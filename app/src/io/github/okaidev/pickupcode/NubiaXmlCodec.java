package io.github.okaidev.pickupcode;

import java.util.ArrayList;

/**
 * Nubia 记事本正文 XML 编解码与条目操作（P2-5 拆分：从 NubiaNotesBackend 独立出来）。
 * 纯字符串/正则操作，不依赖 Android 与 IO，便于单测。
 */
final class NubiaXmlCodec {

    private NubiaXmlCodec() { }

    /**
     * 正文 XML 是否<b>整条</b>都已完成：{@code todo_title_checked="1"} 且没有未勾选的 item。
     *
     * <p>只看 title 不够 —— 按货柜聚合后一条待办里有多个包裹，
     * 只勾了其中一个时整条清掉会把没取的包裹一起丢掉。</p>
     */
    public static boolean allItemsChecked(String xml) {
        if (xml == null || xml.isEmpty()) return false;
        if (!xml.contains("todo_title_checked=\"1\"")) return false;
        return !hasUncheckedItem(xml);
    }

    /** {@code <item>} 上还有没有 {@code checked="0"}（注意别把 todo_title_checked 也算进来） */
    private static final java.util.regex.Pattern UNCHECKED_ITEM =
            java.util.regex.Pattern.compile("<item\\b[^>]*\\bchecked=\"0\"");

    static boolean hasUncheckedItem(String xml) {
        return xml != null && UNCHECKED_ITEM.matcher(xml).find();
    }


    /**
     * 往已有正文 XML 的 {@code <item>} 列表**追加一个条目**（原有条目保持不变）。
     *
     * @return 新的 XML 文本；结构不符（找不到 {@code </nubia-note>}）时返回 null
     */
    public static String addItemToXml(String xml, String newItemText) {
        if (xml == null || xml.isEmpty()) return null;
        int close = xml.lastIndexOf("</nubia-note>");
        if (close < 0) return null;
        String item = "<item type=\"text\" checked=\"0\" content=\""
                + xmlEscape(newItemText == null ? "" : newItemText) + "\" />";
        return xml.substring(0, close) + item + xml.substring(close);
    }

    /** 读取 XML 里所有条目的文本（各 {@code <item>} 的 content 属性），用于判重 */
    public static java.util.List<String> xmlItemTexts(String xml) {
        java.util.List<String> out = new ArrayList<String>();
        if (xml == null) return out;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("<item[^>]*\\bcontent=\"([^\"]*)\"").matcher(xml);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    /**
     * 把正文 XML 里**指定取件码那一个 item** 置为已勾选。
     *
     * <p>为什么不能像早先那样整份 {@code replace("checked=\"0\"", "checked=\"1\"")}：
     * 同货柜的多个包裹被追加进同一条待办后，取一个包裹会把同柜其它包裹一起勾成已完成，
     * 紧接着的清理会把整条隐藏 —— 没取的包裹就丢了。粒度必须是 item。</p>
     *
     * <p>只有当这条待办里**所有** item 都已勾选时，才把 {@code todo_title_checked} 置 1
     * （应用按那个属性决定标题是否显示为已完成）。</p>
     *
     * @return 新的 XML；这条待办里没有该码的 item 时返回 null；已经是完成态时原样返回
     */
    public static String markItemChecked(String xml, String code) {
        if (xml == null || xml.isEmpty()) return null;
        if (code == null || code.trim().isEmpty()) return null;
        java.util.regex.Matcher m = ITEM_TAG.matcher(xml);
        StringBuilder out = new StringBuilder();
        int last = 0;
        boolean matched = false;
        boolean changed = false;
        while (m.find()) {
            String tag = m.group();
            String content = attrOf(tag, "content");
            String text = content == null ? "" : xmlUnescape(content);
            if (text.isEmpty() || !ObsidianBackend.containsCode(text, code)) continue;
            matched = true;
            if ("1".equals(attrOf(tag, "checked"))) continue;   // 这个已经勾了
            out.append(xml, last, m.start()).append(setAttr(tag, "checked", "1"));
            last = m.end();
            changed = true;
        }
        if (!matched) return null;
        if (!changed) return xml;                               // 已经是完成态
        out.append(xml.substring(last));
        String result = out.toString();
        if (!hasUncheckedItem(result)) {
            result = replaceAttrOnce(result, "todo_title_checked", "1");
        }
        return result;
    }

    /** {@code <item ...>} 标签（含自闭合或非自闭合） */
    private static final java.util.regex.Pattern ITEM_TAG =
            java.util.regex.Pattern.compile("<item\\b[^>]*>");

    /**
     * 同码后来消息「只补空缺」：找到含该取件码的 item，只补它 {@code content} 里的
     * 来源 / 地点空缺，**不改已有值、不动时间、不动 checked 状态**。
     *
     * <p>与 {@link TodoContentMerge#fill} 同一套语义：只认默认模板的四段
     * {@code 取件码 X｜来源｜地点｜时间}；解析不出来返回 {@code null}（不改任何东西）。</p>
     *
     * @return 新的 XML；没有可补的空缺时返回 null
     */
    public static String fillBlankInXml(String xml, String code, String newSource, String newPlace) {
        if (xml == null || code == null || code.trim().isEmpty()) return null;
        java.util.regex.Matcher m = ITEM_TAG.matcher(xml);
        int last = 0;
        while (m.find()) {
            String tag = m.group();
            String content = attrOf(tag, "content");
            String text = content == null ? "" : xmlUnescape(content);
            if (text.isEmpty() || !ObsidianBackend.containsCode(text, code)) continue;
            if ("1".equals(attrOf(tag, "checked"))) continue;   // 已勾选的条目不再补空缺
            TodoContentMerge.Result r = TodoContentMerge.fill(text, code, newSource, newPlace);
            if (!r.changed) return null;               // 找到这条了，但没有新信息
            return xml.substring(0, m.start())
                    + setAttr(tag, "content", xmlEscape(r.content))
                    + xml.substring(m.end());
        }
        return null;                                    // 没有该码的 item
    }

    /** 是否存在「含该取件码且仍未勾选」的 item（按单个 item 判断，不用整份 XML contains） */
    public static boolean hasOpenItemForCode(String xml, String code) {
        if (xml == null || code == null || code.trim().isEmpty()) return false;
        java.util.regex.Matcher m = ITEM_TAG.matcher(xml);
        while (m.find()) {
            String tag = m.group();
            if ("1".equals(attrOf(tag, "checked"))) continue;
            String c = attrOf(tag, "content");
            if (c != null && ObsidianBackend.containsCode(xmlUnescape(c), code)) return true;
        }
        return false;
    }

    /** 取标签上某个属性的值（不带引号）；没有该属性返回 null */
    static String attrOf(String tag, String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\b" + java.util.regex.Pattern.quote(name) + "=\"([^\"]*)\"")
                .matcher(tag);
        return m.find() ? m.group(1) : null;
    }

