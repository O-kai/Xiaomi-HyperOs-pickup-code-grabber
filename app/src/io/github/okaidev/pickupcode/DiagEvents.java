package io.github.okaidev.pickupcode;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 诊断事件环形记录（跨进程链路最终落在模块 App 进程里）。
 *
 * <p>为什么不能只看 logcat：系统日志滚动很快，用户收到短信后再导出诊断，
 * 往往只剩 App 打开后的那几秒日志，短信 Hook、解析、去重、写入的记录全被冲掉。
 * 这里把每次进入 {@code TodoProvider} 的事件结果落成一个小文件（最多 80 条），
 * 重启 App、重启手机、日志滚动都不会丢，导出诊断时直接读出来。
 *
 * <p>隐私：不保存完整短信正文；只在「未识别/黑名单/非取件」时保留截断到 160 字的
 * 正文片段，且导出报告时还会统一过一遍脱敏。成功处理的事件只记长度、解析结果和写库结果。
 */
final class DiagEvents {

    private static final String TAG = "PICKUPDEBUG";
    private static final String FILE = "diag_events.jsonl";
    private static final int KEEP_LINES = 160;
    /** 追加写超过该大小才压缩（2026-12-31 P3：此前每条事件都整文件读改写）。 */
    private static final long MAX_FILE_BYTES = 96L * 1024L;
    private static final int PREVIEW_CHARS = 160;
    private static final Object LOCK = new Object();

    private DiagEvents() {
    }

    /** 一条事件记录；TodoProvider 按处理进度填字段，最后统一 record。 */
    static final class Event {
        long eventTime;
        String kind = "短信";
        String stage = "";
        String sender = "";
        int len;
        boolean feature;
        boolean blacklisted;
        int parsed;
        int localNew;
        int localTouched;
        int replays;
        String localError = "";
        String outcome = "";
        int codeCount;
        int written;
        int dedup;
        int failed;
        String writeDiag = "";
        boolean notified;
        String preview = "";
    }

