package io.github.okaidev.pickupcode;

import android.util.Log;
import io.github.libxposed.api.XposedModule;
import java.util.Set;

/** Modern API 102 entry. Each target is installed once per process/classloader. */
public final class XposedEntry extends XposedModule {
    private final java.util.Map<ClassLoader, Set<String>> installed = new java.util.IdentityHashMap<>();
    private String processName;
    private boolean systemServer;
    private static int hookAttempts;
    private static int hookOk;

    @Override public void onModuleLoaded(ModuleLoadedParam param) {
        processName = param.getProcessName();
        systemServer = param.isSystemServer();
        ModuleLog.framework = message -> log(Log.INFO, "PICKUPDEBUG", message);
        HookRuntime.init(this);
        try { HookConfig.attach(getRemotePreferences(HookConfig.GROUP)); }
        catch (Throwable t) { ModuleLog.log("Framework preferences unavailable: " + t.getClass().getSimpleName()); }
        if (!systemServer) {
            try { HookRuntime.captureApplication(); }
            catch (Throwable t) { ModuleLog.log("Application context hook failed: " + t.getClass().getSimpleName()); }
        }
        ModuleLog.log("API102 module loaded process=" + processName + " systemServer=" + systemServer);
    }

    @Override public synchronized void onPackageReady(PackageReadyParam param) {
        if (systemServer) return;
        String pkg = param.getPackageName();
        ClassLoader loader = param.getClassLoader();
        if (!isTarget(pkg) || !installed.computeIfAbsent(loader, ignored -> new java.util.HashSet<>()).add(pkg)) return;
        ModuleLog.log("onPackageReady: pkg=" + pkg + " process=" + processName);
        hookAttempts = 0;
        hookOk = 0;
        if (LauncherProbe.supports(pkg)) LauncherProbe.install(param.getApplicationInfo().dataDir, pkg);
        else if (RearHostHook.HOST.equals(pkg)) RearHostHook.install(loader);
        else if (AppParcelData.supports(pkg)) AppParcelHook.install(pkg, loader);
        else if ("com.android.providers.telephony".equals(pkg)) hookSmsProvider(loader);
        else if ("com.android.phone".equals(pkg) || Flyme.isPhone(pkg)) hookTelephony(loader);
        else if (Honor.PKG_MMS.equals(pkg)) hookHonorMms(loader);
        else if (NotesBackend.PKG_XIAOMI.equals(pkg)) XiaomiTodoSortHook.install(loader);
        else if ("com.android.mms".equals(pkg) || "com.oplus.mms".equals(pkg)
                || Flyme.isMmsApp(pkg)) hookMmsApp(loader);
        else if (XposedTargets.packages().contains(pkg)) {
            // 防漏：XposedTargets 新增了可选应用但这里没有对应 Hook 分支时，日志可见。
            ModuleLog.log("onPackageReady: unhandled target " + pkg);
        }
        boolean smsPkg = "com.android.providers.telephony".equals(pkg)
                || "com.android.phone".equals(pkg) || Flyme.isPhone(pkg)
                || "com.android.mms".equals(pkg) || "com.oplus.mms".equals(pkg)
                || Flyme.isMmsApp(pkg) || Honor.PKG_MMS.equals(pkg);
        if (smsPkg) {
            // 轻量心跳：只写一行到轨迹文件；写不进去时静默跳过，不影响 Hook。
            HookTrace.note("hook", pkg, "ok=" + hookOk + "/" + hookAttempts
                    + " proc=" + processName);
        }
    }

    @Override public void onSystemServerStarting(SystemServerStartingParam param) {
        ModuleLog.log("onSystemServerStarting: pkg=system process=" + processName);
        ClassLoader loader = param.getClassLoader();
        hookTelephony(loader);
        NotiHook.install(loader);
        ColorOsProviderWake.install(loader);
        HookTrace.note("hook", "system_server", "telephony+noti installed proc=" + processName);
    }

    /** 与 scope.list 一一对应的目标包（单测强制一致；system_server 用 "system" 单独表示）。 */
    static Set<String> targetPackages() {
        return XposedTargets.packages();
    }

    private static boolean isTarget(String pkg) {
        return XposedTargets.packages().contains(pkg);
    }

    private static int observe(ClassLoader loader, String cls, String method, boolean before,
                               HookRuntime.Observer observer) {
        hookAttempts++;
        try {
            int count = HookRuntime.hookAllMethods(Reflect.findClass(cls, loader), method,
                    before ? HookRuntime.before(observer) : HookRuntime.after(observer));
            ModuleLog.log("SMS hook " + cls + "#" + method + " count=" + count);
            if (count > 0) hookOk++;
            return count;
        } catch (Throwable t) {
            ModuleLog.log("SMS hook unavailable " + cls + "#" + method + ": " + t.getClass().getSimpleName());
            return 0;
        }
    }

    private static void hookSmsProvider(ClassLoader loader) {
        for (String cls : new String[]{"com.android.providers.telephony.SmsProvider",
                "com.android.providers.telephony.MiuiTelephonyProviderImpl"}) {
            observe(loader, cls, "insert", false, (receiver, args, result) -> {
                if (result != null) SmsBridge.processProviderInsert(args);
            });
        }
    }

    private static void hookMmsApp(ClassLoader loader) {
        String service = "com.android.mms.transaction.SmsReceiverService";
        for (String method : new String[]{"onReceive", "handleSmsMessage", "handleSmsReceived"}) {
            observe(loader, service, method, !"onReceive".equals(method),
                    (receiver, args, result) -> SmsBridge.processArguments(args));
        }
        for (String cls : new String[]{"com.android.mms.transaction.SmsReceiver",
                "com.android.mms.transaction.PrivilegedSmsReceiver",
                "com.android.mms.transaction.HighPrivilegedSmsReceiver",
                "com.android.mms.transaction.BeidouSmsReceiver",
                "com.android.mms.receiver.SmsReceiver", "com.android.mms.receiver.SmsDeliverReceiver",
                "com.oplus.mms.datamodel.SmsReceivedReceiver"}) receiver(loader, cls);
    }

    private static void hookHonorMms(ClassLoader loader) {
        for (String cls : Honor.MMS_RECEIVER_CANDIDATES) receiver(loader, cls);
        for (String cls : new String[]{"com.android.mms.transaction.SmsReceiverService",
                "com.hihonor.mms.transaction.SmsReceiverService"}) {
            observe(loader, cls, "handleSmsMessage", true,
                    (receiver, args, result) -> SmsBridge.processArguments(args));
        }
    }

    private static void hookTelephony(ClassLoader loader) {
        receiver(loader, "com.android.internal.telephony.InboundSmsHandler$SmsBroadcastReceiver");
        receiver(loader, "com.android.internal.telephony.SmsBroadcastReceiver");
    }

    private static void receiver(ClassLoader loader, String cls) {
        observe(loader, cls, "onReceive", false, (receiver, args, result) -> SmsBridge.processArguments(args));
    }
}
