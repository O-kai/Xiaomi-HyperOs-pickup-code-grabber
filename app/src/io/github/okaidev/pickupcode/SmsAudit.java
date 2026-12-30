package io.github.okaidev.pickupcode;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 系统短信库对账（模块之外的独立证据）。
 *
 * <p>为什么需要它：诊断事件只在短信进入 {@code TodoProvider} 之后才记录。
 * 如果短信压根没到模块（Hook 未注入 / 未触发 / 转发失败），事件流是空的，
 * 和「根本没有收到短信」看起来完全一样。这里用 root 只读查询系统短信库，
 * 把「系统确实收到了什么」与「模块看到了什么」按时间放在一起对账。
 *
 * <p>隐私：只读、只在导出诊断时运行、最多比对 120 条收件短信；
 * 不落盘（查询用私有缓存临时副本并随即删除）、不修改系统库。导出的整份报告末尾仍会统一脱敏。
 */
final class SmsAudit {

    private static final String TAG = "PICKUPDEBUG";
    static final int WINDOW_HOURS = 24;
    static final String WINDOW_LABEL = WINDOW_HOURS + " 小时";
    private static final long WINDOW_MS = WINDOW_HOURS * 60L * 60L * 1000L;
    /** 24 小时内不足时，至少回溯最近 30 条收件短信（两者并集）。 */
    private static final int MIN_RECENT = 30;
    /** 防止 24 小时内异常大量短信把报告撑爆的上限。 */
    private static final int MAX_ROWS = 120;
    static final String RANGE_LABEL = "最近 " + WINDOW_LABEL + "且至少回溯最近 " + MIN_RECENT + " 条收件短信";
    private static final long MATCH_WINDOW_MS = 120_000L;
    private static final String TRACE_MARK = "__PICKUP_TRACE_BEGIN__";
    private static final String TRACE_RADIO_MARK = "__PICKUP_TRACE_RADIO__";
    private static final String RCS_DB_MARK = "__PICKUP_RCS_DB__";
    private static final String RCS_TOTAL_MARK = "__PICKUP_RCS_TOTAL__";
    private static final String RCS_ROWS_MARK = "__PICKUP_RCS_ROWS__";
    /**
     * RCS / 5G 消息：K90 实测存放于小米短信 App（com.android.mms）的 bugle 库
     * messages 表，type=2、box_type=1 为收到；sip:...@botplatform.189.cn 也是这类消息。
     * 仅适配已确认的小米/HyperOS 结构；其它 ROM 找不到时只跳过 RCS，不影响普通短信对账。
     */
    private static final String[] RCS_DB_PATHS = {
            "/data/user/0/com.android.mms/databases/bugle",
            "/data/user_de/0/com.android.mms/databases/bugle"
    };
    private static final String TOTAL_MARK = "__PICKUP_SMS_TOTAL__";
    private static final String ROWS_MARK = "__PICKUP_SMS_ROWS__";
    /** 临时快照目录：在 App 私有缓存里，查完立刻删除（绝不直接打开系统原库）。 */
    private static final String SNAP_DIR =
            "/data/data/" + RuntimePaths.PKG + "/cache/smsaudit";

    /** K90 实测：/data/user/0 下的库有 1.5 万条，/data/user_de/0 是空库；两个都探测，取有数据/最新的那个。 */
    private static final String[] DB_PATHS = {
            "/data/user/0/com.android.providers.telephony/databases/mmssms.db",
            "/data/user_de/0/com.android.providers.telephony/databases/mmssms.db",
            "/data/data/com.android.providers.telephony/databases/mmssms.db"
    };

    private SmsAudit() {
    }

    static final class Result {
        String audit = "";
        String trace = "";
    }

    private static final class Row {
        long time;
        String sender = "";
        String body = "";
        int len;
        boolean rcs;
    }

    /** 准备两份 Hook 轨迹文件（root 只创建/授权，不读内容）。 */
    private static String tracePrepSh() {
        return "mkdir -p " + RuntimePaths.SYNC_DIR + " 2>/dev/null; "
                + "touch " + RuntimePaths.HOOK_TRACE_FILE + " 2>/dev/null; "
                + "chmod 666 " + RuntimePaths.HOOK_TRACE_FILE + " 2>/dev/null; "
                + "chcon u:object_r:radio_data_file:s0 " + RuntimePaths.HOOK_TRACE_FILE + " 2>/dev/null; "
                + "mkdir -p /data/misc/radio 2>/dev/null; "
                + "touch " + RuntimePaths.HOOK_TRACE_RADIO_FILE + " 2>/dev/null; "
                + "chmod 666 " + RuntimePaths.HOOK_TRACE_RADIO_FILE + " 2>/dev/null; "
                + "chcon u:object_r:radio_data_file:s0 " + RuntimePaths.HOOK_TRACE_RADIO_FILE + " 2>/dev/null; ";
    }

