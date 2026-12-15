package io.github.okaidev.pickupcode;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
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
    public static final String DEFAULT_BLACKLIST = "12306,验证码,余额,充值,账单,银行,优惠券,退订";

    /** 模板模式：0=极简（仅取件码） 1=完整（默认） 2=自定义模板 */
    public static final int MODE_MIN = 0;
    public static final int MODE_FULL = 1;
    public static final int MODE_CUSTOM = 2;

    /**
     * 自定义模板的默认内容（也是「完整」模式的实际写法）。
     *
     * <p>v4.0 收口：这段字符串原先在三个地方各抄一份（写入默认值、
     * 空模板兜底、界面里的模板编辑初值）。抄三份的代价是改了一处
     * 另两处不会跟着改——正是本项目在规则集上踩过的坑，这里不再重复。
     */
    public static final String TPL_DEFAULT = "取件码 {code}｜{source}｜{place}｜{time}";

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
        // v3.0.0：记录发送方，供用户规则的 senderContains 过滤使用
        // v3.0.0：发送方以显式参数一路传递到提取引擎（避免并发串号）
        // 黑名单预检（12306/银行/广告等）
        if (isBlacklisted(ctx, body)) {
            Log.i(TAG, "blacklist skip: len=" + body.length());
            return new HandleResult(new ArrayList<>(), 0, 0, 0, "blacklisted", "");
        }
        List<String> codes = PickupExtractor.extract(sender, body);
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

        String time = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date());
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        // v4.0.3 第二轮：写入目标 = 系统待办 + 软件内部记录。
        // 这里拿到的是「要写的待办库」列表；空 = 用户把系统待办全关了，
        // 只留内部记录（App 与桌面小组件里仍然看得到这条码）。
        final java.util.List<String> todoTargets = NotesBackend.todoTargets(ctx);
        final boolean noTodo = todoTargets.isEmpty();

        List<String> wrote = new ArrayList<>();
        String place = extractPlace(sender, body);
        String source = resolveSource(sender, body);
        StringBuilder dedupBuf = new StringBuilder();
        int dedupCount = 0;
        int failedCount = 0;
        String failureDiagnostic = "";

        // v3.1.0：整个去重集合的读-改-写必须在同一个锁内。
        // 此前只把「改+写」放进锁里，而 `prefs.getStringSet("seen")` 的「读」留在锁外 ——
        // 两条通道真并发时（T1/T2 都在对方落盘前读到同一份旧集合），
        // 后写的会把先写的指纹整个抹掉，同一个取件码被判「未见过」而写两条待办。
        // 这是唯一一道跨进程去重防线（短信通道 / 通知通道 / 兜底通道都会汇合到这里），
        // 必须读改写全在同一临界区。
        synchronized (DEDUP_LOCK) {
        Set<String> seen = new LinkedHashSet<>(prefs.getStringSet("seen", new LinkedHashSet<>()));
        int mode = prefs.getInt("todo_mode", MODE_FULL);
        String customTpl = prefs.getString("todo_custom", TPL_DEFAULT);
        // v4.0.6：系统待办的指纹只认「码 + 当天」。
        // 原来是「码 + 地点」——短信与通知给出的地点不一致时，
        // 同一个码会在待办里出现两条。按天留一条缝：
        // 同一个码隔天再来，可能是新包裹（驿站会复用短码），不该永久挡掉。
        String day = time.length() >= 10 ? time.substring(0, 10) : time;
        for (String code : codes) {
            String fingerprint = code + "|" + day;
            // v4.4.0：跨天同码重复（真机：16-2-9107 在 12-14、12-15 各写了一条待办）。
            // 指纹带「当天」，隔天再来就失配；但目标库里如果还挂着**同码未完成待办**，
            // 那是同一包裹的重复通知，不该再插第二条。
            // 所以判据从「只有指纹命中才查库」改成：不管指纹，先看目标库有没有未完成同码。
            boolean seenHit = seen.contains(fingerprint);
            boolean activeThere = !noTodo && activeTodoExists(ctx, todoTargets, code);
            if (seenHit || activeThere) {
                // v4.1.0（真机反馈）：指纹是永久保留的，但用户可能在日历里把那条待办
                // 删掉了、或者已经取件完成。这时驿站把同一条短信再发一遍（重发很常见），
                // 旧逻辑会永远跳过写入——表现就是「取件记录里有、待办里没有」。
                // 所以命中后先确认目标库里还有没有**未完成**的待办，没有就照常写。
                boolean stillThere = noTodo || activeThere;
                if (stillThere) {
                    // v4.2.1：命中指纹后不是无脑跳过——同码后来消息带来的新信息，
                    // 按「只补空缺」回填到已写出的系统待办（跟内部记录 mergeField 同语义）。
                    // 只有默认模板（结构可解析）才补；自定义/极简一律不动，不猜用户格式。
                    if (!noTodo && mode == MODE_FULL) {
                        fillBlankInTargets(ctx, todoTargets, code, source, place);
                    }
                    seen.add(fingerprint);
                    Log.i(TAG, "dedup skip: " + fingerprint);
                    if (dedupBuf.length() > 0) dedupBuf.append("; ");
                    dedupBuf.append(fingerprint);
                    dedupCount++;
                    continue;
                }
                Log.i(TAG, "dedup hit but no active todo, rewrite: " + fingerprint);
            }
            seen.add(fingerprint);
            String content = buildContent(mode, customTpl, code, source, place, time);
            boolean ok;
            if (noTodo) {
                // 一个系统待办都没勾：本地库已由 Provider 写好（内部记录开着的话），
                // 这里不再碰系统库。仍走一遍去重集合，
                // 保证同一条短信重发不会重复提醒。
                ok = true;
                Log.i(TAG, "TODO SKIP (no todo target): " + code);
            } else {
                // 多目标：ColorOS 上可能同时勾了「日历待办」和「便签」，
                // 两个库各写一次；任何一个失败都算这次写入不完全成功。
                ok = true;
                for (String target : todoTargets) {
                    if (!writeTodoFor(ctx, target, content, buildTitle(code, content), place)) {
                        ok = false;
                    }
                }
            }
            if (ok) {
                wrote.add(code);
                Log.i(TAG, "TODO OK: code=" + code);
            } else {
                failedCount++;
                failureDiagnostic = lastWriteDiag;
                Log.e(TAG, "TODO FAIL: code=" + code);
                // v3.1.0 修复：写入失败必须把指纹撤掉。
                // 否则一次 su 授权超时 / sqlite3 异常，就会让这个取件码被去重永久挡掉——
                // 用户再也收不到这条提醒，且界面上看不出任何异常。
                seen.remove(fingerprint);
                if (lastWriteDiag == null || lastWriteDiag.isEmpty()) {
                    lastWriteDiag = "写入失败（原因未记录）";
                }
            }
        }

        lastDedupHits = dedupBuf.toString();

        // 持久化去重集合（限制容量）
        while (seen.size() > DEDUP_MAX) {
            java.util.Iterator<String> it = seen.iterator();
            it.next();
            it.remove();
        }
        prefs.edit()
                .putStringSet("seen", seen)
                .putInt("todo_mode", mode)
                .apply();
        } // end synchronized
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
     * <p>这里只在命中指纹时多问一句，代价出现在重复短信上（一天一两条），
     * 正常新取件码完全不经过这条路径。荣耀侧走 Provider 查询（不需要 su），
     * 其他 ROM 回落到原来那条只读 count 探针。
     */
    private static boolean activeTodoExists(Context ctx, java.util.List<String> targets, String code) {
        for (String t : targets) {
            try {
                if (NotesBackend.BACKEND_HONOR_TODO.equals(t)) {
                    if (HonorWriter.existsAlive(ctx, t, code)) return true;
                } else if (NotesBackend.BACKEND_OBSIDIAN.equals(t)) {
                    String target = ObsidianBackend.targetPath(ctx);
                    String text = target == null ? null : ObsidianStore.readText(target);
                    if (fileHasOpenTask(text, code)) return true;
                } else if (NotesBackend.BACKEND_NUBIA.equals(t)) {
                    // nubia 的取件码不在 db 里（标题是「N号柜」、content 是文件名），
                    // SQL 探针查不到，只能按候选待办的正文 XML 判。
                    if (nubiaHasOpenItem(ctx, code)) return true;
                } else {
                    String out = runSqlForOutput(ctx, t, NotesBackend.existsSqlOf(t, code));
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
    private static void fillBlankInTargets(Context ctx, java.util.List<String> targets,
                                           String code, String source, String place) {
        for (String t : targets) {
            try {
                if (NotesBackend.BACKEND_HONOR_TODO.equals(t)) {
                    // 荣耀走 Provider：HonorWriter 按实际表结构现场拼，不用这里的通用 SQL
                    HonorWriter.fillBlank(ctx, t, code, source, place);
                    continue;
                }
                // 两个 opt-in 后端不是 sqlite 目标，必须在这里分流：
                // 走到下面的 selectContentSqlOf 会拼出一条查错误库的 SQL（Obsidian 的
                // dbPathOf 还是空串），既补不到空缺，还会在日志里制造误导性报错。
                if (NotesBackend.BACKEND_OBSIDIAN.equals(t)) {
                    fillBlankObsidian(ctx, code, source, place);
                    continue;
                }
                if (NotesBackend.BACKEND_NUBIA.equals(t)) {
                    fillBlankNubia(ctx, code, source, place);
                    continue;
                }
                String old = runSqlForOutput(ctx, t, NotesBackend.selectContentSqlOf(t, code));
                if (old == null || old.trim().isEmpty()) continue;
                // sqlite3 输出可能有多行，只取第一行（SQL 已 LIMIT 1）
                String line = old.split("\\r?\\n", 2)[0];
                TodoContentMerge.Result r = TodoContentMerge.fill(line, code, source, place);
                if (r.changed) {
                    int n = runSql(ctx, t, NotesBackend.fillContentSqlOf(t, code, r.content));
                    Log.i(TAG, "FILL BLANK: target=" + t + " code=" + code + " rows=" + n);
                }
            } catch (Throwable e) {
                Log.w(TAG, "fillBlankInTargets(" + t + ") failed: " + e);
            }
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
            if (w.ok) Log.i(TAG, "FILL BLANK: obsidian code=" + code);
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
                    ObsidianStore.Result w = ObsidianStore.writeText(xmlPath, merged);
                    if (w.ok) Log.i(TAG, "FILL BLANK: nubia code=" + code);
                    else Log.w(TAG, "FILL BLANK(nubia) 写回失败：" + w.detail);
                    return;
                }
            }
        } catch (Throwable e) {
            Log.w(TAG, "fillBlankNubia failed: " + e);
        }
    }

    /** v3.1.0：去重集合读-改-写的锁（跨通道并发写入的唯一防线） */
    private static final Object DEDUP_LOCK = new Object();

    /**
     * nubia 文件级去重：候选待办里是否还有一条承载该码、且**未勾选**的 item。
     *
     * <p>为什么不能用 SQL：写入侧把带柜号条目的标题精简成「N号柜」，
     * {@code content} 列存的是 XML 文件名 —— 取件码只存在于正文 XML 的 item 里。</p>
     */
    private static boolean nubiaHasOpenItem(Context ctx, String code) {
        try {
            NubiaNotesBackend.loadProfile(ctx);
            String query = NubiaNotesBackend.markDoneCandidateQuerySql();
            if (query == null) return false;
            String db = NubiaNotesBackend.configuredDbPath();
            String out = runSqlForPath(ctx, NotesBackend.BACKEND_NUBIA, db, ".timeout 5000\n" + query);
            if (out == null) return false;
            String filesDir = NubiaNotesBackend.filesDirOf(db);
            for (String f : NubiaNotesBackend.parseCandidateRows(out)) {
                String xml = ObsidianStore.readText(filesDir + "/" + f);
                if (xml == null) continue;
                if (NubiaNotesBackend.xmlHasItemLike(xml, code)
                        && NubiaNotesBackend.hasUncheckedItem(xml)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "nubia dedupe 异常: " + t);
        }
        return false;
    }

    /**
     * Obsidian 文件里是否还有一条**承载该取件码的未完成任务行**。
     *
     * <p>早先是「文件里含这个码 且 文件里有 {@code - [ ]}」，两个条件互不相干：
     * 别的任务行 + 别处出现的码就能骗过它，于是真的新包裹会被判成「已有」而不写。</p>
     */
    static boolean fileHasOpenTask(String fileText, String code) {
        if (fileText == null || code == null || code.trim().isEmpty()) return false;
        for (String raw : fileText.split("\n")) {
            String s = raw.trim();
            if (!s.startsWith(ObsidianBackend.TODO.trim())) continue;
            if (ObsidianBackend.containsCode(s, code)) return true;
        }
        return false;
    }
    /**
     * v3.1.0：su + sqlite3 单次执行的超时上限。
     * 没有它，一旦 su 卡在授权弹窗就会永久挂死调用线程；而写库发生在 DEDUP_LOCK 内，
     * 挂死还会连带锁死后续所有短信处理。
     */
    private static final long SU_TIMEOUT_MS = 15_000L;

    /** 超时销毁进程后读取残余输出（此时流随时会 EOF，不能再阻塞等） */
    private static void drainQuietly(java.io.InputStream in, StringBuilder sb) {
        try {
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(in, "UTF-8"));
            String line;
            int n = 0;
            while ((line = br.readLine()) != null && n++ < 40) sb.append(line).append("\n");
        } catch (Throwable ignored) { }
    }

    /** 按模板构建待办内容 */
    public static String buildContent(int mode, String customTpl, String code, String source, String place, String time) {
        switch (mode) {
            case MODE_MIN:
                return code;
            case MODE_CUSTOM:
                String tpl = customTpl == null || customTpl.isEmpty() ? TPL_DEFAULT : customTpl;
                return tpl.replace("{code}", code)
                        .replace("{source}", source)
                        .replace("{place}", place)
                        .replace("{time}", time);
            case MODE_FULL:
            default:
                return "取件码 " + code + "｜" + source + "｜" + place + "｜" + time;
        }
    }

    /** 黑名单：正文含任一关键词则跳过（默认常见误报词） */
    public static boolean isBlacklisted(Context ctx, String body) {
        if (body == null || body.isEmpty()) return false;
        String list = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("blacklist", DEFAULT_BLACKLIST);
        if (list == null || list.isEmpty()) return false;
        for (String kw : list.split("[,，、;；\\s]+")) {
            if (kw.isEmpty()) continue;
            if (body.contains(kw)) return true;
        }
        return false;
    }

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
            String shellWhy = lastWriteDiag;

            // HyperOS 的 Magisk su 位于 /product/bin/su（应用 PATH 不含该目录）→ 多路径尝试
            String[] suBins = {"su", "/product/bin/su", "/system/bin/su", "/sbin/su", "/su/bin/su"};
            String trace = "";
            for (String suBin : suBins) {
                String cmd = suBin + " -M -c \"id; " + buildSuCmd(ctx, backend, dbPath, sqlFile) + "\"";
                Log.i(TAG, "su attempt(" + suBin + ")");
                Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
                StringBuilder out = new StringBuilder();
                StringBuilder err = new StringBuilder();
                // v3.1.0：这里必须超时。
                //  ① 无超时且 drain() 在 waitFor() 之前 —— su 卡在 Magisk/KernelSU 授权弹窗时
                //     流不关闭、drain 不返回、waitFor 永远等不到，调用线程会被永久挂死。
                //  ② 写库发生在 DEDUP_LOCK 内，一旦挂死锁永不释放，
                //     后续所有短信全部阻塞（Receiver 在主线程 → App ANR；Provider 在 Binder 线程 → 短信入库卡住）。
                final Process proc = p;
                final boolean[] done = {false};
                Thread killer = new Thread(() -> {
                    try { proc.waitFor(); } catch (Throwable ignored) { }
                    done[0] = true;
                });
                killer.start();
                killer.join(SU_TIMEOUT_MS);
                if (!done[0]) {
                    try { p.destroyForcibly(); } catch (Throwable ignored) { }
                    drainQuietly(p.getInputStream(), out);
                    drainQuietly(p.getErrorStream(), err);
                    lastWriteDiag = "写入超时（" + (SU_TIMEOUT_MS / 1000) + "秒）：可能是 root 未授权或授权弹窗未处理";
                    Log.e(TAG, "su attempt(" + suBin + ") timed out " + SU_TIMEOUT_MS + "ms");
                    continue;
                }
                int code = p.exitValue();
                Log.i(TAG, "sqlite exit=" + code + " out=" + out.toString().trim()
                        + " err=" + err.toString().trim());
                if (code == 0) {
                    lastWriteDiag = "OK（su=" + suBin + "）" + (err.length() > 0
                            ? " stderr=" + tail(err.toString(), 160) : "");
                    return out.toString();
                }
                trace += "su=" + suBin + " exit=" + code
                        + " err=" + tail(err.toString(), 160) + "；";
                // 未授权的 su 会输出 "not found"/"Permission denied" —— 记录下来便于诊断。
                // 把常驻通道的原因一并带上：真因常常在那里（表不存在 / 库路径不对）。
                lastWriteDiag = "写入失败：" + shellWhy + "；一次性 su 也失败 → " + trace;
            }
            return null;
        } catch (Throwable t) {
            lastWriteDiag = "runSqlForOutput 异常: " + t;
            Log.e(TAG, "runSqlForOutput err: " + t);
            return null;
        } finally {
            // v3.1.0：唯一化临时文件必须用完即删，否则 filesDir 会越积越多
            if (sqlFile != null) {
                try { sqlFile.delete(); } catch (Throwable ignored) { }
            }
        }
    }

    private static String tail(String s, int max) {
        if (s == null) return "";
        s = s.trim();
        return s.length() <= max ? s : s.substring(s.length() - max);
    }

    /** 简单 SQL 单引号转义 */
    public static String escape(String s) {
        if (s == null) return "";
        return s.replace("'", "''").replace("\0", "");
    }

    /** 地点提取（委托 PickupExtractor 动态规则引擎处理） */
    public static String extractPlace(String body) {
        return PickupExtractor.extractPlace(null, body);
    }

    /** 【推荐】地点提取，显式携带发送方（用户规则指定地点时需同一套号码匹配） */
    public static String extractPlace(String sender, String body) {
        return PickupExtractor.extractPlace(sender, body);
    }

    /** 笔记标题（ColorOS rich_notes 的 summary_title 展示用）：取内容首个「｜」前的短句 */
    public static String buildTitle(String code, String content) {
        if (content == null) return code;
        int cut = content.indexOf('｜');
        String t = cut > 0 ? content.substring(0, cut) : content;
        return t.length() > 40 ? t.substring(0, 40) : t;
    }

    /** 取短信中的括号品牌名（限 12 字以内防误吃正文括号）；无则 null */
    private static String bracketBrand(String text, char open, char close) {
        int l = text.indexOf(open);
        if (l < 0) return null;
        int r = text.indexOf(close, l + 1);
        if (r <= l) return null;
        String inner = text.substring(l + 1, r).trim();
        if (inner.isEmpty() || inner.length() > 12) return null;
        // 排除明显不是品牌名的内容（含数字/网址/标点的多半是正文）
        if (inner.contains("http") || inner.contains("www.")) return null;
        // v6.1：括号里含数字 → 是取件码/编号之类的正文，不是品牌名。
        // 实测「包裹待签收【取件码-7-7-6622】，手机号已加密…」——
        // 原逻辑把「取件码-7-7-6622」整个当成来源写进待办。
        // 品牌名（菜鸟驿站/兔喜生活/驿小哥…）不会含数字，这条判据足够安全。
        for (int i = 0; i < inner.length(); i++) {
            if (Character.isDigit(inner.charAt(i))) return null;
        }
        return inner;
    }

    /** 来源识别（v2.9.1 重构 / v4 增强，来自用户洞察）：
     *  策略1（首选）：取短信开头的括号品牌名——真实来源就是它
     *               （同时支持全角【】与半角[]，欢猫驿站/兔喜生活等新品牌零规则自动支持）
     *  策略2（回退）：无括号时按正文关键字判定 */
    public static String resolveSource(String sender, String body) {
        String t = (body == null ? "" : body);
        // v13：通知通道优先按包名判定，且必须放在括号品牌之前。
        // 淘宝通知正文以「【订单物流】」开头——那不是品牌名，是通知标题；
        // 若先走括号策略就会把来源写成「订单物流」，而不是用户要的「淘宝通知」。
        if (sender != null && sender.startsWith("通知:")) {
            return AppLabels.notiSource(sender.substring(3));
        }
        // 策略1a：全角【】品牌名（限 12 字以内防误吃正文括号）
        String brand = bracketBrand(t, '【', '】');
        if (brand != null) return brand;
        // 策略1b：半角 [] 品牌名（部分驿站短信用 [兔喜生活] 形式）
        brand = bracketBrand(t, '[', ']');
        if (brand != null) return brand;
        // 策略2：关键字回退
        if (t.contains("妈妈驿站")) return "妈妈驿站";
        if (t.contains("兔喜")) return "兔喜生活";
        if (t.contains("申通")) return "申通快递";
        if (t.contains("圆通")) return "圆通速递";
        if (t.contains("中通")) return "中通快递";
        if (t.contains("顺丰") || t.contains("SF")) return "顺丰速运";
        if (t.contains("京东")) return "京东快递";
        if (t.contains("极兔")) return "极兔速递";
        if (t.contains("韵达")) return "韵达快递";
        if (t.contains("邮政") || t.contains("EMS")) return "中国邮政";
        if (t.contains("丰巢") || t.contains("柜")) return "丰巢快递柜";
        if (t.contains("菜鸟") || t.contains("驿站")) return "菜鸟驿站";
        // v6.1：识别不出来源时不再回显发送方号码。
        // 号码（1069888877 之类）对用户没有任何意义，写进待办只是噪音；
        // 按「识别不到就不显示」的原则统一显示「—」。
        return "—";
    }

    /** 简单 SQL 单引号转义（供 NotesBackend 组 SQL 用） */
    public static String sqlEscapePub(String s) {
        return sqlEscape(s);
    }

    /**
     * 直写待办库：内容转义后写入模块私有 SQL 文件，su -M sqlite3 执行。
     * v2.7.0：目标库与置顶算法由 NotesBackend 决定
     * （小米 todo 堆栈置顶 / ColorOS Tasks 直插 / ColorOS rich_notes top_time 置顶）
     */
    private static synchronized boolean writeTodo(Context ctx, String content, String title) {
        String backend = NotesBackend.detect(ctx);
        if (NotesBackend.BACKEND_HONOR_TODO.equals(backend)) {
            return HonorWriter.write(ctx, backend, content, title);
        }
        String sql = ".timeout 5000\n" + NotesBackend.insertSql(ctx, content, title);
        return runSql(ctx, sql) == 0;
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
                    if (markDoneNubia(ctx, code)) ok++;
                    continue;
                }
                if (runSql(ctx, t, NotesBackend.markDoneSqlOf(t, code)) == 0) ok++;
            } catch (Throwable e) {
                Log.w(TAG, "markDone(" + t + ") failed: " + e);
            }
        }
        return ok;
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
    private static synchronized boolean writeTodoFor(Context ctx, String backend,
                                                     String content, String title, String place) {
        // v4.1.0：荣耀侧先走 CalendarProvider、失败再按表结构直写，逻辑在 HonorWriter 里
        if (NotesBackend.BACKEND_HONOR_TODO.equals(backend)) {
            boolean ok = HonorWriter.write(ctx, backend, content, title);
            if (ok) lastWriteDiag = "OK（荣耀）" + HonorWriter.getLastDiag();
            else lastWriteDiag = "荣耀写入失败：" + HonorWriter.getLastDiag();
            return ok;
        }
        if (NotesBackend.BACKEND_OBSIDIAN.equals(backend)) return writeObsidian(ctx, content, place);
        if (NotesBackend.BACKEND_NUBIA.equals(backend)) return writeNubia(ctx, content, place);
        String sql = ".timeout 5000\n" + NotesBackend.insertSqlOf(backend, content, title);
        boolean ok = runSql(ctx, backend, sql) == 0;
        // v4.4.0：小米后端写入成功后，把它的「手动新增排序计数器」也顶到库内最大值，
        // 否则用户下次手动新增会落在我们写的取件码下面（详见方法注释）。
        if (ok && NotesBackend.BACKEND_XIAOMI.equals(backend)) {
            syncXiaomiSortWatermark(ctx);
        }
        return ok;
    }

    /**
     * 把小米笔记「手动新增排序计数器」顶到与库内一致（v4.4.0，真机排序缺陷）。
     *
     * <p><b>为什么需要</b>：小米笔记手动新增待办时不读库里的 MAX(custom_sort_id)，
     * 而是读自己的计数器：`dbpref.db → pref 表 key=todo_max_sort_id`，
     * 每次 +0x100000 并写回（反编译定位：`m7.v7.b()`，日志 DragSort getBigSortId）。
     *
     * <p>本模块直写 todo 表把 custom_sort_id 抬高（MAX+1048576）后，这个计数器不知道，
     * 仍从旧水位 + 一步出发 → 手动新增总是落在我们写的取件码下面
     * （真机实测：905 得 160，与 903 并列，排第 3）。
     *
     * <p>所以每次写入成功后，把计数器顶到 max(现有值, 库内最大 custom_sort_id)。
     * 下次手动新增 = 新值 + 0x100000，自然回到最上层。
     *
     * <p>只增不减：用 CAST 比较，库里最大值不大于现有计数器时不覆盖。
     *
     * <p><b>v4.4.0 真机二验（12-16 补）</b>：光改 dbpref.db 还不够。小米笔记进程会把
     * SharedPreferences 缓存进内存，外部改文件它不重读——下次手动新增仍按内存里的
     * 旧水位 +1 分配（实测：我们已把 pref 提到 161，用户手动新增还是拿到 161、
     * 与取件码并列排第二）。所以：只有当文件里的值真的要被抬高时才写，
     * 写完立刻 force-stop 小米笔记，让它下次启动时重新读文件。
     * （杀掉后实测：手动新增拿到 162，排在最顶层。）
     * 进程没被改过（curVal >= val）就什么都不做，不无谓打断用户。
     */
    private static void syncXiaomiSortWatermark(Context ctx) {
        final String DBPREF = "/data/user/0/" + NotesBackend.PKG_XIAOMI + "/databases/dbpref.db";
        try {
            String maxSort = runSqlForOutput(ctx, NotesBackend.BACKEND_XIAOMI,
                    "SELECT COALESCE(MAX(custom_sort_id), 0) FROM todo;");
            if (maxSort == null) return;
            String v = maxSort.trim();
            if (!v.matches("\\d+")) return;
            long val = Long.parseLong(v);
            if (val <= 0) return;

            // 先读文件里现有计数器：已经不小于库内最大值 → 无需改动，也不用杀进程
            String curRaw = runSqlForPath(ctx, NotesBackend.BACKEND_XIAOMI, DBPREF,
                    "SELECT value FROM pref WHERE key='todo_max_sort_id';");
            long curVal = 0;
            if (curRaw != null) {
                String cv = curRaw.trim();
                if (cv.matches("\\d+")) curVal = Long.parseLong(cv);
            }
            if (curVal >= val) {
                Log.i(TAG, "xiaomi sort watermark already >= " + val + " (cur=" + curVal + ")");
                return;
            }

            String sql = ".timeout 5000\n"
                    + "UPDATE pref SET value='" + val + "' WHERE key='todo_max_sort_id'"
                    + " AND CAST(value AS INTEGER) < " + val + ";\n"
                    + "INSERT INTO pref(key, value) SELECT 'todo_max_sort_id', '" + val + "'"
                    + " WHERE NOT EXISTS (SELECT 1 FROM pref WHERE key='todo_max_sort_id');\n";
            String out = runSqlForPath(ctx, NotesBackend.BACKEND_XIAOMI, DBPREF, sql);
            // 让已被缓存的旧计数器失效：不杀进程，它永远用内存里的旧值。
            // 但小米笔记此刻若在前台（用户正在写笔记/编辑待办），强杀会丢未保存内容——
            // 这时跳过本次，等下次写入回调再杀（只增不减，文件里的新值已写好）。
            if (isXiaomiNotesForeground()) {
                Log.i(TAG, "xiaomi sort watermark file -> " + val
                        + " (cur=" + curVal + "), notes foreground: skip force-stop now");
                return;
            }
            String killOut = RootShell.exec("am force-stop " + NotesBackend.PKG_XIAOMI, 8000);
            Log.i(TAG, "xiaomi sort watermark " + curVal + " -> " + val
                    + "; force-stop notes (out=" + out + " kill=" + killOut + ")");
        } catch (Throwable t) {
            Log.w(TAG, "syncXiaomiSortWatermark failed: " + t);
        }
    }

    /** 小米笔记当前是否在前台（用于决定能否安全 force-stop 让它重读计数器） */
    private static boolean isXiaomiNotesForeground() {
        try {
            String f = RootShell.exec(
                    "dumpsys activity activities | grep -E 'mResumedActivity|mFocusedApp' | head -3", 4000);
            return f != null && f.contains(NotesBackend.PKG_XIAOMI);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 取件码入参白名单（新增后端在做文件/SQL 拼接前的统一防线） */
    public static boolean isValidCode(String s) {
        if (s == null) return false;
        String c = s.trim();
        return c.length() >= 3 && c.length() <= 20 && c.matches("[A-Za-z0-9-]{3,20}");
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
            lastWriteDiag = "未配置 Obsidian 库路径：" + ObsidianBackend.describe(ctx);
            Log.e(TAG, "obsidian not configured: " + ObsidianBackend.describe(ctx));
            return false;
        }
        String target = ObsidianBackend.targetPath(ctx);
        if (target == null) {
            lastWriteDiag = "Obsidian 目标路径校验未通过：" + ObsidianBackend.describe(ctx);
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
                lastWriteDiag = "Obsidian 文件存在但读取失败，为防数据丢失已跳过：" + target;
                Log.e(TAG, "TODO SKIP(obsidian): 读取失败，拒绝写入 " + target);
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
                lastWriteDiag = "OK（Obsidian → 文件里已有该取件码，跳过）" + target;
                return true;
            }
            String locker = ObsidianBackend.extractLockerLabel(place);
            if (!locker.isEmpty()) {
                ObsidianBackend.GroupResult g = ObsidianBackend.groupTask(existing, locker, line);
                if (g.alreadyExisted) {
                    lastWriteDiag = "OK（Obsidian → " + locker + " 下已有该取件码）";
                    return true;
                }
                if (g.inserted) {
                    boolean needHead = existing == null || existing.trim().isEmpty();
                    String body = needHead ? ObsidianBackend.fileHeader() + g.text : g.text;
                    ObsidianStore.Result w = ObsidianStore.writeText(target, body);
                    lastWriteDiag = w.ok ? "OK（Obsidian → " + locker + " → " + target + "）"
                            : "Obsidian 分组写入失败：" + w.detail;
                    return w.ok;
                }
            }
            boolean needHead = existing == null || existing.trim().isEmpty();
            ObsidianStore.Result r = ObsidianStore.appendText(ctx, target, line + "\n",
                    needHead ? ObsidianBackend.fileHeader() : "");
            lastWriteDiag = r.ok ? "OK（Obsidian → " + r.detail + "）"
                    : "Obsidian 写入失败：" + r.detail;
            return r.ok;
        }
    }

    /** 文件里是否已有一条承载同一个取件码的任务行（按码而非整行比对，时间戳会变） */
    static boolean containsSameCode(String fileText, String content) {
        if (fileText == null || content == null || content.trim().isEmpty()) return false;
        String code = ObsidianBackend.firstCode(content);
        for (String raw : fileText.split("\n")) {
            String s = raw.trim();
            if (!(s.startsWith(ObsidianBackend.TODO.trim()) || s.startsWith(ObsidianBackend.DONE.trim()))) {
                continue;
            }
            // 按「带边界的取件码」比对：4-9626 是 16-4-9626 的子串，
            // 用 contains 会把新包裹判成「已存在」而根本不写。
            if (code.isEmpty() ? s.contains(content.trim()) : ObsidianBackend.containsCode(s, code)) {
                return true;
            }
        }
        return false;
    }

    /** nubia：先写正文 XML，成功后再插 db 行；group/cleanup 失败不影响主写入 */
    private static boolean writeNubia(Context ctx, String content, String place) {
        NubiaNotesBackend.Discovery d = NubiaNotesBackend.loadProfile(ctx);
        if (d == null || !d.usable()) {
            lastWriteDiag = "nubia 记事本库未就绪：" + (d == null ? "profile 为空" : d.problem);
            Log.e(TAG, "nubia not ready: " + lastWriteDiag);
            return false;
        }
        // 还没有用户确认过的 profile：用内置已确认 profile 并落盘一次，之后不再运行时探测。
        if (d.dbPath == null || !d.dbPath.equals(NubiaNotesBackend.primaryDbPath())) {
            NubiaNotesBackend.Discovery known = NubiaNotesBackend.knownProfile(ctx);
            if (known == null || !known.usable()) {
                lastWriteDiag = "nubia 内置 profile 不可用";
                return false;
            }
            NubiaNotesBackend.saveProfile(ctx, known);
            d = known;
        }
        cleanupDoneNubia(ctx);
        String locker = ObsidianBackend.extractLockerLabel(place);
        String title = locker.isEmpty() ? content : locker;
        if (!locker.isEmpty() && appendToExistingNubiaGroup(ctx, d, locker, content)) return true;
        NubiaNotesBackend.WritePlan plan = NubiaNotesBackend.buildWrite(
                content, title, NubiaNotesBackend.TodoConfig.todoPinned());
        if (plan == null) {
            lastWriteDiag = "nubia：写入方案构建失败（内部错误）";
            return false;
        }
        String xmlPath = plan.xmlAbsPath(d.dbPath);
        String xmlCmd = NubiaNotesBackend.xmlWriteCommand(xmlPath, plan.xmlContent);
        if (xmlCmd == null) {
            lastWriteDiag = "nubia：正文 XML 编码失败（内部错误）";
            return false;
        }
        // nubia 专用通道：与体检同源的 suExecPublic，避免 RootShell 在 MyOS 上吞输出
        String[] xr = ObsidianStore.runShellForNubia(xmlCmd, 15_000L);
        boolean xmlOk = xr != null && xr[0] != null && xr[0].contains(NubiaNotesBackend.OBS_MARK);
        if (!xmlOk) {
            // v4.3.2：把 stdout / stderr / 是否拿到命令回显 三个来源全打出来。
            // 前两轮报告里 xr[0] 和 xr[1] 都是空，说明失败发生在更早的一步——
            // 连 su 回显都没拿到。打出「通道状态」才能区分「命令失败」和「命令没跑」。
            String so = xr == null ? "" : (xr[0] == null ? "" : xr[0]);
            String se = xr == null ? "" : (xr[1] == null ? "" : xr[1]);
            lastWriteDiag = "nubia：写正文 XML 失败 → " + xmlPath
                    + " | 通道=" + (xr == null ? "无返回" : "有返回")
                    + " | stdout=" + (so.trim().isEmpty() ? "(空)" : tail(so, 200))
                    + " | stderr=" + (se.trim().isEmpty() ? "(空)" : tail(se, 200));
            return false;
        }
        boolean ok = runSqlForPath(ctx, NotesBackend.BACKEND_NUBIA, d.dbPath,
                ".timeout 5000\n" + plan.sql) != null;
        lastWriteDiag = ok ? "OK（nubia 待办 → " + d.dbPath + " + " + plan.xmlFileName + "）"
                : "nubia：db 插入失败（正文 XML 已写入 " + xmlPath + "）";
        return ok;
    }

    /**
     * nubia 按货柜聚合：同柜的快递追加进已有待办的 XML item 列表。
     *
     * <p>候选可能有多条（同柜的历史待办）。必须挑一条**还没整条完成**的：
     * 完成状态只在正文 XML 里，SQL 筛不出来；往一条已完成的待办里追加，
     * 新包裹会挂在一个「已完成」的标题下面，用户根本看不到。</p>
     */
    private static boolean appendToExistingNubiaGroup(Context ctx, NubiaNotesBackend.Discovery d,
                                                      String locker, String itemText) {
        try {
            String out = runSqlForPath(ctx, NotesBackend.BACKEND_NUBIA, d.dbPath,
                    ".timeout 5000\n" + NubiaNotesBackend.findGroupQuerySql(locker));
            if (out == null) return false;
            java.util.List<String[]> rows = NubiaNotesBackend.parseCleanupRows(out);
            if (rows.isEmpty()) return false;
            String filesDir = NubiaNotesBackend.filesDirOf(d.dbPath);
            for (String[] row : rows) {
                String xmlPath = filesDir + "/" + row[1];
                synchronized (ObsidianStore.writeLockFor(xmlPath)) {
                    String xml = ObsidianStore.readText(xmlPath);
                    if (xml == null) continue;
                    // 整条已完成 → 不能往里塞，换下一条候选（都没有就新建）
                    if (NubiaNotesBackend.allItemsChecked(xml)) continue;
                    if (NubiaNotesBackend.xmlHasItemLike(xml, itemText)) {
                        lastWriteDiag = "OK（nubia → " + locker + " 已有该条目）";
                        return true;
                    }
                    String merged = NubiaNotesBackend.addItemToXml(xml, itemText);
                    if (merged == null) continue;
                    ObsidianStore.Result w = ObsidianStore.writeText(xmlPath, merged);
                    if (!w.ok) {
                        Log.w(TAG, "nubia group: 写回失败，改为新建。" + w.detail);
                        return false;
                    }
                    runSqlForPath(ctx, NotesBackend.BACKEND_NUBIA, d.dbPath,
                            ".timeout 5000\nUPDATE notes SET modify=1,"
                                    + " modified=strftime('%s','now')*1000 WHERE _id=" + row[0] + ";\n");
                    lastWriteDiag = "OK（nubia 追加到同柜待办「" + locker + "」→ " + row[1] + "）";
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "nubia group 异常（改为新建）: " + t);
            return false;
        }
    }

    /**
     * nubia 清理已完成条目：SQL 只查出**本模块写的**候选，逐条读 XML 判「全部 item 都已勾选」，
     * 再**软删除**（{@code deleted=1}）。
     *
     * <p>相比早先的实现有三处收紧：</p>
     * <ol>
     *   <li>归属判据不再用「标题里含某中文词」，见 {@link NubiaNotesBackend#cleanupDoneQuerySql}；</li>
     *   <li>必须所有 item 都勾选才算完成（只勾了其中一个包裹时不能整条删掉）；</li>
     *   <li>软删除 + 保留正文 XML：应用自己就是软删，且这样还能恢复。
     *       硬 DELETE + {@code rm} 一旦判错就彻底没了。</li>
     * </ol>
     */
    private static void cleanupDoneNubia(Context ctx) {
        try {
            String db = NubiaNotesBackend.configuredDbPath();
            if (db == null || db.isEmpty()) return;
            String out = runSqlForPath(ctx, NotesBackend.BACKEND_NUBIA, db,
                    ".timeout 5000\n" + NubiaNotesBackend.cleanupDoneQuerySql());
            if (out == null) return;
            java.util.List<String[]> rows = NubiaNotesBackend.parseCleanupRows(out);
            if (rows.isEmpty()) return;
            // filesDir 必须由**同一个** db 路径推出来（早先这里用的是内置 primaryDbPath，
            // 换机型/换包名时会读到别的目录）
            String filesDir = NubiaNotesBackend.filesDirOf(db);
            java.util.List<String> ids = new ArrayList<String>();
            for (String[] row : rows) {
                String xml = ObsidianStore.readText(filesDir + "/" + row[1]);
                if (xml != null && NubiaNotesBackend.allItemsChecked(xml)) {
                    ids.add(row[0]);
                }
            }
            if (ids.isEmpty()) return;
            String del = NubiaNotesBackend.softDeleteSql(ids);
            if (del != null) {
                runSqlForPath(ctx, NotesBackend.BACKEND_NUBIA, db, ".timeout 5000\n" + del);
            }
        } catch (Throwable t) {
            Log.w(TAG, "nubia cleanupDone 异常（不影响本次写入）: " + t);
        }
    }

    /**
     * nubia 已取件。
     *
     * <p>不能按标题找取件码：带柜号的待办标题是「N号柜」，码只存在于正文 XML 的 item 里。
     * 所以先按 {@code classify=-10000 + content LIKE '%.xml'} 取候选，再逐个读 XML
     * 在 Java 侧按 item 匹配，命中后**只把那一个 item** 置为已勾选；
     * 只有当整条都勾完时才把 {@code todo_title_checked} 置 1。</p>
     */
    private static boolean markDoneNubia(Context ctx, String code) {
        NubiaNotesBackend.loadProfile(ctx);
        String query = NubiaNotesBackend.markDoneCandidateQuerySql();
        if (query == null) {
            lastWriteDiag = "nubia：库未就绪，无法标记已取件";
            return false;
        }
        String db = NubiaNotesBackend.configuredDbPath();
        String out = runSqlForPath(ctx, NotesBackend.BACKEND_NUBIA, db,
                ".timeout 5000\n" + query);
        if (out == null) {
            lastWriteDiag = "nubia 已取件：查询没跑起来（su/sqlite3 不可用）";
            return false;
        }
        java.util.List<String> files = NubiaNotesBackend.parseCandidateRows(out);
        String filesDir = NubiaNotesBackend.filesDirOf(db);
        for (String fileName : files) {
            String xmlPath = filesDir + "/" + fileName;
            synchronized (ObsidianStore.writeLockFor(xmlPath)) {
                String xml = ObsidianStore.readText(xmlPath);
                if (xml == null) continue;
                if (!NubiaNotesBackend.xmlHasItemLike(xml, code)) continue;
                String done = NubiaNotesBackend.markItemChecked(xml, code);
                if (done == null) continue;
                if (done.equals(xml)) {
                    lastWriteDiag = "OK（nubia：该包裹已是已完成状态）";
                    return true;
                }
                ObsidianStore.Result w = ObsidianStore.writeText(xmlPath, done);
                lastWriteDiag = w.ok ? "OK（nubia 已取件：只勾选该包裹，其余不动）"
                        : "nubia 已取件写入失败：" + w.detail;
                return w.ok;
            }
        }
        // 找不到不是「成功」：让上层如实显示失败，否则用户以为已经标记了
        lastWriteDiag = "nubia 已取件：没找到含该取件码的待办（" + code + "）";
        return false;
    }

    /** Obsidian 已取件：把对应任务行的 - [ ] 改成 - [x] */
    private static boolean markDoneObsidian(Context ctx, String code) {
        String target = ObsidianBackend.targetPath(ctx);
        if (target == null) {
            lastWriteDiag = "Obsidian 目标路径不可用，无法标记已取件";
            return false;
        }
        synchronized (ObsidianStore.writeLockFor(target)) {
            String text = ObsidianStore.readText(target);
            if (text == null) {
                lastWriteDiag = "读取 Obsidian 文件失败：" + target;
                return false;
            }
            ObsidianBackend.ChangeResult cr = ObsidianBackend.markDoneInText(text, code);
            if (!cr.changed) {
                lastWriteDiag = "OK（Obsidian：文件里没有该码的未完成任务行）";
                return true;
            }
            ObsidianStore.Result w = ObsidianStore.writeText(target, cr.text);
            lastWriteDiag = w.ok ? "OK（Obsidian：- [ ] → - [x]）"
                    : "Obsidian 已取件写入失败：" + w.detail;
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
                lastWriteDiag = "常驻 root 通道不可用";
                Log.w(TAG, "root shell unavailable, fallback to one-shot su");
                return null;
            }
            Log.i(TAG, "root shell exec: exit=" + r.code
                    + " out=" + r.output.trim());
            if (r.ok()) {
                lastWriteDiag = "OK（常驻 root 通道）";
                // 已经付过一次 root 的代价了：顺手把跨进程配置快照同步出去、
                // 并把旧版本留在 /data/local/tmp 的 sqlite3 + 依赖库清掉。
                // 两件事复用同一个常驻通道，不会再多弹一次授权框。
                try { ProcessSync.flushIfReady(ctx); } catch (Throwable ignored) { }
                try { Repair.autoCleanupLegacyOnce(ctx); } catch (Throwable ignored) { }
                return r.output;
            }
            lastWriteDiag = "常驻通道执行失败 exit=" + r.code
                    + " err=" + tail(r.output, 160);
            return null;    // 失败也回退：一次性 su 可能走别的路径成功
        } catch (Throwable t) {
            Log.w(TAG, "root shell exec error: " + t);
            return null;
        }
    }

    private static String buildSuCmd(Context ctx, String backend, String dbPath, File sqlFile) {
        // 自愈式：每次写入前确保目录/文件可访问（App su 子进程缺 DAC 特权，需要放开；仅小米后端需要）
        // LD_LIBRARY_PATH 必须写在命令串内（su 会保留命令行内的环境变量赋值）
        return NotesBackend.chmodCmdOf(backend)
                + "LD_LIBRARY_PATH=" + LIBS + " " + SQLITE + " "
                + dbPath + " < " + sqlFile.getAbsolutePath();
    }

    private static void drain(java.io.InputStream in, StringBuilder sb) {
        try {
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                sb.append(new String(buf, 0, n, "UTF-8"));
            }
        } catch (Throwable ignored) { }
    }

    private static String sqlEscape(String s) {
        if (s == null) return "";
        return s.replace("'", "''").replace("\0", "");
    }
}
