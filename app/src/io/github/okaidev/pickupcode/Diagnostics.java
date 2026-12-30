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

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 诊断与报告（v2.1.2 新增）：
 *  1) healthCheck：四项部署体检（LSPosed 注入 / root / sqlite3 / 笔记库），逐项给结论与修复指引
 *  2) collectReport：一步生成完整诊断报告（设备信息 + 体检 + 写库失败原因 + PICKUPDEBUG 日志
 *     [root 提取，含被 Hook 进程] + LSPosed modules.log + 注入进程清单）
 *  3) sanitize：报告自动脱敏（手机号 / 身份证 / 取件码 / 短信里的短信号）
 *  4) export：保存到 Download/pickup_diag_*.txt 并拉起系统分享
 *
 * 隐私约束（4.0 更新）：Stage 2 起 `SmsBridge`/`TodoWriter` 不再打印短信正文片段，
 *   只记录长度/码；诊断报告仍可能包含历史日志，靠 sanitize 做兜底脱敏。
 */
public class Diagnostics {

    private static final String TAG = "PICKUPDEBUG";
    static final String LIBS = RuntimePaths.LIBS;
    static final String SQLITE = RuntimePaths.SQLITE;
    /**
     * logcat 绝对路径（r5）。
     *
     * <p>Flyme 上 PATH 里挂着 32 位的 /system/xbin/logcat，Android 16 已不支持 32 位，
     * 裸写 {@code logcat} 会命中它并报 "inaccessible or not found"，日志一律为空——
     * 报告里就会呈现出「Hook 从未触发」的假结论。
     */
    static final String LOGCAT_BIN = "/system/bin/logcat";


    /** 单条体检结论 */
    public static class Check {
        public final String title;   // 项目名
        public final boolean ok;     // 是否通过
        public final String detail;  // 详情 / 修复指引
        public Check(String title, boolean ok, String detail) {
            this.title = title; this.ok = ok; this.detail = detail;
        }
    }

    // ==================== 体检 ====================

    /** Modern configuration IPC does not rely on file labels or su. */
    private static Check checkConfigLabels() {
        boolean ready = FrameworkClient.connected()
                && (HookConfig.published() || HookConfig.hasSnapshot());
        return new Check("配置快照", ready, ready
                ? "配置通过框架远程偏好同步，无需 root 或公开文件"
                : "等待框架确认配置同步；本地设置已保留");
    }

    /**
     * ColorOS 的 Provider 唤醒门禁（v4.0.3，仅 ColorOS 显示）。
     *
     * <p>{@link ColorOsProviderWake} 的生效前提是「系统里真的有
     * {@code ContentProviderHelperExtImpl} 这个类」。它在 system_server 里找不到
     * 就静默跳过——静默本身是对的（HyperOS 上本该没有），但对 ColorOS 用户来说，
     * 「静默跳过」和「生效了但没触发」从外面看完全一样，没法区分。
     *
     * <p>所以这里读取 JAR 中的 .class / DEX 类定义，做一次不需要 root 的静态检查：
     * 类在 → 只说明适配目标还在；未定位到 → 可能读不到、已预优化或类路径改变，
     * 不能据此断言 Hook 没有安装，更不能代表实际唤醒结果。
     */
    private static Check checkColorOsWake() {
        ColorOs.GateScan scan = ColorOs.scanGateJars();
        if (scan.jarPath != null) {
            return new Check("ColorOS 唤醒", true,
                    "已定位 Provider 门禁类（" + scan.jarPath + "）✓ 适配目标存在。"
                            + "这是静态检查，不代表 Hook 已安装或冻结后唤醒已通过；"
                            + "实际状态请结合本次开机的 WAKE 日志与冻结后唤醒测试确认");
        }
        return new Check("ColorOS 唤醒", false,
                (scan.complete ? "未在可扫描 JAR 的类定义中定位到 "
                        : "部分系统 JAR 无法读取或解析，暂未定位到 ")
                        + ColorOs.GATE_CLASS_SIMPLE + "。"
                        + "可能是系统预优化、DEX 格式或类路径差异；"
                        + "不能仅据此判定唤醒放行失效。请结合本次开机的 WAKE 日志复核，"
                        + "必要时导出诊断报告供开发者适配");
    }

    /** 从 ls -Z 的输出里取第一个标签，供提示用 */
    private static String guessLabel(String lsOut) {
        for (String line : lsOut.split("\n")) {
            int i = line.indexOf("u:object_r:");
            if (i >= 0) {
                int end = line.indexOf(' ', i);
                return end > i ? line.substring(i, end) : line.substring(i).trim();
            }
        }
        return "未知标签";
    }

    /** 六项体检（含 su 执行，调用方需放到线程里）；v2.2.0 加入作用域与通知检测 */
    public static List<Check> healthCheck(Context ctx) {
        List<Check> out = new ArrayList<>();
        out.add(checkLsposedInject(ctx));
        Check su = checkRoot();
        out.add(su);
        out.add(checkScope(ctx, su.ok));                    // v2.2.0：作用域精确比对
        out.add(checkNotification(ctx));                    // v2.2.0：通知权限
        out.add(checkConfigLabels());
        // 新增后端（Obsidian 文件 / nubia XML）按「用户勾选的待办目标」逐项体检。
        // 这一步只做后端选择，不执行 su：即使 root 不可用，也能说清「目标选了什么、
        // 配置在哪一步断掉」（例如 Obsidian 未填库路径、nubia 未侦察）。
        java.util.List<String> selected = new ArrayList<>();
        try {
            for (String t : NotesBackend.todoTargets(ctx)) {
                if (t != null && !t.trim().isEmpty()) selected.add(t.trim());
            }
        } catch (Throwable ignored) { }
        if (su.ok) {
            try { SmsAudit.prepareTraceFiles(); } catch (Throwable ignored) { }
            // v4.3.2：未适配的 ROM 上顺手清掉旧版本留下的空 tasks.db
            // （0 张表 + root 属主才删，有表的一律不碰）。只在这里做，不在启动时做——
            // 打开 App 不调 su 是硬规矩。
            // v4.3.2 追加：vivo 现在写 calendar.db 的 Todos，同样不再用 tasks.db，
            // 那个空库也是旧版本留下的，一并清理。
            String defBackend = NotesBackend.systemDefaultTodo();
            if (NotesBackend.BACKEND_NONE.equals(defBackend)
                    || NotesBackend.BACKEND_VIVO_TODO.equals(defBackend)) {
                try {
                    String cleaned = Repair.cleanupOrphanTodoDb();
                    if (!"NOFILE".equals(cleaned) && !"skip".equals(cleaned)) {
                        Log.i(TAG, "orphan todo db: " + cleaned);
                    }
                } catch (Throwable ignored) {
                }
            }
            out.add(checkNotiHook(ctx));
            out.add(checkSqlite3());
            out.add(checkNotesDb(ctx));
            // v4.0.3：只在 ColorOS / OPPO 系上加这一项。
            // 别的系统根本没有这个门禁类，给所有人显示只会多一条无关的红字。
            if (ColorOs.isColorOs()) {
                out.add(checkColorOsWake());
            }
        } else {
            out.add(new Check("sqlite3 部署", false, "需要先有 root 才能检测（见上一项）"));
            out.add(new Check("待办库访问", false, "需要先有 root 才能检测（见上一项）"));
            // 配置快照走框架远程偏好，不依赖 root：上面的 checkConfigLabels() 已给出真实结果，
            // 这里不能再塞一条「需要 root」的假失败（会与框架服务状态自相矛盾）。
        }
        // 新后端单独成项：Obsidian 不需要 sqlite3，绝不能因为上面的 sqlite3 失败就判它不可用；
        // nubia 的「已取件」是改 XML，不是 SQL，所以这里只探库是否可读，不复用 checkNotesDb。
        for (String b : selected) {
            if (NotesBackend.BACKEND_OBSIDIAN.equals(b)) {
                out.add(checkObsidianVault(ctx));
            } else if (NotesBackend.BACKEND_NUBIA.equals(b)) {
                out.add(checkNubiaDb(ctx));
                // v4.3.2：正文 XML 写在 App 私有 files 目录，和 db 是两条独立的 su 路径。
                // 之前「写正文 XML 失败」两次都没有原因，就是因为体检只探了 db、没探这个目录。
                out.add(checkNubiaXmlDir(ctx));
            }
        }
        return out;
    }

