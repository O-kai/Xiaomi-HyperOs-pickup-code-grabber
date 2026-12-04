package io.github.okaidev.pickupcode;

import android.app.Notification;
import android.content.Context;
import android.os.Bundle;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import java.util.ArrayList;
import java.util.List;

/**
 * 通知拦截双通道（v2.9.0）：
 *
 * 原理：在 system_server（android 域，已在作用域内）Hook NotificationManagerService 的
 * enqueueNotificationInternal——全系统所有 App 的通知都必经此点，无需"通知使用权"权限，
 * 无保活问题，不受第三方后台冻结影响。
 *
 * 策略：
 *  1) 包名白名单初筛：只处理快递/电商 App 的通知（菜鸟/京东/淘宝/拼多多/丰巢/顺丰等），
 *     杜绝全量扫描的性能与误报面；
 *  2) 文本拼合（title + text + bigText）后喂给 PickupExtractor 动态规则引擎；
 *  3) 提取成功 → 与短信通道共用「码+地点」指纹去重 → 写入待办（与短信双通道无缝合并）；
 *  4) 提取为空但含特征词 → 记入疑似漏抓错题本（与短信同一闭环）；
 *  5) 开关：设置页「通知取件提取」（默认关；开启后 Hook 生效，无需重启）。
 *     开关状态经 /data/local/tmp/pickup_sqlite/enable_noti_hook 标志文件同步
 *     （system_server 读不到模块 SharedPreferences，与冻结免疫直写同一套机制）。
 */
public class NotiHook {

    private static final String TAG = "PICKUPDEBUG";
    /** 开关文件路径统一由 RuntimePaths 提供（App 侧写完会一起 chcon） */
    private static final String FLAG_FILE = RuntimePaths.FLAG_FILE;

    /**
     * 快递/电商通知白名单（v1：主流大厂，按需热扩）
     * v3.1.0：改为 public 常量，供 ProcessSync 同步给系统进程，并支持用户在设置页追加包名。
     */
    public static final String[] BUILTIN_PKGS = {
            "com.cainiao.wireless",     // 菜鸟
            "com.cainiao.guoguo",       // 菜鸟裹裹
            "com.jingdong.app.mall",    // 京东
            "com.taobao.taobao",        // 淘宝
            "com.xunmeng.pinduoduo",    // 拼多多
            "com.sf.cdsibm",            // 顺丰
            "com.fcbox.hiveconsumer",   // 丰巢（v6.2 新增）
            // v4.8：设备互联。小米设备之间会互相中转通知——A 设备收到快递短信，
            // B 设备通过「设备互联」收到同样内容的通知，这里也要读取，
            // 这样 B 设备同样能把取件码写进待办。
            // 非小米设备没有这个包，不影响运行（白名单只按包名匹配，未安装即永不命中）。
            "com.xiaomi.mi_connect_service", // 设备互联
            // v4.0.2 第八轮（来自 PR #14）：抖音电商的取件通知
            "com.ss.android.ugc.aweme"       // 抖音
    };

    /**
     * 包名 → 展示名（供设置页「多平台」弹窗列出支持的应用）
     * v6.1：新增。未收录的包名直接显示包名本身，不会漏。
     */
    /** v13：唯一事实源搬到了无 Xposed 依赖的 {@link AppLabels}，离线测试也能用 */
    public static final java.util.Map<String, String> PKG_LABELS = AppLabels.PKG_LABELS;

    /** 当前生效的通知白名单快照（内置 + 用户追加） */
    public static java.util.List<String> currentPkgs() {
        synchronized (PKG_WHITELIST) {
            return new java.util.ArrayList<>(PKG_WHITELIST);
        }
    }

    /**
     * 运行时白名单 = 内置 + 用户追加。
     * v6.2：改用 LinkedHashSet —— 原 List 在用户重复填同一包名时会累积重复项，
     * 白名单越滚越长（虽不影响匹配结果，但 currentPkgs() 展示会重复）。
     */
    private static final java.util.LinkedHashSet<String> PKG_WHITELIST =
            new java.util.LinkedHashSet<>(java.util.Arrays.asList(BUILTIN_PKGS));

