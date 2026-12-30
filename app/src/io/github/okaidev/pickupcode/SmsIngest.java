package io.github.okaidev.pickupcode;

import android.content.Context;
import android.os.Bundle;
import android.util.Log;

import java.util.Collections;
import java.util.List;

/**
 * 单条短信/通知事件的实际处理器（P1-2）。
 *
 * <p>原逻辑位于 {@code TodoProvider.call("onSms")} 的 Binder 线程中，包含 Room 事务、
 * su/sqlite 写库与通知构建，耗时不可控。现在拆到这里，由 {@link SmsIngestQueue}
 * 的后台单线程调用；{@code TodoProvider} 只负责校验与入队。
 *
 * <p>行为与拆分前保持一致：黑名单 → 提取 → 本地库 ingest → 系统待办写穿 → 通知 →
 * 诊断事件，返回字段与原 {@code onSms} 回执相同。
 */
final class SmsIngest {

    private static final String TAG = "PICKUPDEBUG";

    private SmsIngest() {
    }

    /**
     * 处理一条已通过入口校验（非空、长度、时间钳制）的事件。
     *
     * @param test 链路测试/导入标记，原样传给本地库
     * @return 与原 onSms 回执一致的 Bundle（rc=0；失败信息在 status/diag）
     */
    static Bundle process(Context ctx, String sender, String body, long ts, boolean test) {
        DiagEvents.Event diag = new DiagEvents.Event();
        boolean isNoti = sender != null && sender.startsWith("通知:");
        diag.kind = isNoti ? "通知" : "短信";
        diag.eventTime = ts;
        diag.sender = sender == null ? "" : sender;
        diag.len = body == null ? 0 : body.length();
        diag.feature = true;

        if (body == null || body.trim().isEmpty()) {
            Log.i(TAG, "INGEST: 空正文，跳过");
            diag.stage = "empty_body";
            DiagEvents.record(ctx, diag);
            return statusOnly("empty_body", 0, 0, 0, 0, "");
        }
        long now = System.currentTimeMillis();
        if (ts <= 0 || ts > now + 24L * 60L * 60L * 1000L) ts = now;

        // 4.0 Stage 2：先落本地取件库，再走系统待办写穿。
        // 本地库只在 App 进程使用，Hook/SystemDirectWriter 不引用 Room。
        boolean blacklisted = TodoWriter.isBlacklisted(ctx, body);
        diag.blacklisted = blacklisted;
        List<String> parsed = blacklisted
                ? Collections.emptyList()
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
                        test, ts);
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
                local == null ? Collections.emptyList() : local.completedReplays, ts);
        List<String> wrote = outcome.written;
        boolean localNew = local != null && local.hasNew();
        // 小米聚合通知：本地新增时 PickupRepository.ingest 已经通过 pendingAvailable
        // 触发过一次带提醒的刷新（非测试记录）；这里再调 notifyCodes 会重复快照/重建通知。
        // ColorOS/荣耀等非小米路径 pendingAvailable 不做事，仍需 notifyCodes 分条通知。
        boolean localAlertHandled = localNew && !test && XiaomiSurfaces.active(ctx);
        boolean notified = false;
        if (!wrote.isEmpty()) {
            Log.i(TAG, "INGEST: "
                    + ("local_only".equals(outcome.status) ? "仅记入内部记录 " : "已写入待办 ")
                    + wrote.size() + "条");
            if (!localAlertHandled) Notifier.notifyCodes(ctx, wrote, null);
            notified = true;
        } else if (localNew) {
            // 系统待办已存在（或写入失败），但本地库首次记录：仍然提醒，
            // 因为本地取件库是 4.0 的事实源。
            Log.i(TAG, "INGEST: 本地首次记录 " + parsed.size() + "条");
            if (!localAlertHandled) Notifier.notifyCodes(ctx, parsed, null);
            notified = true;
        } else if (outcome.failedCount > 0 && !blacklisted) {
            String writeDiag = outcome.diagnostic;
            Log.e(TAG, "INGEST: 提取到取件码但写入失败: " + writeDiag);
            Notifier.notifyWriteFailed(ctx,
                    writeDiag == null || writeDiag.trim().isEmpty() ? "原因未知" : writeDiag);
            notified = true;
        } else if (outcome.dedupCount > 0) {
            Log.i(TAG, "INGEST: 全部命中去重 n=" + outcome.dedupCount);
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
        Log.i(TAG, "INGEST: status=" + outcome.status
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

    /** 仅带状态的回执（空正文等防御分支）。 */
    static Bundle statusOnly(String status, int codeCount, int written, int dedup, int failed,
                             String diag) {
        Bundle r = new Bundle();
        r.putInt("rc", 0);
        r.putString("status", status);
        r.putInt("code_count", codeCount);
        r.putInt("written_count", written);
        r.putInt("dedup_count", dedup);
        r.putInt("failed_count", failed);
        r.putString("diag", diag == null ? "" : diag);
        r.putString("result", "[]");
        return r;
    }
}
