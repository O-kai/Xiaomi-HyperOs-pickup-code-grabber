package io.github.okaidev.pickupcode;

import android.util.Log;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 取件码助手 v2 - 模块入口（P1：捕获验证版）
 *
 * 职责：按进程分流注册 Hook 点，捕获短信并输出日志（双通道：XposedBridge.log + Log.i）。
 * P1 只做捕获验证；提取/通知/待办写入在 P2+ 接入。
 */
public class XposedEntry implements IXposedHookLoadPackage {

    private static final String TAG = "PICKUPDEBUG";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        String pkg = lpparam.packageName;
        log("handleLoadPackage: pkg=" + pkg + " process=" + lpparam.processName);
        if (pkg == null) return;
        // 模块自身进程：置位「本进程已被注入」内存标记 + 写文件佐证，然后返回
        // v3.0.1：内存标记是体检判定的首要依据——同进程同 ClassLoader 必然读得到，
        // 不像文件那样会被升级安装 / 清理数据删掉（那正是之前误报「未注入」的根因）。
        if (pkg.equals("io.github.okaidev.pickupcode")) {
            try {
                Diagnostics.markInjectedLive();
            } catch (Throwable ignored) { }
            writeSelfInjectMarker(lpparam);
            return;
        }

        try {
            if (pkg.equals("com.android.mms")) {
                hookMmsApp(lpparam);
            } else if (pkg.equals(Honor.PKG_MMS)) {
                // v4.1.0：荣耀的「信息」是独立包名，AOSP 的 com.android.mms 在这代机器上不存在
                hookHonorMms(lpparam);
            } else if (Flyme.isMmsApp(pkg)) {
                // 魅族 Flyme：信息 App 类名沿用 AOSP（com.android.mms.transaction.*），
                // 与 com.android.mms 同一条链路，直接复用。
                hookMmsApp(lpparam);
            } else if (Flyme.isPhone(pkg)) {
                // 魅族电话进程：收 SMS_RECEIVED 广播，与 com.android.phone 同一条链路
                hookTelephony(lpparam);
            } else if (pkg.equals("com.android.phone")
                    || pkg.equals("android")          // 部分 ROM 将 systemserver 报告为 android
                    || pkg.equals("system")) {         // LSPosed 常见写法
                hookTelephony(lpparam);
                // v2.9.0：system_server 内挂通知管线钩子（双通道之「通知提取」）
                // 仅真正运行在 system_server 进程时挂载（android 域可能含多个进程）
                if ("android".equals(pkg) && lpparam.processName != null
                        && "android".equals(lpparam.processName)) {
                    NotiHook.install(lpparam.classLoader);
                    // v4.0.2 第八轮（来自 PR #13）：ColorOS 会把被划掉的模块强行停止，
                    // 之后短信/通知进程唤醒它的 Provider 会被系统拦截。
                    // 这里在 system_server 里放行「系统身份 → 本模块 Provider」这一种情况。
                    // 非 ColorOS（没有那个扩展类）时内部直接跳过，HyperOS 上不产生任何行为。
                    ColorOsProviderWake.install(lpparam.classLoader);
                }
            } else if (pkg.equals("com.android.providers.telephony")) {
                hookSmsProvider(lpparam);             // S8：短信库写入兜底（网络短信也走这里）
            } else if (pkg.equals(NotesBackend.PKG_XIAOMI)) {
                // v4.4.0：小米笔记进程内修正「手动新增排序计数器」滞后（替代强杀进程）
                XiaomiTodoSortHook.install(lpparam);
            } else if (isLauncher(pkg)) {
                // v4.1.0：桌面进程里读小组件真实像素矩形，供外观页的预览对齐
                if (lpparam.appInfo != null && lpparam.appInfo.dataDir != null) {
                    LauncherProbe.install(lpparam.classLoader, lpparam.appInfo.dataDir, pkg);
                } else {
                    log("launcher probe skipped: no dataDir");
                }
            } else if (unexpectedLogCount < 20) {
                // 用户勾选了非目标应用：明确记录，方便诊断报告看出"作用域勾错"
                unexpectedLogCount++;
                log("SCOPE-NOT-TARGET: pkg=" + pkg + "（该应用不在 Hook 目标内，"
                        + "若大量出现说明作用域勾错）");
            }
        } catch (Throwable t) {
            log("hook setup err [" + pkg + "]: " + t);
        }
    }

    /**
     * 各家桌面的包名（v4.1.0）。
     *
     * <p>桌面进程里能直接读到小组件的真实像素矩形（{@link LauncherProbe}），
     * 这是唯一能拿到「布局边界」的途径 —— Android 没有公开 API，
     * dumpsys 与 uiautomator 都被桌面屏蔽了。
     *
     * <p>和 {@link WidgetPlacement} 里的候选列表保持一致。
     */
    private static final String[] LAUNCHER_PKGS = {
            "com.miui.home",                        // 小米 / HyperOS
            "com.hihonor.home",                     // 荣耀
            "com.android.launcher3",                // AOSP
            "com.google.android.apps.nexuslauncher",// Pixel
            "com.coloros.launcher",                 // ColorOS
            "com.oppo.launcher",
            Flyme.PKG_LAUNCHER,                     // 魅族 Flyme
            "com.bbk.launcher2",                    // vivo
            "com.sec.android.app.launcher"          // 三星
    };

    private static boolean isLauncher(String pkg) {
        for (String p : LAUNCHER_PKGS) {
            if (p.equals(pkg)) return true;
        }
        return false;
    }

    /** 在模块自身 dataDir 写标记文件（v2.1.2）：诊断报告据此判断模块是否真的被 LSPosed 加载 */
    private void writeSelfInjectMarker(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            if (lpparam.appInfo == null || lpparam.appInfo.dataDir == null) return;
            java.io.File f = new java.io.File(lpparam.appInfo.dataDir, "files/pickup_injected.flag");
            // v3.0.1 修复：files 目录可能尚未创建（App 还没启动过），
            // 旧实现直接 return，导致标记永远写不上 → 体检误报「未注入，请重启手机」。
            // 这里主动创建目录后再写。
            java.io.File dir = f.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            if (dir != null && !dir.exists()) {
                log("self-inject marker skipped: files dir not ready");
                return;
            }
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(String.valueOf(System.currentTimeMillis()));
            w.close();
            log("self-inject marker written: " + f.getAbsolutePath());
        } catch (Throwable t) {
            log("self-inject marker err: " + t);
        }
    }

    private static int unexpectedLogCount = 0;

    /**
     * 短信 Provider 进程：Hook insert/bulkInsert（唯一必经的入库点，兜底所有来源）
     */
    private void hookSmsProvider(XC_LoadPackage.LoadPackageParam lpparam) {
        String[] candidates = {
                "com.android.providers.telephony.SmsProvider",
                "com.android.providers.telephony.MiuiTelephonyProviderImpl"
        };
        for (String cn : candidates) {
            try {
                Class<?> cls = XposedHelpers.findClass(cn, lpparam.classLoader);
                XposedBridge.hookAllMethods(cls, "insert", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try { SmsBridge.processProviderInsert(param); } catch (Throwable t) { log("S8 err: " + t); }
                    }
                });
                // v4.2.1：不再 hook bulkInsert（S8b）。
                // 正常收件一次一条，永远走不到 bulkInsert；会走它的只有云恢复 / 换机迁移 /
                // 短信备份还原——全是历史短信。真机 11-27 账号重登触发小米云恢复，
                // 6 分钟内 bulkInsert 灌进 799 条历史取件短信，全部被当成新件记录。
                // 后台误杀该由用户锁后台/开自启解决，不该用「扫历史」兜底。
                // S8（单条 insert）保留——它才是真·新短信兜底。
                log("S8 OK (" + cn + ") @" + lpparam.packageName + " (bulkInsert disabled)");
            } catch (Throwable t) {
                log("S8 NOT FOUND (" + cn + ") @" + lpparam.packageName + ": " + t);
            }
        }
    }

    /**
     * 短信应用进程（com.android.mms）：Hook S2-S7 多点冗余
     */
    private void hookMmsApp(XC_LoadPackage.LoadPackageParam lpparam) {
        // 入口一：服务层（低概率，保留）
        try {
            Class<?> cls = XposedHelpers.findClass(
                    "com.android.mms.transaction.SmsReceiverService", lpparam.classLoader);
            XposedBridge.hookAllMethods(cls, "onReceive", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try { SmsBridge.processArguments(param); } catch (Throwable t) { log("S3 err: " + t); }
                }
            });
            log("S3 OK (SmsReceiverService.onReceive) @" + lpparam.packageName);

            XposedBridge.hookAllMethods(cls, "handleSmsMessage", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try { SmsBridge.processArguments(param); } catch (Throwable t) { log("S2 err: " + t); }
                }
            });
            log("S2 OK (handleSmsMessage) @" + lpparam.packageName);

            XposedBridge.hookAllMethods(cls, "handleSmsReceived", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try { SmsBridge.processArguments(param); } catch (Throwable t) { log("S7 err: " + t); }
                }
            });
            log("S7 OK (handleSmsReceived) @" + lpparam.packageName);
        } catch (Throwable t) {
            log("S2/S3/S7 NOT FOUND @" + lpparam.packageName + ": " + t);
        }

        // 入口二：真正的广播接收器
        hookReceiver(lpparam, "com.android.mms.transaction.SmsReceiver", "S4");
        // S5：ColorOS / 新版 AOSP 的类名是 PrivilegedSmsReceiver（没有 "High" 前缀），
        // 旧版 MIUI 用的是 HighPrivilegedSmsReceiver；两个都挂，命中即用。
        hookReceiver(lpparam, "com.android.mms.transaction.PrivilegedSmsReceiver", "S5");
        hookReceiver(lpparam, "com.android.mms.transaction.HighPrivilegedSmsReceiver", "S5H");
        hookReceiver(lpparam, "com.android.mms.transaction.BeidouSmsReceiver", "S6");

        // v3.1.1 新增：ColorOS（Oplus Mms）侧的短信接收器。
        // 注意：com.android.mms.transaction.SmsReceiver 虽然类存在，但**不在 AndroidManifest 里**，
        // 系统广播不会调用它；manifest 中真正注册的是 com.android.mms.receiver.SmsReceiver。
        // 此前 ColorOS 上真正生效的只有 S8（SmsProvider）+ WAKE 兜底，这里补上正规入口。
        hookReceiver(lpparam, "com.android.mms.receiver.SmsReceiver", "S9");
        hookReceiver(lpparam, "com.android.mms.receiver.SmsDeliverReceiver", "S10");
        hookReceiver(lpparam, "com.oplus.mms.datamodel.SmsReceivedReceiver", "S11");
    }

    /**
     * 荣耀「信息」进程（com.hihonor.mms，v4.1.0）。
     *
     * <p>荣耀独立后短信 App 换了包名，但内核仍是 EMUI 那套 Mms 的延续，
     * 所以接收器类名大概率还叫 {@code com.android.mms.transaction.*}；
     * 独立后又出现过 {@code com.hihonor.mms.*} 的重命名。两族都挂一遍，
     * 找不到的自动跳过——**抓不到也不影响主通道**：S8 挂在 AOSP 的
     * {@code SmsProvider.insert} 上，荣耀同样有这条路径。
     *
     * <p>这里额外补 {@code handleSmsMessage}：EMUI 系把真正的 PDU 解析放在
     * {@code SmsReceiverService} 里，只挂 onReceive 时，某些机型上广播先到
     * Receiver、短信正文却要到 Service 才成形。
     */
    private void hookHonorMms(XC_LoadPackage.LoadPackageParam lpparam) {
        int ok = 0;
        for (int i = 0; i < Honor.MMS_RECEIVER_CANDIDATES.length; i++) {
            String cn = Honor.MMS_RECEIVER_CANDIDATES[i];
            if (hookReceiverQuiet(lpparam, cn, "H" + i)) ok++;
        }
        for (String cn : new String[]{
                "com.android.mms.transaction.SmsReceiverService",
                "com.hihonor.mms.transaction.SmsReceiverService"}) {
            try {
                Class<?> cls = XposedHelpers.findClass(cn, lpparam.classLoader);
                XposedBridge.hookAllMethods(cls, "handleSmsMessage", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try { SmsBridge.processArguments(param); } catch (Throwable t) { log("H-SVC err: " + t); }
                    }
                });
                log("H-SVC OK (handleSmsMessage) " + cn);
                ok++;
            } catch (Throwable t) {
                log("H-SVC NOT FOUND " + cn + ": " + t);
            }
        }
        log("HONOR mms hook done: " + ok + " 个入口 @" + lpparam.packageName);
    }

    /** 同 hookReceiver，但不刷 "NOT FOUND" 噪音（荣耀候选多，逐个报错会淹掉日志） */
    private boolean hookReceiverQuiet(XC_LoadPackage.LoadPackageParam lpparam, String className, String tag) {
        try {
            Class<?> cls = XposedHelpers.findClass(className, lpparam.classLoader);
            XposedBridge.hookAllMethods(cls, "onReceive", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try { SmsBridge.processArguments(param); } catch (Throwable t) { log(tag + " err: " + t); }
                }
            });
            log(tag + " OK (" + className + ") @" + lpparam.packageName);
            return true;
        } catch (Throwable t) {
            log(tag + " 跳过 (" + className + ")：类不存在");
            return false;
        }
    }

    private void hookReceiver(XC_LoadPackage.LoadPackageParam lpparam, String className, String tag) {
        try {
            Class<?> cls = XposedHelpers.findClass(className, lpparam.classLoader);
            XposedBridge.hookAllMethods(cls, "onReceive", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try { SmsBridge.processArguments(param); } catch (Throwable t) { log(tag + " err: " + t); }
                }
            });
            log(tag + " OK (" + className + ") @" + lpparam.packageName);
        } catch (Throwable t) {
            log(tag + " NOT FOUND (" + className + ") @" + lpparam.packageName + ": " + t);
        }
    }

    /**
     * 电话/框架进程：Hook S1（系统级短信广播接收器）
     *
     * v3.1.1：Android 12+ / ColorOS 把短信接收器改成了 InboundSmsHandler 的**内部类**
     * （com.android.internal.telephony.InboundSmsHandler$SmsBroadcastReceiver，
     * 实测存在于 /system/framework/telephony-common.jar），
     * 旧版顶层类 com.android.internal.telephony.SmsBroadcastReceiver 已不存在，
     * 因此此前 S1 在 ColorOS 上必然 NOT FOUND（ColorOS 的 TeleService.apk 里
     * 除语音信箱 VvmSmsReceiver 外没有任何短信接收器，短信接收全在 framework + Mms 侧）。
     * 两个候选都试，命中即挂，互不冲突。
     */
    private void hookTelephony(XC_LoadPackage.LoadPackageParam lpparam) {
        String[] candidates = {
                // Android 12+ / ColorOS：接收器是 InboundSmsHandler 的内部类
                "com.android.internal.telephony.InboundSmsHandler$SmsBroadcastReceiver",
                // 旧版 AOSP / 部分 ROM 的顶层类
                "com.android.internal.telephony.SmsBroadcastReceiver"
        };
        boolean anyHit = false;
        for (String cn : candidates) {
            try {
                Class<?> cls = XposedHelpers.findClass(cn, lpparam.classLoader);
                XposedBridge.hookAllMethods(cls, "onReceive", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try { SmsBridge.processArguments(param); } catch (Throwable t) { log("S1 err: " + t); }
                    }
                });
                log("S1 OK (" + cn + ".onReceive) @" + lpparam.packageName);
                anyHit = true;
            } catch (Throwable t) {
                log("S1 NOT FOUND (" + cn + ") @" + lpparam.packageName + ": " + t);
            }
        }
        if (!anyHit) {
            log("S1 候选全部未命中 @" + lpparam.packageName
                    + "（该 ROM 的短信接收器可能位于别处，请反馈 ROM 与类名）");
        }
    }

    static void log(String msg) {
        try { XposedBridge.log(TAG + ": " + msg); } catch (Throwable ignored) { }
        try { Log.i(TAG, msg); } catch (Throwable ignored) { }
    }
}
