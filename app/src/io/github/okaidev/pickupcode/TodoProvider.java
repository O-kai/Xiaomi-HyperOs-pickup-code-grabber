package io.github.okaidev.pickupcode;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.util.Log;

/**
 * 跨进程事实入口（ContentProvider 唤醒机制）：
 * Hook 进程（短信/电话/system_server）通过 ContentResolver.call 把事件交给模块自身进程，
 * 此处完成：校验调用方 → 提取 → 去重 → 写待办 → 通知。
 *
 * 选择 Provider 而非广播：Provider 调用不受 MIUI 后台冻结/进程冷启动限制。
 *
 * 安全边界（4.0 Stage 0）：
 *  - Provider 必须 exported=true，否则系统进程无法唤醒 App；
 *  - 但 exported=true 不等于任意 App 可调用：onSms/onMissed 只接受系统/电话/短信/
 *    telephony provider/自身 UID；markDone 只接受自身 UID；
 *  - 历史 SmsEventReceiver 广播入口已移除，避免任意 App 发广播伪造短信。
 */
public class TodoProvider extends ContentProvider {

    private static final String TAG = "PICKUPDEBUG";
    private static final String METHOD_ON_SMS = "onSms";
    private static final String METHOD_MARK_DONE = "markDone";
    static final String APP_PARCEL_PREF = "app_parcel_enabled";
    /** r4：通知钩子自检回执。只落探针文件，不提取、不写库 */
    private static final String METHOD_SELFTEST = "selftest";

    private static final int MAX_BODY_CHARS = 4000;
    /** P2-2：按调用方 UID 做速率限制，防止白名单身份被异常高频触发 */
    private static final IpcRateLimiter RATE_LIMITER = new IpcRateLimiter();
    private static final int MAX_SENDER_CHARS = 128;
    private static final long MAX_FUTURE_SKEW_MS = 24L * 60L * 60L * 1000L;

    @Override
    public boolean onCreate() {
        // v3.0.0 架构修复：Provider 是模块进程被短信 Hook 唤起的冷启动入口，
        // 此处必须初始化规则引擎——否则用户从未手动打开 App 时，
        // 热更新 rules.json 与用户自定义规则都不会生效（会静默回落到编译内置规则）
        try {
            PickupExtractor.init(getContext());
        } catch (Throwable t) {
            Log.w(TAG, "Provider init rules skipped: " + t);
        }
        return true;
    }