    /**
     * nubia 正文 XML 目录探测（只读 + 一个临时文件，跑完即删）。
     *
     * <p>为什么单独一项：写待办分两步——先写正文 XML 到 App 私有 files 目录，
     * 再往 notes.db 插行。体检原来只探 db，所以「写正文 XML 失败」连续两轮报告
     * 都只有一句路径、没有原因。这里用与体检同一条 suExecPublic 通道
     * （已证明在这台机器上可用），把目录属主、权限、touch 结果原样写进报告。
     */
    private static Check checkNubiaXmlDir(Context ctx) {
        String title = "nubia 正文目录写入";
        NubiaNotesBackend.loadProfile(ctx);
        NubiaNotesBackend.Discovery d = NubiaNotesBackend.knownProfile(ctx);
        if (d == null || d.dbPath == null) {
            return new Check(title, false, "profile 未就绪，无法定位正文目录");
        }
        String dir = NubiaNotesBackend.filesDirOf(d.dbPath);
        String tmp = dir + "/.pickup_probe";
        // 命令只写临时文件并立刻删除；不碰任何用户正文。
        String cmd = "ls -ld " + dir + " 2>&1; echo LS_EXIT=$?; "
                + "touch " + tmp + " 2>&1; echo TOUCH_EXIT=$?; "
                + "ls -l " + tmp + " 2>&1; "
                + "rm -f " + tmp + "; echo PROBE_DONE";
        String[] r = suExecPublic(cmd + "; echo " + PROBE_MARK, 15);
        String out = hasMark(r) ? stdoutOf(r).replace(PROBE_MARK, "").trim() : "";
        String fields = "cmd=" + cmd + " exit=" + (hasMark(r) ? "0" : "N/A")
                + " stdout=" + (out.isEmpty() ? "(空)" : out)
                + " stderr=" + (nz(r == null ? null : r[1]).trim().isEmpty()
                    ? nz(r == null ? null : r[2]).trim() : nz(r == null ? null : r[1]).trim());
        if (!hasMark(r)) {
            return new Check(title, false, fields + "\nsu 命令没跑起来");
        }
        boolean ok = out.contains("TOUCH_EXIT=0");
        return new Check(title, ok, fields + "\n"
                + (ok ? "正文目录可写 ✓" : "正文目录不可写 ✗ → 把上面 stdout 原文发开发者"));
    }

    /**
     * Obsidian 库体检（按选中目标逐项执行）。
    /**
     * Obsidian 库体检（按选中目标逐项执行）。
     *
     * <p>与 checkNotesDb 的关键区别：本项<b>不检查 sqlite3</b>——目标文件是库目录里的 .md，
     * sqlite3 不存在也照写。文件读写全部走 {@link ObsidianStore#probe}，不在这里另开一条
     * root 执行通道（与 nubia 正文 XML 共用同一套 su 实现）。</p>
     */
    private static Check checkObsidianVault(Context ctx) {
        String title = "Obsidian 库访问";
        if (!ObsidianBackend.isConfigured(ctx)) {
            return new Check(title, false,
                    ObsidianBackend.describe(ctx)
                            + "。先在设置页选库根目录 / 文件名，再点「重新体检」");
        }
        String path = ObsidianBackend.targetPath(ctx);
        if (path == null || path.isEmpty()) {
            return new Check(title, false, ObsidianBackend.describe(ctx));
        }
        ObsidianStore.Result probe;
        try {
            probe = ObsidianStore.probe(ObsidianBackend.vaultPath(ctx));
        } catch (Throwable t) {
            return new Check(title, false, "探测异常：" + tail(String.valueOf(t), 140));
        }
        String head = "目标文件：" + path + "。";
        if (probe == null || !probe.ok) {
            return new Check(title, false, head + (probe == null ? "探测无返回" : probe.detail));
        }
        String detail = probe.detail;
        boolean readable = detail.contains("目录存在 ✓");
        boolean writable = detail.contains("可写 ✓");
        return new Check(title, true,
                head + "可读=" + (readable ? "是" : "未知") + " / 可写="
                        + (writable ? "是" : "未知（root 直写通常仍可成功）")
                        + "。" + detail
                        + "。sqlite3 与本后端无关，不需要部署");
    }

