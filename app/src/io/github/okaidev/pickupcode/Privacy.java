package io.github.okaidev.pickupcode;

import android.content.Context;
import android.content.SharedPreferences;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;

/**
 * 日志与诊断元数据的脱敏工具，以及「是否保留来源原文」的唯一开关。
 *
 * <p>默认保留原文：这是「完整信息」展开/全文复制与诊断定位依赖的既有能力。
 * 关闭后的清理能力保留（当前设置页入口暂时隐藏，默认恒为开启）；关闭时立即清理已保存原文，
 * 诊断仍保留阶段、长度与脱敏摘要。
 */
public final class Privacy {
    private static final String PREFS = "pickup_notification";
    private static final String KEY_KEEP_RAW = "privacy_keep_raw";

    private static final Pattern CODE_SHAPE = Pattern.compile("[A-Za-z0-9]{1,4}(?:-[A-Za-z0-9]{1,6}){2,4}");
    private static final Pattern PHONE_SHAPE = Pattern.compile("(?<![A-Za-z0-9])(?:1[3-9]\\d{9}|106\\d{6,})(?![A-Za-z0-9])");

    private Privacy() { }

    static boolean keepRaw(Context ctx) {
        if (ctx == null) return true;
        try {
            return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_KEEP_RAW, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    static void setKeepRaw(Context ctx, boolean on) {
        if (ctx == null) return;
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_KEEP_RAW, on).apply();
        } catch (Throwable ignored) { }
    }

    /** Keep only a short suffix and the length so a code can still be correlated in one report. */
    public static String code(String value) {
        if (value == null || value.trim().isEmpty()) return "(empty)";
        String s = value.trim();
        int keep = Math.min(2, s.length());
        return "<code len=" + s.length() + " …" + s.substring(s.length() - keep) + ">";
    }

    /** Mask phone-like senders and avoid writing arbitrary sender text into logcat. */
    public static String sender(String value) {
        if (value == null || value.trim().isEmpty()) return "(empty)";
        String s = value.trim();
        if (s.matches("\\d{4,}")) {
            return "<sender digits len=" + s.length() + " …"
                    + s.substring(Math.max(0, s.length() - 2)) + ">";
        }
        if (s.length() <= 2) return "<sender len=" + s.length() + ">";
        return "<sender len=" + s.length() + " " + s.charAt(0) + "…"
                + s.charAt(s.length() - 1) + ">";
    }

    /** Paths are intentionally represented by length and a stable short digest only. */
    public static String path(String value) {
        if (value == null || value.trim().isEmpty()) return "(empty)";
        String s = value.trim();
        return "<path len=" + s.length() + " sha=" + digest8(s) + ">";
    }

    /** Exception class is useful for triage. Its message may contain paths, codes or SQL. */
    public static String error(Throwable error) {
        if (error == null) return "(unknown error)";
        String message = error.getMessage();
        return error.getClass().getSimpleName() + "(msgLen="
                + (message == null ? 0 : message.length()) + ")";
    }

    /** Mask code-like and phone-like tokens inside free-form diagnostic strings. */
    public static String redact(String value) {
        if (value == null || value.isEmpty()) return "";
        String s = CODE_SHAPE.matcher(value).replaceAll("<code>");
        return PHONE_SHAPE.matcher(s).replaceAll("<sender>");
    }

    private static String digest8(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(8);
            for (int i = 0; i < 4; i++) out.append(String.format("%02x", bytes[i] & 0xff));
            return out.toString();
        } catch (Exception ignored) {
            return "????????";
        }
    }
}