    /** 体检 / 链路测试时提前准备轨迹文件，避免漏识别短信发生在首次导出之前。 */
    static void prepareTraceFiles() {
        Diagnostics.suExecPublic(tracePrepSh() + "echo " + Diagnostics.PROBE_MARK, 10);
    }

    static Result run(Context ctx) {
        return run(ctx, false);
    }

    /**
     * @param includePreview 是否把未处理短信的正文预览写进对账结果。
     *        导出诊断默认 false：正文可能含姓名/地址，脱敏规则只能可靠覆盖手机号/证件/取件码。
     */
    static Result run(Context ctx, boolean includePreview) {
        Result result = new Result();
        long now = System.currentTimeMillis();
        long cutoff = now - WINDOW_MS;

        // 一次 root 调用：探测所有候选库 + 准备/读取 Hook 轨迹文件（创建后 666，供 radio 进程追加）。
        // 注意：suExec 通过位置参数把整段命令交给 su -c（外层不再展开引号/变量），
        // 但为兼容旧路径仍不使用 shell 变量、路径全部展开成字面量。
        String probeSql = "'select count(*), coalesce(max(date),0) from sms where date >= "
                + cutoff + " and type = 1'";
        StringBuilder cb = new StringBuilder();
        cb.append("export LD_LIBRARY_PATH=").append(RuntimePaths.LIBS).append("; ");
        for (String db : DB_PATHS) {
            // immutable=1：只做无副作用的候选探测；绝不能对原库直接 sqlite3 打开，
            // 否则 WAL 库会生成 root 属主的 -shm/-wal，导致原 App（如短信 App）闪退。
            cb.append("if [ -f ").append(db).append(" ]; then echo DBCAND ").append(db).append("; ")
                    .append(RuntimePaths.SQLITE).append(" 'file:").append(db)
                    .append("?immutable=1' ").append(probeSql).append(" 2>/dev/null; fi; ");
        }
        for (String rdb : RCS_DB_PATHS) {
            cb.append("if [ -f ").append(rdb).append(" ]; then echo RCSEXIST ").append(rdb).append("; fi; ");
        }
        cb.append("echo '").append(TRACE_MARK).append("'; ")
                .append(tracePrepSh())
                .append("tail -n 60 ").append(RuntimePaths.HOOK_TRACE_FILE).append(" 2>/dev/null; ")
                .append("echo '").append(TRACE_RADIO_MARK).append("'; ")
                .append("tail -n 60 ").append(RuntimePaths.HOOK_TRACE_RADIO_FILE).append(" 2>/dev/null; ")
                .append("echo ").append(Diagnostics.PROBE_MARK);
        String cmd = cb.toString();

        String[] probe = Diagnostics.suExecPublic(cmd, 20);
        if (!Diagnostics.suRan(probe)) {
            result.audit = "（root 命令不可用，无法读取系统短信库：" + clip(Diagnostics.suErr(probe), 140) + "）";
            result.trace = formatTrace("", now);
            return result;
        }

        String out = Diagnostics.suStdout(probe);
        String dbPart = out;
        String traceRaw = "";
        int mark = out.indexOf(TRACE_MARK);
        if (mark >= 0) {
            dbPart = out.substring(0, mark);
            traceRaw = out.substring(mark + TRACE_MARK.length());
        }
        // 两份轨迹文件（system_server 一份、radio 进程一份）合并后按时间排序显示。
        int radioMark = traceRaw.indexOf(TRACE_RADIO_MARK);
        if (radioMark >= 0) {
            traceRaw = traceRaw.substring(0, radioMark) + "\n" + traceRaw.substring(radioMark + TRACE_RADIO_MARK.length());
        }
        result.trace = formatTrace(traceRaw, now);

        String chosen = null;
        long bestCount = -1;
        long bestMax = -1;
        boolean sawDb = false;
        String curDb = null;
        String rcsDb = null;
        for (String line : dbPart.split("\n")) {
            line = line.trim();
            if (line.startsWith("RCSEXIST ")) {
                if (rcsDb == null) rcsDb = line.substring(9).trim();
                continue;
            }
            if (line.startsWith("DBCAND ")) {
                curDb = line.substring(7).trim();
                sawDb = true;
                continue;
            }
            if (curDb == null || line.isEmpty()) continue;
            String[] r = line.split("\\|", 2);
            long cnt = parseLong(r[0], 0);
            long mx = r.length > 1 ? parseLong(r[1], 0) : 0;
            if (chosen == null || cnt > bestCount || (cnt == bestCount && mx > bestMax)) {
                chosen = curDb;
                bestCount = cnt;
                bestMax = mx;
            }
            curDb = null;
        }

        if (chosen == null || chosen.isEmpty()) {
            result.audit = sawDb
                    ? "找到系统短信库，但查询失败（可能该 ROM 的表结构/列名不同，详见 logcat）。"
                    : "未找到可读的系统短信库（已尝试：/data/user/0、/data/user_de/0 下的 "
                            + "com.android.providers.telephony/databases/mmssms.db）。\n"
                            + "这不等于没有收到短信：也可能本机把短信放在别的数据库。";
            return result;
        }

        StringBuilder sb = new StringBuilder();
        SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);

