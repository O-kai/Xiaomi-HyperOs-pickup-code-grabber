import io.github.okaidev.pickupcode.NubiaNotesBackend;

import java.lang.reflect.Method;
import java.util.Set;

/**
 * nubia 记事本后端「XML / schema / SQL」纯函数脱机回归（无 Android 运行时、无真实样本）。
 *
 * <p>为什么单独测：nubia 待办的勾选状态只在正文 XML 的 {@code checked} 属性里
 * （db 里没有完成列），分组去重也靠解析 XML 的 {@code <item>}。这几步拼错的表现是
 * 「写进去了但界面不显示 / 同柜重复建条目 / 取一个包裹把同柜的也标完成」，真机上极难定位。
 * 这里用合成 schema、合成 XML 与固定 SQL golden 钉死关键行为。</p>
 *
 * <p>所有正文均为合成占位（{@code 0-0-1234}、{@code XX小区1号柜}），
 * 不含真实取件码、真实地址、真实姓名、真实包名或设备型号。</p>
 */
public class NubiaXmlTest {

    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            pass++;
            System.out.println("PASS  " + name);
        } else {
            fail++;
            System.out.println("FAIL  " + name + (detail == null ? "" : "  -> " + detail));
        }
    }

    private static final String CODE = "0-0-1234";
    private static final String CODE_B = "0-0-5678";
    private static final String PLACE = "XX小区1号柜";
    private static final String TEXT = "取件码 " + CODE + "｜" + PLACE;
    private static final String TEXT_B = "取件码 " + CODE_B + "｜" + PLACE;

    /** 与 buildNoteXml 一致的 XML 声明（手工 golden 夹具复用） */
    private static final String XML_HEAD = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>";

    /** colsOfTable 是包级可见，跨包用反射调用 */
    @SuppressWarnings("unchecked")
    private static Set<String> colsOfTable(String schema, String table) throws Exception {
        Method m = NubiaNotesBackend.class.getDeclaredMethod("colsOfTable", String.class, String.class);
        m.setAccessible(true);
        return (Set<String>) m.invoke(null, schema, table);
    }

    /**
     * 手工 golden 的「一条待办含两个 item」夹具：
     * 第一个 item 是码 A、第二个是码 B，两个都未勾选，整条待办也未完成。
     */
    private static String twoItemXml() {
        return XML_HEAD + "<nubia-note todo_title_checked=\"0\">"
                + "<item type=\"text\" checked=\"0\" content=\"" + TEXT + "\" />"
                + "<item type=\"text\" checked=\"0\" content=\"" + TEXT_B + "\" />"
                + "</nubia-note>";
    }

    public static void main(String[] args) throws Exception {
        // ---------- buildNoteXml：checked 属性必须存在 ----------
        String todoOpen = NubiaNotesBackend.buildNoteXml(TEXT, true, false);
        check("待办 XML 带 todo_title_checked=0",
                todoOpen.contains("todo_title_checked=\"0\""), todoOpen);
        check("待办 XML 带 item checked=0",
                todoOpen.contains("checked=\"0\""), todoOpen);
        check("待办 XML 不含 checked=1",
                !todoOpen.contains("checked=\"1\""), todoOpen);

        String todoDone = NubiaNotesBackend.buildNoteXml(TEXT, true, true);
        check("已取件 XML 带 checked=1",
                todoDone.contains("todo_title_checked=\"1\"")
                        && todoDone.contains("checked=\"1\""), todoDone);

        String notePlain = NubiaNotesBackend.buildNoteXml(TEXT, false, false);
        check("普通笔记 XML 的 item 不带 checked 属性",
                notePlain.contains("<item type=\"text\" content=\"")
                        && !notePlain.contains("type=\"text\" checked=\""), notePlain);

        // ---------- xmlEscape ----------
        String escaped = NubiaNotesBackend.xmlEscape("A&B<C>\"D'E\nF");
        check("xmlEscape &", escaped.contains("&amp;"), escaped);
        check("xmlEscape < >", escaped.contains("&lt;") && escaped.contains("&gt;"), escaped);
        check("xmlEscape 引号", escaped.contains("&quot;") && escaped.contains("&apos;"), escaped);
        check("xmlEscape 换行", escaped.contains("&#10;"), escaped);

        // ---------- xmlUnescape(xmlEscape(s)) 往返 ----------
        String raw = "A&B <C> \"D\" 'E'\nF\tG";
        String roundTrip = NubiaNotesBackend.xmlUnescape(NubiaNotesBackend.xmlEscape(raw));
        check("xmlEscape/xmlUnescape 往返相等", raw.equals(roundTrip), roundTrip);

        // ---------- allItemsChecked：整条都完成才算完成 ----------
        check("allItemsChecked 未完成条目为 false", !NubiaNotesBackend.allItemsChecked(todoOpen), todoOpen);
        check("allItemsChecked 已完成条目为 true", NubiaNotesBackend.allItemsChecked(todoDone), todoDone);
        check("allItemsChecked null 为 false", !NubiaNotesBackend.allItemsChecked(null), "null");
        check("allItemsChecked 空串为 false", !NubiaNotesBackend.allItemsChecked(""), "empty");

        // 回归点：只勾了部分 item 时 title 仍是「未完成」，绝不能当成整条完成
        String partial = XML_HEAD + "<nubia-note todo_title_checked=\"1\">"
                + "<item type=\"text\" checked=\"1\" content=\"" + TEXT + "\" />"
                + "<item type=\"text\" checked=\"0\" content=\"" + TEXT_B + "\" />"
                + "</nubia-note>";
        check("allItemsChecked 只勾了部分 item 必须为 false",
                !NubiaNotesBackend.allItemsChecked(partial), partial);
        // 全部勾完（title 也是 1）才是完成
        String allDone = XML_HEAD + "<nubia-note todo_title_checked=\"1\">"
                + "<item type=\"text\" checked=\"1\" content=\"" + TEXT + "\" />"
                + "<item type=\"text\" checked=\"1\" content=\"" + TEXT_B + "\" />"
                + "</nubia-note>";
        check("allItemsChecked 全部 item 已勾为 true",
                NubiaNotesBackend.allItemsChecked(allDone), allDone);

        // ---------- markItemChecked：只勾中该码那一个 item ----------
        String twoItems = twoItemXml();
        String afterA = NubiaNotesBackend.markItemChecked(twoItems, CODE);
        String expectedAfterA = XML_HEAD + "<nubia-note todo_title_checked=\"0\">"
                + "<item type=\"text\" checked=\"1\" content=\"" + TEXT + "\" />"
                + "<item type=\"text\" checked=\"0\" content=\"" + TEXT_B + "\" />"
                + "</nubia-note>";
        check("markItemChecked 勾中码 A 后整份 XML golden",
                expectedAfterA.equals(afterA), String.valueOf(afterA));
        check("markItemChecked 勾中码 A 后 A 的 checked=1",
                afterA != null && afterA.contains("checked=\"1\" content=\"" + TEXT + "\""),
                String.valueOf(afterA));
        check("markItemChecked 勾中码 A 后 B 仍是 checked=0",
                afterA != null && afterA.contains("checked=\"0\" content=\"" + TEXT_B + "\""),
                String.valueOf(afterA));
        check("markItemChecked 勾中码 A 后 todo_title_checked 仍为 0",
                afterA != null && afterA.contains("todo_title_checked=\"0\""),
                String.valueOf(afterA));

        String afterBoth = NubiaNotesBackend.markItemChecked(afterA, CODE_B);
        String expectedAfterBoth = XML_HEAD + "<nubia-note todo_title_checked=\"1\">"
                + "<item type=\"text\" checked=\"1\" content=\"" + TEXT + "\" />"
                + "<item type=\"text\" checked=\"1\" content=\"" + TEXT_B + "\" />"
                + "</nubia-note>";
        check("markItemChecked 再勾码 B 后整份 XML golden",
                expectedAfterBoth.equals(afterBoth), String.valueOf(afterBoth));
        check("markItemChecked 两条都勾完 todo_title_checked=1",
                afterBoth != null && afterBoth.contains("todo_title_checked=\"1\""),
                String.valueOf(afterBoth));
        check("markItemChecked 全部勾完时 allItemsChecked 为 true",
                NubiaNotesBackend.allItemsChecked(afterBoth), String.valueOf(afterBoth));

        check("markItemChecked 没有该码返回 null",
                NubiaNotesBackend.markItemChecked(twoItems, "9-9-9999") == null, "9-9-9999");
        String again = NubiaNotesBackend.markItemChecked(afterBoth, CODE);
        check("markItemChecked 已完成条目重复调用原样返回",
                afterBoth != null && afterBoth.equals(again), String.valueOf(again));
        check("markItemChecked null XML 返回 null",
                NubiaNotesBackend.markItemChecked(null, CODE) == null, "null xml");
        check("markItemChecked 空码返回 null",
                NubiaNotesBackend.markItemChecked(twoItems, "") == null, "empty code");

        // 带边界：4-9626 是 16-4-9626 的子串，不能把隔壁包裹勾成已取
        String nestedCodeXml = XML_HEAD + "<nubia-note todo_title_checked=\"0\">"
                + "<item type=\"text\" checked=\"0\" content=\"取件码 16-4-9626｜" + PLACE + "\" />"
                + "</nubia-note>";
        check("markItemChecked 带边界：4-9626 不命中 16-4-9626 的 item",
                NubiaNotesBackend.markItemChecked(nestedCodeXml, "4-9626") == null, nestedCodeXml);
        check("markItemChecked 带边界：16-4-9626 命中自己的 item",
                NubiaNotesBackend.markItemChecked(nestedCodeXml, "16-4-9626") != null, nestedCodeXml);

        // ---------- safeXmlName：进 root 命令前必须过白名单 ----------
        check("safeXmlName 接受合法文件名",
                NubiaNotesBackend.safeXmlName("abc123_1700000000.xml"), "abc123_1700000000.xml");
        check("safeXmlName 拒绝分号注入",
                !NubiaNotesBackend.safeXmlName("a.xml;reboot"), "a.xml;reboot");
        check("safeXmlName 拒绝父目录穿越",
                !NubiaNotesBackend.safeXmlName("../x.xml"), "../x.xml");
        check("safeXmlName 拒绝命令替换",
                !NubiaNotesBackend.safeXmlName("a.xml$(id)"), "a.xml$(id)");
        check("safeXmlName 拒绝反引号",
                !NubiaNotesBackend.safeXmlName("a`.xml"), "a`.xml");
        check("safeXmlName 拒绝空串",
                !NubiaNotesBackend.safeXmlName(""), "empty");
        check("safeXmlName 拒绝非 xml 后缀",
                !NubiaNotesBackend.safeXmlName("a.txt"), "a.txt");
        check("safeXmlName 拒绝 null",
                !NubiaNotesBackend.safeXmlName(null), "null");

        // ---------- parseCleanupRows：文件名过白名单 ----------
        java.util.List<String[]> okRows = NubiaNotesBackend.parseCleanupRows("12|ok.xml\n");
        check("parseCleanupRows 合法行通过",
                okRows.size() == 1 && "12".equals(okRows.get(0)[0]) && "ok.xml".equals(okRows.get(0)[1]),
                String.valueOf(okRows.size()));
        java.util.List<String[]> badRows = NubiaNotesBackend.parseCleanupRows("12|bad.xml;rm -rf /\n");
        check("parseCleanupRows 过滤注入文件名", badRows.isEmpty(), "size=" + badRows.size());
        java.util.List<String[]> mixedRows = NubiaNotesBackend.parseCleanupRows(
                "12|ok.xml\n13|bad.xml;rm -rf /\n__PICKUP_END__\n");
        check("parseCleanupRows 混合输入只留合法行",
                mixedRows.size() == 1 && "12".equals(mixedRows.get(0)[0]),
                "size=" + mixedRows.size());
        check("parseCleanupRows null 返回空列表",
                NubiaNotesBackend.parseCleanupRows(null).isEmpty(), "null");

        // ---------- softDeleteSql：软删除，不是 DELETE ----------
        java.util.List<String> ids = new java.util.ArrayList<String>();
        ids.add("12");
        ids.add("abc");
        ids.add("13; DROP TABLE notes");
        String delSql = NubiaNotesBackend.softDeleteSql(ids);
        check("softDeleteSql 产出 UPDATE notes SET deleted=1",
                delSql != null && delSql.contains("UPDATE notes SET deleted=1"), String.valueOf(delSql));
        check("softDeleteSql 不含 DELETE FROM",
                delSql != null && !delSql.contains("DELETE FROM"), String.valueOf(delSql));
        check("softDeleteSql 只保留合法 id 并带 classify 约束",
                delSql != null && delSql.contains("_id=12 AND classify=-10000")
                        && !delSql.contains("abc") && !delSql.contains("DROP"),
                String.valueOf(delSql));
        check("softDeleteSql 全部非法返回 null",
                NubiaNotesBackend.softDeleteSql(java.util.Arrays.asList("abc", "")) == null, "abc");
        check("softDeleteSql 空列表返回 null",
                NubiaNotesBackend.softDeleteSql(new java.util.ArrayList<String>()) == null, "empty");
        check("softDeleteSql null 返回 null",
                NubiaNotesBackend.softDeleteSql(null) == null, "null");

        // ---------- cleanupDoneQuerySql：归属判据以「号柜」结尾 ----------
        String cleanupSql = NubiaNotesBackend.cleanupDoneQuerySql();
        check("cleanupDoneQuerySql 号柜以结尾匹配",
                cleanupSql.contains("LIKE '%号柜'"), cleanupSql);
        check("cleanupDoneQuerySql 不用前后通配符",
                !cleanupSql.contains("'%号柜%'"), cleanupSql);
        check("cleanupDoneQuerySql 只取待办类且未删除",
                cleanupSql.contains("n.classify=-10000") && cleanupSql.contains("n.deleted=0"), cleanupSql);
        check("cleanupDoneQuerySql 只取 xml 正文",
                cleanupSql.contains("LIKE '%.xml'"), cleanupSql);

        // ---------- buildWrite：SQL golden ----------
        NubiaNotesBackend.WritePlan plan = NubiaNotesBackend.buildWrite(
                "取件码 " + CODE, "1号柜", NubiaNotesBackend.TodoConfig.todoPinned());
        check("buildWrite SQL 含完整列清单",
                plan.sql.contains("INSERT INTO notes (title, content, resource, created, modified, top,"
                        + " classify, deleted, attachment, modify, extra_1, second_title, mode, remind)"),
                plan.sql);
        check("buildWrite classify 为 -10000", plan.sql.contains(", -10000,"), plan.sql);
        check("buildWrite content 列放的是 xml 文件名",
                plan.sql.contains("'" + plan.xmlFileName + "'"), plan.sql);
        check("buildWrite SQL 里不出现正文",
                !plan.sql.contains("取件码 " + CODE), plan.sql);
        check("buildWrite title 列放精简标题",
                plan.sql.contains("VALUES ('1号柜', '"), plan.sql);
        check("buildWrite 文件名过白名单",
                NubiaNotesBackend.safeXmlName(plan.xmlFileName), plan.xmlFileName);
        check("buildWrite 文件名形态 <32hex>_<毫秒>.xml",
                plan.xmlFileName.matches("[0-9a-f]{32}_\\d+\\.xml"), plan.xmlFileName);
        check("buildWrite 待办正文 XML 是未完成态",
                plan.xmlContent.contains("todo_title_checked=\"0\"")
                        && plan.xmlContent.contains("checked=\"0\""), plan.xmlContent);
        check("buildWrite 笔记 classify 为 0",
                NubiaNotesBackend.buildWrite("取件码 " + CODE, "标题",
                        NubiaNotesBackend.TodoConfig.note()).sql.contains(", 0, 0,"),
                NubiaNotesBackend.buildWrite("取件码 " + CODE, "标题",
                        NubiaNotesBackend.TodoConfig.note()).sql);

        // ---------- addItemToXml + xmlHasItemLike：分组去重 ----------
        String grouped = NubiaNotesBackend.addItemToXml(todoOpen, "同柜第二个 " + CODE);
        check("addItemToXml 生成第二个 item",
                grouped != null && grouped.contains("checked=\"0\"") && grouped.contains(CODE),
                String.valueOf(grouped));
        // 原 item 仍在（不覆盖）
        check("addItemToXml 保留原 item",
                grouped.contains("content=\"" + NubiaNotesBackend.xmlEscape(TEXT) + "\""),
                grouped);
        check("xmlHasItemLike 命中原码", NubiaNotesBackend.xmlHasItemLike(grouped, CODE), grouped);
        check("xmlHasItemLike 未命中", !NubiaNotesBackend.xmlHasItemLike(grouped, "9-9-9999"), grouped);
        check("xmlHasItemLike 结构错误 XML 返回 false",
                !NubiaNotesBackend.xmlHasItemLike("not-xml", CODE), "not-xml");
        check("addItemToXml 结构错误返回 null",
                NubiaNotesBackend.addItemToXml("not-xml", CODE) == null, "not-xml");

        // ---------- parseXmlFileName ----------
        String xmlName = "abc123def456_1700000000000.xml";
        check("parseXmlFileName 取合法文件名",
                xmlName.equals(NubiaNotesBackend.parseXmlFileName("uid=0(root)\n" + xmlName + "\n__PICKUP_END__")),
                NubiaNotesBackend.parseXmlFileName("uid=0(root)\n" + xmlName));
        check("parseXmlFileName 拒绝对路径",
                NubiaNotesBackend.parseXmlFileName("/data/user/0/x/files/a.xml") == null,
                "absolute path");
        check("parseXmlFileName 无 xml 返回 null",
                NubiaNotesBackend.parseXmlFileName("noise\nno-file-here") == null, "noise");
        check("parseXmlFileName 过滤注入文件名后返回 null",
                NubiaNotesBackend.parseXmlFileName("12|bad.xml;rm -rf /") == null, "injection");

        // ---------- colsOfTable：合成 schema，不用真实数据 ----------
        String schema = "CREATE TABLE notes (_id INTEGER PRIMARY KEY, title TEXT, content TEXT,"
                + " classify INTEGER DEFAULT 0, top INTEGER, deleted INTEGER NOT NULL DEFAULT 0,"
                + " extra_1 INTEGER NOT NULL DEFAULT 0, second_title TEXT);";
        Set<String> cols = colsOfTable(schema, "notes");
        check("colsOfTable 解析出列",
                cols.contains("_id") && cols.contains("title") && cols.contains("content")
                        && cols.contains("classify") && cols.contains("top") && cols.contains("deleted"),
                String.valueOf(cols));
        check("colsOfTable 跳过 PRIMARY KEY 约束", !cols.contains("PRIMARY"), String.valueOf(cols));
        check("colsOfTable 大小写不敏感",
                colsOfTable(schema, "NOTES").contains("title"), String.valueOf(colsOfTable(schema, "NOTES")));
        check("colsOfTable 未知表返回空", colsOfTable(schema, "missing_table").isEmpty(), "missing");

        // ---------- fillBlankInXml：同码后来消息「只补空缺」（v4.2.1 语义） ----------
        // 夹具：来源空缺（两个 ｜ 之间为空），地点已有，时间已有，checked 未完成
        String fbXml = XML_HEAD
                + "<nubia-note todo_title_checked=\"0\"><item type=\"text\" checked=\"0\" content=\""
                + "取件码 " + CODE + "｜｜" + PLACE + "｜2026-10-04 14:22\" /></nubia-note>";
        String fbMerged = NubiaNotesBackend.fillBlankInXml(fbXml, CODE, "菜鸟驿站", PLACE);
        check("fillBlankInXml 补上空缺的来源",
                fbMerged != null && fbMerged.contains("取件码 " + CODE + "｜菜鸟驿站｜" + PLACE + "｜2026-10-04 14:22"),
                String.valueOf(fbMerged));
        check("fillBlankInXml 保留 checked 未完成",
                fbMerged != null && fbMerged.contains("checked=\"0\"")
                        && fbMerged.contains("todo_title_checked=\"0\""), String.valueOf(fbMerged));
        check("fillBlankInXml 只改一个 item（其余结构不变）",
                fbMerged != null
                        && fbMerged.startsWith(XML_HEAD)
                        && fbMerged.endsWith("</nubia-note>"), String.valueOf(fbMerged));

        // 已有来源 → 不覆盖，返回 null
        String fbXmlFull = XML_HEAD
                + "<nubia-note todo_title_checked=\"0\"><item type=\"text\" checked=\"0\" content=\""
                + "取件码 " + CODE + "｜顺丰｜" + PLACE + "｜2026-10-04 14:22\" /></nubia-note>";
        check("fillBlankInXml 不覆盖已有值",
                NubiaNotesBackend.fillBlankInXml(fbXmlFull, CODE, "菜鸟驿站", "别的柜") == null, "");

        // 没有该码 → null
        check("fillBlankInXml 没有该码返回 null",
                NubiaNotesBackend.fillBlankInXml(fbXml, "9-9-9999", "菜鸟驿站", PLACE) == null, "");

        // 自定义模板（段数不对）→ null
        String fbXmlCustom = XML_HEAD
                + "<nubia-note todo_title_checked=\"0\"><item type=\"text\" checked=\"0\" content=\""
                + "自定义 " + CODE + " 放门口\" /></nubia-note>";
        check("fillBlankInXml 自定义模板不动",
                NubiaNotesBackend.fillBlankInXml(fbXmlCustom, CODE, "菜鸟驿站", "") == null, "");


        // ---------- 本轮审计修复的回归断言 ----------
        String auditTwoItems = XML_HEAD
                + "<nubia-note todo_title_checked=\"0\">"
                + "<item type=\"text\" checked=\"0\" content=\"取件码 " + CODE + "｜菜鸟驿站｜" + PLACE + "\" />"
                + "<item type=\"text\" checked=\"1\" content=\"取件码 " + CODE_B + "｜菜鸟驿站｜" + PLACE + "\" />"
                + "</nubia-note>";

        // 1) 按单个 item 判重：未勾选的同码 → true
        check("hasOpenItemForCode 命中未勾选的 item",
                NubiaNotesBackend.hasOpenItemForCode(auditTwoItems, CODE), auditTwoItems);

        // 2) 只有已勾选的同码 → false
        check("hasOpenItemForCode 忽略已勾选的 item",
                !NubiaNotesBackend.hasOpenItemForCode(auditTwoItems, CODE_B), auditTwoItems);

        // 3) fillBlankInXml 不补已勾选 item
        check("fillBlankInXml 跳过 checked=1 的 item",
                NubiaNotesBackend.fillBlankInXml(auditTwoItems, CODE_B, "别的来源", "别的柜") == null,
                auditTwoItems);

        // 4) setAttr 替换值含 \$ / \\ 不抛异常（Matcher.quoteReplacement）
        try {
            java.lang.reflect.Method sm = NubiaNotesBackend.class.getDeclaredMethod(
                    "setAttr", String.class, String.class, String.class);
            sm.setAccessible(true);
            String tag = "<item type=\"text\" checked=\"0\" content=\"old\" />";
            String replaced = (String) sm.invoke(null, tag, "content", "a\\$b");
            check("setAttr 对反斜杠与美元符号安全",
                    replaced != null && replaced.contains("a\\$b"), String.valueOf(replaced));
        } catch (Throwable t) {
            check("setAttr 对反斜杠与美元符号安全", false, String.valueOf(t));
        }
        System.out.println();
        System.out.println("TOTAL pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
