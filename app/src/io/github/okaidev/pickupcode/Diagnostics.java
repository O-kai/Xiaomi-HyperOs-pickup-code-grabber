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
    private static final String LIBS = RuntimePaths.LIBS;
    private static final String SQLITE = RuntimePaths.SQLITE;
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
        boolean ready = FrameworkClient.connected() && HookConfig.published();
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

    private static String nz(String s) { return s == null ? "" : s; }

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
    private static Check checkNotesDb(Context ctx) {
        String db = NotesBackend.dbPath(ctx);
        String backend = NotesBackend.detect(ctx);
        // 魅族等未适配 ROM：没有系统待办后端，这项本来就不适用。
        // 以前会拿空路径去跑 su，把「没有这个功能」报成「root 命令没跑起来」，
        // 让人以为是权限问题去折腾 Magisk。
        if (NotesBackend.BACKEND_NONE.equals(backend) || db == null || db.isEmpty()) {
            // v4.3.2：vivo 已经适配（Todos 表），这句「还没适配」是 4.3.1 的旧结论。
            // 正常路径下 vivo 走不到这里，但文案留着就是错的——万一将来回退到 NONE，
            // 用户会看到一句与事实相反的话。
            String why = NotesBackend.isVivoRom()
                    ? "vivo / iQOO 的系统待办当前没启用（可在「取件码写入目标」里勾选「vivo 待办」）"
                    : "本机没有适配的系统待办后端";
            return new Check("待办库访问", true,
                    "不适用：" + why + "，取件码只写模块内部记录 ✓"
                            + "（抓取与列表不受影响）");
        }
        // v4.1.0：荣耀有 task.db / calendar.db 两个候选库，表名也不固定，
        // 通用分支的「一个路径 + 一个表名」模型套不上，单独一条探测。
        if (NotesBackend.BACKEND_HONOR_TODO.equals(backend)) {
            return checkHonorDb(ctx, backend);
        }
        // 两个 opt-in 后端不是 sqlite 目标，必须在这里早退：
        //  · Obsidian 的 dbPathOf 返回空串 → 命令退化成 `sqlite3 '…'`（内存库），
        //    必然报 no such table，把配好的后端误判成红的；
        //  · nubia 的库是 notes 表，用通用分支的 `todo` 表名探测同样必然失败。
        // 它们各自的体检在 checkObsidianVault / checkNubiaDb 里，这里不该再报一条。
        if (NotesBackend.BACKEND_OBSIDIAN.equals(backend)
                || NotesBackend.BACKEND_NUBIA.equals(backend)) {
            return new Check("待办库访问", true,
                    "当前主目标是「" + NotesBackend.targetAppNameOf(backend)
                            + "」，不走 sqlite3；本项对其不适用（见下方该项体检）");
        }
        String table = NotesBackend.BACKEND_COLOROS_TODO.equals(backend) ? "Tasks"
                : NotesBackend.BACKEND_COLOROS_NOTE.equals(backend) ? "rich_notes"
                : NotesBackend.BACKEND_VIVO_TODO.equals(backend) ? NotesBackend.TABLE_VIVO_TODO : "todo";
        String dbFile = db.substring(db.lastIndexOf('/') + 1);
        // v4.0.5：先判文件在不在。sqlite3 打开一个不存在的路径会「创建」空库，
        // 然后必然报 no such table——把「路径不对」误报成「表不存在」，
        // 还会在别的 App 目录里留下一个 0 字节的 tasks.db（真机上踩到过）。
        String[] exist = suExecPublic("[ -f " + db + " ] && echo YES || echo NO; echo " + PROBE_MARK, 15);
        if (hasMark(exist) && "NO".equals(stdoutOf(exist))) {
            String targetApp = NotesBackend.targetAppNameOf(backend);
            return new Check("待办库访问", false,
                    "找不到 " + db + "。先在「" + targetApp + "」里手动建一条待办再看："
                            + "系统待办是懒创建的，建过才会生成这张库。" + discoverTodoDbs()
                            + "建过仍然没有，就是这台机器的路径不同——把这一行发给开发者即可适配"
                            + "（不影响短信与通知抓取）");
        }
        // v3.2.0：同 checkSqlite3，改走 suExecPublic 多路径 + 2>&1/哨兵。
        // 这里对 stdout 的依赖是【必须的】（靠纯数字判断 count 成功），
        // 所以更依赖哨兵：没有哨兵就说明 5 条 su 路径全没跑起来，
        // 此时若还去读 stdout，只会读到空串并误判成「库打不开」。
        String[] r = sqliteSnap(db, NotesBackend.countProbeSql(ctx), 15);
        if (!hasMark(r)) {
            return new Check("待办库访问", false, "root 命令没跑起来：" + tail(suErr(r), 140));
        }
        // 摘掉哨兵后再判 count：命令成功时 stdout 就是那个纯数字，
        // 失败时 stdout 是 sqlite 的报错文本（2>&1 收过来的），不会误判成 count。
        String out = stdoutOf(r);
        if (out.matches("\\d+")) {
            return new Check("待办库访问", true,
                    table + " 表可读，当前 " + out + " 条 ✓");
        }
        String e = out + " " + suErr(r);
        if (e.contains("unable to open")) {
            return new Check("待办库访问", false,
                    "打不开 " + dbFile + "（权限不足）→ 正常情况模块写入时会自动处理；"
                            + "可先跑一次「一键测试」让它自愈，再导出报告");
        }
        if (e.contains("no such table")) {
            // 文件在、表名不对：把这张库里真实存在的表名列出来，
            // 下次一看就知道该适配成什么名字，不用再让用户来回跑。
            String targetApp = NotesBackend.targetAppNameOf(backend);
            return new Check("待办库访问", false,
                    db + " 里没有 " + table + " 表。"
                            + "如果还没在「" + targetApp + "」里建过待办，先建一条（表是懒创建的）；"
                            + "建过仍然如此，就是这版 ROM 换了表名。" + tablesOf(db)
                            + "把这一行发给开发者即可适配（不影响短信与通知抓取）");
        }
        if (e.contains(PROBE_MARK)) {   // 理论上到不了，留着防以后有人改命令把哨兵吃掉
            e = e.replace(PROBE_MARK, "").trim();
        }
        return new Check("待办库访问", false, "探测失败：" + tail(e, 140));
    }

    /**
     * 荣耀专属体检项（v4.1.0）：把两个候选库的真实表/列写进报告。
     *
     * <p>为什么不能套通用分支：荣耀的待办库是 {@code task.db}（不是 calendar.db），
     * 表名也未必叫 {@code Tasks}，一条「路径 + 表名」的探针根本不成立。
     *
     * <p>判绿的条件是「找到一个有正文列 + 有完成列的待办表」——缺一样，
     * 写入或标记已取件就会降级；这时候报告里的列名就是适配依据。
     */
    private static Check checkHonorDb(Context ctx, String backend) {
        java.util.Map<String, HonorSql.Schema> probes;
        try {
            probes = HonorWriter.probeAll(ctx, backend);
        } catch (Throwable t) {
            return new Check("待办库访问", false, "探测异常：" + tail(String.valueOf(t), 140));
        }
        StringBuilder all = new StringBuilder();
        String bestDb = null;
        HonorSql.Schema best = null;
        for (java.util.Map.Entry<String, HonorSql.Schema> e : probes.entrySet()) {
            String name = e.getKey().substring(e.getKey().lastIndexOf('/') + 1);
            HonorSql.Schema s = e.getValue();
            all.append(name).append(" → ").append(s.describe()).append("\n");
            if (best == null && s.usable() && s.textColumn() != null && s.doneColumn() != null) {
                best = s;
                bestDb = e.getKey();
            }
        }
        if (best == null) {
            return new Check("待办库访问", false,
                    "两个候选库里都没有能写待办的表。\n" + all
                            + "把这几行发给开发者即可适配（不影响短信与通知抓取）");
        }
        String count = TodoWriter.runSqlForPath(ctx, backend, bestDb, HonorSql.countSql(best));
        String countText = count == null ? "读不到条数" : count.trim();
        return new Check("待办库访问", true,
                best.describe() + "，当前 " + countText + " 条 ✓（库：" 
                        + bestDb.substring(bestDb.lastIndexOf('/') + 1) + "）");
    }

    /** 扫一遍常见的待办库路径（只读）。用来在「默认路径不存在」时给出线索。 */
    private static String discoverTodoDbs() {
        String[] r = suExecPublic("ls -1 /data/user/0/*/databases/*.db 2>/dev/null"
                + " | grep -Ei 'calendar|task|note|todo' | head -6; echo " + PROBE_MARK, 20);
        if (!hasMark(r)) return "";
        String out = stdoutOf(r);
        if (out.isEmpty()) return "也没在常见目录里扫到 tasks / calendar / note 库。";
        return "已扫到候选：" + out.replace('\n', '、') + "。";
    }

    /**
     * 扫描「可能承载待办」的第三方库，给未适配 ROM 用（vivo / 其它）。
     *
     * <p>为什么放进诊断报告而不是做个新按钮：使用方不一定有终端，
     * 让他跑命令不现实；报告本来就是「导出一次、发回来」的通道。
     * 这里只做只读查询（列包名、列库、列表、抓 task/todo 建表语句），
     * 不改任何文件，也不读表里的内容。</p>
     *
     * <p>输出有上限：包/库多的时候截断到 6000 字符，避免报告过大。</p>
     */
    /**
     * 链路预演（只读，零副作用）：用内置样例跑一遍识别，再查目标库能不能写。
     *
     * <p>为什么要它：以前一份报告回答不了「这台机器上识别引擎正不正常」——
     * 得让用户手动点一次「一键链路测试」，而那一步会真往库里写一条记录。
     * 这里改用纯函数 + 只读探测：不写内部库、不写系统待办，
     * 但足以判断「规则命中 / 后端选对 / 库可写」三件事。
     *
     * <p>真正写入是否生效（系统 App 会不会显示）仍然只能在真机上验一次，
     * 那是适配后的第二轮，不是这一轮能替代的。
     */
    static String pipelinePreview(Context ctx) {
        StringBuilder sb = new StringBuilder();
        // ① 识别引擎：短信与通知两种形态各一条，与内置规则同源
        String[][] cases = {
                {"1069888877", "取件码 4-3-5120，请到菜鸟驿站领取"},
                {"通知:com.taobao.taobao", "您的包裹已到站，取件码 4-3-5120，请及时领取"},
        };
        for (String[] c : cases) {
            String got;
            try {
                java.util.List<String> codes = PickupExtractor.extract(c[0], c[1]);
                got = (codes == null || codes.isEmpty()) ? "未识别" : codes.toString();
            } catch (Throwable t) {
                got = "异常：" + t;
            }
            sb.append("样例[").append(c[0].startsWith("通知:") ? "通知" : "短信").append("] ")
              .append(tail(c[1], 40)).append(" → ").append(got).append("\n");
        }
        // ② 后端选择：这台机器到底会写去哪
        String backend = NotesBackend.detect(ctx);
        sb.append("后端: ").append(backend).append("（")
          .append(NotesBackend.targetAppNameOf(backend)).append("）\n");
        String db = NotesBackend.dbPathOf(backend);
        if (db == null || db.isEmpty()) {
            sb.append("目标库: 无（写入只会落到内部记录）\n");
        } else {
            sb.append("目标库: ").append(db).append("\n");
            // ③ 只读探测：文件在不在、root 能不能写（不建表、不插数据）
            String[] r = suExecPublic("[ -f " + db + " ] && echo F1 || echo F0; "
                    + "[ -w " + db + " ] && echo W1 || echo W0; echo " + PROBE_MARK, 10);
            if (hasMark(r)) {
                String o = stdoutOf(r);
                sb.append("库文件: ").append(o.contains("F1") ? "存在 ✓" : "不存在 ✗")
                  .append(" / 可写: ").append(o.contains("W1") ? "是 ✓" : "否 ✗").append("\n");
            } else {
                sb.append("库文件: 探测失败（su 没跑起来）\n");
            }
        }
        sb.append("内部记录: ").append(NotesBackend.localSelected(ctx) ? "开" : "关").append("\n");
        return sb.toString();
    }

    /**
     * ROM 待办深度探测（标记法，只读）。
     *
     * <p>为什么不再猜库名/表名：公开资料确认 OriginOS 的待办在「原子笔记」的私有存储里，
     * 没有公开表结构，也没有 Provider；之前按包名 + *.db 猜了三轮都没命中。
     * 换一个不依赖厂商实现的问题：让用户建一条内容为固定标记的待办，
     * 然后在所有 Android 用户、所有候选 App 目录里【只读取】搜这个标记。
     * 命中哪个文件就是它真正的落点；是 SQLite 就顺便 dump 命中表的 DDL 和那一行。
     *
     * <p>不写任何文件（除了 /data/local/tmp 下的临时命中清单，跑完即删），
     * 不发网络请求，不碰系统设置。标记由用户自己输入，报告里只出现这条自造的待办。
     *
     * <p>这套方法对未来的 ROM 也通用：换一个标记字符串就能复用，
     * 不需要先知道对方把待办存在哪里。
     */
    static String deepTodoProbe() {
        final String marker = "PCDIAG7788";
        // v4.3.2 修正：用户 ID 必须【从 pm list users 动态取】，不能写死。
        // vivo V2606A 实际有 0 / 666(XSpace) / 999(应用分身) 三个用户，
        // 上一版写死 0/10/11/12/13，正好把 666、999 全漏了——报告里 HITS 为空是探针的锅，
        // 不是"标记不存在"。这一版同时搜 /data/user 与 /data/user_de 的所有用户、所有候选目录。
        String script = "q() { LD_LIBRARY_PATH=" + LIBS + " " + SQLITE + " \"$@\"; }; "
                + "echo \"MARKER=" + marker + "\"; "
                + "U=$(pm list users 2>/dev/null | grep -o 'UserInfo{[0-9][0-9]*:' "
                + "| sed 's/UserInfo{\\([0-9][0-9]*\\):/\\1/' | tr '\\n' ' '); "
                + "[ -z \"$U\" ] && U=0; "
                + "echo \"UIDS=$U\"; "
                // v4.3.2 隐私修复：原来这里是 `pm list users` 的整行原样输出，
                // 而它的格式是 `UserInfo{0:用户名:4c13} running` —— 报告里直接带出
                // 手机主人的真实姓名。诊断报告是要发给别人看的，这一行必须只留编号。
                // 上面 USERS 段的用途只是「这台机器有哪些用户（XSpace/分身）」，
                // 编号足够，名字没有任何排查价值。
                + "echo \"USERS=$(pm list users 2>/dev/null "
                + "| grep -o 'UserInfo{[0-9][0-9]*:' | sed 's/UserInfo{//; s/://' "
                + "| tr '\\n' ' ')\"; "
                + "echo \"== PKGS ==\"; "
                + "for u in $U; do "
                + "pm list packages --user $u 2>/dev/null | sed 's/^package://' "
                + "| grep -Ei 'note|calendar|todo|memo|task|remind' | head -12 "
                + "| sed \"s/^/U$u:/\"; done; "
                + "echo \"== PROVIDERS ==\"; "
                + "for p in com.android.notes com.bbk.calendar com.vivo.notes; do "
                + "echo \"P=$p\"; dumpsys package $p 2>/dev/null "
                + "| grep -Ei 'authority|content://' | head -12; done; "
                + "echo \"== HITS ==\"; "
                + "H=/data/local/tmp/pc_hits.txt; : > $H; "
                + "for u in $U; do "
                + "for base in /data/user/$u /data/user_de/$u; do "
                + "[ -d \"$base\" ] || continue; "
                // 目录名匹配候选（含 clone / xspace 这类改名包），不依赖 pm 能否列出
                + "for d in $(find \"$base\" -mindepth 1 -maxdepth 1 -type d 2>/dev/null "
                + "| grep -Ei 'note|calendar|todo|memo|task|clone|xspace'); do "
                + "grep -ral '" + marker + "' \"$d\" 2>/dev/null | head -4 >> $H; "
                + "done; "
                + "for p in com.android.notes com.bbk.calendar com.vivo.notes com.android.providers.calendar; do "
                + "[ -d \"$base/$p\" ] && grep -ral '" + marker
                + "' \"$base/$p\" 2>/dev/null | head -4 >> $H; "
                + "done; done; done; "
                + "sort -u $H | head -12 > $H.u; cat $H.u; "
                + "for f in $(cat $H.u); do "
                + "echo \"HIT=$f\"; "
                + "if head -c 16 \"$f\" | grep -q SQLite; then "
                + "T=$(q \"file:$f?immutable=1\" .tables 2>/dev/null | tr '\\n' ' '); "
                + "echo \"TABLES=$(echo $T | cut -c1-300)\"; "
                + "for t in $(echo $T | tr ' ' '\\n' | head -25); do "
                + "if q -separator '|' \"file:$f?immutable=1\" \"select * from $t\" 2>/dev/null "
                + "| grep -qm1 '" + marker + "'; then "
                + "echo \"HITTABLE=$t\"; "
                + "echo \"DDL=$(q \"file:$f?immutable=1\" \".schema $t\" 2>/dev/null | tr '\\n' ' ' | cut -c1-900)\"; "
                + "echo \"ROW=$(q -separator '|' \"file:$f?immutable=1\" \"select * from $t\" 2>/dev/null "
                + "| grep -m1 '" + marker + "' | cut -c1-400)\"; "
                + "fi; done; "
                + "else echo NONSQLITE; fi; done; "
                + "echo \"== GLOBAL ==\"; "
                + "for u in $U; do "
                + "F=$(find /data/user/$u /data/user_de/$u -maxdepth 6 -type f "
                + "\\( -name '*.db' -o -name '*.json' -o -name '*.xml' \\) "
                + "-size -30M 2>/dev/null | head -200); "
                + "[ -n \"$F\" ] && echo \"$F\" | xargs grep -al '" + marker
                + "' 2>/dev/null | head -6; "
                + "done; "
                + "rm -f $H $H.u; echo " + PROBE_MARK;

        RootShell.Result r = RootShell.execResult(script, 60_000L);
        if (r == null) return "(root 常驻通道不可用，跳过深度探测)\n";
        String out = r.output == null ? "" : r.output.trim().replace(PROBE_MARK, "").trim();
        if (out.isEmpty()) return "(深度探测没有输出" + (r.ok() ? "" : "；exit=" + r.code) + ")\n";
        if (out.length() > 12000) out = out.substring(0, 12000) + "\n…(已截断)";
        return out + "\n";
    }

    static String scanTodoCandidates() {
        // ⚠️ suExec() 会把命令里的双引号全部替换成单引号（防止外层 sh 提前展开），
        // 所以这里【不能出现双引号】：一旦写了 "\"$p\"" 就会变成 '$p'，整段脚本静默失效。
        // 包名与库路径都不含空格，直接不加引号即可；SQL 一律用 .tables / .schema 点命令。
        // RootShell 直接把脚本喂给 root shell 的 stdin，不做引号替换，
        // 所以这里可以正常用双引号：$(...) 必须加引号，否则输出会被再次分词/通配展开
        // （schema 里的 `strftime('%s','now') * 1000` 会被当成通配符，把根目录文件列进去）。
        //
        // v4.3.2 第二轮：这份扫描的定位是「发一次报告就能适配一个新 ROM」，
        // 所以不能只列表名——要一次给全：文件属主/权限/SELinux 标签（决定能不能直写）、
        // 每张表的行数（判断哪张是真在用的）、待办表的完整建表语句、以及一条样例值
        // （时间戳是秒还是毫秒、状态位怎么表示，光看 DDL 猜不出来）。
        //
        // 上一版只打整库 .schema 的前 600 字，notes.db 里 notestable 排第一，
        // notes_todo / memo_todo 永远被截掉——vivo 那份报告就是这样：知道有表，看不到字段。
        // v4.3.2 第三轮：vivo 报告里待办明明建好了，notes_todo 却是 0 行——
        // 说明数据不在我们猜的那张表里，也可能不在 databases/ 目录、甚至文件名不带 .db。
        // 光靠「包名关键字 + *.db 通配」永远找不到，所以加一段【按修改时间找】：
        // 刚建的待办必然让某个库在最近被写过，不管它叫什么、在哪个目录。
        // 这一段不依赖包名，是兜底；找到路径后再看表名，下一轮就能精准适配。
        String script = "echo \"VIVO_PKGS=$(pm list packages 2>/dev/null | sed 's/^package://' "
                + "| grep -Ei 'com\\.vivo|com\\.bbk' | tr '\\n' ' ' | cut -c1-600)\"; "
                // ① 近 24 小时被写过的库（全应用），只列路径 + 表名，省额度
                + "echo \"== RECENT ==\"; "
                + "for f in $(find /data/user/0/*/databases /data/user_de/0/*/databases "
                + "-maxdepth 1 -type f -mmin -1440 2>/dev/null | head -40); do "
                + "T=$(LD_LIBRARY_PATH=" + LIBS + " " + SQLITE
                + " \"file:$f?immutable=1\" .tables 2>/dev/null | tr '\\n' ' '); "
                + "[ -z \"$T\" ] && continue; "
                + "echo \"R=$f | $(echo $T | cut -c1-200)\"; "
                // 只对含待办表的库展开结构 + 样例，避免把额度吃光
                + "for t in $(echo $T | tr ' ' '\\n' | grep -Ei 'todo|task' | head -3); do "
                + "echo \"RDDL[$t]=$(LD_LIBRARY_PATH=" + LIBS + " " + SQLITE
                + " \"file:$f?immutable=1\" \".schema $t\" 2>/dev/null | tr '\\n' ' ' | cut -c1-700)\"; "
                + "echo \"RSAMPLE[$t]=$(LD_LIBRARY_PATH=" + LIBS + " " + SQLITE
                + " -separator '|' \"file:$f?immutable=1\" \"select * from $t limit 1\" 2>/dev/null"
                + " | tr '\\n' ' ' | cut -c1-300)\"; "
                + "done; "
                + "done; "
                // ② 原有：按包名找候选库，看结构/行数/样例
                + "for p in $(pm list packages 2>/dev/null | sed 's/^package://' "
                + "| grep -Ei 'note|calendar|todo|memo|task|remind' | head -14); do "
                + "echo PKG=$p; "
                + "for db in /data/user/0/$p/databases/*.db; do "
                + "[ -f \"$db\" ] || continue; "
                + "echo DB=$db; "
                + "echo \"LS=$(ls -lZ \"$db\" 2>/dev/null | awk '{print $1, $3, $4, $5}')\"; "
                + "T=$(LD_LIBRARY_PATH=" + LIBS + " " + SQLITE
                + " \"file:$db?immutable=1\" .tables 2>/dev/null | tr '\\n' ' '); "
                + "echo \"TABLES=$(echo $T | cut -c1-400)\"; "
                // 只有含待办表的库才展开：行数 + 建表语句 + 样例值。
                // 否则日历库那十几张表的行数就能把 12KB 额度吃光，轮不到 notes.db。
                + "if echo \"$T\" | grep -Eqi 'todo|task'; then "
                + "for t in $(echo $T | tr ' ' '\\n' | head -20); do "
                + "echo \"N[$t]=$(LD_LIBRARY_PATH=" + LIBS + " " + SQLITE
                + " \"file:$db?immutable=1\" \"select count(*) from $t\" 2>/dev/null)\"; "
                + "done; "
                + "for t in $(echo $T | tr ' ' '\\n' | grep -Ei 'todo|task' | head -4); do "
                + "echo \"DDL[$t]=$(LD_LIBRARY_PATH=" + LIBS + " " + SQLITE
                + " \"file:$db?immutable=1\" \".schema $t\" 2>/dev/null | tr '\\n' ' ' | cut -c1-900)\"; "
                + "echo \"SAMPLE[$t]=$(LD_LIBRARY_PATH=" + LIBS + " " + SQLITE
                + " -separator '|' \"file:$db?immutable=1\" \"select * from $t limit 1\" 2>/dev/null"
                + " | tr '\\n' ' ' | cut -c1-400)\"; "
                + "done; "
                + "fi; "
                + "done; done; echo " + PROBE_MARK;
        // ⚠️ 必须走常驻 RootShell，不能走 suExecPublic：后者把命令塞进
        // `sh -c "su -M -c \"<script>\""`，脚本里的 $(...) 会被【外层】shell
        // 以 App 的 uid 先展开一遍——`pm list packages` 在 App 身份下拿不到列表，
        // 于是整段扫描静默返回空（真机踩到过，报告里显示「没有匹配到候选包」）。
        // RootShell 是把脚本直接喂给 root shell 的 stdin，不存在外层展开。
        // 行数 + 结构 + 样例比原来多出十几倍查询，超时放宽到 45 秒。
        RootShell.Result r = RootShell.execResult(script, 45_000L);
        if (r == null) return "(root 常驻通道不可用，跳过扫描)\n";
        String out = r.output == null ? "" : r.output.trim();
        out = out.replace(PROBE_MARK, "").trim();
        if (out.isEmpty()) {
            return "(没有匹配到候选包：note / calendar / todo / memo / task"
                    + (r.ok() ? "" : "；exit=" + r.code) + ")\n";
        }
        // 上限放宽：一份完整证据大概 6-10KB，截太早又会漏掉后面的包
        if (out.length() > 16000) out = out.substring(0, 16000) + "\n…(已截断)";
        return out + "\n";
    }

    /** 列出库里真实存在的表名（只读，走快照副本，不在原库目录留下任何附属文件）。 */
    private static String tablesOf(String db) {
        String[] r = sqliteSnap(db, ".tables", 15);
        if (!hasMark(r)) return "";
        String out = stdoutOf(r).replace('\n', ' ').trim();
        if (out.isEmpty()) return "";
        if (out.length() > 240) out = out.substring(0, 240) + "…";
        return "库里的表：" + out + "。";
    }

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
    private static String[] sqliteSnap(String db, String sqlOrCmd, int timeoutSec) {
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
                .append(" -readonly ").append(dir).append("/db '").append(sqlOrCmd).append("' 2>&1; ");
        cb.append("rm -rf ").append(dir).append("; echo ").append(PROBE_MARK);
        return suExecPublic(cb.toString(), timeoutSec);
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
            p = Runtime.getRuntime().exec(new String[]{"sh", "-c",
                    suBin + " -M -c \"" + cmd.replace("\"", "'") + "\""});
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
