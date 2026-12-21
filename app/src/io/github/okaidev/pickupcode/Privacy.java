package io.github.okaidev.pickupcode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Small, dependency-free redaction helpers for logs and diagnostic metadata. */
final class Privacy {
    private Privacy() { }

    /** Keep only a short suffix and the length so a code can still be correlated in one report. */
    static String code(String value) {
        if (value == null || value.trim().isEmpty()) return "(empty)";
        String s = value.trim();
        int keep = Math.min(2, s.length());
        return "<code len=" + s.length() + " …" + s.substring(s.length() - keep) + ">";
    }

    /** Mask phone-like senders and avoid writing arbitrary sender text into logcat. */
    static String sender(String value) {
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
    static String path(String value) {
        if (value == null || value.trim().isEmpty()) return "(empty)";
        String s = value.trim();
        return "<path len=" + s.length() + " sha=" + digest8(s) + ">";
    }

    /** Exception class is useful for triage. Its message may contain paths, codes or SQL. */
    static String error(Throwable error) {
        if (error == null) return "(unknown error)";
        String message = error.getMessage();
        return error.getClass().getSimpleName() + "(msgLen="
                + (message == null ? 0 : message.length()) + ")";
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