    /**
     * nubia 记事本库体检（按选中目标逐项执行）。
     *
     * <p>沿用 checkNotesDb 的输出字段（cmd / exit / stdout / stderr），便于用户把整段
     * 复制给开发者；但只读探测，不写任何文件。若用户还没在设置页侦察并确认 profile，
     * 给出一句可操作的中文指引，而不是抛一个空路径让 sqlite3 报「no such table」。</p>
     */
    private static Check checkNubiaDb(Context ctx) {
        String title = "nubia 记事本库访问";
        // 体检也要先把 profile 装进本进程缓存，否则 *OfConfigured 永远是 null，
        // 会误报成「还没保存可用的配置」（用户明明已经配好了）。
        NubiaNotesBackend.loadProfile(ctx);
        String db = NubiaNotesBackend.primaryDbPath();
        String configured = NubiaNotesBackend.configuredDbPath();
        if (configured != null && !configured.trim().isEmpty()) db = configured;
        String sql = NubiaNotesBackend.countProbeSqlOfConfigured();
        if (sql == null || sql.trim().isEmpty()) {
            return new Check(title, false,
                    "cmd=(未生成：profile 不可用) exit=N/A stdout=(空) stderr=(空)\n"
                            + "还没保存可用的 nubia 记事本配置 → "
                            + "先在设置页侦察并确认 nubia 记事本配置，再重新体检。"
                            + "（不猜库路径，避免写错库）");
        }
        String cmd = LD() + SQLITE + " -readonly（快照副本） " + db + " '" + sql + "'";
        String[] r = sqliteSnap(db, sql, 15);
        String out = stdoutOf(r).replace(PROBE_MARK, "").trim();
        String err = nz(r == null ? null : r[1]).trim();
        String third = nz(r == null ? null : r[2]).trim();
        String exit = hasMark(r) ? (out.matches("\\d+") ? "0" : "1") : "N/A";
        String fields = "cmd=" + cmd + " exit=" + exit
                + " stdout=" + (out.isEmpty() ? "(空)" : out)
                + " stderr=" + (err.isEmpty() ? (third.isEmpty() ? "(空)" : third) : err);
        if (!hasMark(r)) {
            return new Check(title, false, fields + "\nroot 命令没跑起来：" + tail(suErr(r), 140));
        }
        if (out.matches("\\d+")) {
            return new Check(title, true, fields + "\nnotes 表可读，当前 " + out + " 条 ✓");
        }
        if (out.contains("unable to open") || err.contains("unable to open")) {
            return new Check(title, false,
                    fields + "\n打不开库（权限不足或路径不对）→ "
                            + "先在设置页侦察并确认 nubia 记事本配置");
        }
        if (out.contains("no such table") || err.contains("no such table")) {
            return new Check(title, false,
                    fields + "\n库里没有目标表 → 先在设置页侦察并确认 nubia 记事本配置");
        }
        return new Check(title, false, fields + "\n探测失败：" + tail(out + " " + err, 140));
    }

    /**
     * 轻量体检：<b>完全不调用 su</b>。
     *
     * <p>v4.0.1 新增。起因：Magisk 的 su 每次被调用都会弹一次
     * 「取件码助手已授予超级用户权限」——而原先 App 一启动就体检一次，
     * 于是用户每次打开 App 都要看一次那个框。用户反馈「这信息没有价值、没有意义，
     * 因为我本身都已经一切正常了」。
     *
     * <p>只有两项不需要 root：
     *  - LSPosed 注入：读进程内的 Xposed 标志；
     *  - 通知权限：查 NotificationManager。
     *
     * <p>需要 root 的四项（root 授权 / 作用域 / sqlite3 部署 / 待办库访问）
     * 留到用户主动点「重新体检」时再跑。
     */
    public static List<Check> lightHealthCheck(Context ctx) {
        List<Check> out = new ArrayList<>();
        out.add(checkLsposedInject(ctx));
        out.add(checkNotification(ctx));
        return out;
    }

    /** 供 Repair 调用的 su 执行器（多路径：HyperOS 的 su 常不在应用 PATH） */
    public static String[] suExecPublic(String cmd, int timeoutSec) {
        // v4.3.2：路径清单取 RootShell 的唯一事实源，不再自己抄一份。
        // 抄两份会漂移：曾经这里少 /system/xbin/su、KernelSU 与 APatch 的 su，
        // 导致「常驻通道能连、体检却报 root 跑不起来」的假故障。
        String[] suBins = RootShell.suBins();
        String[] last = null;
        for (String suBin : suBins) {
            String[] r = suExec(suBin, cmd, timeoutSec);
            if (r != null && r[0] != null && !r[0].trim().isEmpty()) return r;
            if (r != null) last = r;
        }
        return last;
    }

    // ---------- suExecPublic 的返回值约定（改这 4 处前务必读完这段）----------
    // 返回 {stdout, stderr, 第三个元素}，其中：
    //   · stdout 有内容 → 采用「第一个跑通的 su 路径」的那次结果（正常情况）；
    //   · stdout 全空   → 循环会【试完 5 个 su 路径】，返回的是【最后一次】尝试的结果，
    //     也就是「最后一个 su（/su/bin/su）根本不存在」的假错误，和真实故障没关系。
    // 命令天然没有 stdout 时（logcat 没日志 / tail 找不到文件 / sqlite 报错只写 stderr），
    // 后半句就会把真正的报错吃掉，只剩一句莫名其妙的 "sh: su: not found"。
    // 解决办法（本类所有改走 suExecPublic 的探针都这么写）：
    //   命令尾部统一加 "2>&1; echo __PICKUP_PROBE_END__"：
    //     · 2>&1   → 把命令自己的 stderr 也并进 stdout，信息不丢；
    //     · echo 哨 → 只要 su 真的跑起来了，stdout 就【必然】非空，
    //                 于是 suExecPublic 会在第一个可用路径上正确停下；
    //                 反过来「stdout 里没有哨兵」就等于「5 个 su 路径一个都没跑起来」。
    public static final String PROBE_MARK = "__PICKUP_PROBE_END__";

    /** v4.0.1：判断 su 是否真的跑起来了（其它探针也要用；false = 所有 su 路径都没起来） */
    public static boolean suRan(String[] r) { return hasMark(r); }

    /** v4.0.1：摘掉哨兵行后的干净 stdout */
    public static String suStdout(String[] r) { return stdoutOf(r); }

    /** 是否拿到了哨兵行：true = su 至少有一条路径真的跑起来了 */
    static boolean hasMark(String[] r) {
        return r != null && r[0] != null && r[0].contains(PROBE_MARK);
    }

    /** 摘掉哨兵行后的干净 stdout */
    static String stdoutOf(String[] r) {
        if (r == null || r[0] == null) return "";
        return r[0].replace(PROBE_MARK + "\n", "").replace(PROBE_MARK, "").trim();
    }

