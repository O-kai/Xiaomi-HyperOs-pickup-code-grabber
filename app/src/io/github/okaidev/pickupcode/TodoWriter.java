package io.github.okaidev.pickupcode;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 待办写入器（P2）：在模块自身进程运行。
 * 流程：提取取件码 → 去重（本地指纹 On）→ su sqlite3 直写目标库（堆栈置顶）→ 日志
 * v2.7.0：目标库由 NotesBackend 决定（小米笔记 todo.db / ColorOS 日历 tasks.db / ColorOS 便签
 * nearme_note.db），置顶与完成算法随后端自动切换（多 ROM 支持）。
 */
public class TodoWriter {

    private static final String TAG = "PICKUPDEBUG";
    // sqlite3 部署在【应用私有目录】（卸载时随应用数据自动删除），依赖库同目录
    private static final String LIBS = RuntimePaths.LIBS;
    private static final String SQLITE = RuntimePaths.SQLITE;
    private static final String PREFS = "dedup";
    private static final int DEDUP_MAX = 500;

    /** 最近一次 su/sqlite 执行记录（诊断报告用）：含失败原因与命令输出 */
    private static volatile String lastWriteDiag =
            "尚未执行过写库操作（还没有收到取件短信/跑过一键测试）";

    public static String getLastWriteDiag() { return lastWriteDiag; }

    /**
     * 本次调用线程最近一次写库诊断（2026-12-31 P2-5）。
     *
     * <p>全局 {@link #lastWriteDiag} 仍保留给诊断报告/界面展示“最近一次”；
     * 但并发事件时全局值会被后一条覆盖，`HandleResult.diagnostic` 必须取本线程的值。
     */
    private static final ThreadLocal<String> THREAD_DIAG = new ThreadLocal<>();

    static void setLastWriteDiag(String diag) {
        lastWriteDiag = diag;
        if (diag == null) THREAD_DIAG.remove();
        else THREAD_DIAG.set(diag);
    }

    private static String currentWriteDiag() {
        String d = THREAD_DIAG.get();
        return d != null ? d : lastWriteDiag;
    }

    private static void clearThreadDiag() { THREAD_DIAG.remove(); }

    /**
     * v3.0.0：最近一次处理中被去重拦截的指纹（多条以 ; 分隔）
     * 用途：区分「写入失败」与「命中去重（本就写过了）」——
     * 两者返回给调用方的 wrote 列表都是空的，若不区分会被误报成失败。
     */
    private static volatile String lastDedupHits = "";

    public static String getLastDedupHits() { return lastDedupHits; }

    /**
     * 黑名单默认关键词（唯一来源）。
     *
     * <p>v4.0 收口：这段词表原先在四个地方各抄一份——写入判断、跨进程快照、
     * 系统进程兜底、界面上的「恢复默认」。抄四份的代价是改了一处另三处不跟着改，
     * 于是「界面里显示的默认」和「真正生效的默认」可能对不上。
     */
    public static final String DEFAULT_BLACKLIST = TodoContent.DEFAULT_BLACKLIST;

    /** 模板模式：0=极简（仅取件码） 1=完整（默认） 2=自定义模板 */
    public static final int MODE_MIN = TodoContent.MODE_MIN;
    public static final int MODE_FULL = TodoContent.MODE_FULL;
    public static final int MODE_CUSTOM = TodoContent.MODE_CUSTOM;

    /**
     * 自定义模板的默认内容（也是「完整」模式的实际写法）。
     *
     * <p>v4.0 收口：这段字符串原先在三个地方各抄一份（写入默认值、
     * 空模板兜底、界面里的模板编辑初值）。抄三份的代价是改了一处
     * 另两处不会跟着改——正是本项目在规则集上踩过的坑，这里不再重复。
     */
    public static final String TPL_DEFAULT = TodoContent.TPL_DEFAULT;

    /**
     * 单条事件的写入结果（v4.0.2 第八轮，来自 PR #14）。
     *
     * <p>为什么需要它：原来 Provider 只能用全局的 {@code lastWriteDiag} /
     * {@code lastDedupHits} 判断「这条事件到底写成功没有」。这两份状态是
     * <b>进程级共享</b>的，两条短信并发时，后一条的结果会覆盖前一条——
     * 于是把 A 的失败报到 B 头上，或者反过来把真失败当成去重吞掉。
     *
     * <p>现在每条事件带着自己的结果返回，跨进程回执用它，不再看全局变量。
     */
    public static final class HandleResult {
        /** 真正写进待办的取件码 */
        public final List<String> written;
        /** 本条事件解析出的取件码个数 */
        public final int codeCount;
        /** 命中去重（之前写过）的个数 */
        public final int dedupCount;
        /** 写入失败的个数 */
        public final int failedCount;
        /** 黑名单 / 无码 / 全部去重 / 全写失败 / 部分成功 / 全成功 */
        public final String status;
        /** 最近一次失败原因（供诊断，不含短信正文） */
        public final String diagnostic;

        HandleResult(List<String> written, int codeCount, int dedupCount,
                     int failedCount, String status, String diagnostic) {
            this.written = written;
            this.codeCount = codeCount;
            this.dedupCount = dedupCount;
            this.failedCount = failedCount;
            this.status = status;
            this.diagnostic = diagnostic;
        }
    }

    /** 入口：模块进程收到短信事件后处理一条短信（只要写入成功的码） */
    public static List<String> handle(Context ctx, String sender, String body) {
        return handleDetailed(ctx, sender, body).written;
    }

