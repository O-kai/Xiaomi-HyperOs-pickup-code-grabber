package io.github.okaidev.pickupcode;

import android.os.Build;

/**
 * 魅族 Flyme 适配（社区补丁 v4.3.0-meizu）。
 *
 * <p>定位与 {@link Honor} 同级：只放 ROM 常量与判定，不放业务逻辑。
 *
 * <p>为什么 Flyme 只需要很小的改动：
 * <ul>
 *   <li>通知抓取钩的是 {@code com.android.server.notification.NotificationManagerService
 *       .enqueueNotificationInternal}，这是 AOSP 原类，Flyme 同样有；</li>
 *   <li>短信兜底钩的是 {@code com.android.providers.telephony.SmsProvider.insert}，
 *       与 ROM 无关（荣耀那条路也是靠它）；</li>
 *   <li>短信 App 的类名 {@code com.android.mms.transaction.*} 在 Flyme 上沿用 AOSP 命名。</li>
 * </ul>
 *
 * <p>真正缺的只有三样：短信/电话进程的包名白名单、桌面包名、以及待办写入后端。
 * 待办这块不做猜测——Flyme 备忘录库结构没有实测，宁可只写模块内部记录，
 * 也不把 SQL 写到不存在的库上（宁可少一个功能，不要一个会静默丢数据的后端）。
 */
final class Flyme {

    /** Flyme「信息」。多数版本沿用 com.android.mms，这两个是部分版本/定制版的包名。 */
    static final String PKG_MMS = "com.meizu.mms";
    static final String PKG_MMS_ALT = "com.meizu.flyme.mms";
    /** Flyme 电话（部分版本与 com.android.phone 并存） */
    static final String PKG_PHONE = "com.meizu.phone";
    /** Flyme 桌面 */
    static final String PKG_LAUNCHER = "com.meizu.flyme.launcher";
    /** Flyme 备忘录（只用于诊断展示，写入未适配） */
    static final String PKG_NOTE = "com.meizu.notepaper";

    private Flyme() { }

    static boolean isMmsApp(String pkg) {
        return PKG_MMS.equals(pkg) || PKG_MMS_ALT.equals(pkg);
    }

    static boolean isPhone(String pkg) {
        return PKG_PHONE.equals(pkg);
    }

    private static String prop(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Object v = sp.getMethod("get", String.class).invoke(null, key);
            return v instanceof String ? (String) v : "";
        } catch (Throwable t) {
            return "";
        }
    }

    /** Flyme 版本号，如 "12.5.0.0A"；非魅族设备返回空串 */
    static String version() {
        String[] keys = {"ro.build.version.flyme", "ro.flyme.version", "ro.meizu.build.flyme"};
        for (String k : keys) {
            String v = prop(k);
            if (v != null && !v.isEmpty()) return v;
        }
        return "";
    }

    static boolean isFlyme() {
        if (!version().isEmpty()) return true;
        String d = Build.DISPLAY == null ? "" : Build.DISPLAY.toLowerCase(java.util.Locale.ROOT);
        String m = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase(java.util.Locale.ROOT);
        return d.contains("flyme") || m.contains("meizu") || m.contains("mblu");
    }
}