    /** su 没跑起来时的摘要（此时 suExecPublic 给的是最后一次尝试，典型就是 "sh: su: not found"） */
    /** su 的 stderr（Repair 的自检要用来给出失败原因） */
    public static String suErr(String[] r) {
        if (r == null) return "(无返回值)";
        String e = (nz(r[1]) + " " + nz(r[2])).trim();
        if (e.isEmpty()) e = "(无 stderr)";
        if (e.contains("not found") || e.contains("No such file")) {
            return e + "（本应用 PATH 里通常没有 su；Magisk 的 su 多在 /product/bin/su，"
                    + "请确认 Magisk 已安装并已对本应用授权）";
        }
        return e;
    }

    /** Service binding is live activation evidence; historical self-hook marker files are ignored. */
    private static Check checkLsposedInject(Context ctx) {
        return new Check("LSPosed 服务", FrameworkClient.connected(), FrameworkClient.description());
    }

    /** Scope comes from the framework service and is compared as package tokens. */
    private static Check checkScope(Context ctx, boolean rootOk) {
        Repair.LsposedStatus st = Repair.lsposedStatus(ctx);
        if (!st.scopeReadable) {
            // v4.0.1：这里只是「自动核对不了」，不等于配置一定不对——把这句话讲明白，
            // 否则用户会以为自己没勾作用域，反复折腾（真机上已出现过这种误报）
            return new Check("LSPosed 作用域", false,
                    "无法自动核对（" + st.detail + "）。\n"
                            + "这不代表配置有问题——请手动确认一次：LSPosed / Vector → 模块 → 取件码助手 →"
                            + " 作用域已勾选「系统框架」（旧版叫「Android 系统」）+ 电话 + 短信"
                            + " + 电话和短信存储（com.android.providers.telephony）。\n"
                            + "核对无误即可忽略本项。");
        }
        if (!st.moduleEnabled) {
            return new Check("LSPosed 作用域", false,
                    "模块在 LSPosed 中未启用 → LSPosed 管理器 → 模块 → 勾选「取件码助手」，然后重启手机");
        }
        if (st.missingScope == null) {
            String extra = "";
            return new Check("LSPosed 作用域", true,
                    "必需目标齐全 ✓ " + st.scopeList + extra);
        }
        // 按整项比对：com.android.providers.telephony 里也含 "android"，子串匹配会误报
        boolean missFramework = false;
        for (String p : st.missingScope.split("、")) {
            String t = p.trim();
            if ("android".equals(t) || "system".equals(t)) missFramework = true;
        }
        return new Check("LSPosed 作用域", false,
                "缺少必需作用域：" + st.missingScope
                        + " → LSPosed 管理器 → 模块 → 取件码助手 → 作用域补勾后【重启手机】；"
                        + (missFramework
                            // v4.1.0：LSPosed 2.x 把框架记作 system（置顶、带推荐标记），
                            // 旧版记作 android。原先这段写反了（让人别勾系统框架），已纠正。
                            ? "框架那一项是「系统框架（system）」，置顶、带推荐标记；"
                              + "旧版 LSPosed 显示为「Android 系统（android）」。API 102 必须勾选 system，android 仅代表系统应用进程；"
                            : "")
                        + "当前：" + (st.scopeList.isEmpty() ? "(空)" : st.scopeList));
    }

    /** 3.6) 通知权限（v2.2.0）：Android 13+ POST_NOTIFICATIONS */
    private static Check checkNotification(Context ctx) {
        if (android.os.Build.VERSION.SDK_INT < 33) {
            return new Check("通知权限", true, "Android 12 及以下默认允许");
        }
        boolean granted = ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
        if (granted) return new Check("通知权限", true, "已授权 ✓");
        return new Check("通知权限", false,
                "未授权 → 系统设置 → 应用 → 取件码助手 → 通知，允许（否则收不到取件码弹窗）");
    }

    /** 2) root：任一 su 路径可拿到 uid=0 */
    private static Check checkRoot() {
        // v4.0.3：优先走【常驻 root 通道】。
        //
        // 完整体检是用户主动点的（点首页状态卡），此刻正是建立 shell 的好时机：
        // 用户正看着屏幕，Magisk 的授权框能立刻被点掉。
        // 建成后，后续每一次写待办都复用它——
        // Magisk 就不会每写一条就弹一次「取件码助手已被授予超级用户权限」。
        try {
            RootShell.Result r = RootShell.execResult("id", 20_000);
            if (r != null && r.ok() && r.output != null && r.output.contains("uid=0")) {
                String who = r.output.contains("uid=0(root)") ? "root" : r.output.trim();
                return new Check("root 授权（常驻通道）", true, "uid=0 ✓ " + who
                        + " · 后续写入不再重复请求授权");
            }
        } catch (Throwable ignored) { }

        // 通道建不起来（没装 Magisk / 未授权）→ 回退到逐路径探测，
        // 给出与原来一样的可操作提示。
        String[] suBins = {"su", "/product/bin/su", "/system/bin/su", "/system/xbin/su",
                "/sbin/su", "/su/bin/su", "/debug_ramdisk/su",
                "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su"};
        for (String suBin : suBins) {
            String[] r = suExec(suBin, "id", 20);
            if (r != null && r[0] != null && r[0].contains("uid=0")) {
                String who = r[0].contains("uid=0(root)") ? "root" : r[0].trim();
                return new Check("root 授权（" + suBin + "）", true, "uid=0 ✓ " + who);
            }
        }
        return new Check("root 授权", false,
                "所有 su 路径不可用或被拒绝 → 确认 Magisk 已安装；"
                        + "若弹了授权框请选【允许】并勾选\"不再询问\"");
    }

    /** 3) sqlite3 二进制就位 */
    private static Check checkSqlite3() {
        // v3.2.0：原来硬编码 suExec("su", …) 只试一条路径。HyperOS 上 Magisk 的 su 在
        // /product/bin/su、不在应用 PATH，于是体检出现自相矛盾的两行：
        //   [✓] root 授权（/product/bin/su）: uid=0 ✓ root      ← checkRoot 走了多路径
        //   [✗] sqlite3 部署: 探测失败：sh: su: not found       ← 这里只试了 "su"
        // 用户完全不知道该干什么。改成 suExecPublic 多路径 + 哨兵（理由见文件上方约定）。
        String[] r = suExecPublic("ls -l " + SQLITE + " 2>&1; echo " + PROBE_MARK, 15);
        if (!hasMark(r)) {
            return new Check("sqlite3 部署", false, "root 命令没跑起来：" + tail(suErr(r), 140));
        }
        String all = stdoutOf(r);
        // 判据顺序有讲究：文件不存在时 ls 打的错误里也带着 "sqlite3" 这个路径，
        // 必须先判 "No such file"，否则会把「没部署」误报成「已部署 ✓」。
        if (all.contains("No such file") || all.contains("Not a directory")) {
            return new Check("sqlite3 部署", false,
                    SQLITE + " 不存在 → 点首页「一键部署 sqlite3」自动完成（无需 adb/Termux）");
        }
        if (all.contains("sqlite3")) {
            return new Check("sqlite3 部署", true, SQLITE + " 存在 ✓");
        }
        return new Check("sqlite3 部署", false, "探测失败：" + tail(all, 120));
    }

