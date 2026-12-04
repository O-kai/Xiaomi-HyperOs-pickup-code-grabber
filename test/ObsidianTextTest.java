import io.github.okaidev.pickupcode.ObsidianBackend;

/**
 * Obsidian 后端纯文本函数的脱机回归（无 Android 运行时、无真实样本）。
 *
 * <p>为什么单独测这些函数：Obsidian 后端「写待办」= 往 .md 追加一行，
 * 「已取件」= 把 {@code - [ ]} 改成 {@code - [x]}，
 * 「清理」= 删已完成行。这几步全是字符串处理，一旦写错就会**静默丢条目**
 * （例如把用户自己写的 {@code - [x] 买菜} 一起删掉，或误删还带未完成子任务的父任务），
 * 而且真机上很难复现。这里用合成文本钉死。</p>
 *
 * <p>覆盖点：
 * <ol>
 *   <li>{@code buildTaskLine}：前缀、emoji、due、标签拼接、换行折叠；</li>
 *   <li>{@code normalizeTags}：# 前缀去重、空格/标点过滤；</li>
 *   <li>{@code containsCode} / {@code markDoneInText}：带边界匹配（4-9626 不命中 16-4-9626）；</li>
 *   <li>{@code purgeDone}：只删本模块写的已完成行，用户自己的 {@code - [x]} 不动；
 *       已完成父任务若还有未完成子任务 → 不删、翻回 {@code - [ ]}；</li>
 *   <li>{@code groupTask}：父任务在顶层、以标题开头即可（允许被补 due/tags），子任务两空格缩进、同码不重复；</li>
 *   <li>{@code extractLockerLabel}：从合成地点里提「几号柜」/ 格口号，且不误判 A3栋 / T2 / 占位符；</li>
 *   <li>{@code mustRefuseWrite}：读不到内容但文件存在时必须拒绝写入。</li>
 * </ol>
 *
 * <p>所有正文/地点均为合成占位（如 {@code 0-0-1234}、{@code XX小区1号柜}），
 * 不含真实取件码、真实地址、真实姓名或设备标识。</p>
 */
public class ObsidianTextTest {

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