        String countSql = "select count(*) from sms where date >= " + cutoff + " and type = 1";
        String rcsCountSql = "select count(*) from messages where type = 2 and box_type = 1 and date >= " + cutoff;
        String rcsSql = "select date, hex(address), hex(body), length(body) from messages "
                + "where type = 2 and box_type = 1 and (date >= " + cutoff
                + " or _id in (select _id from messages where type = 2 and box_type = 1 order by date desc limit "
                + MIN_RECENT + ")) order by date desc limit " + MAX_ROWS;
        // 最近 24 小时内的全部收件短信，并至少回溯最近 30 条收件短信（两者并集）。
        String sql = "select date, hex(address), hex(body), length(body) from sms "
                + "where type = 1 and (date >= " + cutoff
                + " or _id in (select _id from sms where type = 1 order by date desc limit " + MIN_RECENT + ")) "
                + "order by date desc limit " + MAX_ROWS;
        // 先复制 db/-wal/-shm 到 App 私有缓存目录再查，查完立刻删除；绝不直接打开原库。
        StringBuilder qb = new StringBuilder();
        qb.append("rm -rf ").append(SNAP_DIR).append("; mkdir -p ").append(SNAP_DIR).append("; ")
                .append("cp ").append(chosen).append(" ").append(SNAP_DIR).append("/m.db 2>/dev/null; ")
                .append("[ -f ").append(chosen).append("-wal ] && cp ").append(chosen).append("-wal ")
                .append(SNAP_DIR).append("/m.db-wal 2>/dev/null; ")
                .append("[ -f ").append(chosen).append("-shm ] && cp ").append(chosen).append("-shm ")
                .append(SNAP_DIR).append("/m.db-shm 2>/dev/null; ");
        if (rcsDb != null) {
            qb.append("cp ").append(rcsDb).append(" ").append(SNAP_DIR).append("/m2.db 2>/dev/null; ")
                    .append("[ -f ").append(rcsDb).append("-wal ] && cp ").append(rcsDb).append("-wal ")
                    .append(SNAP_DIR).append("/m2.db-wal 2>/dev/null; ")
                    .append("[ -f ").append(rcsDb).append("-shm ] && cp ").append(rcsDb).append("-shm ")
                    .append(SNAP_DIR).append("/m2.db-shm 2>/dev/null; ");
        }
        qb.append("echo ").append(TOTAL_MARK).append("; ")
                .append("LD_LIBRARY_PATH=").append(RuntimePaths.LIBS).append(" ").append(RuntimePaths.SQLITE)
                .append(" -readonly ").append(SNAP_DIR).append("/m.db '").append(countSql).append("' 2>&1; ")
                .append("echo ").append(ROWS_MARK).append("; ")
                .append("LD_LIBRARY_PATH=").append(RuntimePaths.LIBS).append(" ").append(RuntimePaths.SQLITE)
                .append(" -readonly ").append(SNAP_DIR).append("/m.db '").append(sql).append("' 2>&1; ");
        if (rcsDb != null) {
            qb.append("echo ").append(RCS_DB_MARK).append("; ")
                    .append("echo ").append(RCS_TOTAL_MARK).append("; ")
                    .append("LD_LIBRARY_PATH=").append(RuntimePaths.LIBS).append(" ").append(RuntimePaths.SQLITE)
                    .append(" -readonly ").append(SNAP_DIR).append("/m2.db '").append(rcsCountSql).append("' 2>&1; ")
                    .append("echo ").append(RCS_ROWS_MARK).append("; ")
                    .append("LD_LIBRARY_PATH=").append(RuntimePaths.LIBS).append(" ").append(RuntimePaths.SQLITE)
                    .append(" -readonly ").append(SNAP_DIR).append("/m2.db '").append(rcsSql).append("' 2>&1; ");
        }
        qb.append("rm -rf ").append(SNAP_DIR).append("; echo ").append(Diagnostics.PROBE_MARK);
        String[] qr = Diagnostics.suExecPublic(qb.toString(), 30);
        if (!Diagnostics.suRan(qr)) {
            sb.append("窗口: ").append(df.format(new Date(cutoff))).append(" ~ ")
                    .append(df.format(new Date(now))).append("\n");
            sb.append("库文件: ").append(chosen).append("\n");
            sb.append("查询系统短信库失败: ").append(clip(Diagnostics.suErr(qr), 140)).append("\n");
            result.audit = sb.toString().trim();
            return result;
        }
        String qout = Diagnostics.suStdout(qr);
        int rcsIdx = qout.indexOf(RCS_DB_MARK);
        String smsPart = rcsIdx >= 0 ? qout.substring(0, rcsIdx) : qout;
        String rcsPart = rcsIdx >= 0 ? qout.substring(rcsIdx + RCS_DB_MARK.length()) : "";
        String totalStr = "";
        String rowsOut = "";
        int tIdx = smsPart.indexOf(TOTAL_MARK);
        int rIdx = smsPart.indexOf(ROWS_MARK);
        if (tIdx >= 0 && rIdx > tIdx) {
            totalStr = smsPart.substring(tIdx + TOTAL_MARK.length(), rIdx).trim();
            rowsOut = smsPart.substring(rIdx + ROWS_MARK.length());
        } else {
            rowsOut = smsPart;
        }
        long totalSms24 = bestCount;
        try {
            String firstLine = totalStr.split("\n")[0].trim();
            if (firstLine.matches("\\d+")) totalSms24 = Long.parseLong(firstLine);
        } catch (Throwable ignored) { }