    /** 设置（或补上）标签上某个属性，返回新的标签文本 */
    static String setAttr(String tag, String name, String value) {
        String q = java.util.regex.Pattern.quote(name);
        java.util.regex.Pattern p = java.util.regex.Pattern.compile("\\b" + q + "=\"[^\"]*\"");
        if (p.matcher(tag).find()) {
            return p.matcher(tag).replaceFirst(
                    java.util.regex.Matcher.quoteReplacement(name + "=\"" + value + "\""));
        }
        int slash = tag.lastIndexOf("/>");
        if (slash >= 0) return tag.substring(0, slash) + " " + name + "=\"" + value + "\"" + tag.substring(slash);
        int gt = tag.lastIndexOf('>');
        return gt >= 0 ? tag.substring(0, gt) + " " + name + "=\"" + value + "\"" + tag.substring(gt) : tag;
    }

    /** 只替换第一次出现的根元素属性（用于 {@code todo_title_checked}） */
    static String replaceAttrOnce(String xml, String name, String value) {
        java.util.regex.Pattern p = java.util.regex.Pattern.compile(
                "\\b" + java.util.regex.Pattern.quote(name) + "=\"[^\"]*\"");
        java.util.regex.Matcher m = p.matcher(xml);
        if (!m.find()) return xml;
        return xml.substring(0, m.start()) + name + "=\"" + value + "\"" + xml.substring(m.end());
    }

    /**
     * XML 属性值反转义（与 {@link #xmlEscape} 严格对称）。
     *
     * <p>不反转义就会出现「写入时转义、读出来仍是实体」的错位：
     * 含 {@code &} 或引号的条目文本永远比不中，于是同柜追加会重复插入同一条。</p>
     */
    public static String xmlUnescape(String s) {
        if (s == null) return "";
        // 顺序要紧：&amp; 必须最后还原，否则 &amp;lt; 会被二次解成 <
        String r = s.replace("&#10;", "\n").replace("&#13;", "\r").replace("&#9;", "\t")
                .replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&apos;", "'");
        return r.replace("&amp;", "&");
    }

    /** XML 里是否已有某条目文本（按取件码判重时用**带边界**的匹配） */
    public static boolean xmlHasItemLike(String xml, String needle) {
        if (xml == null || needle == null || needle.isEmpty()) return false;
        String code = ObsidianBackend.firstCode(needle);
        for (String t : xmlItemTexts(xml)) {
            String text = xmlUnescape(t);
            if (!code.isEmpty()) {
                if (ObsidianBackend.containsCode(text, code)) return true;
            } else if (text.contains(needle)) {
                return true;
            }
        }
        return false;
    }


    /**
     * nubia 笔记正文 XML。
     *
     * <p>两种形态（都来自真实样本）：</p>
     * <ul>
     *   <li>普通笔记：{@code <nubia-note todo_title_checked="0"><item type="text" content="…" /></nubia-note>}</li>
     *   <li>待办：{@code <nubia-note todo_title_checked="1"><item type="text" checked="1" content="…" /></nubia-note>}</li>
     * </ul>
     * 待办条目的 {@code checked} 属性就是勾选状态（{@code 1}=已完成）。
     */
    public static String buildNoteXml(String content, boolean isTodo, boolean checked) {
        String c = xmlEscape(content == null ? "" : content);
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>");
        sb.append("<nubia-note todo_title_checked=\"").append(checked ? "1" : "0").append("\">");
        sb.append("<item type=\"text\"");
        if (isTodo) sb.append(" checked=\"").append(checked ? "1" : "0").append("\"");
        sb.append(" content=\"").append(c).append("\" />");
        sb.append("</nubia-note>");
        return sb.toString();
    }

    /** XML 属性值转义（样本里换行是 &#10;） */
    public static String xmlEscape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '"': sb.append("&quot;"); break;
                case '\'': sb.append("&apos;"); break;
                case '\n': sb.append("&#10;"); break;
                case '\r': sb.append("&#13;"); break;
                case '\t': sb.append("&#9;"); break;
                default:
                    if (ch < 0x20) sb.append("&#").append((int) ch).append(';');
                    else sb.append(ch);
            }
        }
        return sb.toString();
    }
}