    /** 从通知正文里取自检 token：PICKUP-SELFTEST:abc123 → abc123 */
    static String extractSelfTestToken(String body) {
        if (body == null) return null;
        int i = body.indexOf(NotiSelfTest.PREFIX);
        if (i < 0) return null;
        String rest = body.substring(i + NotiSelfTest.PREFIX.length()).trim();
        int cut = rest.length();
        for (int k = 0; k < rest.length(); k++) {
            char c = rest.charAt(k);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '-' || c == '_')) {
                cut = k;
                break;
            }
        }
        String token = rest.substring(0, cut);
        return token.length() > 64 ? token.substring(0, 64) : token;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        final Context ctx = getContext();
        final int callingUid = Binder.getCallingUid();
        if (!RATE_LIMITER.allow(callingUid, System.currentTimeMillis())) {
            Log.w(TAG, "IPC rate limited: method=" + method + " " + CallerPolicy.describe(ctx, callingUid));
            return error("rate_limited");
        }

        if ("appParcelEnabled".equals(method) || "onAppParcel".equals(method)) {
            if (!CallerPolicy.isAppParcelUid(ctx, callingUid, arg)) {
                return denied(ctx, callingUid, method);
            }
            boolean enabled = ctx.getSharedPreferences("dedup", Context.MODE_PRIVATE)
                    .getBoolean(APP_PARCEL_PREF, false);
            if ("appParcelEnabled".equals(method)) {
                Bundle result = new Bundle();
                result.putBoolean("enabled", enabled);
                return result;
            }
            if (!enabled) return error("app_parcel_disabled");
            // Authorization uses the producer UID; downstream writes and notifications
            // must use this module's identity rather than the producer's Binder identity.
            long identity = Binder.clearCallingIdentity();
            try {
                return ingestAppParcel(ctx, arg, extras);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        if (METHOD_MARK_DONE.equals(method)) {
            // 标记已取件只能由模块自身发起（通知动作/链路测试都在 App 进程）。
            // 旧实现允许任意 App 通过 Provider 传一个合法码把用户待办标记完成。
            if (!CallerPolicy.isSelf(callingUid)) {
                return denied(ctx, callingUid, method);
            }
            if (arg == null || arg.trim().isEmpty()) {
                return error("empty_code");
            }
            String code = arg.trim();
            // 与通知动作/本地库统一：纯数字码（72778 / 267961）同样合法；
            // 目标写入仍受 TodoLinks 回执约束，无回执的码不会改任何系统待办。
            if (!TodoContent.isValidCode(code)) {
                Log.w(TAG, "MARK_DONE(call) 拒绝非法入参: " + Privacy.code(code));
                return error("invalid_code");
            }
            if (ctx == null) {
                return error("no_context");
            }
            // v4.0.3：写入目标可多选，标记已取也要覆盖所有勾选的库
            int okCount = TodoWriter.markDoneAll(ctx, code);
            int rc = okCount > 0 ? 0 : -1;
            Log.i(TAG, "MARK_DONE(call): " + Privacy.code(code) + " rc=" + rc
                    + " targets=" + okCount);
            Bundle r = new Bundle();
            r.putInt("rc", rc);
            return r;
        }

        if (METHOD_SELFTEST.equals(method)) {
            // r4：自检回执。system_server 侧 NotiHook 看到 PICKUP-SELFTEST 前缀就调这里，
            // 说明「钩子装上了 + 能跨进程回执 + Provider 被放行」三件事同时成立。
            if (!CallerPolicy.isTrustedSmsUid(ctx, callingUid)) {
                return denied(ctx, callingUid, method);
            }
            if (extras == null || ctx == null) {
                return error("empty_extras");
            }
            String body = extras.getString("body");
            String token = extractSelfTestToken(body);
            if (token == null || token.isEmpty()) {
                return error("no_token");
            }
            try {
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("token", token);
                o.put("ts", System.currentTimeMillis());
                o.put("sender", extras.getString("sender", ""));
                o.put("sdk", android.os.Build.VERSION.SDK_INT);
                java.io.File f = new java.io.File(ctx.getFilesDir(), NotiSelfTest.FILE);
                java.io.FileOutputStream fo = new java.io.FileOutputStream(f, false);
                try {
                    fo.write(o.toString().getBytes("UTF-8"));
                    fo.flush();
                } finally {
                    fo.close();
                }
            } catch (Throwable t) {
                Log.w(TAG, "SELFTEST 写探针失败: " + t);
                return error("probe_write_failed");
            }
            // token 是随机串，不含取件码与手机号，可以进日志
            Log.i(TAG, "SELFTEST 回执已记录: " + token);
            Bundle r = new Bundle();
            r.putInt("rc", 0);
            return r;
        }

        if (METHOD_ON_SMS.equals(method)) {
            if (!CallerPolicy.isTrustedSmsUid(ctx, callingUid)) {
                return denied(ctx, callingUid, method);
            }
            if (extras == null || ctx == null) {
                return error("empty_extras");
            }

            String sender = extras.getString("sender");
            String body = extras.getString("body");
            long ts = extras.getLong("ts", System.currentTimeMillis());
            boolean miss = extras.getBoolean("miss", false);
            boolean isNoti = sender != null && sender.startsWith("通知:");
            DiagEvents.Event diag = new DiagEvents.Event();
            diag.kind = isNoti ? "通知" : "短信";
            diag.eventTime = ts;
            diag.sender = sender == null ? "" : sender;
            diag.len = body == null ? 0 : body.length();

            if (body == null || body.trim().isEmpty()) {
                Log.i(TAG, "PROVIDER-CALL: 空正文，跳过");
                diag.stage = "empty_body";
                DiagEvents.record(ctx, diag);
                return error("empty_body");
            }
            if (body.length() > MAX_BODY_CHARS) {
                // 只记录长度，不打印正文；避免日志/诊断泄露。
                Log.w(TAG, "PROVIDER-CALL: body too long len=" + body.length());
                diag.stage = "body_too_long";
                DiagEvents.record(ctx, diag);
                return error("body_too_long");
            }
            if (sender != null && sender.length() > MAX_SENDER_CHARS) {
                sender = sender.substring(0, MAX_SENDER_CHARS);
            }
            long now = System.currentTimeMillis();
            if (ts <= 0 || ts > now + MAX_FUTURE_SKEW_MS) {
                ts = now;
            }

            // 漏抓样本：通知通道在模块 App 进程记录（有 Context），不需要再走广播。
            if (miss) {
                try {
                    MissedSmsStore.record(ctx, sender == null ? "" : sender, body);
                    Log.i(TAG, "PROVIDER-CALL: missed sample recorded");
                } catch (Throwable t) {
                    Log.w(TAG, "PROVIDER-CALL: missed sample failed: " + t);
                }
                diag.kind = "通知漏抓";
                diag.stage = "miss_sample";
                DiagEvents.record(ctx, diag);
                Bundle r = new Bundle();
                r.putInt("rc", 0);
                return r;
            }

            Log.i(TAG, "PROVIDER-CALL: sender=" + Privacy.sender(sender) + " ts=" + ts);
            // v3.0.0：发送方以显式参数传入（避免并发时号码与短信错配）
            // v2.8.0：预检放宽为「含快递特征词」——提取与漏抓错题本判定都在 handle 内完成
            boolean feature = PickupExtractor.hasFeatureWords(sender, body);
            diag.feature = feature;
            if (!feature) {
                Log.i(TAG, "PROVIDER-CALL: 非取件短信，跳过");
                diag.stage = "not_pickup";
                diag.preview = body;
                DiagEvents.record(ctx, diag);
                Bundle r = new Bundle();
                r.putInt("rc", 0);
                r.putString("status", "not_pickup");
                r.putInt("code_count", 0);
                r.putString("result", "[]");
                return r;
            }

            // 4.0 Stage 2：先落本地取件库，再走系统待办写穿。
            // 本地库只在 App 进程使用，Hook/SystemDirectWriter 不引用 Room。
            boolean blacklisted = TodoWriter.isBlacklisted(ctx, body);
            diag.blacklisted = blacklisted;
            java.util.List<String> parsed = blacklisted
                    ? java.util.Collections.emptyList()
                    : PickupExtractor.extract(sender, body);
            diag.parsed = parsed.size();
            if (blacklisted) diag.preview = body;
            // v4.0.3 第二轮：「软件内部记录」关掉时不往 Room 落数据。
            // 用户在那个开关上表达的是「不要 App 帮我记」，此时还偷存一份就是撒谎；
            // 系统待办的写入与通知不受影响，那条链路照常。
            final boolean localOn = NotesBackend.localSelected(ctx);
            PickupRepository.IngestResult local = null;
            if (localOn && !blacklisted && !parsed.isEmpty()) {
                try {
                    local = PickupRepository.get(ctx).ingest(
                            sender, body, parsed,
                            TodoWriter.resolveSource(sender, body),
                            TodoWriter.extractPlace(sender, body),
                            extras.getBoolean("test", false), ts);
                } catch (Throwable t) {
                    Log.w(TAG, "LOCAL DB ingest failed: " + t);
                    diag.localError = String.valueOf(t);
                }
            }
            if (local != null) {
                diag.localNew = local.inserted;
                diag.localTouched = local.touched;
                diag.replays = local.completedReplays.size();
            }

            // v4.0.2 第八轮（来自 PR #14）：用「这条事件自己的结果」判断，
            // 不再读进程级的 lastWriteDiag / lastDedupHits——
            // 两条短信并发时那份全局状态会被后一条覆盖，导致误报/漏报。
            TodoWriter.HandleResult outcome = TodoWriter.handleDetailed(ctx, sender, body,
                    local == null ? java.util.Collections.emptyList() : local.completedReplays, ts);
            java.util.List<String> wrote = outcome.written;
            boolean localNew = local != null && local.hasNew();
            boolean notified = false;
            if (!wrote.isEmpty()) {
                Log.i(TAG, "PROVIDER-CALL: "
                        + ("local_only".equals(outcome.status) ? "仅记入内部记录 " : "已写入待办 ")
                        + wrote.size() + "条");
                Notifier.notifyCodes(ctx, wrote, null);
                notified = true;
            } else if (localNew) {
                // 系统待办已存在（或写入失败），但本地库首次记录：仍然提醒，
                // 因为本地取件库是 4.0 的事实源。
                Log.i(TAG, "PROVIDER-CALL: 本地首次记录 " + parsed.size() + "条");
                Notifier.notifyCodes(ctx, parsed, null);
                notified = true;
            } else if (outcome.failedCount > 0 && !blacklisted) {
                String writeDiag = outcome.diagnostic;
                Log.e(TAG, "PROVIDER-CALL: 提取到取件码但写入失败: " + writeDiag);
                Notifier.notifyWriteFailed(ctx,
                        writeDiag == null || writeDiag.trim().isEmpty() ? "原因未知" : writeDiag);
                notified = true;
            } else if (outcome.dedupCount > 0) {
                Log.i(TAG, "PROVIDER-CALL: 全部命中去重 n=" + outcome.dedupCount);
            }
            diag.outcome = outcome.status;
            diag.stage = outcome.status;
            diag.codeCount = outcome.codeCount;
            diag.written = wrote.size();
            diag.dedup = outcome.dedupCount;
            diag.failed = outcome.failedCount;
            diag.writeDiag = outcome.diagnostic == null ? "" : outcome.diagnostic;
            diag.notified = notified;
            if (parsed.isEmpty() && diag.preview.isEmpty()) diag.preview = body;
            DiagEvents.record(ctx, diag);
            Log.i(TAG, "PROVIDER-CALL: status=" + outcome.status
                    + " codes=" + outcome.codeCount + " written=" + wrote.size()
                    + " dedup=" + outcome.dedupCount + " failed=" + outcome.failedCount);
            Bundle r = new Bundle();
            r.putInt("rc", 0);
            r.putString("status", outcome.status);
            r.putInt("code_count", outcome.codeCount);
            r.putInt("written_count", wrote.size());
            r.putInt("dedup_count", outcome.dedupCount);
            r.putInt("failed_count", outcome.failedCount);
            r.putString("diag", outcome.diagnostic == null ? "" : outcome.diagnostic);
            r.putString("result", wrote.toString());   // 兼容旧调用方
            return r;
        }
        return null;
    }

    private Bundle denied(Context ctx, int uid, String method) {
        Log.w(TAG, "IPC denied: method=" + method + " " + CallerPolicy.describe(ctx, uid));
        Bundle b = new Bundle();
        b.putInt("rc", -3);
        b.putString("error", "unauthorized");
        return b;
    }

    private Bundle ingestAppParcel(Context ctx, String pkg, Bundle extras) {
        if (extras == null) return error("empty_extras");
        String code = extras.getString("code");
        String place = extras.getString("place", "—");
        if (!AppParcelData.validCode(code) || place == null || place.length() > 200) {
            return error("invalid_parcel");
        }
        AppParcelData.Event event = new AppParcelData.Event(code, place);
        String body = "取件码 " + code + "｜" + event.place;
        if (TodoWriter.isBlacklisted(ctx, body)) return error("blacklisted");
        java.util.List<String> codes = java.util.Collections.singletonList(code);
        PickupRepository.IngestResult local = null;
        try {
            if (NotesBackend.localSelected(ctx)) {
                local = PickupRepository.get(ctx).ingest("App:" + pkg, body, codes,
                        AppParcelData.label(pkg), event.place, false);
            }
            if (local != null && local.completedReplays.contains(code)) {
                Bundle result = new Bundle();
                result.putInt("rc", 0);
                result.putString("status", "completed_replay");
                return result;
            }
            TodoWriter.HandleResult outcome = TodoWriter.handleAppParcel(ctx, pkg, event);
            if (!outcome.written.isEmpty() || (local != null && local.hasNew())) {
                Notifier.notifyCodes(ctx, codes, null);
            }
            Bundle result = new Bundle();
            // A failure must remain retryable by the producer.
            result.putInt("rc", outcome.failedCount > 0 ? -1 : 0);
            result.putString("status", outcome.status);
            return result;
        } catch (Throwable t) {
            Log.w(TAG, "APP-DATA ingest failed: " + t.getClass().getSimpleName());
            return error("ingest_failed");
        }
    }

    private Bundle error(String reason) {
        Bundle b = new Bundle();
        b.putInt("rc", -2);
        b.putString("error", reason == null ? "unknown" : reason);
        return b;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}
