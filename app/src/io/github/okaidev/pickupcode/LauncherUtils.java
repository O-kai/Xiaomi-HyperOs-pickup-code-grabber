package io.github.okaidev.pickupcode;

import android.content.Context;

/**
 * LauncherActivity 的纯工具方法（P2-5 拆分：从巨型 UI 类独立出来，便于单测与复用）。
 */
final class LauncherUtils {

    private LauncherUtils() { }

    static boolean hasScopeToken(String missing, String pkg) {
        if (missing == null) return false;
        for (String p : missing.split("、")) {
            if (pkg.equals(p.trim())) return true;
        }
        return false;
    }

    /** 包名转成人话；认不出的原样显示，总比不提示强 */
    static String friendlyScopeName(String pkg) {
        if ("system".equals(pkg)) return "系统框架（置顶那一项，带推荐标记）";
        if ("android".equals(pkg)) return "Android 系统应用（不能替代系统框架）";
        if ("com.android.phone".equals(pkg)) return "电话";
        if ("com.android.mms".equals(pkg)) return "短信";
        if ("com.android.messaging".equals(pkg)
                || "com.google.android.apps.messaging".equals(pkg)) return "短信";
        if (Honor.PKG_MMS.equals(pkg)) return "信息（荣耀）";
        if ("com.android.providers.telephony".equals(pkg)) return "电话和短信存储";
        if ("com.miui.home".equals(pkg)) return "系统桌面";
        if ("com.hihonor.home".equals(pkg)) return "系统桌面（荣耀）";
        if (pkg != null && (pkg.contains("launcher") || pkg.endsWith(".home"))) {
            return "系统桌面";
        }
        if (NotesBackend.PKG_XIAOMI.equals(pkg)) return "小米笔记";
        if (NotesBackend.PKG_COLOROS_NOTE.equals(pkg)) return "ColorOS 便签";
        return pkg;
    }

    static String sysProp(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            return (String) sp.getMethod("get", String.class).invoke(null, key);
        } catch (Throwable t) {
            return "";
        }
    }

    static boolean isPackageInstalled(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            ctx.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    static String backendAppName(String value) {
        if (NotesBackend.BACKEND_XIAOMI.equals(value)) return "小米笔记";
        if (NotesBackend.BACKEND_HONOR_TODO.equals(value)) return "荣耀日历";
        if (NotesBackend.BACKEND_COLOROS_TODO.equals(value)) return "ColorOS 日历";
        if (NotesBackend.BACKEND_COLOROS_NOTE.equals(value)) return "ColorOS 便签";
        if (NotesBackend.BACKEND_OBSIDIAN.equals(value)) return "Obsidian";
        if (NotesBackend.BACKEND_NUBIA.equals(value)) return "nubia 记事本";
        if (NotesBackend.BACKEND_VIVO_TODO.equals(value)) return "vivo 待办";
        return "";
    }

    static String shortName(String backend) {
        if (NotesBackend.BACKEND_XIAOMI.equals(backend)) return "小米笔记待办";
        if (NotesBackend.BACKEND_HONOR_TODO.equals(backend)) return "日历待办";
        if (NotesBackend.BACKEND_COLOROS_NOTE.equals(backend)) return "便签";
        if (NotesBackend.BACKEND_OBSIDIAN.equals(backend)) return "Obsidian 待办";
        if (NotesBackend.BACKEND_NUBIA.equals(backend)) return "nubia 记事本";
        if (NotesBackend.BACKEND_VIVO_TODO.equals(backend)) return "vivo 待办";
        return "日历待办";
    }

    static boolean isEmoji(int cp) {
        return (cp >= 0x1F000 && cp <= 0x1FAFF) || (cp >= 0x2600 && cp <= 0x27BF)
                || (cp >= 0x2B00 && cp <= 0x2BFF) || cp == 0x2705 || cp == 0x274C;
    }

    static String stripLeadingEmoji(String s) {
        if (s == null || s.isEmpty()) return "";
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            if (isEmoji(cp) || cp == 0xFE0F) i += Character.charCount(cp);
            else break;
        }
        String rest = s.substring(i);
        while (rest.startsWith(" ") || rest.startsWith("\u3000")) rest = rest.substring(1);
        return rest;
    }

    static String renderTemplate(String tpl, String code, String source, String place, String time) {
        if (tpl == null || tpl.isEmpty()) return "（空模板）";
        return tpl.replace("{code}", code).replace("{source}", source)
                .replace("{place}", place).replace("{time}", time);
    }

    static String modeLabel(int mode) {
        if (mode == TodoWriter.MODE_MIN) return "极简";
        if (mode == TodoWriter.MODE_CUSTOM) return "自定义";
        return "完整";
    }

    static int indexOfMode(int mode) {
        if (mode == TodoWriter.MODE_MIN) return 0;
        if (mode == TodoWriter.MODE_CUSTOM) return 2;
        return 1;
    }
}