    /** 只保留首段可读文本，压掉换行/连续空白，避免撑爆事件文件。 */
    static String snippet(String body, int max) {
        if (body == null) return "";
        String s = body.replaceAll("\\s+", " ").trim();
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    static void record(Context ctx, Event e) {
        if (ctx == null || e == null) return;
        try {
            JSONObject o = new JSONObject();
            long at = System.currentTimeMillis();
            o.put("at", at);
            o.put("t", e.eventTime > 0 && e.eventTime <= at ? e.eventTime : at);
            o.put("kind", e.kind == null ? "" : e.kind);
            o.put("stage", e.stage == null ? "" : e.stage);
            o.put("sender", Privacy.sender(e.sender));
            o.put("len", e.len);
            o.put("feature", e.feature ? 1 : 0);
            o.put("black", e.blacklisted ? 1 : 0);
            o.put("parsed", e.parsed);
            o.put("localNew", e.localNew);
            o.put("localTouched", e.localTouched);
            o.put("replays", e.replays);
            if (e.localError != null && !e.localError.isEmpty()) {
                o.put("localErr", Privacy.redact(snippet(e.localError, 160)));
            }
            if (e.outcome != null && !e.outcome.isEmpty()) o.put("outcome", e.outcome);
            o.put("codeCount", e.codeCount);
            o.put("written", e.written);
            o.put("dedup", e.dedup);
            o.put("failed", e.failed);
            if (e.writeDiag != null && !e.writeDiag.isEmpty()) {
                o.put("writeDiag", Privacy.redact(snippet(e.writeDiag, 260)));
            }
            o.put("notified", e.notified ? 1 : 0);
            boolean keepPreview = Privacy.keepRaw(ctx);
            o.put("previewKept", keepPreview ? 1 : 0);
            if (keepPreview && e.preview != null && !e.preview.isEmpty()) {
                o.put("preview", snippet(e.preview, PREVIEW_CHARS));
            }
            append(ctx, o);
        } catch (Throwable t) {
            Log.w(TAG, "DiagEvents record failed: " + t);
        }
    }

    /** 关闭「保留来源原文」时立即抹掉已保存的事件正文预览，保留结构化诊断字段。 */
    static void clearPreviews(Context ctx) {
        if (ctx == null) return;
        synchronized (LOCK) {
            List<String> lines = readLines(ctx);
            List<String> out = new ArrayList<>(lines.size());
            for (String line : lines) {
                try {
                    JSONObject o = new JSONObject(line);
                    o.remove("preview");
                    o.put("previewKept", 0);
                    out.add(o.toString());
                } catch (Throwable ignored) {
                    // 坏行直接丢弃，避免继续留在诊断文件里
                }
            }
            File f = new File(ctx.getFilesDir(), FILE);
            try {
                writeLines(f, out);
            } catch (Throwable t) {
                Log.w(TAG, "DiagEvents clearPreviews failed: " + t);
            }
        }
    }

    private static void append(Context ctx, JSONObject o) {
        synchronized (LOCK) {
            File f = new File(ctx.getFilesDir(), FILE);
            try {
                // 2026-12-31 P3：正常只追加一行；文件超过阈值再读回压缩到最近 KEEP_LINES 行。
                // 原来每条事件都 readLines + 重写整份文件，通知洪峰时会放大 IO。
                FileOutputStream fo = new FileOutputStream(f, true);
                try {
                    fo.write((o.toString() + "\n").getBytes("UTF-8"));
                    fo.flush();
                } finally {
                    fo.close();
                }
                if (f.length() > MAX_FILE_BYTES) {
                    List<String> lines = readLines(ctx);
                    if (lines.size() > KEEP_LINES) {
                        lines = new ArrayList<>(lines.subList(lines.size() - KEEP_LINES, lines.size()));
                    }
                    File tmp = new File(ctx.getFilesDir(), FILE + ".tmp");
                    writeLines(tmp, lines);
                    if (!tmp.renameTo(f)) {
                        writeLines(f, lines);
                        //noinspection ResultOfMethodCallIgnored
                        tmp.delete();
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "DiagEvents append failed: " + t);
            }
        }
    }

    private static void writeLines(File file, List<String> lines) throws Exception {
        FileOutputStream fo = new FileOutputStream(file, false);
        try {
            StringBuilder sb = new StringBuilder();
            for (String line : lines) sb.append(line).append('\n');
            fo.write(sb.toString().getBytes("UTF-8"));
            fo.flush();
        } finally {
            fo.close();
        }
    }

    private static List<String> readLines(Context ctx) {
        List<String> out = new ArrayList<>();
        File f = new File(ctx.getFilesDir(), FILE);
        if (!f.exists()) return out;
        try {
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(new FileInputStream(f), "UTF-8"));
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    if (!line.trim().isEmpty()) out.add(line);
                }
            } finally {
                br.close();
            }
        } catch (Throwable t) {
            Log.w(TAG, "DiagEvents read failed: " + t);
        }
        return out;
    }

    private static List<JSONObject> load(Context ctx) {
        List<JSONObject> out = new ArrayList<>();
        synchronized (LOCK) {
            for (String line : readLines(ctx)) {
                try {
                    out.add(new JSONObject(line));
                } catch (Throwable ignored) { }
            }
        }
        return out;
    }

    /** 诊断对账用：取某时间点之后的持久化事件（按原有顺序返回）。 */
    static List<JSONObject> recent(Context ctx, long sinceMs) {
        List<JSONObject> out = new ArrayList<>();
        for (JSONObject o : load(ctx)) {
            if (o.optLong("t", 0) >= sinceMs) out.add(o);
        }
        return out;
    }

    /** 供系统短信库对账复用同一套阶段中文名。 */
    static String stageLabelOf(String stage) {
        return stageLabel(stage);
    }

    /** 诊断报告用：最近事件（取最近 max 条，按时间正序展示）。默认不输出正文预览（隐私）。 */
    static String formatRecent(Context ctx, int max) {
        return formatRecent(ctx, max, false);
    }

    static String formatRecent(Context ctx, int max, boolean includePreview) {
        List<JSONObject> all = load(ctx);
        if (all.isEmpty()) return "（暂无持久化事件记录）";
        int start = Math.max(0, all.size() - Math.max(1, max));
        SimpleDateFormat sdf = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA);
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < all.size(); i++) {
            JSONObject o = all.get(i);
            long t = o.optLong("t");
            String kind = opt(o, "kind", "短信");
            String stage = opt(o, "stage", "");
            String sender = opt(o, "sender", "");
            sb.append("[").append(sdf.format(new Date(t))).append("] ")
                    .append(kind).append(" · ").append(stageLabel(stage))
                    .append(" · 特征词=").append(o.optInt("feature") == 1 ? "是" : "否")
                    .append(" 黑名单=").append(o.optInt("black") == 1 ? "是" : "否")
                    .append(" 解析=").append(o.optInt("parsed"))
                    .append(" 本地新增=").append(o.optInt("localNew"))
                    .append(" 待办=").append(opt(o, "outcome", "-"))
                    .append(" 写入=").append(o.optInt("written"))
                    .append(" 去重=").append(o.optInt("dedup"))
                    .append(" 失败=").append(o.optInt("failed"))
                    .append(" 通知=").append(o.optInt("notified") == 1 ? "是" : "否")
                    .append(" len=").append(o.optInt("len"));
            if (!sender.isEmpty()) sb.append(" sender=").append(sender);
            sb.append('\n');
            String localErr = opt(o, "localErr", "");
            if (!localErr.isEmpty()) sb.append("    本地库异常: ").append(localErr).append('\n');
            String diag = opt(o, "writeDiag", "");
            if (!diag.isEmpty()) sb.append("    写库诊断: ").append(diag).append('\n');
            String preview = includePreview ? opt(o, "preview", "") : "";
            if (!preview.isEmpty()) sb.append("    正文预览: ").append(preview).append('\n');
        }
        return sb.toString().trim();
    }

    /** 最近一次进入写入流程的结果（供「最近一次写库结果」段落使用）。 */
    static String lastWriteSummary(Context ctx) {
        List<JSONObject> all = load(ctx);
        for (int i = all.size() - 1; i >= 0; i--) {
            JSONObject o = all.get(i);
            String outcome = opt(o, "outcome", "");
            if (outcome.isEmpty()) continue;
            if ("not_pickup".equals(outcome) || "blacklisted".equals(outcome)
                    || "no_code".equals(outcome) || "empty_body".equals(outcome)
                    || "body_too_long".equals(outcome)) {
                continue;
            }
            SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);
            StringBuilder sb = new StringBuilder();
            sb.append(sdf.format(new Date(o.optLong("t"))))
                    .append(" | status=").append(outcome)
                    .append(" 解析=").append(o.optInt("parsed"))
                    .append(" 写入=").append(o.optInt("written"))
                    .append(" 去重=").append(o.optInt("dedup"))
                    .append(" 失败=").append(o.optInt("failed"));
            String diag = opt(o, "writeDiag", "");
            if (!diag.isEmpty()) sb.append("\n写库诊断: ").append(diag);
            return sb.toString();
        }
        return "";
    }

    private static String opt(JSONObject o, String key, String def) {
        String v = o.optString(key, def);
        return v == null ? def : v;
    }

    private static String stageLabel(String stage) {
        if ("written".equals(stage) || "ok".equals(stage)) return "已处理";
        if ("local_only".equals(stage)) return "仅记内部记录";
        if ("partial".equals(stage)) return "部分写入";
        if ("failed".equals(stage) || "write_failed".equals(stage)) return "写入失败";
        if ("dedup".equals(stage)) return "全部命中去重";
        if ("completed_replay".equals(stage)) return "已完成记录重放";
        if ("no_code".equals(stage)) return "未提取到取件码";
        if ("not_pickup".equals(stage)) return "非取件短信";
        if ("blacklisted".equals(stage)) return "命中黑名单";
        if ("empty_body".equals(stage)) return "空正文";
        if ("body_too_long".equals(stage)) return "正文过长";
        if ("miss_sample".equals(stage)) return "通知漏抓样本";
        if ("app_parcel".equals(stage)) return "App 内包裹";
        return stage == null || stage.isEmpty() ? "未知" : stage;
    }
}