    static String nz(String s) { return s == null ? "" : s; }

    /**
     * 通知钩子自检（魅族适配轮新增）。
     *
     * <p>为什么需要这一项：作用域勾对了不等于注入成功。App 侧那项「LSPosed 注入」
     * 只能证明模块自己被加载进 App 进程，证明不了 system_server 里
     * NotificationManagerService 那条钩子真的挂上了。深度定制 ROM（Flyme / OriginOS 等）
     * 上恰恰是后者可能整条失败，而用户看到的症状只是「一条都抓不到」。
     *
     * <p>三段判据，按可靠性排序：自检回环（自己发一条通知等回执）→ LSPosed modules.log
     * → logcat 按正文过滤。都拿不到时不武断判失败，只说清「无法判定 + 下一步做什么」。
     */
    private static Check checkNotiHook(Context ctx) {
        // ① 自检回环（r4）：唯一不依赖 logcat 缓冲的证据。
        //
        // 旧判据是 logcat -d -b all -s PICKUPDEBUG —— 按 <b>tag</b> 过滤。
        // 而 NotiHook.install() 用的是 XposedBridge.log()，logcat 里的 tag 是
        // LSPosed-Bridge，PICKUPDEBUG 只出现在 message 正文里。按 tag 过滤永远拿不到
        // 安装凭证，于是钩子好不好都报 ✗（假阴性）；反过来，hookAllMethods 没匹配到
        // 方法时旧代码照样打印 installed，读日志又成了假阳性。
        //
        // 现在改成主动探针：App 用自身包名发一条带随机 token 的通知，
        // system_server 侧的钩子看到 PICKUP-SELFTEST 前缀就经 Provider 回执，
        // 回执落到 App 私有 files/noti_selftest.json。回环成功 = 钩子真挂上了。
        String token = "st" + Long.toHexString(System.currentTimeMillis());
        SelfTest st = runNotiSelfTest(ctx, token);

        // ② LSPosed modules.log：XposedBridge.log 的真正落点（新版/旧版路径都试）
        String mod = "";
        String[] mr = suExecPublic(
                "for f in /data/adb/lspd/log/modules.log "
                        + "/data/adb/modules/zygisk_lsposed/logs/modules.log "
                        + "/data/adb/lspd/log/modules_old.log; do "
                        + "[ -f \"$f\" ] && echo \"<<< $f\" && tail -n 400 \"$f\"; done; echo "
                        + PROBE_MARK, 20);
        if (hasMark(mr)) mod = stdoutOf(mr);

        // ③ logcat 全量（按 message 匹配，不再按 tag）。
        // 必须用绝对路径：Flyme 的 PATH 里 /system/xbin/logcat 是 32 位的，
        // Android 16 上直接 "inaccessible or not found"，裸写 logcat 会被它抢先命中。
        String[] r = suExecPublic(
                LOGCAT_BIN + " -d -b main,system -t 2000 2>&1"
                        + " | grep -E 'NotiHook|PICKUPDEBUG' | tail -n 60; echo "
                        + PROBE_MARK, 40);
        boolean logOk = hasMark(r);
        String out = logOk ? stdoutOf(r) : "";

        String all = mod + "\n" + out;
        if (all.contains("NotiHook install FAILED")) {
            return new Check("通知钩子", false,
                    "注入失败：" + lineAround(all, "NotiHook install FAILED"));
        }
        if (st.ok) {
            // 钩子通了不等于会抓：真正拦截还要过「通知取件提取」开关（默认开启，可手动关）。
            boolean notiOn = ctx.getSharedPreferences("dedup", Context.MODE_PRIVATE)
                    .getBoolean("noti_hook", true);
            String tail = notiOn ? "通知抓取通道可用"
                    : "但「通知取件提取」开关当前已关闭——通知不会被提取；去「通知提取」页打开（简洁模式需先切到进阶模式）";
            return new Check("通知钩子", true,
                    "系统框架注入成功 ✓ 自检回环通过（" + st.latencyMs + "ms），" + tail);
        }
        if (all.contains("NotiHook installed")) {
            return new Check("通知钩子", true,
                    "已加载 ✓ 日志里有安装凭证（开机时装的），但自检未回环。"
                            + "若通知抓取确实没反应，重启手机后立刻再体检一次");
        }
        if (!st.notifEnabled) {
            return new Check("通知钩子", false,
                    "自检通知发不出去：本应用的通知权限没开，无法用回环判定。"
                            + "先去系统设置放开通知，再重启手机后体检");
        }
        if (!logOk && mod.isEmpty()) {
            return new Check("通知钩子", false,
                    "无法判定：logcat 与 LSPosed 日志都读不到，自检也没回环。"
                            + "重启手机后再体检一次");
        }
        // 走不到「日志有凭证」那条，说明这一轮既没回环、也没有安装记录。
        // 刚更新过（包是开机之后装的）是最常见的真相，此时 system_server 里跑的还是旧代码，
        // 先把这个前提讲清楚，再给下一步；判不出来就只说通用做法，不硬下结论。
        String hint = rebootHint();
        return new Check("通知钩子", false, hint.isEmpty()
                ? "没找到注入凭证，自检通知也没回来。确认 LSPosed 作用域勾了「系统框架」，"
                        + "重启手机后立刻再体检一次"
                : hint + "重启手机后再体检一次");
    }

    /** 自检结果 */
    private static final class SelfTest {
        boolean ok;
        boolean notifEnabled;
        long latencyMs;
    }