        long totalRcs24 = -1;
        String rcsRowsOut = "";
        boolean rcsOk = rcsDb != null;
        if (rcsDb != null) {
            int rt = rcsPart.indexOf(RCS_TOTAL_MARK);
            int rr = rcsPart.indexOf(RCS_ROWS_MARK);
            if (rt >= 0 && rr > rt) {
                String rs = rcsPart.substring(rt + RCS_TOTAL_MARK.length(), rr).trim();
                rcsRowsOut = rcsPart.substring(rr + RCS_ROWS_MARK.length());
                try {
                    String firstLine = rs.split("\n")[0].trim();
                    if (firstLine.matches("\\d+")) totalRcs24 = Long.parseLong(firstLine);
                } catch (Throwable ignored) { }
            }
            if (totalRcs24 < 0) rcsOk = false;
        }

        sb.append("范围: ").append(RANGE_LABEL).append("（最多比对 ").append(MAX_ROWS).append(" 条；普通短信 + RCS/5G 合并计）\n");
        sb.append("窗口: ").append(df.format(new Date(cutoff))).append(" ~ ")
                .append(df.format(new Date(now)))
                .append(" | ").append(WINDOW_LABEL).append("内收件：普通短信 ")
                .append(Math.max(0, totalSms24)).append(" 条");
        if (rcsDb == null) {
            sb.append("；RCS/5G 未找到已适配的小米 Messages 库");
        } else if (rcsOk) {
            sb.append(" + RCS/5G ").append(Math.max(0, totalRcs24)).append(" 条");
        } else {
            sb.append("；RCS/5G 查询失败或表结构不匹配");
        }
        sb.append("\n");
        sb.append("库文件: 普通短信 ").append(chosen).append("；RCS/5G ")
                .append(rcsDb == null ? "（未找到）" : rcsDb)
                .append("（复制快照到私有缓存后只读查询，原库零改动）\n");
        sb.append("说明: 这是模块之外的独立证据；普通短信取 mmssms.db，"
                + "RCS/5G 取小米短信应用 bugle.messages（type=2、box_type=1）；"
                + "不含系统拦截/垃圾箱/回收站与彩信（尚未适配）。\n");