    public static void main(String[] args) {
        // ---------- 常量 golden（改了就说明行格式变了，必须同步改测试） ----------
        check("常量 TODO 为 - [ ] 前缀", "- [ ] ".equals(ObsidianBackend.TODO), ObsidianBackend.TODO);
        check("常量 DONE 为 - [x] 前缀", "- [x] ".equals(ObsidianBackend.DONE), ObsidianBackend.DONE);
        check("常量 SUB_INDENT 为两个空格", "  ".equals(ObsidianBackend.SUB_INDENT), ObsidianBackend.SUB_INDENT);
        check("常量 DEFAULT_TAGS 为取件串", "取件".equals(ObsidianBackend.DEFAULT_TAGS), ObsidianBackend.DEFAULT_TAGS);
        check("常量 DUE_EMOJI 为 Tasks 到期日", "📅".equals(ObsidianBackend.DUE_EMOJI), ObsidianBackend.DUE_EMOJI);
        check("常量 DEFAULT_EMOJI 为空串", "".equals(ObsidianBackend.DEFAULT_EMOJI), ObsidianBackend.DEFAULT_EMOJI);

        // ---------- buildTaskLine / normalizeTags ----------
        String line = ObsidianBackend.buildTaskLine(
                "取件码 " + CODE + "｜" + PLACE, "", "2026-10-05", "取件,快递");
        check("buildTaskLine 有未完成前缀", line.startsWith("- [ ] "), line);
        check("buildTaskLine 保留正文", line.contains(CODE) && line.contains(PLACE), line);
        check("buildTaskLine 带 due", line.contains("📅 2026-10-05"), line);
        check("buildTaskLine 标签规范化", line.contains("#取件 #快递"), line);
        check("buildTaskLine 整行 golden",
                ("- [ ] 取件码 " + CODE + "｜" + PLACE + " 📅 2026-10-05 #取件 #快递").equals(line), line);

        String withEmoji = ObsidianBackend.buildTaskLine("取件码 " + CODE, "📦", "", "");
        check("buildTaskLine 带 emoji golden", ("- [ ] 📦 取件码 " + CODE).equals(withEmoji), withEmoji);

        String noDueNoTag = ObsidianBackend.buildTaskLine("取件码 " + CODE, null, null, null);
        check("buildTaskLine 无 due 无标签时不补空格", ("- [ ] 取件码 " + CODE).equals(noDueNoTag), noDueNoTag);

        // 折叠换行：一条任务必须是一行，否则 Obsidian 会拆成多行
        String folded = ObsidianBackend.buildTaskLine("取件码 " + CODE + "\n第二行", "", "", "");
        check("buildTaskLine 折叠 content 换行", !folded.contains("\n"), folded);
        String foldedGolden = "- [ ] 取件码 " + CODE + " 第二行";
        check("buildTaskLine 折叠后整行 golden", foldedGolden.equals(folded), folded);
        String foldedEmoji = ObsidianBackend.buildTaskLine("取件码 " + CODE, "📦\r\n", "", "");
        check("buildTaskLine 折叠 emoji 换行", ("- [ ] 📦 取件码 " + CODE).equals(foldedEmoji), foldedEmoji);

        String tags = ObsidianBackend.normalizeTags("#取件, 快递；#取件/明天");
        check("normalizeTags 去重复 #", tags.equals("#取件 #快递 #取件/明天"), tags);
        check("normalizeTags 空串返回空", "".equals(ObsidianBackend.normalizeTags("")),
                ObsidianBackend.normalizeTags(""));
        check("normalizeTags null 返回空", "".equals(ObsidianBackend.normalizeTags(null)),
                String.valueOf(ObsidianBackend.normalizeTags(null)));

        check("fileHeader 含模块标识与标签承诺",
                ObsidianBackend.fileHeader().contains("取件码助手")
                        && ObsidianBackend.fileHeader().contains("#取件")
                        && ObsidianBackend.fileHeader().endsWith("\n"),
                ObsidianBackend.fileHeader());
        String due = ObsidianBackend.dueTomorrow();
        String expectedDue = java.time.LocalDate.now().plusDays(1).toString();
        check("dueTomorrow 为明天的 yyyy-MM-dd", expectedDue.equals(due), due);

        // ---------- containsCode：必须带边界 ----------
        check("containsCode 子串不算命中",
                !ObsidianBackend.containsCode("取件码 16-4-9626", "4-9626"),
                String.valueOf(ObsidianBackend.containsCode("取件码 16-4-9626", "4-9626")));
        check("containsCode 完整码命中",
                ObsidianBackend.containsCode("取件码 16-4-9626", "16-4-9626"),
                String.valueOf(ObsidianBackend.containsCode("取件码 16-4-9626", "16-4-9626")));
        check("containsCode 行首任务形态命中",
                ObsidianBackend.containsCode("- [ ] 取件码 " + CODE + "｜" + PLACE, CODE),
                "task line");
        check("containsCode null 文本为 false",
                !ObsidianBackend.containsCode(null, CODE), "null text");
        check("containsCode null 码为 false",
                !ObsidianBackend.containsCode("取件码 " + CODE, null), "null code");

        // ---------- hasCode / firstCode ----------
        check("hasCode 认得取件码形态",
                ObsidianBackend.hasCode("取件码 " + CODE + "｜" + PLACE), "has code");
        check("hasCode 认不出纯中文",
                !ObsidianBackend.hasCode("买菜 交水费"), "no code");
        check("firstCode 取第一个码", CODE.equals(ObsidianBackend.firstCode("取件码 " + CODE + "｜" + PLACE)),
                ObsidianBackend.firstCode("取件码 " + CODE + "｜" + PLACE));
        check("firstCode 没有码返回空串", "".equals(ObsidianBackend.firstCode("没有取件码")),
                ObsidianBackend.firstCode("没有取件码"));

        // ---------- isOwnTaskBody：清理归属判据 ----------
        check("isOwnTaskBody 认「取件码」字样",
                ObsidianBackend.isOwnTaskBody("📦 取件码 " + CODE, "取件"), "取件码 body");
        check("isOwnTaskBody 认模块标签",
                ObsidianBackend.isOwnTaskBody("0-0-1111 #取件", "取件"), "tag body");
        check("isOwnTaskBody 用户的买菜行不认",
                !ObsidianBackend.isOwnTaskBody("买菜", "取件"), "买菜");
        check("isOwnTaskBody 无码不认（即便带标签）",
                !ObsidianBackend.isOwnTaskBody("交水费 #取件", "取件"), "交水费");

        // ---------- markDoneInText ----------
        String md = "- [ ] 📦 取件码 " + CODE + "｜" + PLACE + "\n"
                + "- [ ] 📦 取件码 " + CODE_B + "｜" + PLACE + "\n"
                + "- [x] 📦 取件码 0-0-9999｜" + PLACE + "\n";
        ObsidianBackend.ChangeResult done = ObsidianBackend.markDoneInText(md, CODE);
        check("markDoneInText 命中", done.changed && done.hit.contains(CODE), done.hit);
        check("markDoneInText 只翻 [ ]→[x]",
                done.text.contains("- [x] 📦 取件码 " + CODE)
                        && done.text.contains("- [ ] 📦 取件码 " + CODE_B),
                done.text);
        check("markDoneInText 不动已完成任务",
                done.text.contains("- [x] 📦 取件码 0-0-9999"), done.text);
        // 已完成任务再 mark 一次不能改（幂等）
        ObsidianBackend.ChangeResult again = ObsidianBackend.markDoneInText(done.text, CODE);
        check("markDoneInText 幂等", !again.changed, String.valueOf(again.changed));
        check("markDoneInText 幂等时文本不变", done.text.equals(again.text), again.text);

        // 带边界：16-4-9626 与 4-9626 同文件时只能改后者
        String nested = "- [ ] 📦 取件码 16-4-9626｜" + PLACE + "\n"
                + "- [ ] 📦 取件码 4-9626｜" + PLACE + "\n";
        ObsidianBackend.ChangeResult nestedRes = ObsidianBackend.markDoneInText(nested, "4-9626");
        check("markDoneInText 带边界：16-4-9626 那行不动",
                nestedRes.text.contains("- [ ] 📦 取件码 16-4-9626"), nestedRes.text);
        check("markDoneInText 带边界：4-9626 那行被勾",
                nestedRes.text.contains("- [x] 📦 取件码 4-9626"), nestedRes.text);
        check("markDoneInText 带边界：hit 指向 4-9626 那行",
                nestedRes.hit.contains("取件码 4-9626") && !nestedRes.hit.contains("16-4-9626"),
                nestedRes.hit);

        // ---------- purgeDone：绝不能动用户自己的 - [x] ----------
        String userText = "- [ ] 📦 取件码 " + CODE + "｜菜鸟驿站｜" + PLACE + " 📅 2026-10-05 #取件\n"
                + "- [x] 📦 取件码 " + CODE_B + "｜菜鸟驿站｜" + PLACE + " #取件\n"
                + "- [x] 买菜\n"
                + "- [x] 交水费 2026-10-01\n";
        ObsidianBackend.PurgeResult purgeUser = ObsidianBackend.purgeDone(userText, "取件");
        check("purgeDone 删除本模块的已完成行",
                !purgeUser.text.contains(CODE_B), purgeUser.text);
        check("purgeDone 保留用户的买菜行",
                purgeUser.text.contains("- [x] 买菜"), purgeUser.text);
        check("purgeDone 保留用户的交水费行",
                purgeUser.text.contains("- [x] 交水费 2026-10-01"), purgeUser.text);
        check("purgeDone 保留未完成的取件行",
                purgeUser.text.contains("- [ ] 📦 取件码 " + CODE), purgeUser.text);
        check("purgeDone 只删一行 removed=1", purgeUser.removed == 1,
                String.valueOf(purgeUser.removed));
        check("purgeDone 有改动时 changed=true", purgeUser.changed, String.valueOf(purgeUser.changed));
        check("purgeDone 结果 golden（三行按原顺序）",
                ("- [ ] 📦 取件码 " + CODE + "｜菜鸟驿站｜" + PLACE + " 📅 2026-10-05 #取件\n"
                        + "- [x] 买菜\n"
                        + "- [x] 交水费 2026-10-01\n").equals(purgeUser.text),
                purgeUser.text);
        // 兼容重载（tags=""）：仍按「取件码」字样认归属，用户那两行照样不动
        ObsidianBackend.PurgeResult purgeLegacy = ObsidianBackend.purgeDone(userText);
        check("purgeDone 兼容重载也保留用户行",
                purgeLegacy.text.contains("- [x] 买菜")
                        && purgeLegacy.text.contains("- [x] 交水费 2026-10-01")
                        && !purgeLegacy.text.contains(CODE_B),
                purgeLegacy.text);
        check("purgeDone 兼容重载 removed=1", purgeLegacy.removed == 1,
                String.valueOf(purgeLegacy.removed));

        // fail-safe：认不出归属就不删（有码形态但没有「取件码」字样、tags 为空）
        String unknown = "- [x] 0-0-1234 已取\n";
        ObsidianBackend.PurgeResult purgeUnknown = ObsidianBackend.purgeDone(unknown, "");
        check("purgeDone 认不出归属时不删", purgeUnknown.text.equals(unknown), purgeUnknown.text);
        check("purgeDone 认不出归属时 removed=0", purgeUnknown.removed == 0,
                String.valueOf(purgeUnknown.removed));
        check("purgeDone 认不出归属时 changed=false", !purgeUnknown.changed,
                String.valueOf(purgeUnknown.changed));

        // 认得出（靠模块标签）就删
        String tagged = "- [x] 📦 0-0-1234 #取件\n";
        ObsidianBackend.PurgeResult purgeTagged = ObsidianBackend.purgeDone(tagged, "取件");
        check("purgeDone 靠标签认得归属并删除",
                purgeTagged.removed == 1 && purgeTagged.text.trim().isEmpty(),
                "removed=" + purgeTagged.removed + " text=" + purgeTagged.text);

        // 父任务保护：已完成父任务 + 仍有未完成子任务 → 不删、父任务翻回 [ ]
        String parentText = "- [x] 取件码 " + CODE + "｜1号柜 #取件\n"
                + "  - [ ] 📦 取件码 " + CODE_B + "｜菜鸟驿站｜" + PLACE + " #取件\n";
        ObsidianBackend.PurgeResult purgeParent = ObsidianBackend.purgeDone(parentText, "取件");
        check("purgeDone 父任务翻回未完成",
                purgeParent.text.contains("- [ ] 取件码 " + CODE + "｜1号柜 #取件"), purgeParent.text);
        check("purgeDone 父任务保护后没有 [x] 行",
                !purgeParent.text.contains("- [x]"), purgeParent.text);
        check("purgeDone 父任务保护保留未完成子任务",
                purgeParent.text.contains("  - [ ] 📦 取件码 " + CODE_B), purgeParent.text);
        check("purgeDone 父任务保护 removed=0", purgeParent.removed == 0,
                String.valueOf(purgeParent.removed));
        check("purgeDone 父任务保护只改不删 changed=true", purgeParent.changed,
                String.valueOf(purgeParent.changed));

        // 父任务（不带取件码，标题就是「N号柜」）靠**子任务**继承归属：
        // 全部子任务都已完成时，父任务也不能留成空壳，否则每取一次件就多堆一行。
        String groupDone = "- [x] 1号柜\n"
                + "  - [x] 📦 取件码 " + CODE + "｜菜鸟驿站｜" + PLACE + " #取件\n"
                + "  - [x] 📦 取件码 " + CODE_B + "｜菜鸟驿站｜" + PLACE + " #取件\n";
        ObsidianBackend.PurgeResult purgeGroup = ObsidianBackend.purgeDone(groupDone, "取件");
        check("purgeDone 整组取完时父任务一并清掉", purgeGroup.text.trim().isEmpty(),
                purgeGroup.text);
        check("purgeDone 整组取完时 removed=3", purgeGroup.removed == 3,
                String.valueOf(purgeGroup.removed));

        // 父任务被勾完成、子任务还没取完 → 父任务翻回 [ ]（归属靠子任务继承才可能命中）
        String groupOpen = "- [x] 1号柜\n"
                + "  - [x] 📦 取件码 " + CODE + "｜菜鸟驿站｜" + PLACE + " #取件\n"
                + "  - [ ] 📦 取件码 " + CODE_B + "｜菜鸟驿站｜" + PLACE + " #取件\n";
        ObsidianBackend.PurgeResult purgeGroupOpen = ObsidianBackend.purgeDone(groupOpen, "取件");
        check("purgeDone 分组父任务在子任务未取完时翻回未完成",
                purgeGroupOpen.text.startsWith("- [ ] 1号柜\n"), purgeGroupOpen.text);
        check("purgeDone 分组父任务翻回后只剩已取的那行被删", purgeGroupOpen.removed == 1,
                String.valueOf(purgeGroupOpen.removed));
        check("purgeDone 分组父任务保护保留未完成子任务",
                purgeGroupOpen.text.contains("  - [ ] 📦 取件码 " + CODE_B),
                purgeGroupOpen.text);

        // 用户自己的父任务（子任务里没有本模块的行）不受影响
        String userParent = "- [x] 装修清单\n  - [x] 买油漆\n";
        ObsidianBackend.PurgeResult purgeUserParent = ObsidianBackend.purgeDone(userParent, "取件");
        check("purgeDone 不动用户自己的父子任务", purgeUserParent.text.equals(userParent),
                purgeUserParent.text);

        // ---------- groupTask：两空格缩进 + 同码去重 ----------
        ObsidianBackend.GroupResult g1 = ObsidianBackend.groupTask("", "1号柜", "📦 取件码 " + CODE);
        check("groupTask 新建父+子", g1.inserted && g1.createdParent, g1.text);
        check("groupTask 子任务两空格缩进",
                g1.text.contains("\n  - [ ] 📦 取件码 " + CODE), g1.text);
        check("groupTask 新建时父任务 golden",
                g1.text.startsWith("- [ ] 1号柜\n  - [ ] 📦 取件码 " + CODE + "\n"), g1.text);

        ObsidianBackend.GroupResult g2 = ObsidianBackend.groupTask(
                g1.text, "1号柜", "📦 取件码 " + CODE);
        check("groupTask 同码去重", g2.alreadyExisted && !g2.inserted, g2.text);
        check("groupTask 同码去重时文本不变", g1.text.equals(g2.text), g2.text);

        ObsidianBackend.GroupResult g3 = ObsidianBackend.groupTask(
                g1.text, "1号柜", "📦 取件码 " + CODE_B);
        check("groupTask 同柜追加第二个子任务",
                g3.inserted && g3.text.contains("  - [ ] 📦 取件码 " + CODE_B), g3.text);
        check("groupTask 追加时不新建父任务", !g3.createdParent, String.valueOf(g3.createdParent));

        // 父任务被 Tasks 插件补了 due / 标签，也算同一个父任务（不能每来一个包裹就新建一个）
        String parentWithMeta = "- [ ] 1号柜 📅 2026-10-05 #取件\n"
                + "  - [ ] 📦 取件码 " + CODE + "｜" + PLACE + " #取件\n";
        ObsidianBackend.GroupResult g4 = ObsidianBackend.groupTask(
                parentWithMeta, "1号柜", "📦 取件码 " + CODE_B + "｜" + PLACE);
        check("groupTask 父任务带 due/标签时不得新建父任务", !g4.createdParent,
                String.valueOf(g4.createdParent));
        check("groupTask 父任务带 due/标签时仍追加子任务", g4.inserted, String.valueOf(g4.inserted));
        int parentLines = 0;
        for (String one : g4.text.split("\n")) {
            if (one.startsWith("- [ ] 1号柜")) parentLines++;
        }
        check("groupTask 父任务带 due/标签时父任务行仍只有 1 行", parentLines == 1,
                "lines=" + parentLines + " text=" + g4.text);

        // 父任务必须在顶层：缩进 2 空格的同名行不是父任务
        String indentedParent = "  - [ ] 1号柜 📅 2026-10-05\n";
        ObsidianBackend.GroupResult g5 = ObsidianBackend.groupTask(
                indentedParent, "1号柜", "📦 取件码 " + CODE_B + "｜" + PLACE);
        check("groupTask 缩进的同名行不当作父任务", g5.createdParent,
                String.valueOf(g5.createdParent));
        check("groupTask 缩进同名行时新建顶层父任务",
                g5.text.contains("\n- [ ] 1号柜\n"), g5.text);
        int topParents = 0;
        for (String one : g5.text.split("\n")) {
            if (one.startsWith("- [ ] 1号柜")) topParents++;
        }
        check("groupTask 缩进同名行时顶层父任务只有 1 行", topParents == 1,
                "lines=" + topParents + " text=" + g5.text);

        // ---------- extractLockerLabel ----------
        // 注意：这里用「合成地址中性串」而不是 PLACE 占位符 —— 占位符里含字母+数字组合，
        // 早年会被格口号正则误命中（测试夹具自身的坑）。
        String where = "合成地点";
        check("柜号：N号柜", "1号柜".equals(
                ObsidianBackend.extractLockerLabel(where + "1号兔喜快递柜")),
                ObsidianBackend.extractLockerLabel(where + "1号兔喜快递柜"));
        check("柜号：中文数字", "3号柜".equals(
                ObsidianBackend.extractLockerLabel(where + "三号柜")),
                ObsidianBackend.extractLockerLabel(where + "三号柜"));
        check("柜号：3号柜", "3号柜".equals(
                ObsidianBackend.extractLockerLabel(where + "3号柜")),
                ObsidianBackend.extractLockerLabel(where + "3号柜"));
        check("柜号：无柜号返回空", "".equals(
                ObsidianBackend.extractLockerLabel(where)),
                ObsidianBackend.extractLockerLabel(where));
        check("柜号：null 返回空", "".equals(ObsidianBackend.extractLockerLabel(null)),
                String.valueOf(ObsidianBackend.extractLockerLabel(null)));

        // 格口号 A-12：判定规则是「紧邻 ASCII 字母/数字 → 不算；前后是地址词 → 不算；
        // 其余（含紧邻『格口/柜』这类汉字）→ 算」。真实取件地点常把格口号紧贴汉字，
        // 所以不能一刀切要求「必须独立成段」。
        // 注：当前实现**保留连字符**原样大写返回（"A-12"），不是 "A12"。
        check("柜号：格口号 A-12", "A-12".equals(
                ObsidianBackend.extractLockerLabel(where + " A-12")),
                ObsidianBackend.extractLockerLabel(where + " A-12"));
        check("柜号：紧贴汉字的格口 A-12 仍然认（格口A-12）", "A-12".equals(
                ObsidianBackend.extractLockerLabel("格口A-12")),
                ObsidianBackend.extractLockerLabel("格口A-12"));
        check("柜号：紧邻 ASCII 字母的 A-12 不认（AB12）", "".equals(
                ObsidianBackend.extractLockerLabel("AB12")),
                ObsidianBackend.extractLockerLabel("AB12"));
        check("柜号：紧邻 ASCII 数字的 A-12 不认（1A12）", "".equals(
                ObsidianBackend.extractLockerLabel("1A12")),
                ObsidianBackend.extractLockerLabel("1A12"));
        check("柜号：丰巢 格口号 A-12", "A-12".equals(
                ObsidianBackend.extractLockerLabel("丰巢 A-12")),
                ObsidianBackend.extractLockerLabel("丰巢 A-12"));
        check("柜号：小写格口号转大写", "A-12".equals(
                ObsidianBackend.extractLockerLabel("丰巢 a-12")),
                ObsidianBackend.extractLockerLabel("丰巢 a-12"));

        // 不误判：地址词紧邻时是楼栋/航站楼编号，不是快递格口
        check("柜号：万科A3栋不误判", "".equals(
                ObsidianBackend.extractLockerLabel("万科A3栋")),
                ObsidianBackend.extractLockerLabel("万科A3栋"));
        check("柜号：T2航站楼不误判", "".equals(
                ObsidianBackend.extractLockerLabel("T2航站楼")),
                ObsidianBackend.extractLockerLabel("T2航站楼"));
        check("柜号：B2单元不误判", "".equals(
                ObsidianBackend.extractLockerLabel("B2单元")),
                ObsidianBackend.extractLockerLabel("B2单元"));
        check("柜号：占位符不误判", "".equals(
                ObsidianBackend.extractLockerLabel("XX小区A3栋")),
                ObsidianBackend.extractLockerLabel("XX小区A3栋"));

        // ---------- mustRefuseWrite：读不到内容但文件存在 → 必须拒绝 ----------
        check("mustRefuseWrite 读失败且文件存在要拒绝",
                ObsidianBackend.mustRefuseWrite(null, true), "null+exists");
        check("mustRefuseWrite 读失败且文件不存在可写",
                !ObsidianBackend.mustRefuseWrite(null, false), "null+missing");
        check("mustRefuseWrite 读到空串可以写",
                !ObsidianBackend.mustRefuseWrite("", true), "empty+exists");

        // ---------- fillBlankInText：同码后来消息「只补空缺」（v4.2.1 语义） ----------
        String fbLine = "- [ ] 取件码 " + CODE + "｜｜" + PLACE + "｜2026-10-04 14:22 📅 2026-10-05 #取件\n";
        ObsidianBackend.MergeResult fb1 =
                ObsidianBackend.fillBlankInText(fbLine, CODE, "菜鸟驿站", PLACE);
        check("fillBlank 补上空缺的来源", fb1 != null && fb1.changed, "");
        check("fillBlank 结果写法正确",
                fb1 != null && fb1.text.contains(
                        "取件码 " + CODE + "｜菜鸟驿站｜" + PLACE + "｜2026-10-04 14:22"),
                fb1 == null ? "null" : fb1.text);
        check("fillBlank 保留到期日 📅", fb1 != null && fb1.text.contains("📅 2026-10-05"), "");
        check("fillBlank 保留 #标签", fb1 != null && fb1.text.contains("#取件"), "");
        check("fillBlank 仍是未完成复选框", fb1 != null && fb1.text.startsWith("- [ ] "), "");

        String fbFull = "- [ ] 取件码 " + CODE + "｜顺丰｜" + PLACE + "｜2026-10-04 14:22";
        ObsidianBackend.MergeResult fb2 = ObsidianBackend.fillBlankInText(fbFull, CODE, "菜鸟驿站", "别的柜");
        check("fillBlank 不覆盖已有值", fb2 != null && !fb2.changed && fb2.text.equals(fbFull), "");

        String fbDone = "- [ ] 取件码 " + CODE + "｜｜" + PLACE + "｜2026-10-04 14:22（已取件）";
        ObsidianBackend.MergeResult fb3 = ObsidianBackend.fillBlankInText(fbDone, CODE, "菜鸟驿站", "");
        check("fillBlank 已取件文案不动", fb3 != null && !fb3.changed, "");

        String fbCustom = "- [ ] 自定义 " + CODE + " 放门口";
        ObsidianBackend.MergeResult fb4 = ObsidianBackend.fillBlankInText(fbCustom, CODE, "菜鸟驿站", "");
        check("fillBlank 自定义模板不动", fb4 != null && !fb4.changed, "");

        ObsidianBackend.MergeResult fb5 =
                ObsidianBackend.fillBlankInText("- [ ] 别的事\n", CODE, "菜鸟驿站", "");
        check("fillBlank 没有该码不动", fb5 != null && !fb5.changed, "");

        check("fillBlank 空码返回 null", ObsidianBackend.fillBlankInText(fbLine, "", "x", "y") == null, "");


        // ---------- 本轮审计修复的回归断言 ----------
        // 1) 已勾选的父任务 [X] 不应被 groupTask 复用（应新建 [ ] 父任务）
        String parentX = "- [X] 1号柜\n"
                + "  - [ ] 📦 取件码 " + CODE + "｜菜鸟驿站｜" + PLACE + "\n";
        ObsidianBackend.GroupResult gx = ObsidianBackend.groupTask(parentX, "1号柜", "📦 取件码 " + CODE_B);
        check("groupTask 不复用已勾选 [X] 父任务", gx.createdParent, gx.text);

        // 2) 已勾选的子任务 [X] 不算「该码已存在」
        String childX = "- [ ] 1号柜\n"
                + "  - [X] 📦 取件码 " + CODE + "｜菜鸟驿站｜" + PLACE + "\n";
        ObsidianBackend.GroupResult gcx = ObsidianBackend.groupTask(childX, "1号柜", "📦 取件码 " + CODE);
        check("groupTask 不把 [X] 子任务判为已存在", !gcx.alreadyExisted && gcx.inserted, gcx.text);

        // 3) 调用方误传带 "- [ ] " 前缀的正文时，groupTask 不写出双前缀
        String withPrefix = ObsidianBackend.TODO + "📦 取件码 " + CODE;
        ObsidianBackend.GroupResult gp = ObsidianBackend.groupTask("", "1号柜", withPrefix);
        check("groupTask 防重剥离 TODO 前缀",
                !gp.text.contains("- [ ] - [ ]") && gp.text.contains("📦 取件码 " + CODE), gp.text);

        // 4) purgeDone 兼容大写 [X]
        String upperDone = "- [ ] 📦 取件码 " + CODE + "｜菜鸟驿站｜" + PLACE + " #取件\n"
                + "- [X] 📦 取件码 " + CODE_B + "｜菜鸟驿站｜" + PLACE + " #取件\n";
        ObsidianBackend.PurgeResult pu = ObsidianBackend.purgeDone(upperDone, "取件");
        check("purgeDone 删除大写 [X] 的已完成行",
                pu.removed == 1 && !pu.text.contains(CODE_B), pu.text);
        System.out.println();
        System.out.println("TOTAL pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