    /**
     * 通知钩子自检：发一条自身包名的通知，等 system_server 侧的钩子回执。
     *
     * <p>为什么可行：{@code NotiHook.handleEnqueue} 里对自身包名有专门的早退分支，
     * 不看白名单、不看开关、不写待办，只经 {@code NotiRelay} 回执一个 token。
     * 回执走的是 ContentResolver.call，能证明「钩子挂上 + NMS 入队点命中 +
     * Provider 放行」同时成立。
     */
    private static SelfTest runNotiSelfTest(Context ctx, String token) {
        SelfTest st = new SelfTest();
        if (ctx == null) return st;
        android.app.NotificationManager nm = (android.app.NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return st;
        long start = System.currentTimeMillis();
        try {
            // 通知权限关着时 notify() 不抛异常，只是静默不显示 —— 必须单独问一次，
            // 否则「没发出去」会被误判成「钩子没挂上」。
            st.notifEnabled = nm.areNotificationsEnabled();
            if (Build.VERSION.SDK_INT >= 26) {
                android.app.NotificationChannel ch = new android.app.NotificationChannel(
                        NotiSelfTest.CHANNEL_ID, NotiSelfTest.CHANNEL_NAME,
                        android.app.NotificationManager.IMPORTANCE_MIN);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
            android.app.Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new android.app.Notification.Builder(ctx, NotiSelfTest.CHANNEL_ID)
                    : new android.app.Notification.Builder(ctx);
            android.app.Notification n = b
                    .setSmallIcon(android.R.drawable.stat_notify_sync)
                    .setContentTitle("取件码助手自检")
                    .setContentText(NotiSelfTest.PREFIX + token)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true)
                    .build();
            nm.notify(NotiSelfTest.NOTI_ID, n);
        } catch (Throwable t) {
            Log.w("PICKUPDEBUG", "self-test post failed: " + t);
        }
        // 轮询回执文件，最长约 4 秒
        for (int i = 0; i < 40; i++) {
            if (selfTestProbeContains(ctx, token)) {
                st.ok = true;
                st.latencyMs = System.currentTimeMillis() - start;
                break;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException ignored) {
                break;
            }
        }
        try {
            nm.cancel(NotiSelfTest.NOTI_ID);
        } catch (Throwable ignored) {
        }
        return st;
    }

    /**
     * 判断「APK 装好之后有没有重启手机」。
     *
     * <p>这是这类问题最常见的真相：LSPosed 的模块代码在 system_server 里是按
     * 进程启动那一刻加载的，覆盖安装 APK 只影响 App 自己的进程，
     * 系统框架里跑的还是旧的 dex。钩子要是这轮才修好，不重启就永远测不出效果。
     *
     * @return 命中时返回一句可直接显示的提示，否则空串
     */
    private static String rebootHint() {
        try {
            long now = System.currentTimeMillis();
            String[] up = suExecPublic("cat /proc/uptime; echo " + PROBE_MARK, 10);
            if (!hasMark(up)) return "";
            String u = stdoutOf(up).trim();
            if (u.isEmpty()) return "";
            double upSec = Double.parseDouble(u.split("\\s+")[0]);
            long bootAt = now - (long) (upSec * 1000L);

            String[] mt = suExecPublic(
                    "stat -c %Y $(pm path " + RuntimePaths.PKG
                            + " | head -1 | cut -d: -f2) 2>/dev/null; echo " + PROBE_MARK, 10);
            if (!hasMark(mt)) return "";
            String ms = stdoutOf(mt).trim();
            if (ms.isEmpty()) return "";
            long apkAt = Long.parseLong(ms.split("\\s+")[0]) * 1000L;
            if (apkAt > bootAt) {
                long mins = Math.max(1L, (apkAt - bootAt) / 60000L);
                return "【包是这次开机之后才装的（" + mins + " 分钟前）】"
                        + "system_server 里跑的还是旧代码，";
            }
        } catch (Throwable ignored) {
            // 拿不到时间就当没有这条提示，不影响主判据
        }
        return "";
    }

    /** 回执文件里是否出现本次 token */
    private static boolean selfTestProbeContains(Context ctx, String token) {
        try {
            File f = new File(ctx.getFilesDir(), NotiSelfTest.FILE);
            if (!f.exists()) return false;
            byte[] buf = new byte[(int) Math.min(f.length(), 4096)];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                int n = in.read(buf);
                if (n <= 0) return false;
                return new String(buf, 0, n, "UTF-8").contains(token);
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return false;
        }
    }

    /** 取包含关键字的整行，便于把失败原因回显给用户 */
    private static String lineAround(String txt, String key) {
        if (txt == null) return "";
        for (String line : txt.split("\n")) {
            if (line.contains(key)) return tail(line.trim(), 140);
        }
        return "";
    }

    /** 4) 待办库可打开（只读 count 探针，不读内容）；v2.7.0 起按 NotesBackend 后端分派 */
    // ===== 待办库探针已抽到 DiagProbes（P2-5 拆分），保留旧入口转调 =====
    private static Check checkNotesDb(Context ctx) { return DiagProbes.checkNotesDb(ctx); }
    private static Check checkHonorDb(Context ctx, String backend) { return DiagProbes.checkHonorDb(ctx, backend); }
    private static String discoverTodoDbs() { return DiagProbes.discoverTodoDbs(); }
    static String pipelinePreview(Context ctx) { return DiagProbes.pipelinePreview(ctx); }
    static String deepTodoProbe() { return DiagProbes.deepTodoProbe(); }
    static String scanTodoCandidates() { return DiagProbes.scanTodoCandidates(); }
    static String tablesOf(String db) { return DiagProbes.tablesOf(db); }

    // ==================== 报告（实现已抽到 DiagReport，P2-5 拆分） ====================

    /** 一步生成完整诊断报告（脱敏后纯文本） */
    public static String collectReport(Context ctx) {
        return DiagReport.collectReport(ctx);
    }

    public static String collectReport(Context ctx, List<Check> health) {
        return DiagReport.collectReport(ctx, health);
    }

    /** 保存到 Download/pickup_diag_*.txt 并拉起分享 */
    public static String exportAndShare(Context ctx, String report) {
        return DiagReport.exportAndShare(ctx, report);
    }

    /** 机器可读的诊断报告（JSON） */
    public static String collectReportJson(Context ctx) {
        return DiagReport.collectReportJson(ctx);
    }

    // ==================== 工具 ====================

    /**
     * 用 root 只读查询某个 sqlite 库：先复制 db / -wal / -shm 到 App 缓存临时目录再查，查完立即删除。
     *
     * <p>为什么必须这么做：直接以 root 打开别家 App 的数据库（哪怕加 {@code -readonly}），
     * 只要它原本没有 -wal/-shm 或处于 WAL 模式，sqlite3 就会在原目录创建 root 属主的
     * 附属文件；之后原 App（如短信 App 的 bugle 库）再写入就会被系统判成
     * 「attempt to write a readonly database」直接闪退。所有诊断探针统一走这里。
     */
    static String[] sqliteSnap(String db, String sqlOrCmd, int timeoutSec) {
        String dir = "/data/data/" + RuntimePaths.PKG + "/cache/diagdb";
        StringBuilder cb = new StringBuilder();
        cb.append("rm -rf ").append(dir).append("; mkdir -p ").append(dir).append("; ");
        cb.append("[ -f ").append(db).append(" ] && cp ").append(db).append(" ")
                .append(dir).append("/db 2>/dev/null; ");
        cb.append("[ -f ").append(db).append("-wal ] && cp ").append(db).append("-wal ")
                .append(dir).append("/db-wal 2>/dev/null; ");
        cb.append("[ -f ").append(db).append("-shm ] && cp ").append(db).append("-shm ")
                .append(dir).append("/db-shm 2>/dev/null; ");
        cb.append("LD_LIBRARY_PATH=").append(LIBS).append(" ").append(SQLITE)
                .append(" -readonly ").append(dir).append("/db ")
                .append(shellSingleQuote(sqlOrCmd)).append(" 2>&1; ");
        cb.append("rm -rf ").append(dir).append("; echo ").append(PROBE_MARK);
        return suExecPublic(cb.toString(), timeoutSec);
    }

    /** 把一段文本安全地包成 POSIX shell 单引号参数（内部单引号用 '\'' 转义）。 */
    static String shellSingleQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static String LD() { return "LD_LIBRARY_PATH=" + LIBS; }

    /** 收流上限：单条流最多留 20 万字符（≈ 日志 400 行的量级），防止异常输出把内存吃穿 */
    private static final int DRAIN_MAX_CHARS = 200_000;
    /** 收流线程收尾等待上限：给 1s，够正常 EOF 用不完；到点就走，绝不无限等 */
    private static final long DRAIN_JOIN_MS = 1000L;

    /**
     * 执行 su 命令；返回 {stdout, stderr, 原始err消息}，异常时 null
     *
     * v3.2.0 重排了执行顺序（重要，踩过的坑）：
     *   旧顺序 = 阻塞读完 stdout → 阻塞读完 stderr → waitFor(timeout)。
     *   BufferedReader.readLine() 要到 EOF 才返回，而 EOF 只有子进程退出时才发生，
     *   所以 waitFor(timeout, SECONDS) 那一行【永远轮不到执行】，超时分支是死代码：
     *     · 子进程正常退出：drain 先返回，waitFor 立刻就是 true，超时形同虚设；
     *     · 子进程卡住（Magisk/KernelSU 的授权弹窗没人点）：drain 永久阻塞，
     *       调用线程被永久挂起，体检界面一直转圈，用户只能强杀 App。
     *   新顺序 = 后台线程持续收流 + 主线程 waitFor(timeout) → 超时则 destroyForcibly
     *             → 最后取已经收下来的残余内容。三条约束缺一不可：
     *     · 收流必须放后台线程：否则管道缓冲写满（Linux 约 64KB）会把子进程堵死，
     *       制造出「本来能跑完，却被我们自己的等待逻辑憋死」的假超时；
     *     · 超时必须 destroyForcibly：su 卡在授权框时 destroy() 只是发 SIGTERM，不保证它死；
     *     · 收流与 join 都必须有上限：绝不允许在修完超时之后再造出第二次无限期阻塞。
     */
    private static String[] suExec(String suBin, String cmd, int timeoutSec) {
        Process p = null;
        try {
            // 2026-12-31 审批修补：不再把 cmd 拼进双引号并替换其中的 "。
            // 通过 sh 的位置参数把 cmd 原样作为单个参数传给 su -c（su 自己会交给 shell 解析），
            // 外层 shell 不展开/改写 cmd 里的引号、$、反引号；sqliteSnap 的 SQL 可安全含单引号。
            p = Runtime.getRuntime().exec(new String[]{"sh", "-c",
                    "exec \"$0\" -M -c \"$1\"", suBin, cmd});
            final StringBuilder out = new StringBuilder();
            final StringBuilder err = new StringBuilder();
            Thread tOut = drainThread(p.getInputStream(), out, DRAIN_MAX_CHARS);
            Thread tErr = drainThread(p.getErrorStream(), err, DRAIN_MAX_CHARS);

            boolean done;
            try {
                done = p.waitFor(timeoutSec, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                done = false;
            }
            if (!done) {
                p.destroyForcibly();
                try {
                    p.waitFor(2, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            // 进程已经死了，两条流必然很快 EOF；join 也只等 DRAIN_JOIN_MS，留最后一道保险
            joinBounded(tOut);
            joinBounded(tErr);

            String third = done ? err.toString()
                    : "(超时 " + timeoutSec + "s 未返回，已强制结束；"
                    + "通常是 root 授权弹窗没处理或命令本身卡住)";
            return new String[]{out.toString(), err.toString(), third};
        } catch (Throwable t) {
            if (p != null) {
                try { p.destroyForcibly(); } catch (Throwable ignored) { }
            }
            return new String[]{null, null, String.valueOf(t)};
        }
    }

    /** 收流线程：daemon + 有上限，保证它挂住也拖不死调用方 */
    private static Thread drainThread(final java.io.InputStream in,
                                      final StringBuilder sb, final int max) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() { drain(in, sb, max); }
        }, "pickup-su-drain");
        t.setDaemon(true);
        t.start();
        return t;
    }

    /**
     * 读干一条流（带字符上限）。
     * 旧版没有上限：对端不关流时 readLine 永久阻塞，这正是上一任 suExec 死锁的元凶。
     * 超过上限后【继续读、只是不再追加】——直接 break 会让管道写满，把子进程堵死。
     */
    private static void drain(java.io.InputStream in, StringBuilder sb, int max) {
        if (in == null) return;
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                if (sb.length() < max) sb.append(line).append('\n');
            }
        } catch (Throwable ignored) { }
    }