    /**
     * 入口（带结果）：处理一条事件，返回这条事件自己的结果。
     * 需要跨进程回执或区分「去重 / 失败」时用这个。
     */
    public static HandleResult handleDetailed(Context ctx, String sender, String body) {
        return handleDetailed(ctx, sender, body, java.util.Collections.emptyList());
    }

    static HandleResult handleDetailed(Context ctx, String sender, String body, List<String> completedReplays) {
        return handleDetailed(ctx, sender, body, completedReplays, 0L);
    }

    /**
     * 带事件原始时间的入口：短信传短信时间，通知/测试传当前时间（或 0）。
     *
     * <p>待办模板里的 {time} 与去重日期都按这个时间算，和本地库 receivedAt 保持同一口径；
     * 事件时间不会晚于当前时间。用显式参数一路传，不存进程级静态字段，避免并发串时间。
     */
    static HandleResult handleDetailed(Context ctx, String sender, String body,
                                       List<String> completedReplays, long eventTime) {
        // v3.0.0：记录发送方，供用户规则的 senderContains 过滤使用
        // v3.0.0：发送方以显式参数一路传递到提取引擎（避免并发串号）
        // 黑名单预检（12306/银行/广告等）
        if (isBlacklisted(ctx, body)) {
            Log.i(TAG, "blacklist skip: len=" + body.length());
            return new HandleResult(new ArrayList<>(), 0, 0, 0, "blacklisted", "");
        }
        List<String> codes = new ArrayList<>(PickupExtractor.extract(sender, body));
        int parsedCount = codes.size();
        codes.removeAll(completedReplays);
        if (parsedCount > 0 && codes.isEmpty()) {
            return new HandleResult(codes, parsedCount, parsedCount, 0, "completed_replay", "");
        }
        if (codes.isEmpty()) {
            // v4.1.0：错题本只收「有码形 token 但没认出来」的短信。
            //
            // 原来只要求「含快递特征词」，结果真机上 20 条样本全是
            // 派送中 / 已签收 / 商家已接单 / 包裹已寄出 这类状态通知——
            // 它们本来就没有取件码，谈不上"漏抓"，只是把错题本灌满噪声。
            //
            // lookLikePickupSms = 特征词 + 至少一个码形 token（3~9 位数字等）。
            // 代价：真·没有数字码的取件通知（"请凭手机号取件"）不再进错题本——
            // 但它本来也没有码可提取，记下来也没法修。
            if (PickupExtractor.lookLikePickupSms(sender, body)) {
                MissedSmsStore.record(ctx, sender, body);
            }
            return new HandleResult(codes, 0, 0, 0, "no_code", "");
        }

        return handleParsedDetailed(ctx, codes, resolveSource(sender, body),
                extractPlace(sender, body), eventTime);
    }

    /** Structured app data already contains a code and place; do not reparse it as SMS. */
    static HandleResult handleAppParcel(Context ctx, String pkg, AppParcelData.Event event) {
        String body = "取件码 " + event.code + "｜" + event.place;
        if (isBlacklisted(ctx, body)) {
            return new HandleResult(new ArrayList<>(), 0, 0, 0, "blacklisted", "");
        }
        return handleParsedDetailed(ctx, java.util.Collections.singletonList(event.code),
                AppParcelData.label(pkg), event.place, 0L);
    }

    private static HandleResult handleParsedDetailed(Context ctx, List<String> codes,
                                                     String source, String place,
                                                     long eventTime) {
        long at = RecordText.effectiveTime(eventTime, System.currentTimeMillis());
        String time = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date(at));
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        // v4.0.3 第二轮：写入目标 = 系统待办 + 软件内部记录。
        // 这里拿到的是「要写的待办库」列表；空 = 用户把系统待办全关了，
        // 只留内部记录（App 与桌面小组件里仍然看得到这条码）。
        final java.util.List<String> todoTargets = NotesBackend.todoTargets(ctx);
        final boolean noTodo = todoTargets.isEmpty();

        List<String> wrote = new ArrayList<>();
        StringBuilder dedupBuf = new StringBuilder();
        int dedupCount = 0;
        int failedCount = 0;
        String failureDiagnostic = "";

        // v3.1.0：去重集合的读-改-写必须在同一个锁内（跨进程/跨通道唯一防线）。
        // 2026-12-31 P1-1：锁内只做内存集合操作与 apply，不再执行任何 su/sqlite 写库 IO。
        // 这样一次 root 授权超时不会把后续短信/通知/已取件的去重判定一起堵死。
        final int mode;
        final String customTpl;
        final String day = time.length() >= 10 ? time.substring(0, 10) : time;
        final List<String> pending = new ArrayList<>();
        synchronized (DEDUP_LOCK) {
            Set<String> seen = new LinkedHashSet<>(prefs.getStringSet("seen", new LinkedHashSet<>()));
            mode = prefs.getInt("todo_mode", MODE_FULL);
            customTpl = prefs.getString("todo_custom", TPL_DEFAULT);
            for (String code : codes) {
                String fingerprint = code + "|" + day;
                if (noTodo && seen.contains(fingerprint)) {
                    if (dedupBuf.length() > 0) dedupBuf.append("; ");
                    dedupBuf.append(fingerprint);
                    dedupCount++;
                    continue;
                }
                // 先在短锁内预留指纹，写库失败时在阶段 3 撤销；同一码并发事件进入写库阶段后
                // 会在 WRITE_LOCK 内重新查目标库（activeTodoExists），不会双写。
                seen.add(fingerprint);
                pending.add(code);
            }
            TodoContent.trimSeen(seen, DEDUP_MAX);
            // 不回写 todo_mode：它是用户在设置页改的偏好，写库期间用户可能刚好改过；
            // 用读到的旧值回写会把新设置覆盖掉（T10）。默认值由读取方兜底（MODE_FULL）。
            prefs.edit().putStringSet("seen", seen).apply();
        }