    /** 模块入口调用：在 system_server 注册通知管线钩子 */
    public static void install(ClassLoader sysCl) {
        try {
            // v3.0.0：system_server 冷启动时先加载用户规则（从 root 同步文件读）
            // v3.1.0：同时加载「官方规则集 + 黑名单/模板偏好」快照（ProcessSync），
            // 否则通知通道会用编译内置旧规则跑，出现「短信已修好、通知还在漏抓」的组合债
            try {
                ProcessSync.State st = ProcessSync.load();
                PickupExtractor.initForSystemProcess(st != null ? st.rulesJson : null);
                PickupExtractor.loadUserRules(null, UserRules.loadForSystemProcess());
                if (st != null && st.notiPkgs != null && !st.notiPkgs.trim().isEmpty()) {
                    synchronized (PKG_WHITELIST) {
                        PKG_WHITELIST.clear();
                        // v4.0.2 第八轮（来自 PR #14）：先放回内置白名单。
                        // 旧实现只填快照里的包名，而快照是「内置 + 用户追加」拼出来的；
                        // 一旦 App 侧拼接逻辑变化（或快照来自旧版本），
                        // 内置项就会被整份覆盖掉，表现为「升级后通知通道突然什么都收不到」。
                        PKG_WHITELIST.addAll(java.util.Arrays.asList(BUILTIN_PKGS));
                        for (String p : st.notiPkgs.split("[,，\\s]+")) {
                            String t = p.trim();
                            if (!t.isEmpty()) PKG_WHITELIST.add(t);   // Set 天然去重
                        }
                    }
                }
                XposedBridge.log(TAG + ": user rules loaded: " + PickupExtractor.userRuleCount()
                        + " / official rules v" + PickupExtractor.getActiveRulesVersion());
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": load rules skipped: " + t);
            }

            Class<?> nms = XposedHelpers.findClass(
                    "com.android.server.notification.NotificationManagerService", sysCl);
            // r4：hookAllMethods 找不到方法时不会抛异常，返回值也不能丢。
            // 旧写法忽略返回值 → 方法被改名/内联时静默失败，日志里照样打 installed，
            // 体检拿到的是假阳性；反过来（日志被滚掉）又变成假阴性。
            java.util.Set<XC_MethodHook.Unhook> unhooks =
                    XposedBridge.hookAllMethods(nms, "enqueueNotificationInternal", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            try {
                                handleEnqueue(param);
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + ": NotiHook err: " + t);
                            }
                        }
                    });
            if (unhooks == null || unhooks.isEmpty()) {
                XposedBridge.log(TAG + ": NotiHook install FAILED: "
                        + "enqueueNotificationInternal 无匹配方法 sdk="
                        + android.os.Build.VERSION.SDK_INT);
                return;
            }
            XposedBridge.log(TAG + ": NotiHook installed on NotificationManagerService"
                    + " x" + unhooks.size() + " (sdk=" + android.os.Build.VERSION.SDK_INT + ")");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": NotiHook install FAILED: " + t);
        }
    }

    /** 单条通知处理：白名单 → 文本拼合 → 引擎提取 → 指纹去重 → 转发写入 */
    private static void handleEnqueue(XC_MethodHook.MethodHookParam param) {
        try {
            Object[] args = param.args;
            // 参数形态：enqueueNotificationInternal(String pkg, String opPkg, int uid, ...)
            //
            // v4.0.2 第八轮（来自 PR #14）：原来要求 args.length >= 10。
            // 新系统（Android 16/17、ColorOS 17）改过参数个数，这个硬门槛会让整条
            // 通知通道<b>静默失效</b>——日志里一个字都没有，表现为「通知取件突然全收不到」。
            // 改成只校验首参是包名字符串；真正的类型判断交给 findNotification，
            // 找不到 Notification 就直接返回，不会误处理别的调用。
            if (args == null || args.length == 0 || !(args[0] instanceof String)) return;

            // r4：自检回环。体检时 App 用自身包名发一条带随机 token 的通知，
            // 这里看到标记就经 Provider 回执——不看白名单、不看开关、不写任何待办。
            // 这是唯一不依赖 logcat 缓冲的「钩子真的挂上了」证据。
            // 先用包名等值比较挡掉冷路径，避免给每条系统通知都多算一次文本。
            String probePkg = (String) args[0];
            if (RuntimePaths.PKG.equals(probePkg)) {
                Notification probeN = findNotification(args);
                String probeText = probeN == null ? "" : buildText(probeN);
                if (probeText != null && probeText.contains(NotiSelfTest.PREFIX)) {
                    NotiRelay.relaySelfTest(param, probePkg, probeText);
                    return;
                }
            }

            refreshConfig();
            String pkg = probePkg;
            if (pkg == null || !isWhitelisted(pkg)) return;
            if (!isFlagOn()) return;

            // 取 Notification 对象（倒数第 2/3 个参数位置因版本而异，稳妥做法：全参数扫）
            Notification n = findNotification(args);
            if (n == null) return;

            String text = buildText(n);
            if (text == null || text.isEmpty()) return;
            // v3.0.0：通知通道没有真实发送号码，用「通知:包名」作为匹配依据，
            // 用户若对通知来源做了号码规则，可用包含匹配（如包名片段）覆盖
            // ⚠️ 本方法运行在 system_server 多线程环境，sender 必须显式传参，不可存全局
            String notiSender = "通知:" + pkg;

            // v3.2.0 加固：通知通道不再用 hasFeatureWords 做前置门禁。
            //
            // 原因（Issue 实测）：白名单里的电商 App 通知形态与短信差别很大——
            //   · 「您的包裹已到站，点击查看详情」：有特征词、没有码
            //   · 「取件码 4-3-5120」：有码、可能没有特征词（标题是 App 名）
            //   · 拼多多/淘宝多用 MessagingStyle，正文分散在多条 message 里
            // 前置门禁会把第二类直接拦掉，连错题本都进不去，表现为
            // 「用户明明收到通知，App 却毫无反应」。
            //
            // 现在改为：白名单命中即无条件尝试提取。
            // 安全性不受影响——extract() 内部仍有 Tier0 特征门禁 + 四层判定 +
            // 语义排除（URL/手机号/单号/量词/时间），空结果不会写入任何待办。
            List<String> codes = PickupExtractor.extract(notiSender, text);
            if (codes.isEmpty()) {
                // 提取为空：仅在「含特征词」时才记错题本，避免把纯广告通知也记进去
                if (PickupExtractor.hasFeatureWords(notiSender, text)) {
                    NotiRelay.relayMissed(param, pkg, text);
                }
                return;
            }
            // v4.0.2 第八轮（来自 PR #14）：同一条通知会被同名重载处理两遍，
            // 30 秒内同 (包名, 文本) 只处理一次。持久化去重仍在 TodoWriter 里。
            if (!NotiEventWindow.accept(pkg, text, android.os.SystemClock.elapsedRealtime())) {
                return;
            }
            // 提取成功：转发模块 App（与短信通道共用 TodoWriter.handle 的去重与写入）
            NotiRelay.relayHit(param, pkg, text, codes);
        } catch (Throwable t) {
            // 以前这里是 catch (Throwable ignored){}：
            // system_server 里出错完全不留痕，排查时只能靠猜。现在记一行。
            XposedEntry.log("NotiHook handle err: " + t);
        }
    }

    private static boolean isWhitelisted(String pkg) {
        synchronized (PKG_WHITELIST) {
            return PKG_WHITELIST.contains(pkg);
        }
    }

    // ==================== 配置热重载（v4.0.2，来自 PR #14） ====================

    private static long nextRefresh;
    private static long configStamp = Long.MIN_VALUE;
    /** 开关文件读到的值（null = 还没成功读过） */
    private static volatile Boolean flagOn = null;
    /** 配置读不到时不要每隔 30 秒刷一行日志 */
    private static long lastUnreadableLogAt;

    /**
     * 每 30 秒按文件 mtime 决定要不要重载「官方规则 / 用户规则 / 通知白名单」，
     * 同时把通知开关的缓存刷新一遍。
     *
     * <p>为什么需要：system_server 只在开机时加载一次配置，用户在设置页
     * 改完规则或加完白名单后，必须重启手机才生效——很容易被当成「功能坏了」。
     * 这里用 mtime 做变更检测，改完最多 30 秒自动生效，不需要重启。
     *
     * <p><b>v4.0.2 第十轮修正</b>：原先只要 mtime 变了就打「config reloaded」，
     * 哪怕 {@code load()} 返回 null（读不到）也照打——日志看着正常、实际用的还是
     * 编译内置规则，排查时会被这条假日志带偏。现在把两种情况分开记，
     * 并且<b>读失败时不更新 stamp</b>，下个周期会重试（比如权限/标签刚被修好）。
     */
    private static synchronized void refreshConfig() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now < nextRefresh) return;
        nextRefresh = now + 30_000L;

        // ① 开关文件：每 30 秒读一次并缓存。
        //    原来每条通知都开一次文件（system_server 的通知入队线程上），
        //    量大了纯属浪费；而且文件读不到时没有留痕。
        Boolean flag = readFlagFile();
        if (flag != null) flagOn = flag;

        try {
            java.io.File f = new java.io.File(ProcessSync.SYNC_FILE);
            long stamp = f.lastModified();
            if (stamp <= 0L) {
                logUnreadable("mtime=0（文件不存在或不可 stat）");
                return;
            }
            if (stamp == configStamp) return;

            ProcessSync.State st = ProcessSync.load();
            if (st == null) {
                // 读不到：保持现有规则不动，也不更新 stamp → 下个周期重试
                logUnreadable("load() 返回 null（SELinux 标签 / 目录权限？）mtime=" + stamp);
                return;
            }
            int rulesLen = st.rulesJson == null ? 0 : st.rulesJson.length();
            PickupExtractor.initForSystemProcess(st.rulesJson);
            PickupExtractor.loadUserRules(null, UserRules.loadForSystemProcess());
            int pkgCount;
            synchronized (PKG_WHITELIST) {
                PKG_WHITELIST.clear();
                PKG_WHITELIST.addAll(java.util.Arrays.asList(BUILTIN_PKGS));
                if (st.notiPkgs != null) {
                    for (String p : st.notiPkgs.split("[,，\\s]+")) {
                        String t = p.trim();
                        if (!t.isEmpty()) PKG_WHITELIST.add(t);
                    }
                }
                pkgCount = PKG_WHITELIST.size();
            }
            configStamp = stamp;
            XposedBridge.log(TAG + ": config reloaded (mtime=" + stamp
                    + ", rules=" + rulesLen + "B, pkgs=" + pkgCount + ")");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": config reload skipped: " + t);
        }
    }

    /** 读不到配置时节流记一行——要有痕迹，但不能刷屏 */
    private static void logUnreadable(String why) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastUnreadableLogAt < 5 * 60_000L) return;
        lastUnreadableLogAt = now;
        XposedBridge.log(TAG + ": config NOT readable -> " + why);
    }

    /** 直读开关文件；读不到返回 null（区别于「读到 0」） */
    private static Boolean readFlagFile() {
        try {
            java.io.File f = new java.io.File(FLAG_FILE);
            if (!f.exists()) return Boolean.FALSE;
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f));
            String line = r.readLine();
            r.close();
            return line != null && line.trim().equals("1");
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 标志文件开关（默认关；设置页经 su 写入 1/0 同步）。
     *
     * <p>优先用 {@link #refreshConfig()} 每 30 秒刷新的缓存值；
     * 还没读到过（开机后第一条通知）才直读一次。
     */
    private static boolean isFlagOn() {
        Boolean cached = flagOn;
        if (cached != null) return cached;
        Boolean v = readFlagFile();
        if (v != null) flagOn = v;
        return v != null && v;
    }

    /** 在参数数组里找 Notification 对象 */
    private static Notification findNotification(Object[] args) {
        for (Object a : args) {
            if (a instanceof Notification) return (Notification) a;
        }
        return null;
    }

    /**
     * 通知文本：交给 {@link NotificationText}（只取公开字段 + 长度上限）。
     *
     * <p>v4.0.2 第八轮（来自 PR #14）：原来在这里自己拼 extras，
     * 没有长度上限，也没有防御 OEM 自定义 extras 的异常结构。
     * 这段代码跑在 system_server，一次异常就是系统进程崩溃。
     */
    private static String buildText(Notification n) {
        return NotificationText.build(n);
    }
}