    private static void joinBounded(Thread t) {
        if (t == null) return;
        try { t.join(DRAIN_JOIN_MS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    /** 系统属性（反射，不依赖隐藏 API） */
    static String prop(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            return (String) sp.getMethod("get", String.class).invoke(null, key);
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 一行系统标识，如 {@code 小米 HyperOS OS4.0.8.0.XPMCNXM} / {@code MagicOS 9.0} /
     * {@code Flyme 12.7.0.0A} / {@code ColorOS V15.0.1}。
     *
     * <p>版本信息弹窗与诊断报告共用这一个方法：以前弹窗里写死「小米 HyperOS」，
     * 魅族 / OPPO / 荣耀机器上打开版本信息会显示成小米，而报告那边是另一套判断，
     * 两边各写各的，改一处漏一处。
     *
     * <p>顺序有讲究：小米系属性最具体（HyperOS 也会带 MIUI 代号），先判；
     * 荣耀的老机型厂商字段是 HUAWEI，靠 MagicOS 版本号认；最后才回落到厂商 + 内部版本号。
     */
    public static String osLabel() {
        String inc = prop("ro.build.version.incremental");
        String miOs = prop("ro.mi.os.version.name");
        if (!isBlank(miOs)) {
            // incremental 形如 OS4.0.8.0.XPMCNXM，和 HyperOS 前缀重复一个 OS
            String v = isBlank(inc) ? miOs : inc;
            if (v.startsWith("OS")) v = v.substring(2);
            return "小米 HyperOS " + v;
        }
        String miui = prop("ro.miui.ui.version.name");
        if (!isBlank(miui)) return "MIUI " + (isBlank(inc) ? miui : inc);
        if (Honor.isHonor()) return Honor.describe();
        if (Flyme.isFlyme()) {
            String v = Flyme.version();
            return v.isEmpty() ? "Flyme（版本号未暴露）" : "Flyme " + v;
        }
        String oplus = prop("ro.build.version.oplusRom");
        if (!isBlank(oplus)) return "ColorOS " + oplus;
        // 都不命中：厂商 + 内部版本号，至少能看出是哪台机器
        String disp = Build.DISPLAY == null ? "" : Build.DISPLAY.trim();
        return Build.MANUFACTURER + (isBlank(disp) ? " " + Build.MODEL : " " + disp);
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    /** LSPosed 模块日志（多路径尝试） */
    static String readModulesLog() {
        String[] paths = {
                "/data/adb/lspd/log/modules.log",
                "/data/adb/lsposed/logs/modules.log",
                "/data/adb/lsposed/modules.log"
        };
        for (String p : paths) {
            // v3.2.0：改走 suExecPublic 多路径 + 2>&1/哨兵（理由同 checkSqlite3）。
            // 不加 2>&1 的话，文件不存在时 tail 的报错只进 stderr → stdout 空 →
            // suExecPublic 会一路试完 5 个 su 并返回「/su/bin/su: not found」，
            // 于是这里永远拿不到真正的日志路径，整节报告恒为空。
            String[] r = suExecPublic("tail -n 200 " + p + " 2>&1; echo " + PROBE_MARK, 15);
            if (!hasMark(r)) break;                       // su 一个路径都没跑起来：换路径也没用，直接放弃
            String out = stdoutOf(r);
            if (out.isEmpty()) continue;                   // 文件存在但是空的 → 试下一个路径
            if (out.contains("No such file") || out.contains("Not a directory")
                    || out.contains("Permission denied") || out.contains("cannot open")) {
                continue;                                  // 路径不对 / 读不到 → 试下一个
            }
            return "(" + p + ")\n" + out;
        }
        return "";
    }

    /**
     * 短信链路专项日志（v4.3.2，采纳社区魅族 PR 的思路）。
     *
     * <p>全量 logcat 的取景窗口只有 400 行，容易被无障碍/系统噪音顶掉，
     * 导致「短信 hook 到底通不通」看不出来。这里专门 grep 短信链路关键词，
     * 只取最近 60 行，体积可控。
     *
     * <p>关键词来自实际链路：{@code S8} 是短信库探针、{@code SmsProvider} 是注入点、
     * {@code handleLoadPackage} 是注入日志、{@code PROVIDER-INSERT} 是 Provider 落库、
     * {@code SmsBridge} 是转发通道。
     */
    static String smsHookLog() {
        // v4.3.2：关键词必须带上下文，不能只写裸的 S8。
        //
        // 社区 PR 给的是 'S8|SmsProvider|...'，直接照搬会在真机上抓一堆噪音——
        // 实测「S8」会命中包路径里的 hash（jcS-S80PmleF…）和 base64 里的随机字符
        // （MI NLP EN=…S8xLrPpil），整段日志全是无关行，反而看不出短信链路。
        //
        // 主线里这几条日志的实际格式是固定的（见 XposedEntry）：
        //   S8 OK (…) / S8 NOT FOUND (…) / S8 err:  / S2/S3/S7 OK|NOT FOUND
        // 所以用「空格 + 大写状态词」做锚点，既精确又不依赖具体类名。
        String pat = "'S8 OK|S8 NOT FOUND|S8 err|S2 OK|S2 NOT FOUND|S3 OK|S3 NOT FOUND"
                + "|S7 OK|S7 NOT FOUND|SmsProvider|handleLoadPackage|PROVIDER-INSERT|PROVIDER-CALL'";
        String cmd = LOGCAT_BIN
                + " -d -b main,system 2>&1"
                + " | grep -E " + pat
                // 排除 adbd：用 adb 触发诊断时，命令文本本身会出现在 logcat 里，
                // 而它就含这些关键词 —— 不排除的话报告里会混进自己的命令回显。
                + " | grep -v adbd | tail -n 60; echo " + PROBE_MARK;
        String[] r = suExecPublic(cmd, 20);
        if (!hasMark(r)) return "";
        String out = stdoutOf(r);
        if (out == null) return "";
        return out.replace(PROBE_MARK, "").trim();
    }

    /**
     * 脱敏：手机号 → 138****8888；身份证 → 6+8+4 分段掩码；取件码 → 保留形状的 * 掩码。
     *
     * v3.2.0 重做要点（详见文件头的「脱敏规则」注释）：
     *   · 码形从 1 种扩到 5 条规则（多段横线 / 字母 / 竖线指纹位 / 左语境 / 右语境）；
     *   · 短信正文片段确实会随 PICKUPDEBUG 日志进报告（EVENT: … body=…），
     *     所以除取件码外还要盖手机号与身份证；
     *   · 刻意【不做】姓名/住址脱敏：要可靠就得带姓名词典和行政区划词典，
     *     APK 体积、误伤率和维护成本都不划算，而报告本就是用户主动导出给自己看的。
     *     需要时用户可在导出前自行删掉正文——这属于产品策略，不在脱敏层硬凑。
     *   顺序有讲究：先手机号/身份证，再取件码。反过来的话「取件码 13812345678」会被
     *   取件码规则先吃掉一段数字，剩下的残骸再也匹配不上手机号规则。
     */
    public static String sanitize(String s) {
        return DiagSanitizer.sanitize(s);
    }

    static String tail(String s, int max) {
        if (s == null) return "";
        s = s.trim();
        return s.length() <= max ? s : s.substring(s.length() - max);
    }
}
