package io.github.okaidev.pickupcode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 组合场景回归：数据形态边界 D3–D13（来源 test/COMBO_TEST_DESIGN.md）。
 *
 * <p>这些场景覆盖「有码无地点、超长码、2 位码、特殊字符、LIKE 子串、超长正文、
 * 语义排除、跨天时间、500 条去重淘汰、便签 HTML 转义」，全部在普通 JVM 上跑，不依赖真机。
 */
public class ComboDataShapeTest {

    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            pass++;
            System.out.println("  ok   " + name + (detail == null ? "" : " -> " + detail));
        } else {
            fail++;
            System.out.println("  FAIL " + name + (detail == null ? "" : " -> " + detail));
        }
    }

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(s);
        return sb.toString();
    }

    public static void main(String[] args) {
        PickupExtractor.init(null);
        run();
        System.out.println("ComboDataShapeTest: PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }

    public static void run() {
        // ---------- D3：有码但地点提不到 ----------
        String d3Body = "【菜鸟驿站】取件码12-3-4567，请及时取件";
        String place = PickupExtractor.extractPlace(null, d3Body);
        String content = TodoContent.buildContent(TodoContent.MODE_FULL, "",
                "12-3-4567", "菜鸟驿站", place, "2026-12-31 00:00");
        check("D3 无地点占位为 —", "—".equals(place), place);
        check("D3 完整模板保留占位", content.contains("｜—｜"), content);
        check("D3 标题在首个｜前截断", "取件码 12-3-4567".equals(TodoContent.buildTitle("12-3-4567", content)),
                TodoContent.buildTitle("12-3-4567", content));

        // ---------- D4：超长码（>20 字符） ----------
        ExtractorRules rules = ExtractorRules.createDefault();
        rules.compile();
        String longDash = "123456-123456-123456-123456"; // 27 字符，4 段
        boolean shapeMatch = rules.patternDashShape.matcher(longDash).matches();
        boolean valid = PickupExtractor.validCode(rules, longDash);
        check("D4 超长横线串形状可匹配", shapeMatch, longDash.length() + " chars");
        check("D4 validCode 统一 20 字符上限拒绝", !valid, "valid=" + valid + "（规则边界：不会写入错误记录）");
        check("D4 20 字符内横线码正常通过",
                PickupExtractor.validCode(rules, "12-3-4567"), "12-3-4567");

        // ---------- D5：多段横线码 5-5-9-13 ----------
        List<String> d5 = PickupExtractor.extract(null, "【某驿站】取件码5-5-9-13，请到柜取件");
        check("D5 多段横线码提取", d5.contains("5-5-9-13"), String.valueOf(d5));

        // ---------- D6：纯数字 2 位丢、3-9 位收 ----------
        List<String> d6short = PickupExtractor.extract(null, "【某驿站】取件码12已生成");
        List<String> d6ok = PickupExtractor.extract(null, "【某驿站】取件码123已生成");
        check("D6 2 位纯数字不提取", d6short.isEmpty(), String.valueOf(d6short));
        check("D6 3 位纯数字正常提取", d6ok.contains("123"), String.valueOf(d6ok));

        // ---------- D7：特殊字符 SQL 转义安全 ----------
        String nasty = "a'b\\c\nd\"e😀";
        String esc = TodoContent.escape(nasty);
        check("D7 单引号翻倍", esc.contains("a''b"), esc);
        check("D7 反斜杠/换行/双引号/emoji 保持原样",
                esc.contains("\\c") && esc.contains("\n") && esc.contains("\"e😀"), esc);
        check("D7 NUL 被移除", !TodoContent.escape("a\0b").contains("\0"), "NUL stripped");

        // ---------- D8：LIKE 子串误命中 ----------
        String clause = TodoMatch.legacyClause("text", "2-2-75");
        check("D8 不再使用 LIKE 子串匹配", !clause.toUpperCase().contains("LIKE"), clause);
        check("D8 精确/前缀匹配 2-2-75",
                clause.contains("='2-2-75'") && clause.contains("substr(text,1,"), clause);
        check("D8 非法码返回 0 条件", "0".equals(TodoMatch.legacyClause("text", "取")), "0");
        check("D8 Obsidian 边界判重不命中子串",
                !ObsidianBackend.containsCode("取件码 12-2-7508", "2-2-75"), "12-2-7508");

        // ---------- D9：超长正文 ----------
        check("D9 正文上限 4096", PickupExtractor.MAX_BODY_CHARS == 4096, "MAX_BODY_CHARS");
        check("D9 clipBody 截断", PickupExtractor.clipBody(repeat("x", 5000)).length() == 4096, "len=4096");
        List<String> d9front = PickupExtractor.extract(null,
                "【菜鸟】取件码12-3-4567 " + repeat("x", 5000));
        List<String> d9tail = PickupExtractor.extract(null,
                repeat("x", 5000) + " 【菜鸟】取件码12-3-4567");
        check("D9 上限内前段仍可提取", d9front.contains("12-3-4567"), String.valueOf(d9front));
        check("D9 超出上限的后段不参与", d9tail.isEmpty(), String.valueOf(d9tail));

        // ---------- D10：语义排除（码后紧跟 号/个/件/单/天/元） ----------
        List<String> d10bad = PickupExtractor.extract(null, "【菜鸟】取件码284号格口，请取件");
        List<String> d10good = PickupExtractor.extract(null, "【菜鸟】取件码12-3-4567，请取件");
        check("D10 号/格口紧跟时按既有语义排除", d10bad.isEmpty(), String.valueOf(d10bad));
        check("D10 正常分隔的真码仍提取", d10good.contains("12-3-4567"), String.valueOf(d10good));
        check("D10 真码带标点不被误杀",
                PickupExtractor.extract(null, "【丰巢】您的取件码72778已生成").contains("72778"), "72778");

        // ---------- D11：跨天/跨月/跨年（事件时间口径） ----------
        long dec31 = 1798732799000L; // 2026-12-31 23:59:59 +08:00 附近
        long jan01 = dec31 + 2_000L;
        check("D11 跨年事件保留事件时间", RecordText.effectiveTime(dec31, jan01) == dec31,
                RecordText.effectiveTime(dec31, jan01) + "");
        check("D11 未来事件时间钳到当前", RecordText.effectiveTime(jan01, dec31) == dec31,
                RecordText.effectiveTime(jan01, dec31) + "");
        check("D11 无事件时间回退当前", RecordText.effectiveTime(0L, jan01) == jan01, "now");
        check("D11 跨年模板按事件时间格式化",
                TodoContent.buildContent(TodoContent.MODE_FULL, "", "12-3-4567",
                        "菜鸟", "驿站", "2026-12-31 23:59").contains("2026-12-31 23:59"), "time");

        // ---------- D12：500 条去重上限（按插入序淘汰最旧） ----------
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < 501; i++) seen.add("code" + i + "|2026-12-31");
        TodoContent.trimSeen(seen, 500);
        check("D12 上限保留 500 条", seen.size() == 500, "size=" + seen.size());
        check("D12 淘汰最旧指纹", !seen.contains("code0|2026-12-31"), "oldest evicted");
        check("D12 保留最新指纹", seen.contains("code500|2026-12-31"), "newest kept");
        List<String> order = new ArrayList<>(seen);
        check("D12 顺序保持插入序", order.get(0).startsWith("code1|")
                && order.get(order.size() - 1).startsWith("code500|"), "order");

        // ---------- D13：ColorOS 便签 raw_text 是 HTML，正文必须转义 ----------
        String evil = "取件码 12-3-4567｜<script>alert('x')</script>｜A&B";
        String noteSql = NotesBackend.insertSqlOf(NotesBackend.BACKEND_COLOROS_NOTE, evil, "取件码 12-3-4567");
        check("D13 便签 raw_text 转义标签与 &",
                noteSql != null && noteSql.contains("&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt;")
                        && noteSql.contains("A&amp;B"), "escaped");
        check("D13 便签 text 列仍保留纯文本",
                noteSql != null && noteSql.contains("<script>alert(''x'')</script>"), "plain text");
        check("D13 htmlEscape 空值安全", "".equals(NotesBackend.htmlEscape(null)), "empty");
        check("D13 纯横线串被 isValidCode 拒绝", !TodoContent.isValidCode("---"), "reject ---");
        check("D13 纯数字码仍合法", TodoContent.isValidCode("72778"), "72778");
    }
}
