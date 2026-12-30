package io.github.okaidev.pickupcode;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 诊断报告生成与导出（P2-5 拆分：从 Diagnostics 独立出来）。
 * 体检、链路预演等探针仍在 Diagnostics；对外入口在 Diagnostics 保留转调。
 */
final class DiagReport {

    private static final String TAG = "PICKUPDEBUG";

    private DiagReport() { }


    /** 一步生成完整诊断报告（脱敏后纯文本） */
    public static String collectReport(Context ctx) {
        return collectReport(ctx, null, false);
    }

    /**
     * @param health 已算好的体检结果；传 null 则现场再跑一遍。
     *        JSON 报告会先把体检结果算一次再传进来，避免两次 su 体检把等待时间翻倍。
     */
    public static String collectReport(Context ctx, List<Diagnostics.Check> health) {
        return collectReport(ctx, health, false);
    }

    /**
     * @param includeRaw 是否在导出文本中保留短信正文预览（事件/对账/错题本）。
     *        导出默认 false：姓名/地址无法靠现有脱敏规则可靠覆盖；结构化字段与脱敏摘要仍保留。
     */
    static String collectReport(Context ctx, List<Diagnostics.Check> health, boolean includeRaw) {
        // v4.0.1：版本号统一走 AppVersion，报告里不再混排两套数字
        String ver = AppVersion.dotted(ctx);
        int verCode = AppVersion.code(ctx);
        StringBuilder sb = new StringBuilder();
        sb.append("===== 取件码助手 诊断报告 V").append(ver).append(" =====\n");
        sb.append("生成时间: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date())).append("\n\n");

        sb.append("---- 基本信息 ----\n");
        sb.append("设备: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
          .append("（").append(Build.DEVICE).append("）\n");
        sb.append("系统: Android ").append(Build.VERSION.RELEASE)
          .append(" (SDK ").append(Build.VERSION.SDK_INT).append(") / build ").append(Build.DISPLAY).append("\n");
        // v4.3.1：系统标识收口到 Diagnostics.osLabel()，版本信息弹窗用的是同一个方法——
        // 以前报告里分四行判断、弹窗里写死「小米 HyperOS」，魅族/OPPO 机器上直接显示错。
        sb.append("系统标识: ").append(Diagnostics.osLabel()).append("\n");
        // v4.1.0：荣耀（MagicOS）——待办库与系统名是两件事，单独一行
        if (Honor.isHonor()) {
            sb.append("荣耀待办库: ").append(Honor.dbHint()).append("\n");
        }
        sb.append("写入后端: ").append(NotesBackend.detect(ctx)).append("（")
          .append(NotesBackend.targetAppName(ctx)).append("）\n");
        sb.append("Magisk: ").append(Diagnostics.prop("magisk.version") ).append("\n");
        sb.append("模块版本: V").append(ver)
          .append("（构建号 ").append(verCode).append("）")
          .append(" · ").append(AppVersion.buildLabel(ctx)).append("\n");
        // 同版本号可能对应多次构建，构建时间才是「手机上这份是哪一次打的」的唯一线索
        sb.append("构建时间: ").append(AppVersion.builtAt(ctx)).append("\n");
        // v4.5.0：通知通道总开关与手动追加的包名——「钩子自检通过但通知抓不到」多半就是开关关着
        boolean notiOn = ctx.getSharedPreferences("dedup", Context.MODE_PRIVATE)
                .getBoolean("noti_hook", true);
        sb.append("通知取件提取: ").append(notiOn ? "已开启" : "已关闭（通知不会被提取）").append("\n");
        // 直接读偏好，不引 ProcessSync——离线规则回归只编译 Diagnostics 的依赖子集
        String extraPkgs = "";
        try {
            extraPkgs = ctx.getSharedPreferences("dedup", Context.MODE_PRIVATE)
                    .getString("noti_extra_pkgs", "");
        } catch (Throwable ignored) { }
        String extraLine = extraPkgs == null ? "" : extraPkgs.trim().replaceAll("[,\\uFF0C\\s]+", ", ");
        sb.append("手动追加的通知包名: ").append(extraLine.isEmpty() ? "（无）" : extraLine).append("\n");
        // P1-2：短信事件异步队列积压（只数文件，不引 SmsIngestQueue，避免拖入 Room 依赖链）。
        try {
            java.io.File qdir = new java.io.File(ctx.getFilesDir(), "sms_queue");
            java.io.File[] qf = qdir.listFiles((d, name) -> name.endsWith(".json"));
            sb.append("待处理短信事件: ").append(qf == null ? 0 : qf.length).append(" 条\n");
        } catch (Throwable ignored) { }
        sb.append("\n");

        // v4.3.2：链路预演——让一份报告就能回答「识别引擎正不正常、后端选对没、库能不能写」，
        // 不用再让用户手动跑一次「一键链路测试」（那一步会真写一条记录）。
        sb.append("---- 链路预演（只读，不写任何库）----\n");
        try {
            sb.append(Diagnostics.pipelinePreview(ctx));
        } catch (Throwable t) {
            sb.append("预演异常：").append(t).append("\n");
        }
        sb.append("\n");

        sb.append("---- LSPosed 框架服务与作用域----\n");
        try {
            Repair.LsposedStatus lst = Repair.lsposedStatus(ctx);
            sb.append("框架服务: ").append(lst.moduleEnabled ? "已连接" : "未连接").append("\n");
            sb.append("作用域查询: ").append(lst.scopeReadable ? "成功" : "暂不可用").append("\n");
            sb.append("当前作用域: ").append(lst.scopeList == null || lst.scopeList.isEmpty() ? "(空)" : lst.scopeList).append("\n");
            if (lst.detail != null && !lst.detail.isEmpty()) sb.append("判定说明: ").append(lst.detail).append("\n");
            sb.append("原始输出（每行一条）：\n");
            String raw = lst.rawOut == null ? "" : lst.rawOut.trim();
            sb.append(raw.isEmpty() ? "(空——说明查询没拿到任何输出)\n" : raw + "\n");
        } catch (Throwable t) {
            sb.append("查询失败: ").append(t.getMessage()).append("\n");
        }
        sb.append("\n");

        sb.append("---- 部署体检 ----\n");
        try {
            for (Diagnostics.Check c : (health != null ? health : Diagnostics.healthCheck(ctx))) {
                sb.append(c.ok ? "[✓] " : "[✗] ").append(c.title).append(": ").append(c.detail).append("\n");
            }
        } catch (Throwable t) {
            sb.append("体检异常: ").append(t).append("\n");
        }
        sb.append("\n");

        sb.append("---- 待办库候选扫描（只读，用于适配新 ROM）----\n");
        sb.append(Diagnostics.scanTodoCandidates()).append("\n");

        // v4.3.2：标记法深度探测。只有用户按指引在待办里写了 PCDIAG7788 才会有命中，
        // 平时是几行空结果，不影响普通用户的报告。
        sb.append("---- 待办深度探测（标记法，只读）----\n");
        try {
            sb.append(Diagnostics.deepTodoProbe());
        } catch (Throwable t) {
            sb.append("探测异常：").append(t).append("\n");
        }
        sb.append("\n");

        // 系统短信库对账（独立地面真相）：回答「系统确实收到了，但模块完全没识别」。
        SmsAudit.Result auditRes = null;
        Throwable auditErr = null;
        try {
            auditRes = SmsAudit.run(ctx, includeRaw);
        } catch (Throwable t) {
            auditErr = t;
            Log.w(TAG, "SmsAudit failed: " + t);
        }
        sb.append("---- 系统短信库对账（").append(SmsAudit.RANGE_LABEL).append("，只读）----\n");
        if (auditRes == null) {
            sb.append("（对账执行异常：").append(auditErr == null ? "未知" : auditErr).append("）\n");
        } else {
            sb.append(auditRes.audit).append("\n");
        }
        sb.append("\n");

        sb.append("---- 最近处理事件（持久化，重启/日志滚动不丢）----\n");
        try {
            sb.append(DiagEvents.formatRecent(ctx, 12, includeRaw)).append("\n\n");
        } catch (Throwable t) {
            sb.append("读取持久化事件失败: ").append(t).append("\n\n");
        }

        sb.append("---- Hook 侧轨迹与心跳（文件，只读）----\n");
        try {
            sb.append(auditRes == null ? "（轨迹读取未执行）" : auditRes.trace).append("\n\n");
        } catch (Throwable t) {
            sb.append("读取 Hook 轨迹失败: ").append(t).append("\n\n");
        }

        sb.append("---- 短信链路校准（自发短信）----\n");
        sb.append("想验证「系统收到 → Hook → 模块」整段是否通，可以做一次可控复现：\n");
        sb.append("1. 本报告生成时已尝试准备好 Hook 轨迹文件；请用另一台手机给本机发一条【普通短信】"
                + "（不要用 RCS/5G 消息），正文里带一个按当前规则格式编写的取件码"
                + "（报告导出时会自动脱敏，不必担心明文）。\n");
        sb.append("2. 收到后 1 分钟内再导出一次报告，对照上面的「系统短信库对账」"
                + "（范围：" + SmsAudit.RANGE_LABEL + "）：\n");
        sb.append("   · 库里有这条 + 模块事件有 → 链路正常；\n");
        sb.append("   · 库里有这条 + 模块事件无 → 再看「Hook 侧轨迹」：有「短信到达 Hook」说明转发失败，"
                + "完全没有则说明 Hook 未注入/未触发；\n");
        sb.append("   · 库里也没有 → 大概率不是普通短信（RCS/5G、通知或 App 内推送），换个通道查。\n\n");

        sb.append("---- 最近一次写库结果 ----\n");
        String lastWrite = "";
        try {
            lastWrite = DiagEvents.lastWriteSummary(ctx);
        } catch (Throwable ignored) { }
        if (lastWrite == null || lastWrite.trim().isEmpty()) {
            sb.append("暂无持久化写库记录（最近没有短信/通知事件进入写入流程，"
                    + "或事件早于当前记录窗口）。\n");
        } else {
            sb.append(lastWrite).append("\n");
        }
        sb.append("当前进程内存态: ").append(TodoWriter.getLastWriteDiag())
                .append("（仅当前 App 进程，不代表其他进程）\n\n");

        sb.append("---- 疑似漏抓样本（错题本，已脱敏）----\n");
        try {
            appendMissedSamples(ctx, sb, includeRaw);
        } catch (Throwable t) {
            sb.append("读取漏抓样本失败: ").append(t).append("\n");
        }
        sb.append("\n");

        sb.append("---- PICKUPDEBUG 日志（root 提取，近 400 行，已脱敏）----\n");
        sb.append("（若下方为空或提示不可用：root 下的 logcat 被 PATH/SELinux 限制，"
                + "可在电脑上执行 adb logcat -d -b all | grep -E \'PICKUPDEBUG|LSPosed\' 导出后附上）\n");
        // v3.2.0：改走 suExecPublic 多路径 + 2>&1/哨兵。
        // 原来只调 "su" 时，HyperOS 上这段整块日志会被换成 "sh: su: not found"，
        // 用户看到的是「无 PICKUPDEBUG 日志——说明 Hook 从未触发」——一个彻头彻尾的假结论，
        // 反而把排查方向带偏（真因是 su 路径，日志其实根本没抓到）。
        // v4.0.3：root 下的 logcat 可能因 PATH / SELinux 取不到（真机实测两种写法都报
        // "inaccessible or not found"），这里把常见写法和 /proc 兜底都试一遍；
        // 全都拿不到时给出一句【真实原因】，而不是让用户看到「无日志 → Hook 从未触发」的假结论。
        // r5：固定 /system/bin/logcat，并按 message 匹配（XposedBridge.log 的 tag 是
        // LSPosed-Bridge，用 -s PICKUPDEBUG 按 tag 过滤永远抓不到）。
        String[] lg = null;
        // 只按本模块相关关键字过滤，【不做】全量 tail 兜底：
        // 诊断报告是要发给别人看的，全量日志里会夹着别的 App 的聊天内容、网址、账号，
        // 而脱敏只认手机号 / 身份证 / 取件码，兜不住这些。
        String[] tries = {
                // v4.3.2：先截断再过滤。`-b all` 全量 dump 在 Android 17 上会超过 25 秒
                // （vivo 那份报告里就是超时，整段日志为空）；kernel/crash 缓冲对我们没用，
                // 只取 main + system，并用 -t 限制条数，耗时可控。
                Diagnostics.LOGCAT_BIN + " -d -b main,system -t 4000 2>&1"
                        // v4.3.2：关键词只保留真正属于本模块的两个。
                        // 曾经加过一个裸的 `pickupcode`（想抓模块进程的日志），
                        // 结果它把 SurfaceFlinger / MIUIInput / SchedBoost 里带包名的
                        // 系统行全抓了进来——真机实测 400 行全是噪音，模块日志一条不剩。
                        //
                        // tag 因实现而异：AOSP/Magisk 版 LSPosed 是 `LSPosed-Bridge`，
                        // 小米 HyperOS 上的实机是 `LSPosedFramework`（真机实测）。
                        // 两种都要覆盖，否则换台机器就漏。正文里的 PICKUPDEBUG 是稳定的。
                        + " | grep -E 'PICKUPDEBUG|LSPosed-Bridge|LSPosedFramework'"
                        + " | grep -v adbd | tail -n 400",
        };
        for (String t : tries) {
            String[] r = Diagnostics.suExecPublic(t + "; echo " + Diagnostics.PROBE_MARK, 25);
            lg = r;
            if (Diagnostics.hasMark(r) && !Diagnostics.stdoutOf(r).isEmpty()) break;
        }
        if (lg == null || !Diagnostics.hasMark(lg) || Diagnostics.stdoutOf(lg).isEmpty()) {
            // 命令本身不可用时，把真实原因摆出来，别再伪装成「没有日志」
            String[] probe = Diagnostics.suExecPublic(
                    "ls -l " + Diagnostics.LOGCAT_BIN + " /system/xbin/logcat 2>&1; echo " + Diagnostics.PROBE_MARK, 15);
            if (Diagnostics.hasMark(probe) && !Diagnostics.stdoutOf(probe).isEmpty()) {
                sb.append("(logcat 探测：").append(Diagnostics.stdoutOf(probe).replace("\n", " | ")).append(")\n");
            }
        }
        boolean logOk = Diagnostics.hasMark(lg);
        String logcat = logOk ? Diagnostics.stdoutOf(lg) : "";
        if (!logOk) {
            sb.append("(提取失败：root 命令没跑起来 —— ").append(Diagnostics.tail(Diagnostics.suErr(lg), 160)).append(")\n\n");
        } else if (logcat.isEmpty()) {
            // 按关键字过滤后为空有两种可能：日志已滚动，或钩子确实没装。
            // 这里只陈述事实，不替用户下「Hook 从未触发」的结论——那是以前最容易带偏人的一句。
            sb.append("(近 400 行里没有本模块相关日志：可能日志已滚动，或钩子没装上。"
                    + "重启手机后立刻再导出一次，能区分这两种情况)\n\n");
        } else {
            sb.append(logcat).append("\n\n");
        }

        sb.append("---- 被注入的进程（从日志统计）----\n");
        TreeSet<String> injected = new TreeSet<>();
        Matcher m = Pattern.compile("(?:onPackageReady|onSystemServerStarting): pkg=([\\w.]+)").matcher(logcat);
        while (m.find()) injected.add(m.group(1));
        if (injected.isEmpty()) {
            sb.append("(未统计到——日志为空)");
        } else {
            for (String p : injected) sb.append("  ").append(p).append("\n");
            sb.append("以上是目标进程的加载日志，不代表真实包裹已成功入库；模块激活状态由框架服务确认。\n");
        }
        sb.append("\n");

        // v4.3.2（采纳社区魅族 PR 的思路）：短信链路专项日志。
        //
        // 全量 logcat 很容易被无关日志顶掉——无障碍服务每秒几十条内容变化事件、
        // 各种系统噪音，400 行的取景窗口根本轮不到短信 hook。这一段单独 grep
        // 短信链路关键词，能一眼看出「短信实时抓取到底通不通」。
        // 纯诊断，不影响任何写入行为。
        sb.append("---- 短信 hook 专项日志（grep S8/SmsProvider/handleLoadPackage）----\n");
        String smsLog = Diagnostics.smsHookLog();
        sb.append(smsLog.isEmpty()
                ? "(未抓到短信 hook 日志——短信存储进程可能未被注入，或本机还没收过短信)\n"
                : smsLog).append("\n\n");

        sb.append("---- LSPosed modules.log 尾部（已脱敏）----\n");
        String ml = Diagnostics.readModulesLog();
        sb.append(ml.isEmpty() ? "(读取失败——可手动从 LSPosed 管理器导出模块日志)" : ml).append("\n\n");

        sb.append("===== 报告结束（内容已脱敏：手机号 / 身份证 / 取件码；正文预览默认不导出）=====\n");
        return DiagSanitizer.sanitize(sb.toString());
    }

    /** 诊断报告：把错题本里的疑似漏抓样本摘要带出来（最多最近 3 条）。 */
    static void appendMissedSamples(Context ctx, StringBuilder sb) {
        appendMissedSamples(ctx, sb, false);
    }

    static void appendMissedSamples(Context ctx, StringBuilder sb, boolean includeRaw) {
        java.util.List<MissedSmsStore.Sample> list = MissedSmsStore.getAll(ctx);
        sb.append("共 ").append(list.size()).append(" 条（错题本开关: ")
                .append(MissedSmsStore.isEnabled(ctx) ? "开" : "关").append("）\n");
        if (list.isEmpty()) return;
        SimpleDateFormat sdf = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA);
        int show = Math.min(3, list.size());
        for (int i = 0; i < show; i++) {
            MissedSmsStore.Sample s = list.get(i);
            sb.append("[").append(sdf.format(new Date(s.timestamp))).append("] ");
            if (s.sender != null && !s.sender.isEmpty()) {
                sb.append("发件人=").append(Privacy.sender(s.sender)).append(" | ");
            }
            if (includeRaw) {
                sb.append(DiagEvents.snippet(MissedSmsStore.sanitize(s.body), 220)).append("\n");
            } else {
                sb.append("正文预览已省略（长度=").append(s.body == null ? 0 : s.body.length())
                        .append("；隐私保护，可在 App 内查看原文）\n");
            }
        }
    }

    /** 保存到 Download/pickup_diag_*.txt 并拉起分享 */
    public static String exportAndShare(Context ctx, String report) {
        String name = "pickup_diag_" + new SimpleDateFormat("MMdd-HHmmss", Locale.CHINA).format(new Date()) + ".txt";
        String where;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = ctx.getContentResolver().insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                OutputStream os = ctx.getContentResolver().openOutputStream(uri);
                os.write(report.getBytes("UTF-8"));
                os.close();
                where = "Download/" + name;
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS), "");
                if (!dir.exists()) dir.mkdirs();
                File f = new File(dir, name);
                java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
                fos.write(report.getBytes("UTF-8"));
                fos.close();
                where = f.getAbsolutePath();
            }
        } catch (Throwable t) {
            where = "(保存失败: " + t.getMessage() + ")";
        }
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_SUBJECT, "取件码助手诊断报告");
            i.putExtra(Intent.EXTRA_TEXT, report);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(Intent.createChooser(i, "分享诊断报告").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable ignored) { }
        return where;
    }


    /**
     * 机器可读的诊断报告（JSON）。
     *
     * <p>与 Diagnostics.collectReport() 的纯文本报告并存：
     * 文本给人看，JSON 给 issue 自动化与二次排查用（可按字段检索、可被脚本消费）。
     *
     * <p>隐私：所有字符串都过一遍 DiagSanitizer.sanitize()；短信正文不落库、日志里也只剩长度与码，
     * 这里再做一层兜底。文本报告原文一并放进 "text" 字段，方便一次性贴到 issue。
     */
    public static String collectReportJson(Context ctx) {
        JSONObject root = new JSONObject();
        try {
            root.put("schema", 1);
            root.put("generatedAt",
                    new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.CHINA).format(new Date()));

            JSONObject app = new JSONObject();
            // v4.0.1：version 字段是给人看的主版本号（点分），
            // versionCode 保留给机器判定用；两者分开，不再混成一个字符串。
            app.put("version", AppVersion.dotted(ctx));
            app.put("versionLabel", AppVersion.label(ctx));
            app.put("versionCode", AppVersion.code(ctx));
            app.put("buildType", AppVersion.isDebug(ctx) ? "debug" : "release");
            app.put("builtAt", AppVersion.builtAt(ctx));
            try {
                app.put("rulesVersion", PickupExtractor.getActiveRulesVersion());
            } catch (Throwable ignored) { }
            root.put("app", app);

            JSONObject dev = new JSONObject();
            dev.put("manufacturer", Build.MANUFACTURER);
            dev.put("model", Build.MODEL);
            dev.put("device", Build.DEVICE);
            dev.put("androidRelease", Build.VERSION.RELEASE);
            dev.put("sdkInt", Build.VERSION.SDK_INT);
            dev.put("build", Build.DISPLAY);
            putIf(dev, "miOs", Diagnostics.prop("ro.mi.os.version.name"));
            putIf(dev, "miui", Diagnostics.prop("ro.miui.ui.version.name"));
            putIf(dev, "colorOs", Diagnostics.prop("ro.build.version.oplusRom"));
            putIf(dev, "flyme", Flyme.version());
            putIf(dev, "magicOs", Honor.isHonor() ? Honor.magicVersion() : "");
            putIf(dev, "magisk", Diagnostics.prop("magisk.version"));
            root.put("device", dev);

            JSONObject be = new JSONObject();
            try {
                be.put("backend", NotesBackend.detect(ctx));
                be.put("targetApp", NotesBackend.targetAppName(ctx));
            } catch (Throwable ignored) { }
            root.put("backend", be);

            // 体检只跑一次，文本报告复用同一份结果
            List<Diagnostics.Check> health = null;
            JSONArray arr = new JSONArray();
            try {
                health = Diagnostics.healthCheck(ctx);
                for (Diagnostics.Check c : health) {
                    JSONObject o = new JSONObject();
                    o.put("title", c.title);
                    o.put("ok", c.ok);
                    o.put("detail", DiagSanitizer.sanitize(c.detail));
                    arr.put(o);
                }
            } catch (Throwable t) {
                JSONObject o = new JSONObject();
                o.put("title", "体检");
                o.put("ok", false);
                o.put("detail", "体检异常：" + t.getMessage());
                arr.put(o);
            }
            root.put("health", arr);

            try {
                root.put("text", DiagSanitizer.sanitize(Diagnostics.collectReport(ctx, health)));
            } catch (Throwable t) {
                root.put("text", "文本报告生成失败：" + t.getMessage());
            }
            return root.toString(2);
        } catch (Throwable t) {
            try {
                JSONObject err = new JSONObject();
                err.put("error", String.valueOf(t.getMessage()));
                return err.toString(2);
            } catch (Throwable ignored) {
                return "{\"error\":\"unknown\"}";
            }
        }
    }

    static void putIf(JSONObject o, String k, String v) {
        if (v != null && !v.isEmpty()) {
            try { o.put(k, v); } catch (Throwable ignored) { }
        }
    }

}