        // 阶段 2：写库在 DEDUP_LOCK 之外进行；WRITE_LOCK 保留“同一时刻只写一个系统待办”
        // 的串行保证（原 writeTodoFor 的 synchronized 已移到这里），但不再阻塞去重集合读写。
        List<String> failedFingerprints = new ArrayList<>();
        for (String code : pending) {
            String fingerprint = code + "|" + day;
            if (noTodo) {
                // 一个系统待办都没勾：本地库已由 Provider 写好（内部记录开着的话），
                // 这里不再碰系统库。仍走一遍去重集合，保证同一条短信重发不会重复提醒。
                wrote.add(code);
                Log.i(TAG, "TODO SKIP (no todo target): " + Privacy.code(code));
                continue;
            }
            String content = buildContent(mode, customTpl, code, source, place, time);
            boolean ok = true;
            boolean missingTarget = false;
            clearThreadDiag();
            synchronized (WRITE_LOCK) {
                // Check every target before inserting, even on the next day or after
                // fingerprint eviction. Partial retries must not duplicate successful targets.
                // Re-check inside WRITE_LOCK: a concurrent event for the same code may have
                // written it while this event was waiting.
                for (String target : todoTargets) {
                    if (activeTodoExists(ctx, java.util.Collections.singletonList(target), code)) {
                        if (mode == MODE_FULL) fillBlankInTarget(ctx, target, code, source, place);
                        continue;
                    }
                    missingTarget = true;
                    if (!writeTodoFor(ctx, target, code, content, buildTitle(code, content), place)) {
                        ok = false;
                    }
                }
            }
            if (!missingTarget) {
                if (dedupBuf.length() > 0) dedupBuf.append("; ");
                dedupBuf.append(fingerprint);
                dedupCount++;
                continue;
            }
            if (ok) {
                wrote.add(code);
                Log.i(TAG, "TODO OK: " + Privacy.code(code));
            } else {
                failedCount++;
                failureDiagnostic = currentWriteDiag();
                Log.e(TAG, "TODO FAIL: " + Privacy.code(code));
                // v3.1.0 修复：写入失败必须把指纹撤掉。
                // 否则一次 su 授权超时 / sqlite3 异常，就会让这个取件码被去重永久挡掉——
                // 用户再也收不到这条提醒，且界面上看不出任何异常。
                failedFingerprints.add(fingerprint);
                if (failureDiagnostic == null || failureDiagnostic.isEmpty()) {
                    setLastWriteDiag("写入失败（原因未记录）");
                    failureDiagnostic = currentWriteDiag();
                }
            }
        }

        // 阶段 3：只把失败码的指纹撤销；成功/去重/仅本地模式的预留保留。
        if (!failedFingerprints.isEmpty()) {
            synchronized (DEDUP_LOCK) {
                Set<String> seen = new LinkedHashSet<>(prefs.getStringSet("seen", new LinkedHashSet<>()));
                seen.removeAll(failedFingerprints);
                TodoContent.trimSeen(seen, DEDUP_MAX);
                prefs.edit().putStringSet("seen", seen).apply();
            }
        }