        List<JSONObject> events = DiagEvents.recent(ctx, 0);
        long eventsStart = 0;
        for (JSONObject o : events) {
            long at = o.optLong("at", 0);
            if (at > 0 && (eventsStart == 0 || at < eventsStart)) eventsStart = at;
        }
        List<Long> localTimes = localTimes(ctx, 0);
        SimpleDateFormat sdf = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA);

        int withEvent = 0, withoutEvent = 0, offlineOk = 0, failedRead = 0;
        int inWindow = 0, olderFallback = 0, beforeCoverage = 0;
        int smsShown = 0, rcsShown = 0;
        boolean truncatedRows = false;
        StringBuilder lines = new StringBuilder();
        StringBuilder previews = new StringBuilder();
        StringBuilder sqliteNotes = new StringBuilder();
        int previewBudget = 6;

        List<Row> allRows = new ArrayList<>();
        collectRows(rowsOut, false, allRows, sqliteNotes);
        if (rcsOk) collectRows(rcsRowsOut, true, allRows, sqliteNotes);
        java.util.Collections.sort(allRows, (a, b) -> Long.compare(b.time, a.time));
        if (sqliteNotes.length() > 0) {
            lines.append(sqliteNotes);
            failedRead++;
        }

        int rows = 0, weakMatches = 0, multiMatches = 0;
        for (int allIdx = 0; allIdx < allRows.size(); allIdx++) {
            Row row = allRows.get(allIdx);
            // 排序后：前 30 条无条件保留（至少回溯最近 30 条），其后只保留 24 小时内的。
            if (allIdx >= MIN_RECENT && row.time < cutoff) continue;
            if (rows >= MAX_ROWS) {
                truncatedRows = true;
                break;
            }
            long smsTime = row.time;
            String sender = row.sender;
            String body = row.body;
            int len = row.len;
            rows++;
            if (row.rcs) rcsShown++; else smsShown++;
            if (smsTime >= cutoff) inWindow++; else olderFallback++;

            boolean feature = false;
            List<String> codes = null;
            boolean black = false;
            try {
                feature = PickupExtractor.hasFeatureWords(sender, body);
            } catch (Throwable ignored) { }
            try {
                codes = PickupExtractor.extract(sender, body);
            } catch (Throwable t) {
                codes = null;
            }
            try {
                black = TodoWriter.isBlacklisted(ctx, body);
            } catch (Throwable ignored) { }
            int codeCount = codes == null ? 0 : codes.size();
            if (codeCount > 0) offlineOk++;

            JSONObject ev = findEvent(events, smsTime, sender);
            String matchFlag = matchFlagOf(events, smsTime, sender, ev);
            if (matchFlag.contains("仅按时间") || matchFlag.contains("弱匹配")) weakMatches++;
            if (matchFlag.contains("多候选")) multiMatches++;
            boolean localHas = hasTime(localTimes, smsTime);
            boolean handled = ev != null && isRecognized(ev);
            if (ev != null) withEvent++; else withoutEvent++;

            String verdict;
            String eventLabel;
            if (ev != null) {
                String kind = ev.optString("kind", "短信");
                String stage = ev.optString("stage", "");
                if (stage.isEmpty()) stage = ev.optString("outcome", "");
                eventLabel = kind + "·" + DiagEvents.stageLabelOf(stage) + matchFlag;
                if ("not_pickup".equals(stage)) {
                    verdict = "被特征词拦截" + (codeCount > 0 ? "（离线可解析 " + codeCount + " 码）" : "");
                } else if ("no_code".equals(stage)) {
                    verdict = "规则未提取到取件码";
                } else if ("blacklisted".equals(stage)) {
                    verdict = "命中黑名单";
                } else if (handled) {
                    verdict = "已识别";
                } else {
                    verdict = "未识别（" + DiagEvents.stageLabelOf(stage) + "）";
                }
            } else {
                eventLabel = "无";
                if (localHas) {
                    verdict = "已入库（事件记录可能已轮转）";
                } else if (eventsStart <= 0) {
                    verdict = "未见模块事件（事件记录为空，无法判断）";
                } else if (smsTime < eventsStart - MATCH_WINDOW_MS) {
                    verdict = "未见模块事件（早于事件记录起点，无法判断）";
                    beforeCoverage++;
                } else if (codeCount > 0) {
                    verdict = "未进模块链路（离线可识别 " + codeCount + " 码）";
                } else if (feature) {
                    verdict = "未进模块链路（特征词命中，离线无码）";
                } else {
                    verdict = "未进模块（离线看非取件）";
                }
            }
            if (localHas) verdict += " · 本地记录=有";

            lines.append("[").append(sdf.format(new Date(smsTime))).append("] ")
                    .append(row.rcs ? "来源=RCS/5G | " : "来源=普通短信 | ")
                    .append("发件人=").append(sender.isEmpty() ? "(空)" : sender)
                    .append(" | 特征词=").append(feature ? "是" : "否")
                    .append(" 离线解析=").append(codeCount).append("码")
                    .append(" 黑名单=").append(black ? "是" : "否")
                    .append(" 事件=").append(eventLabel)
                    .append(" → ").append(verdict).append("\n");

            boolean wantPreview = (ev == null && (feature || codeCount > 0))
                    || (ev != null && !handled);
            if (includePreview && wantPreview && previewBudget > 0) {
                previewBudget--;
                previews.append("  [").append(sdf.format(new Date(smsTime))).append("] 正文预览: ")
                        .append(DiagEvents.snippet(body, 120)).append("\n");
            }
        }

        sb.append("小计: 实际比对 ").append(rows).append(" 条（").append(WINDOW_LABEL).append("内 ")
                .append(inWindow).append(" + 回溯更早 ").append(olderFallback)
                .append("；普通短信 ").append(smsShown).append(" / RCS/5G ").append(rcsShown).append("）")
                .append(" | 模块有事件 ").append(withEvent)
                .append(" | 模块无事件 ").append(withoutEvent)
                .append(" | 离线可识别 ").append(offlineOk).append(" 条\n");
        long totalFor24 = totalSms24 + (rcsOk ? Math.max(0, totalRcs24) : 0);
        if (totalFor24 > MAX_ROWS || truncatedRows) {
            sb.append("注意：").append(WINDOW_LABEL).append("内/回溯范围内收件 ").append(totalFor24)
                    .append(" 条，超过显示上限，仅比对了最近 ").append(MAX_ROWS).append(" 条。\n");
        }
        if (rcsDb == null) {
            sb.append("注意：RCS/5G 对账跳过——未找到已适配的小米 Messages bugle 库；普通短信对账不受影响。\n");
        } else if (!rcsOk) {
            sb.append("注意：RCS/5G 库存在但查询失败或表结构不匹配；普通短信对账不受影响。\n");
        }
        if (eventsStart > 0 && beforeCoverage > 0) {
            sb.append("注意：有 ").append(beforeCoverage)
                    .append(" 条早于模块事件记录起点（重启/升级/清空后可能重新开始），无法仅凭事件判断是否进过模块。\n");
        }
        if (eventsStart <= 0) {
            sb.append("注意：模块侧事件记录为空，无法区分「未进模块」与「事件尚未开始记录」；"
                    + "请按下面的校准流程复现一次。\n");
        }
        if (weakMatches > 0 || multiMatches > 0) {
            sb.append("注意：有 ").append(weakMatches)
                    .append(" 条事件为弱匹配（仅按时间兜底），").append(multiMatches)
                    .append(" 条存在多个候选；可能串行，请结合来源/发件人/正文预览核对。\n");
        }
        if (failedRead > 0) sb.append("（查询过程中出现 ").append(failedRead).append(" 条 sqlite 提示）\n");
        if (rows == 0) {
            sb.append("（比对范围内没有读到收件短信 / RCS）\n");
        } else {
            sb.append(lines);
            if (previews.length() > 0) sb.append("需关注短信的正文预览（用于判断规则/特征词）：\n").append(previews);
        }
        result.audit = sb.toString().trim();
        return result;
    }

    /** 把 hex 查询输出解析成短信/RCS 行；sqlite 报错行单独留提示，不静默吞掉。 */
    private static void collectRows(String out, boolean rcs, List<Row> dst, StringBuilder notes) {
        if (out == null) return;
        for (String line : out.split("\n")) {
            line = line.trim();
            if (line.isEmpty()) continue;
            String[] p = line.split("\\|", 4);
            if (p.length < 4) {
                if (line.contains("Error") || line.contains("error") || line.contains("no such")) {
                    notes.append("（").append(rcs ? "RCS" : "短信")
                            .append("查询提示: ").append(clip(line, 140)).append("）\n");
                }
                continue;
            }
            Row r = new Row();
            r.rcs = rcs;
            r.time = parseLong(p[0], 0);
            r.sender = fromHex(p[1]);
            r.body = fromHex(p[2]);
            r.len = (int) parseLong(p[3], r.body.length());
            dst.add(r);
        }
    }

    /** 有事件且确实解析/入库/去重过，说明模块识别到了这条短信。 */
    private static boolean isRecognized(JSONObject ev) {
        String stage = ev.optString("stage", "");
        if (stage.isEmpty()) stage = ev.optString("outcome", "");
        if ("not_pickup".equals(stage) || "no_code".equals(stage) || "blacklisted".equals(stage)
                || "empty_body".equals(stage) || "body_too_long".equals(stage)) {
            return false;
        }
        return ev.optInt("parsed", 0) > 0
                || ev.optInt("codeCount", 0) > 0
                || ev.optInt("written", 0) > 0
                || ev.optInt("localNew", 0) > 0
                || "written".equals(stage) || "local_only".equals(stage)
                || "partial".equals(stage) || "dedup".equals(stage)
                || "completed_replay".equals(stage);
    }

    /** 时间窗口内优先匹配短信事件（发件人一致），其次短信事件，再次通知事件。 */
    private static JSONObject findEvent(List<JSONObject> events, long smsTime, String sender) {
        JSONObject bestSms = null;
        JSONObject bestNoti = null;
        long bestSmsDt = Long.MAX_VALUE;
        long bestNotiDt = Long.MAX_VALUE;
        String ns = normSender(sender);
        for (JSONObject o : events) {
            long t = o.optLong("t", 0);
            long dt = Math.abs(t - smsTime);
            if (dt > MATCH_WINDOW_MS) continue;
            String kind = o.optString("kind", "短信");
            if ("通知".equals(kind)) {
                if (dt < bestNotiDt) { bestNotiDt = dt; bestNoti = o; }
                continue;
            }
            if (!"短信".equals(kind)) continue;
            String es = normSender(o.optString("sender", ""));
            boolean same = !ns.isEmpty() && ns.equals(es);
            // 发件人一致的优先；发件人不同的只在时间几乎完全重合时兜底
            if (same && (bestSms == null || dt < bestSmsDt)) {
                bestSms = o;
                bestSmsDt = dt;
            } else if (bestSms == null && dt <= 5_000L) {
                bestSms = o;
                bestSmsDt = dt;
            }
        }
        return bestSms != null ? bestSms : bestNoti;
    }

    private static String matchFlagOf(List<JSONObject> events, long smsTime, String sender, JSONObject ev) {
        if (ev == null) return "";
        String kind = ev.optString("kind", "短信");
        String ns = normSender(sender);
        int cands = 0;
        boolean weak;
        if ("通知".equals(kind)) {
            weak = true;
            for (JSONObject o : events) {
                if (Math.abs(o.optLong("t", 0) - smsTime) <= MATCH_WINDOW_MS
                        && "通知".equals(o.optString("kind", "短信"))) cands++;
            }
        } else {
            String es = normSender(ev.optString("sender", ""));
            boolean same = !ns.isEmpty() && ns.equals(es);
            weak = !same;
            for (JSONObject o : events) {
                if (!"短信".equals(o.optString("kind", "短信"))) continue;
                long dt = Math.abs(o.optLong("t", 0) - smsTime);
                if (dt > MATCH_WINDOW_MS) continue;
                if (same) {
                    if (ns.equals(normSender(o.optString("sender", "")))) cands++;
                } else if (dt <= 5000L) {
                    cands++;
                }
            }
        }
        if (weak && cands > 1) return "（弱匹配·多候选" + cands + "）";
        if (weak) return "（仅按时间匹配）";
        if (cands > 1) return "（多候选" + cands + "）";
        return "";
    }

    private static String normSender(String s) {
        if (s == null) return "";
        String x = s.replaceAll("[\\s\\-]", "");
        if (x.startsWith("+86")) x = x.substring(3);
        else if (x.startsWith("86") && x.length() > 11) x = x.substring(2);
        return x;
    }

    private static boolean hasTime(List<Long> times, long target) {
        for (long t : times) {
            if (Math.abs(t - target) <= MATCH_WINDOW_MS) return true;
        }
        return false;
    }

    /** 本地取件库里的接收时间（只读，最多 500 条）；失败返回空表，不影响主报告。 */
    private static List<Long> localTimes(Context ctx, long since) {
        List<Long> out = new ArrayList<>();
        if (ctx == null) return out;
        SQLiteDatabase db = null;
        Cursor c = null;
        try {
            File f = ctx.getDatabasePath("pickup_records.db");
            if (!f.exists()) return out;
            db = SQLiteDatabase.openDatabase(f.getPath(), null, SQLiteDatabase.OPEN_READONLY);
            c = db.rawQuery(
                    "select received_at from pickup_records where received_at >= ? "
                            + "order by received_at desc limit 500",
                    new String[]{Long.toString(since)});
            while (c.moveToNext()) out.add(c.getLong(0));
        } catch (Throwable t) {
            Log.w(TAG, "local record audit read failed: " + t);
        } finally {
            try { if (c != null) c.close(); } catch (Throwable ignored) { }
            try { if (db != null) db.close(); } catch (Throwable ignored) { }
        }
        return out;
    }

    /** 解析 Hook 侧轨迹文件（ts|type|a|b）。 */
    private static String formatTrace(String raw, long now) {
        StringBuilder sb = new StringBuilder();
        sb.append("轨迹文件: ").append(RuntimePaths.HOOK_TRACE_FILE).append(" 与 ")
                .append(RuntimePaths.HOOK_TRACE_RADIO_FILE)
                .append("（Hook 进程追加，各最多约 32KB；只记长度/哈希，不记正文）\n");
        Map<String, String> hooks = new LinkedHashMap<>();
        List<String> events = new ArrayList<>();
        List<String> notiEvents = new ArrayList<>();
        SimpleDateFormat sdf = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA);
        // 合并两份文件后按时间戳排序（同一行可能两边都写，先保留，展示时自然去重不明显也无妨）
        List<String> rawLines = new ArrayList<>();
        if (raw != null) {
            for (String line : raw.split("\n")) {
                line = line.trim();
                if (!line.isEmpty()) rawLines.add(line);
            }
        }
        java.util.Collections.sort(rawLines, (a, b) -> Long.compare(
                parseLong(a.split("\\|", 2)[0], 0), parseLong(b.split("\\|", 2)[0], 0)));
        int parsed = 0;
        if (raw != null) {
            for (String line : rawLines) {
                String[] p = line.split("\\|", 4);
                if (p.length < 4) continue;
                long ts = parseLong(p[0], 0);
                if (ts <= 0) continue;
                parsed++;
                String type = p[1], a = p[2], b = p[3];
                if ("hook".equals(type)) {
                    hooks.put(a, "[" + sdf.format(new Date(ts)) + "] " + a + " " + b);
                } else if ("noti".equals(type)) {
                    notiEvents.add("[" + sdf.format(new Date(ts)) + "] 通知候选[" + a + "] " + b);
                } else if ("noti_relay".equals(type)) {
                    notiEvents.add("[" + sdf.format(new Date(ts)) + "] 通知转发[" + a + "] " + b);
                } else {
                    String label;
                    if ("sms".equals(type)) label = "短信到达 Hook";
                    else if ("dispatch".equals(type)) {
                        if ("ok".equals(a)) label = "转发 Provider 成功（" + b + "）";
                        else if ("denied".equals(a)) label = "转发被拒（" + b + "）";
                        else label = "转发失败（" + b + "）";
                    } else label = type + " " + a + " " + b;
                    events.add("[" + sdf.format(new Date(ts)) + "] " + label);
                }
            }
        }
        if (parsed == 0) {
            sb.append("（暂无轨迹：若漏识别短信发生在首次准备文件之前，本次没有轨迹不代表 Hook 未注入，"
                    + "按下方校准流程再复现一次即可看到；也可能是 SELinux 不允许 Hook 进程写入）\n");
            return sb.toString().trim();
        }
        if (hooks.isEmpty()) {
            sb.append("Hook 安装心跳: （暂无——可能相关进程还没重启 / Hook 未注入 / 该进程无写入权限）\n");
        } else {
            sb.append("Hook 安装心跳:\n");
            int skip = Math.max(0, hooks.size() - 6);
            int i = 0;
            for (String h : hooks.values()) {
                if (i++ < skip) continue;
                sb.append("  ").append(h).append("\n");
            }
        }
        if (events.isEmpty()) {
            sb.append("短信/转发轨迹: （暂无——自上次准备文件后还没有短信到达 Hook）\n");
        } else {
            sb.append("短信/转发轨迹（最近 ").append(Math.min(12, events.size())).append(" 条）:\n");
            int start = Math.max(0, events.size() - 12);
            for (int i = start; i < events.size(); i++) {
                sb.append("  ").append(events.get(i)).append("\n");
            }
        }
        if (notiEvents.isEmpty()) {
            sb.append("通知通道轨迹: （暂无取件相关通知候选）\n");
        } else {
            sb.append("通知通道轨迹（最近 ").append(Math.min(8, notiEvents.size())).append(" 条）:\n");
            int nstart = Math.max(0, notiEvents.size() - 8);
            for (int ni = nstart; ni < notiEvents.size(); ni++) {
                sb.append("  ").append(notiEvents.get(ni)).append("\n");
            }
        }
        return sb.toString().trim();
    }

    private static byte[] unhex(String s) {
        if (s == null) return new byte[0];
        int n = s.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            int hi = Character.digit(s.charAt(i * 2), 16);
            int lo = Character.digit(s.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return new byte[0];
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static String fromHex(String s) {
        try {
            return new String(unhex(s), "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    private static long parseLong(String s, long def) {
        try {
            return Long.parseLong(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        s = s.replaceAll("\\s+", " ").trim();
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
