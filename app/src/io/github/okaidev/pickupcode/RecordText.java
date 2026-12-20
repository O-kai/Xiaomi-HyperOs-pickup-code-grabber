package io.github.okaidev.pickupcode;

/**
 * 取件记录显示用的纯文本规则（不依赖 Android，可离线单测）。
 *
 * <p>列表副标题的「来源 · 地点」去重、待办模板的事件时间口径
 * 都是容易悄悄回归的小逻辑，需要能在普通 JVM 上直接验证。
 */
public final class RecordText {

    private RecordText() {
    }

    /**
     * 列表卡片副标题：来源 · 地点 · 时间。
     *
     * <p>地点里已经包含来源（如地点「菜鸟驿站(东营店)」、来源「菜鸟驿站」）时，
     * 不再前置来源，避免出现「菜鸟驿站 · 菜鸟驿站(东营店) · 时间」这种重复；
     * 空值与占位符「—」保持原有显示行为不变。
     */
    public static String metaLine(String source, String place, String timeText) {
        String s = source == null ? "" : source.trim();
        String p = place == null ? "" : place.trim();
        String t = timeText == null ? "" : timeText.trim();
        boolean hideSource = !s.isEmpty() && !"—".equals(s)
                && !p.isEmpty() && !"—".equals(p)
                && p.contains(s);
        StringBuilder sb = new StringBuilder();
        if (!hideSource) sb.append(orDash(s)).append(" · ");
        sb.append(orDash(p)).append(" · ").append(t);
        return sb.toString();
    }

    /**
     * 事件时间口径：事件自带有效时间（> 0）就使用它，且不晚于当前时间；
     * 无事件时间（通知、测试等）回退到当前时间。
     */
    public static long effectiveTime(long eventTime, long now) {
        return eventTime > 0 ? Math.min(eventTime, now) : now;
    }

    private static String orDash(String s) {
        return s == null || s.isEmpty() ? "—" : s;
    }
}