        lastDedupHits = dedupBuf.toString();
        String status = failedCount > 0
                ? (wrote.isEmpty() ? "write_failed" : "partial")
                : (wrote.isEmpty() ? "deduplicated"
                        : (noTodo ? "local_only" : "written"));
        return new HandleResult(wrote, codes.size(), dedupCount, failedCount,
                status, failureDiagnostic == null ? "" : failureDiagnostic);
    }

    /**
     * 目标库里是否还有这条取件码的**未完成**待办（v4.1.0）。
     *
     * <p>去重指纹只记「写过」，不记「还在不在」：用户在日历里把待办删掉或划掉之后，
     * 指纹仍然会挡掉后续相同的短信——驿站重发短信时就表现为
     * 「取件记录里有、待办里没有」（真机反馈 2026-11-10）。
     *
     * <p>每次插入前检查各目标，不以当天指纹作为前提。荣耀侧走 Provider 查询，
     * 其他 ROM 使用只读 count 探针；有回执时仍严格校验目标 ID 与正文。
     */
    private static boolean activeTodoExists(Context ctx, java.util.List<String> targets, String code) {
        for (String t : targets) {
            try {
                if (NotesBackend.BACKEND_HONOR_TODO.equals(t)) {
                    if (HonorWriter.exists(ctx, t, code)) return true;
                } else if (NotesBackend.BACKEND_OBSIDIAN.equals(t)) {
                    String target = ObsidianBackend.targetPath(ctx);
                    String text = target == null ? null : ObsidianStore.readText(target);
                    if (fileHasOpenTask(text, code)) return true;
                } else if (NotesBackend.BACKEND_NUBIA.equals(t)) {
                    // nubia 的取件码不在 db 里（标题是「N号柜」、content 是文件名），
                    // SQL 探针查不到，只能按候选待办的正文 XML 判。
                    if (TodoNubia.hasOpenItem(ctx, code)) return true;
                } else {
                    String out = runSqlForOutput(ctx, t, NotesBackend.existsSqlOf(t, code, TodoLinks.notesWhere(ctx, t, code)));
                    if (out != null && out.trim().matches("\\d+") && !out.trim().equals("0")) return true;
                }
            } catch (Throwable e) {
                Log.w(TAG, "activeTodoExists(" + t + ") failed: " + e);
            }
        }
        return false;
    }

    /**
     * v4.2.1：同码后来消息只补空缺到系统待办（不改已有值、不改时间）。
     *
     * <p>每个后端独立处理：读出旧内容 → {@link TodoContentMerge#fill} 判断有没有新信息
     * → 有才 UPDATE。自定义模板/极简模式已在调用方排除；这里再靠 merge 的解析边界兜底，
     * 解析不出来一律不动。写入目标开关由调用方的 todoTargets 保证——关掉的后端不在这个列表里。
     */
    private static void fillBlankInTarget(Context ctx, String backend,
                                          String code, String source, String place) {
        try {
            if (NotesBackend.BACKEND_HONOR_TODO.equals(backend)) {
                HonorWriter.fillBlank(ctx, backend, code, source, place);
                return;
            }
            if (NotesBackend.BACKEND_OBSIDIAN.equals(backend)) {
                fillBlankObsidian(ctx, code, source, place);
                return;
            }
            if (NotesBackend.BACKEND_NUBIA.equals(backend)) {
                fillBlankNubia(ctx, code, source, place);
                return;
            }
            String owned = TodoLinks.notesWhere(ctx, backend, code);
            if (owned == null || "0".equals(owned)) return;
            String row = runSqlForOutput(ctx, backend, NotesBackend.selectOwnedContentSql(backend, owned));
            if (row == null) return;
            int separator = row.indexOf('|');
            if (separator <= 0) return;
            long id = Long.parseLong(row.substring(0, separator));
            String previous = row.substring(separator + 1).replaceFirst("\\r?\\n$", "");
            TodoContentMerge.Result merged = TodoContentMerge.fill(previous, code, source, place);
            if (!merged.changed) return;
            String changed = runSqlForOutput(ctx, backend, ".bail on\n.timeout 5000\n"
                    + NotesBackend.fillOwnedContentSql(backend, id, previous, merged.content));
            if (changed != null && "1".equals(changed.trim())) {
                TodoLinks.remember(ctx, backend, code, NotesBackend.dbPathOf(backend),
                        TodoLinks.table(backend), TodoLinks.column(backend), id, merged.content);
            }
        } catch (Exception e) {
            Log.w(TAG, "Todo field update failed: " + e.getClass().getSimpleName());
        }
    }

    /**
     * Obsidian：同码后来消息只补空缺。
     *
     * <p>定位「含该码的未完成任务行」→ 正文交给 {@link TodoContentMerge#fill}
     * → 命中且有新信息才替换那一行的正文；{@code 📅} 到期日、{@code #标签}、
     * 缩进与复选框一律原样保留。</p>
     */
    private static void fillBlankObsidian(Context ctx, String code, String source, String place) {
        String target = ObsidianBackend.targetPath(ctx);
        if (target == null) return;
        synchronized (ObsidianStore.writeLockFor(target)) {
            String text = ObsidianStore.readText(target);
            if (text == null) return;
            ObsidianBackend.MergeResult mr =
                    ObsidianBackend.fillBlankInText(text, code, source, place);
            if (mr == null || !mr.changed) return;
            ObsidianStore.Result w = ObsidianStore.writeText(target, mr.text);
            if (w.ok) Log.i(TAG, "FILL BLANK: obsidian " + Privacy.code(code));
            else Log.w(TAG, "FILL BLANK(obsidian) 写回失败：" + w.detail);
        }
    }

    /**
     * nubia：同码后来消息只补空缺。
     *
     * <p>按候选待办逐个读正文 XML，只在「含该码的 item」上改 {@code content}；
     * 找到第一条就写回并结束，不继续翻后面的候选。</p>
     */
    private static void fillBlankNubia(Context ctx, String code, String source, String place) {
        try {
            NubiaNotesBackend.loadProfile(ctx);
            String query = NubiaNotesBackend.markDoneCandidateQuerySql();
            if (query == null) return;
            String db = NubiaNotesBackend.configuredDbPath();
            String out = runSqlForPath(ctx, NotesBackend.BACKEND_NUBIA, db,
                    ".timeout 5000\n" + query);
            if (out == null) return;
            String filesDir = NubiaNotesBackend.filesDirOf(db);
            for (String f : NubiaNotesBackend.parseCandidateRows(out)) {
                String xmlPath = filesDir + "/" + f;
                synchronized (ObsidianStore.writeLockFor(xmlPath)) {
                    String xml = ObsidianStore.readText(xmlPath);
                    if (xml == null) continue;
                    String merged = NubiaNotesBackend.fillBlankInXml(xml, code, source, place);
                    if (merged == null || merged.equals(xml)) continue;
                    ObsidianStore.Result w = ObsidianStore.writeAppOwnedText(xmlPath, merged);
                    if (w.ok) Log.i(TAG, "FILL BLANK: nubia " + Privacy.code(code));
                    else Log.w(TAG, "FILL BLANK(nubia) 写回失败：" + w.detail);
                    return;
                }
            }
        } catch (Throwable e) {
            Log.w(TAG, "fillBlankNubia failed: " + e);
        }
    }

    /** v3.1.0：去重集合读-改-写的锁（跨通道并发写入的唯一防线；只做内存操作，禁止放 IO） */
    private static final Object DEDUP_LOCK = new Object();

    /**
     * 写系统待办/标记已取的串行锁（2026-12-31 P1-1）。
     *
     * <p>与 {@link #DEDUP_LOCK} 分离：写库可能因 su 授权/超时阻塞数十秒，
     * 不能把去重集合的读改写一起占住；但同一时刻仍只允许一个写库/已取件操作，
     * 避免并发 sqlite3 写同一目标库和同码双写。
     */
    private static final Object WRITE_LOCK = new Object();

    /**
     * v3.1.0：su + sqlite3 单次执行的超时上限。
     * 没有它，一旦 su 卡在授权弹窗就会永久挂死调用线程；而写库发生在 DEDUP_LOCK 内，
     * 挂死还会连带锁死后续所有短信处理。
     */
    private static final long SU_TIMEOUT_MS = 15_000L;

    /** 统一 SQL 执行器（一键测试 / 已取件 共用，走主目标） */
    public static int runSql(Context ctx, String sql) {
        String out = runSqlForOutput(ctx, sql);
        return out == null ? -1 : 0;
    }

    /** 指定后端执行（多目标写入 / 标记已取用） */
    public static int runSql(Context ctx, String backend, String sql) {
        String out = runSqlForOutput(ctx, backend, sql);
        return out == null ? -1 : 0;
    }

    /** 统一 SQL 执行器（返回输出；多路径 su 尝试），走主目标 */
    public static String runSqlForOutput(Context ctx, String sql) {
        return runSqlForOutput(ctx, NotesBackend.detect(ctx), sql);
    }

    /**
     * 统一 SQL 执行器（指定后端）。
     *
     * <p>v4.0.3：写入目标改成多选之后，同一段 SQL 要对多个库各跑一次
     * （小米只有一个库；ColorOS 可以有日历待办 + 便签两个），
     * 所以「用哪个库」必须由调用方显式传进来，不能再在内部读全局状态。
     */
    public static String runSqlForOutput(Context ctx, String backend, String sql) {
        return runSqlForPath(ctx, backend, NotesBackend.dbPathOf(backend), sql);
    }

    /**
     * 统一 SQL 执行器（指定后端 + 指定库文件）。
     *
     * <p>v4.1.0：荣耀侧有多个候选库（{@code task.db} / {@code calendar.db}），
     * 同一个后端要对不同文件各跑一次探测，所以库路径必须能单独传进来。
     */
    public static String runSqlForPath(Context ctx, String backend, String dbPath, String sql) {
        if (ctx == null || sql == null || sql.isEmpty()) {
            setLastWriteDiag("SQL 参数为空");
            return null;
        }
        if (dbPath == null || dbPath.isEmpty()) {
            setLastWriteDiag("目标库路径为空");
            return null;
        }
        String dbPathError = ObsidianStore.validateShellSafe(dbPath);
        if (dbPathError != null) {
            setLastWriteDiag("目标库路径非法：" + dbPathError);
            Log.w(TAG, "runSqlForPath rejected unsafe db path: " + Privacy.path(dbPath));
            return null;
        }
        // v3.1.0：临时文件名唯一化。
        //   此前所有路径共用固定名 todo_sql.sql，而写入本方法的两条调用方互不排斥：
        //     · writeTodo（static synchronized，锁 TodoWriter.class）
        //     · runSql/runSqlForOutput（无锁，来自 TodoProvider 的 Binder 线程与 LauncherActivity 主线程）
        //   new FileOutputStream 是 O_TRUNC，两边会互相抹掉对方刚写的 SQL。
        //   最坏情况：handle() 的 INSERT 脚本被 markDone 的脚本顶掉 → sqlite 返回 0 →
        //   writeTodo 判定成功 → 去重指纹照常落盘 → 该待办永远不会被写入、也永远不重试。
        //   改为「每次唯一文件名 + 用完即删」，彻底消除共享文件。
        File sqlFile = null;
        try {
            File dir = ctx.getFilesDir();
            sqlFile = new File(dir, "todo_sql_" + System.nanoTime() + ".sql");
            try (FileOutputStream fos = new FileOutputStream(sqlFile)) {
                fos.write(sql.getBytes("UTF-8"));
            }
            // v4.0.3：优先走【常驻 root 通道】。
            //
            // Magisk 的 su 每调一次就弹一次「取件码助手已被授予超级用户权限」。
            // 本模块每写一条待办就要调一次 su，于是用户看到的就是「时不时弹一次」
            // （取件短信本身不常有，所以显得随机）。
            //
            // 常驻通道把 su 的调用次数从「每条待办一次」降到「每进程一次」：
            // 第一次建 shell 时弹一次（用户打开 App 时就在建，有心理预期），
            // 之后全程静默。
            String viaShell = runViaRootShell(ctx, backend, dbPath, sqlFile);
            if (viaShell != null) return viaShell;
            // 记住常驻通道给出的原因：它往往就是真因（比如「no such table」），
            // 不能被下面一次性 su 的失败信息覆盖掉——vivo 那份诊断报告就是这么被误导的。
            String shellWhy = currentWriteDiag();

            // HyperOS 的 Magisk su 位于 /product/bin/su（应用 PATH 不含该目录）→ 多路径尝试
            String[] suBins = {"su", "/product/bin/su", "/system/bin/su", "/sbin/su", "/su/bin/su"};
            String trace = "";
            for (String suBin : suBins) {
                Log.i(TAG, "su attempt(" + suBin + ")");
                // Keep query stdout clean: an `id` prefix breaks numeric/schema results.
                Process p;
                try {
                    p = Runtime.getRuntime().exec(new String[]{suBin, "-M", "-c",
                            buildSuCmd(ctx, backend, dbPath, sqlFile)});
                } catch (java.io.IOException e) {
                    trace += "su=" + suBin + " unavailable；";
                    setLastWriteDiag("全部 su 路径失败 → " + trace);
                    continue;
                }
                ProcessOutput.Result result = ProcessOutput.collect(p, SU_TIMEOUT_MS);
                if (result.timedOut) {
                    setLastWriteDiag("写入超时（" + (SU_TIMEOUT_MS / 1000) + "秒）：可能是 root 未授权或授权弹窗未处理");
                    Log.e(TAG, "su attempt(" + suBin + ") timed out " + SU_TIMEOUT_MS + "ms");
                    continue;
                }
                int code = result.code;
                String out = result.out;
                String err = result.err;
                Log.i(TAG, "sqlite exit=" + code);
                if (code == 0) {
                    setLastWriteDiag("OK（su=" + suBin + "）" + (!err.isEmpty()
                            ? " stderr=" + tail(err, 160) : ""));
                    return out;
                }
                trace += "su=" + suBin + " exit=" + code
                        + " err=" + tail(err, 160) + "；";
                // 未授权的 su 会输出 "not found"/"Permission denied" —— 记录下来便于诊断。
                // 把常驻通道的原因一并带上：真因常常在那里（表不存在 / 库路径不对）。
                setLastWriteDiag("写入失败：" + shellWhy + "；一次性 su 也失败 → " + trace);
            }
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            setLastWriteDiag("SQL 执行已中断");
            return null;
        } catch (Throwable t) {
            setLastWriteDiag("runSqlForOutput 异常: " + Privacy.error(t));
            Log.e(TAG, "runSqlForOutput err: " + Privacy.error(t));
            return null;
        } finally {
            // v3.1.0：唯一化临时文件必须用完即删，否则 filesDir 会越积越多
            if (sqlFile != null) {
                try { sqlFile.delete(); } catch (Throwable ignored) { }
            }
        }
    }

    static String tail(String s, int max) {
        return TodoContent.tail(s, max);
    }

    // ===== 纯文本规则已抽到 TodoContent（P2-5 拆分），这里保留旧入口转调 =====
    public static String buildContent(int mode, String customTpl, String code, String source, String place, String time) {
        return TodoContent.buildContent(mode, customTpl, code, source, place, time);
    }

    public static boolean isBlacklisted(Context ctx, String body) {
        return TodoContent.isBlacklisted(ctx, body);
    }

    public static String escape(String s) {
        return TodoContent.escape(s);
    }

    public static String sqlEscapePub(String s) {
        return TodoContent.sqlEscapePub(s);
    }

    public static String extractPlace(String body) {
        return TodoContent.extractPlace(body);
    }

    public static String extractPlace(String sender, String body) {
        return TodoContent.extractPlace(sender, body);
    }

    public static String buildTitle(String code, String content) {
        return TodoContent.buildTitle(code, content);
    }

    public static String resolveSource(String sender, String body) {
        return TodoContent.resolveSource(sender, body);
    }

    public static boolean isValidCode(String s) {
        return TodoContent.isValidCode(s);
    }

    static boolean fileHasOpenTask(String fileText, String code) {
        return TodoContent.fileHasOpenTask(fileText, code);
    }

    static boolean containsSameCode(String fileText, String content) {
        return TodoContent.containsSameCode(fileText, content);
    }

    /**
     * 在所有勾选的待办目标里把某条标记为已取（v4.0.3）。
     *
     * <p>多选之后不能只改一个库：用户勾了两个（ColorOS 日历 + 便签），
     * 只把日历标完成、便签还留着，会留下一条永远清不掉的旧待办。
     *
     * @return 成功写入的目标数；0 表示没有待办目标或全部失败
     */
    public static int markDoneAll(Context ctx, String code) {
        // 2026-12-31 P1-1：与写库共用 WRITE_LOCK（不再占用 DEDUP_LOCK）。
        synchronized (WRITE_LOCK) {
        java.util.List<String> targets = NotesBackend.todoTargets(ctx);
        int ok = 0;
        for (String t : targets) {
            try {
                // v4.1.0：荣耀后端的 SQL 要按实际表结构现场拼，不能取静态模板
                if (NotesBackend.BACKEND_HONOR_TODO.equals(t)) {
                    if (HonorWriter.markDone(ctx, t, code)) ok++;
                    continue;
                }
                // 新后端是文本/两步写入：只在自己分支做白名单校验，
                // 不改 Xiaomi/ColorOS/Honor 既有行为。
                if (NotesBackend.BACKEND_OBSIDIAN.equals(t)) {
                    if (!isValidCode(code)) {
                        Log.w(TAG, "markDone(" + t + ") rejected invalid code");
                        continue;
                    }
                    if (markDoneObsidian(ctx, code)) ok++;
                    continue;
                }
                if (NotesBackend.BACKEND_NUBIA.equals(t)) {
                    if (!isValidCode(code)) {
                        Log.w(TAG, "markDone(" + t + ") rejected invalid code");
                        continue;
                    }
                    if (TodoNubia.markDone(ctx, code)) ok++;
                    continue;
                }
                String owned = TodoLinks.notesWhere(ctx, t, code);
                if (owned == null || "0".equals(owned)) continue;
                if (runSql(ctx, t, NotesBackend.markDoneSqlOf(t, code, owned)) == 0) ok++;
            } catch (Throwable e) {
                Log.w(TAG, "markDone(" + t + ") failed: " + e);
            }
        }
        return ok;
        }
    }

    /**
     * 写入指定后端（v4.0.3 多选目标用）。
     *
     * <p>与 {@link #writeTodo} 的区别只有一处：用哪张表由 {@code backend} 决定，
     * 不再读全局的「当前后端」。</p>
     *
     * <p>{@code place} 只有 nubia / Obsidian 用（按货柜聚合要它），
     * 其余后端完全忽略 —— 所以没有「不带 place」的重载，
     * 免得新后端被从一条没有地点的路径调进来、分组静默失效。</p>
     */
    private static boolean writeTodoFor(Context ctx, String backend,
                                         String code, String content, String title, String place) {
        // 调用方必须持有 WRITE_LOCK（2026-12-31 P1-1：锁从方法级 synchronized 移到 WRITE_LOCK）。
        // v4.1.0：荣耀侧先走 CalendarProvider、失败再按表结构直写，逻辑在 HonorWriter 里
        if (NotesBackend.BACKEND_HONOR_TODO.equals(backend)) {
            boolean ok = HonorWriter.write(ctx, backend, code, content, title);
            if (ok) setLastWriteDiag("OK（荣耀）" + HonorWriter.getLastDiag());
            else setLastWriteDiag("荣耀写入失败：" + HonorWriter.getLastDiag());
            return ok;
        }
        if (NotesBackend.BACKEND_OBSIDIAN.equals(backend)) return writeObsidian(ctx, content, place);
        if (NotesBackend.BACKEND_NUBIA.equals(backend)) return TodoNubia.write(ctx, content, place);
        String sql = ".bail on\n.timeout 5000\n" + NotesBackend.insertSqlOf(backend, content, title)
                + TodoMatch.CAPTURE_ROW_SQL;
        String output = runSqlForOutput(ctx, backend, sql);
        if (output == null) return false;
        long rowId = TodoMatch.insertedRow(output);
        if (rowId <= 0) {
            setLastWriteDiag("待办写入缺少目标行 ID");
            return false;
        }
        TodoLinks.remember(ctx, backend, code, NotesBackend.dbPathOf(backend),
                TodoLinks.table(backend), TodoLinks.column(backend), rowId, content);
        return true;
    }

    // ==================== 新增后端：Obsidian / nubia（opt-in） ====================

    /**
     * Obsidian：往配置好的 .md 文件写一条 Markdown 任务行。
     *
     * <p>整段「读→purge/分组/判重→写回」按目标路径持锁，避免两条短信并发时
     * 后写者用旧快照覆盖前一条。readText 返回 null 且文件确实存在时直接失败，
     * 防止把用户的真实笔记当成空文件覆盖（上游写入的安全铁律）。</p>
     */
    private static boolean writeObsidian(Context ctx, String content, String place) {
        if (!ObsidianBackend.isConfigured(ctx)) {
            setLastWriteDiag("未配置 Obsidian 库路径");
            Log.e(TAG, "obsidian not configured");
            return false;
        }
        String target = ObsidianBackend.targetPath(ctx);
        if (target == null) {
            setLastWriteDiag("Obsidian 目标路径校验未通过");
            return false;
        }
        // 配置读取统一走 ObsidianBackend 的三个 getter，默认值与设置页保持一致
        String tags = ObsidianBackend.tagsOf(ctx);
        String line = ObsidianBackend.buildTaskLine(content,
                ObsidianBackend.emojiOf(ctx),
                ObsidianBackend.dueEnabled(ctx) ? ObsidianBackend.dueTomorrow() : "",
                tags);
        synchronized (ObsidianStore.writeLockFor(target)) {
            String existing = ObsidianStore.readText(target);
            if (ObsidianBackend.mustRefuseWrite(existing, ObsidianStore.fileExists(target))) {
                setLastWriteDiag("Obsidian 文件存在但读取失败，为防数据丢失已跳过（文件="
                        + Privacy.path(target) + "）");
                Log.e(TAG, "TODO SKIP(obsidian): 读取失败，拒绝写入文件=" + Privacy.path(target));
                Notifier.notifyWriteFailed(ctx, "Obsidian 笔记读取失败（已防误删，未写入）");
                return false;
            }
            // 清理已完成项：只删本模块写的行，且「每日笔记」模式下不做 ——
            // 那种模式的目标是用户当天的日记，里面的 - [x] 是用户自己的事。
            if (existing != null && !ObsidianBackend.dailyMode(ctx)
                    && (existing.contains("- [x]") || existing.contains("- [X]"))) {
                ObsidianBackend.PurgeResult pr = ObsidianBackend.purgeDone(existing, tags);
                if (pr.changed) {
                    // 覆盖写之前留一份 .bak：清理是不可逆操作
                    ObsidianStore.backup(target);
                    ObsidianStore.Result w = ObsidianStore.writeText(target, pr.text);
                    if (w.ok) existing = pr.text;
                    else Log.w(TAG, "obsidian purgeDone 失败（不影响追加）: " + w.detail);
                }
            }
            if (existing != null && containsSameCode(existing, content)) {
                setLastWriteDiag("OK（Obsidian → 文件里已有该取件码，跳过）");
                return true;
            }
            String locker = ObsidianBackend.extractLockerLabel(place);
            if (!locker.isEmpty()) {
                String subtaskBody = line.startsWith(ObsidianBackend.TODO)
                        ? line.substring(ObsidianBackend.TODO.length()) : line;
                ObsidianBackend.GroupResult g = ObsidianBackend.groupTask(existing, locker, subtaskBody);
                if (g.alreadyExisted) {
                    setLastWriteDiag("OK（Obsidian → " + locker + " 下已有该取件码）");
                    return true;
                }
                if (g.inserted) {
                    boolean needHead = existing == null || existing.trim().isEmpty();
                    String body = needHead ? ObsidianBackend.fileHeader() + g.text : g.text;
                    ObsidianStore.Result w = ObsidianStore.writeText(target, body);
                    setLastWriteDiag(w.ok ? "OK（Obsidian → " + locker + "）"
                            : "Obsidian 分组写入失败：" + w.detail);
                    return w.ok;
                }
            }
            boolean needHead = existing == null || existing.trim().isEmpty();
            ObsidianStore.Result r = ObsidianStore.appendText(ctx, target, line + "\n",
                    needHead ? ObsidianBackend.fileHeader() : "");
            setLastWriteDiag(r.ok ? "OK（Obsidian → " + r.detail + "）"
                    : "Obsidian 写入失败：" + r.detail);
            return r.ok;
        }
    }

    /** Obsidian 已取件：把对应任务行的 - [ ] 改成 - [x] */
    private static boolean markDoneObsidian(Context ctx, String code) {
        String target = ObsidianBackend.targetPath(ctx);
        if (target == null) {
            setLastWriteDiag("Obsidian 目标路径不可用，无法标记已取件");
            return false;
        }
        synchronized (ObsidianStore.writeLockFor(target)) {
            String text = ObsidianStore.readText(target);
            if (text == null) {
                setLastWriteDiag("读取 Obsidian 文件失败：" + Privacy.path(target));
                return false;
            }
            ObsidianBackend.ChangeResult cr = ObsidianBackend.markDoneInText(text, code);
            if (!cr.changed) {
                setLastWriteDiag("OK（Obsidian：文件里没有该码的未完成任务行）");
                return true;
            }
            ObsidianStore.Result w = ObsidianStore.writeText(target, cr.text);
            setLastWriteDiag(w.ok ? "OK（Obsidian：- [ ] → - [x]）"
                    : "Obsidian 已取件写入失败：" + w.detail);
            return w.ok;
        }
    }

    /**
     * 走常驻 root 通道执行 SQL（v4.0.3）。
     *
     * @return 输出文本；通道不可用时返回 null，调用方退回一次性 su
     */
    private static String runViaRootShell(Context ctx, String backend, String dbPath, File sqlFile) {
        try {
            // 常驻 shell 本身就是 root，不需要再跑一遍 id 探针。
            // 错误信息并入 stdout：sqlite3 的报错本来也走 stdout，混在一起便于诊断。
            String script = buildSuCmd(ctx, backend, dbPath, sqlFile) + " 2>&1";
            RootShell.Result r = RootShell.execResult(script, SU_TIMEOUT_MS);
            if (r == null) {
                setLastWriteDiag("常驻 root 通道不可用");
                Log.w(TAG, "root shell unavailable, fallback to one-shot su");
                return null;
            }
            Log.i(TAG, "root shell exec: exit=" + r.code
                    + " out=" + r.output.trim());
            if (r.ok()) {
                setLastWriteDiag("OK（常驻 root 通道）");
                // 已经付过一次 root 的代价了：顺手把跨进程配置快照同步出去。
                // ProcessSync.flushIfReady 只是调度到后台单线程（180ms 去抖），不会阻塞锁。
                // 旧版本残留清理（Repair.autoCleanupLegacyOnce）需要再跑 RootShell.exec，
                // 曾放在这里导致 DEDUP_LOCK 内多等最多 20s；改由完整体检/手动清理触发，
                // 不再占用写库临界区（2026-12-31 审批）。
                try { ProcessSync.flushIfReady(ctx); } catch (Throwable ignored) { }
                return r.output;
            }
            setLastWriteDiag("常驻通道执行失败 exit=" + r.code
                    + " err=" + tail(r.output, 160));
            return null;    // 失败也回退：一次性 su 可能走别的路径成功
        } catch (Throwable t) {
            Log.w(TAG, "root shell exec error: " + t);
            return null;
        }
    }

    private static String buildSuCmd(Context ctx, String backend, String dbPath, File sqlFile) {
        if (ObsidianStore.validateShellSafe(dbPath) != null
                || sqlFile == null
                || ObsidianStore.validateShellSafe(sqlFile.getAbsolutePath()) != null) {
            return "false";
        }
        // 自愈式：每次写入前确保目录/文件可访问（App su 子进程缺 DAC 特权，需要放开；仅小米后端需要）
        // LD_LIBRARY_PATH 必须写在命令串内（su 会保留命令行内的环境变量赋值）。
        // 2026-12-31 P2-2：chmod 666 只在子 shell 内临时生效，写完恢复 660（见 NotesBackend.wrapChmodOf）。
        String body = "LD_LIBRARY_PATH=" + LIBS + " " + SQLITE + " "
                + dbPath + " < " + sqlFile.getAbsolutePath();
        return NotesBackend.wrapChmodOf(backend, body);
    }


}
