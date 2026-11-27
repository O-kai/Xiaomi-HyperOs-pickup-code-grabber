package io.github.okaidev.pickupcode;

import java.util.Arrays;
import java.util.List;

/**
 * 系统待办内容的「只补空缺」合并（v4.2.1）。
 *
 * <p>场景：同一取件码先来短信、后来通知。内部取件记录会按 {@code mergeField}
 * 把后到的非空信息合进去；但系统待办命中去重指纹后原来直接跳过，内容停在第一条。
 * 这里让待办也跟着补——但<b>只补空缺</b>，不覆盖已有值，跟内部记录的前后一致。
 *
 * <p>安全边界：只处理我们能可靠解析的默认模板格式
 * {@code 取件码 <code>｜<source>｜<place>｜<time>}。极简（纯码）、自定义模板、
 * 已取件追加文案、任何解析不出的格式一律返回 {@code null}（表示「不要动这条待办」）——
 * 宁可不补，也不猜用户的自定义格式把它改坏。
 */
final class TodoContentMerge {

    private static final String SEP = "｜";
    private static final String PREFIX = "取件码 ";

    /** 结果：要不要写回、写回什么 */
    static final class Result {
        final boolean changed;
        final String content;
        Result(boolean changed, String content) {
            this.changed = changed;
            this.content = content;
        }
    }

    /**
     * 用新消息的 source / place 补旧待办内容的空缺。
     *
     * @param oldContent 待办里已写出的内容
     * @param code       当前取件码（用于确认这条待办确实是同一个码）
     * @param newSource  新消息解析出的来源，可为空
     * @param newPlace   新消息解析出的地点，可为空
     * @return 需要写回时返回 changed=true 与新内容；否则 changed=false
     */
    static Result fill(String oldContent, String code, String newSource, String newPlace) {
        if (oldContent == null || code == null) return new Result(false, null);
        // 已取件/已完成的待办一律不动——ColorOS 便签就是在正文尾部追加「（已取件）」，
        // 不能因为有空缺就把已完成的记录改回去
        if (oldContent.contains("已取件")) return new Result(false, null);
        List<String> parts = Arrays.asList(oldContent.split(SEP, -1));
        // 默认模板恰好 4 段：取件码 X / source / place / time
        if (parts.size() != 4) return new Result(false, null);
        String codePart = parts.get(0).trim();
        if (!codePart.equals(PREFIX + code.trim())) return new Result(false, null);

        String oldSource = parts.get(1).trim();
        String oldPlace = parts.get(2).trim();
        String time = parts.get(3);          // 时间永不改

        String source = blank(oldSource) ? usable(newSource) : oldSource;
        String place = blank(oldPlace) ? usable(newPlace) : oldPlace;

        if (source.equals(oldSource) && place.equals(oldPlace)) {
            return new Result(false, null);   // 没有新信息，不写回
        }
        String merged = codePart + SEP + source + SEP + place + SEP + time;
        return new Result(true, merged);
    }

    /** 空缺：空串、—、-、未知、（无） */
    private static boolean blank(String s) {
        if (s == null) return true;
        String t = s.trim();
        return t.isEmpty() || "—".equals(t) || "-".equals(t)
                || "未知".equals(t) || "（无）".equals(t) || "(无)".equals(t);
    }

    /** 新值可用：非空、非占位符 */
    private static String usable(String s) {
        if (blank(s)) return "";
        String t = s.trim();
        // 占位符不算新信息，别用它去覆盖旧的空缺
        if ("未知".equals(t) || "（无）".equals(t) || "(无)".equals(t)) return "";
        return t;
    }

    private TodoContentMerge() { }
}
