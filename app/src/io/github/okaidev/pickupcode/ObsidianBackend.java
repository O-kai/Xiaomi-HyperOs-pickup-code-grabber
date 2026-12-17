package io.github.okaidev.pickupcode;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Obsidian 待办后端（与 xiaomi / coloros_todo / coloros_note / honor_todo 并列的又一个后端）。
 *
 * <h3>定位</h3>
 * 取件码不写数据库，而是往 Obsidian 库里的一个 .md 文件追加一行 Markdown 任务：
 * <pre>
 * - [ ] 📦 取件码 16-4-9626｜菜鸟驿站｜XX小区1号柜｜2026-10-04 14:22 📅 2026-10-05
 * </pre>
 * 该行同时被两套东西认出来：
 * <ul>
 *   <li><b>Obsidian 本体 + Tasks 插件</b>：{@code - [ ]} 是标准任务语法；
 *       {@code 📅 YYYY-MM-DD} 是 Tasks 插件的到期日字段，可在 Tasks 查询块里按
 *       {@code due} 排序/筛选（见 <a href="https://github.com/obsidian-tasks-group/obsidian-tasks">obsidian-tasks</a>）；</li>
 *   <li><b>纯 Markdown 阅读</b>：不加插件也是一条能勾选的待办。</li>
 * </ul>
 *
 * <h3>与 sqlite 后端的差异（接线时注意）</h3>
 * <ol>
 *   <li><b>不需要 sqlite3</b>：{@link NotesBackend#dbPathOf} 对本后端返回空串，
 *       {@link Diagnostics} 的 sqlite3 体检项不应再判为阻断项；</li>
 *   <li><b>「已取件」不是 UPDATE 而是改文本</b>：把 {@code - [ ]} 改成 {@code - [x]}。
 *       实现见 {@link #markDoneInText}（纯函数，便于脱机回归）；</li>
 *   <li><b>去重靠文件内容</b>：{@link ObsidianStore#readText} 读回文件，
 *       判断取件码是否已出现（放在 {@link TodoWriter} 的写入门禁之后，作为第二道保险）；</li>
 *   <li><b>追加到文件末尾</b>，不做「置顶」；同货柜的包裹收在同一个父任务下
 *       （父任务 + 两空格缩进的子任务），见 {@link #groupTask}。</li>
 * </ol>
 *
 * <h3>破坏性操作的红线</h3>
 * 本后端会读写用户自己的笔记文件，因此两条必须守住：
 * <ul>
 *   <li>清理已完成项只能删<b>本模块写的</b>行（{@link #isOwnTaskBody}），
 *       且「每日笔记」模式下不清理（{@link #dailyMode}）；</li>
 *   <li>读不到内容但文件确实存在时<b>必须拒绝写入</b>，不能当成空文件覆盖
 *       （{@link #mustRefuseWrite}）。</li>
 * </ul>
 *
 * <h3>状态</h3>
 * ⚠️ 本后端的<strong>取件码提取、写库门面、通知链路都不改动</strong>，只换写入落点。
 * 短信链路与 Obsidian 无关（Obsidian 不是 Hook 目标）。
 */
public class ObsidianBackend {

    private static final String TAG = "PICKUPDEBUG";

    /**
     * 与主配置共用同一份 SharedPreferences（与 TodoWriter.PREFS 同一字符串）。
     * ⚠️ 这里**不能**写 {@code TodoWriter.PREFS}：上游那个常量是 private 的，
     * 引用它编译不过。所以本地重复声明同一个字符串（上游 TodoWriter/ProcessSync/UserRules
     * 也各自重复声明过 /data/local/tmp 路径，是同一套「有意解耦」的写法）。
     */
    static final String PREFS = "dedup";

    // ---- SharedPreferences 键（与 TodoWriter 共用同一份 prefs）----
    /** 库根目录绝对路径，如 /storage/emulated/0/Documents/Obsidian/MyVault */
    public static final String KEY_VAULT = "obsidian_vault";
    /** 库内目标文件（相对路径），默认「取件码待办.md」 */
    public static final String KEY_FILE = "obsidian_file";
    /** 用「每日笔记」文件名（YYYY-MM-DD.md）代替固定文件；0/1 */
    public static final String KEY_DAILY = "obsidian_daily";
    /** 附加 tag（逗号分隔，写进任务行末尾，如 取件,快递） */
    public static final String KEY_TAGS = "obsidian_tags";
    /** 自动加「今天+1 天」的 Tasks 到期日；0/1 */
    public static final String KEY_DUE = "obsidian_due";
    /** 任务开头标记 emoji（便于 Tasks 插件按 description 过滤） */
    public static final String KEY_EMOJI = "obsidian_emoji";

    public static final String DEFAULT_FILE = "取件码待办.md";
    /**
     * 默认**不加**额外 emoji。
     * ⚠️ 踩坑：{@code TodoWriter} 的默认模板本身已经以「📦 取件码 …」开头，
     * 若这里再默认加一个 📦，任务行会变成「- [ ] 📦 📦 取件码 …」。
     * 所以默认空串；想要「一行一图标、模板里不写 emoji」的用户可以自己填。
     */
    public static final String DEFAULT_EMOJI = "";
    /** Tasks 插件到期日 emoji（可被用户改成 ⏳ 计划日、🛫 开始日） */
    public static final String DUE_EMOJI = "📅";

    /** 默认标签；空标签时自动回落它，避免「打开设置保存一次就永久丢 #取件」 */
    public static final String DEFAULT_TAGS = "取件";

    /** 任务行前缀：Markdown 未完成复选框 */
    public static final String TODO = "- [ ] ";
    /** 任务行前缀：已完成 */
    public static final String DONE = "- [x] ";
    /** Tasks 插件把任务标记完成时使用的大写形态 */
    private static final String DONE_UPPER = "- [X] ";

    /**
     * 取件码形态（带边界）。三选一：多段横线码 / 字母+数字 / 纯数字。
     *
     * <p>⚠️ 必须带边界（前后不是字母数字与横线），否则 {@code 4-9626} 会命中
     * {@code 16-4-9626} 那一行 —— 单号级别的误判会直接把取件标到别的包裹上。</p>
     */
    private static final java.util.regex.Pattern CODE_RE = java.util.regex.Pattern.compile(
            "(?<![0-9A-Za-z\\-])"
                    // 字母开头的「A7-7777」这类码：引擎能认，这里也必须认，
                    // 否则判重、已取件、清理三件事都会静默失效（真机实测到过）
                    + "(?:[A-Za-z][0-9]{1,3}-[0-9]{1,5}(?:-[0-9]{1,5}){0,2}"
                    + "|[0-9]{1,3}-[0-9]{1,5}(?:-[0-9]{1,5}){0,2}"
                    + "|[A-Za-z][0-9]{4,6}|[0-9]{4,9})"
                    + "(?![0-9A-Za-z\\-])");

    /** 文本里有没有取件码形态的串 */
    public static boolean hasCode(String text) {
        return text != null && CODE_RE.matcher(text).find();
    }

    /** 从一段文本里取第一个取件码形态的串；没有则返回空串 */
    public static String firstCode(String text) {
        if (text == null) return "";
        java.util.regex.Matcher m = CODE_RE.matcher(text);
        return m.find() ? m.group() : "";
    }

    /**
     * 文本里是否**带边界地**含有指定取件码。
     *
     * <p>判重与「已取件」都必须用它，不能用 {@code String.contains}：
     * {@code "16-4-9626".contains("4-9626")} 是 true。</p>
     */
    public static boolean containsCode(String text, String code) {
        if (text == null || code == null) return false;
        String c = code.trim();
        if (c.isEmpty()) return false;
        java.util.regex.Pattern p = java.util.regex.Pattern.compile(
                "(?<![0-9A-Za-z\\-])" + java.util.regex.Pattern.quote(c) + "(?![0-9A-Za-z\\-])");
        return p.matcher(text).find();
    }

    /**
     * 一行是否**本模块写的**取件任务（清理已完成项时的归属判据）。
     *
     * <p>此前 {@link #purgeDone} 只看「是不是 {@code - [x]}」，于是用户在同一个笔记里
     * 的 {@code - [x] 买菜} 会被一起删掉；开了「每日笔记」时那条笔记就是用户当天的日记。
     * 现在要求同时满足：<b>含取件码形态</b> 且 <b>含「取件码」字样或模块标签</b>。
     * 认不出就**不删**（宁可留一条，也不删错一行）。</p>
     *
     * @param body 去掉复选框前缀后的行内容
     * @param tags 模块标签（已由 {@link #normalizeTags} 规范化）；空串表示不看标签
     */
    public static boolean isOwnTaskBody(String body, String tags) {
        if (body == null) return false;
        if (!hasCode(body)) return false;
        if (body.contains("取件码")) return true;
        String t = normalizeTags(tags);
        if (t.isEmpty()) return false;
        for (String tag : t.split(" ")) {
            if (!tag.isEmpty() && body.contains(tag)) return true;
        }
        return false;
    }

    private ObsidianBackend() { }

    // ==================== 设置读取 ====================

    /** 库根目录（未配置返回空串） */
    public static String vaultPath(Context ctx) {
        try {
            return ObsidianStore.normalize(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_VAULT, ""));
        } catch (Throwable t) {
            return "";
        }
    }

    /** 库内相对文件名（支持「每日笔记」模式自动换成 YYYY-MM-DD.md） */
    public static String relFile(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (p.getInt(KEY_DAILY, 0) == 1) {
            return dailyFileName();
        }
        String f = p.getString(KEY_FILE, DEFAULT_FILE);
        if (f == null || f.trim().isEmpty()) f = DEFAULT_FILE;
        f = f.trim().replace('\\', '/');
        if (!f.endsWith(".md")) f = f + ".md";
        return f;
    }

    /** 「每日笔记」模式的目标文件名（yyyy-MM-dd.md），与 relFile 保持同一口径 */
    public static String dailyFileName() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date()) + ".md";
    }

    /** 是否已配置到「可以写」的程度 */
    public static boolean isConfigured(Context ctx) {
        return ObsidianStore.validateVaultPath(vaultPath(ctx)) == null;
    }

    /** 目标的绝对路径（未配置或非法返回 null） */
    public static String targetPath(Context ctx) {
        return ObsidianStore.joinSafe(vaultPath(ctx), relFile(ctx));
    }

    /**
     * 是否「每日笔记」模式。
     *
     * <p>该模式下目标文件是用户<b>当天的日记</b>（{@code yyyy-MM-dd.md}），
     * 所以破坏性的自动清理（删已完成项）必须关掉 —— 那里面的 {@code - [x]} 是用户自己的事，
     * 不是本模块写的取件任务。</p>
     */
    public static boolean dailyMode(Context ctx) {
        try {
            return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_DAILY, 0) == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 任务开头 emoji；未设置返回空串（不额外加，避免和模板自带的 📦 重复） */
    public static String emojiOf(Context ctx) {
        try {
            String s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_EMOJI, DEFAULT_EMOJI);
            return oneLine(s);
        } catch (Throwable t) {
            return DEFAULT_EMOJI;
        }
    }

    /** 是否给任务加「到期日 = 明天」（默认加；键不存在也算加） */
    public static boolean dueEnabled(Context ctx) {
        try {
            return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_DUE, 1) == 1;
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 标签（已规范化为 {@code #a #b}）。
     *
     * <p>未设置或用户清空时回落到 {@link #DEFAULT_TAGS}：文件头承诺「可按 {@code #取件} 查询」，
     * 若保存一次空值就永久不带标签，那个承诺就断了。</p>
     */
    public static String tagsOf(Context ctx) {
        String raw = null;
        try {
            raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TAGS, "");
        } catch (Throwable ignored) { }
        String t = normalizeTags(raw);
        return t.isEmpty() ? normalizeTags(DEFAULT_TAGS) : t;
    }

    /**
     * 写入门禁（纯函数，便于脱机断言）。
     *
     * <p>{@code existing == null} 有歧义：可能是「文件不存在」，也可能是「读失败」。
     * 后者若被当成空文件，接下来的整体覆盖写会把用户真实笔记清空。
     * 所以只要文件确实存在就读不到内容时必须拒绝写入。</p>
     *
     * @param existing   读取结果（null = 没读到）
     * @param fileExists 探针结果：文件是否真的存在
     */
    public static boolean mustRefuseWrite(String existing, boolean fileExists) {
        return existing == null && fileExists;
    }

    // ==================== 任务行构建（纯函数，可脱机回归）====================

    /**
     * 构建一条 Markdown 任务行（**不含**结尾换行）。
     *
     * @param content 已经由 {@link TodoWriter#buildContent} 渲染好的正文（保证含取件码）
     * @param emoji   任务开头标记，null/空 = 不加
     * @param dueDate 到期日 yyyy-MM-dd；null/空 = 不加 📅 字段
     * @param tags    逗号分隔标签；null/空 = 不加
     */
    public static String buildTaskLine(String content, String emoji, String dueDate, String tags) {
        StringBuilder sb = new StringBuilder(TODO);
        String e = oneLine(emoji);
        if (!e.isEmpty()) sb.append(e).append(' ');
        // 正文来自可自定义模板，可能自带换行 —— 一条任务必须是**一行**，
        // 否则会被 Obsidian 拆成多行，其中半截若是复选框还会被清理逻辑误判。
        sb.append(oneLine(content));
        if (dueDate != null && !dueDate.trim().isEmpty()) {
            sb.append(' ').append(DUE_EMOJI).append(' ').append(oneLine(dueDate));
        }
        // 标签规范化：去掉 # 前缀重复、空格，统一成 #a #b
        String t = normalizeTags(tags);
        if (!t.isEmpty()) sb.append(' ').append(t);
        return sb.toString();
    }

    /** 折叠换行与制表符成单个空格（构建单行 Markdown 任务用） */
    static String oneLine(String s) {
        if (s == null) return "";
        return s.replaceAll("[\\r\\n\\t]+", " ").trim();
    }

    /** 前缀匹配的「边界」：后面不再是字母/数字/连字符（用于「1号柜」不误命中「1号柜区」） */
    static boolean isBoundary(char c) {
        return !Character.isLetterOrDigit(c) && c != '-' && c != '_';
    }

    /** ASCII 字母/数字（注意：汉字也算 {@code isLetterOrDigit}，所以这里必须手写范围） */
    static boolean isAsciiAlnum(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    /** 地址词：紧邻格口号时说明那是楼栋/单元/航站楼编号，不是快递格口 */
    private static final String ADDRESS_WORDS = "\u680B\u5E62\u5355\u5143\u697C\u5BA4\u5C42\u9662\u8857\u8DEF\u533A\u822A";

    /** 标签规范化：逗号/顿号/空格分隔 → "#a #b"；已带 # 的不重复加 */
    public static String normalizeTags(String tags) {
        if (tags == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String raw : tags.split("[,，、;；\\s]+")) {
            String t = raw.trim();
            while (t.startsWith("#")) t = t.substring(1);
            if (t.isEmpty()) continue;
            // 标签字符白名单：Obsidian 标签不允许空格与标点
            StringBuilder clean = new StringBuilder();
            for (int i = 0; i < t.length(); i++) {
                char c = t.charAt(i);
                if (Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '/') clean.append(c);
            }
            if (clean.length() == 0) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append('#').append(clean);
        }
        return sb.toString();
    }

    /** 到期日 = 明天（取件码的默认心理预期；用户可在设置里关掉） */
    public static String dueTomorrow() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
                .format(new Date(System.currentTimeMillis() + 24L * 3600 * 1000));
    }

    /** 新文件首次创建时写入的头部（H1 + 一句说明，避免 Obsidian 打开是空文件） */
    public static String fileHeader() {
        return "> 由「取件码助手」自动追加（LSPosed 模块）。Tasks 插件可直接查询本文件里的 `#取件` 任务。\n";
    }

    // ==================== 「已取件」：改文本而不是 UPDATE ====================

    /**
     * 在文件文本里把包含 code 的未完成任务改成已完成（纯函数，脱机可测）。
     *
     * <p>只改 {@code - [ ]} → {@code - [x]}，**不动行的其余内容**（保留 due/tags 等元数据）。</p>
     *
     * @return ChangeResult：changed 是否真的改动了；text 新文本；hit 命中的行（用于诊断）
     */
    public static ChangeResult markDoneInText(String text, String code) {
        ChangeResult r = new ChangeResult();
        r.text = text == null ? "" : text;
        if (code == null || code.trim().isEmpty()) return r;
        String[] lines = r.text.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            // 只认未完成的复选框；已完成的（- [x]）不动
            if (!r.changed && trimmed.startsWith(TODO.trim())) {
                // 必须按「带边界的取件码」匹配：4-9626 是 16-4-9626 的子串，
                // 用 contains 会把取件标到隔壁那个包裹上。
                if (containsCode(line, code)) {
                    int idx = line.indexOf(TODO.trim());
                    line = line.substring(0, idx) + DONE.trim() + line.substring(idx + TODO.trim().length());
                    r.changed = true;
                    r.hit = line.trim();
                }
            }
            sb.append(line);
            if (i < lines.length - 1) sb.append('\n');
        }
        r.text = sb.toString();
        return r;
    }

    /** {@link #markDoneInText} 的返回值 */
    public static class ChangeResult {
        public boolean changed;
        public String text = "";
        public String hit = "";
    }

    /** {@link #fillBlankInText} 的返回值 */
    public static class MergeResult {
        public final boolean changed;
        public final String text;
        public MergeResult(boolean changed, String text) {
            this.changed = changed;
            this.text = text;
        }
    }

    /**
     * 同码后来消息「只补空缺」：找到含该取件码的**未完成任务行**，只补它正文里的
     * 来源 / 地点空缺，**不改已有值、不动时间、不动 {@code 📅} 到期日与 {@code #标签}**。
     *
     * <p>与 {@link TodoContentMerge#fill} 同一套语义（只认默认模板的四段
     * {@code 取件码 X｜来源｜地点｜时间}；解析不出来就返回 {@code changed=false}，
     * 绝不猜用户的自定义格式）。</p>
     *
     * <p>只处理第一条命中的未完成任务行 —— 同一取件码在文件里出现两行本来就不该发生。</p>
     */
    public static MergeResult fillBlankInText(String text, String code,
                                              String newSource, String newPlace) {
        if (text == null || code == null || code.trim().isEmpty()) return null;
        String[] lines = text.split("\n", -1);
        boolean changed = false;
        for (int i = 0; i < lines.length; i++) {
            String raw = lines[i];
            String trimmed = raw.trim();
            if (!trimmed.startsWith(TODO.trim())) continue;   // 只动未完成的
            if (!containsCode(trimmed, code)) continue;
            int at = raw.indexOf(TODO);
            if (at < 0) continue;
            String body = raw.substring(at + TODO.length());   // 正文 + 可能的 📅/#标签
            String contentPart = taskContentPart(body);
            TodoContentMerge.Result r = TodoContentMerge.fill(contentPart.trim(), code, newSource, newPlace);
            if (!r.changed) continue;
            // 只替换正文部分，后缀（due / tags）原样保留
            lines[i] = raw.substring(0, at + TODO.length()) + r.content
                    + body.substring(contentPart.length());
            changed = true;
            break;
        }
        return new MergeResult(changed, String.join("\n", lines));
    }

    /**
     * 从任务行正文里切出「模板内容」部分：截到第一个 {@code " 📅"} 或 {@code " #"} 之前。
     *
     * <p>{@code TodoContentMerge} 只认四段内容，若把 due/tags 一起喂进去就会解析失败。
     * 这里只负责切分，不判断内容是否合法（那交给 merge）。</p>
     */
    static String taskContentPart(String body) {
        if (body == null) return "";
        int cut = body.length();
        int i = body.indexOf(" " + DUE_EMOJI);
        if (i >= 0) cut = Math.min(cut, i);
        int j = body.indexOf(" #");
        if (j >= 0) cut = Math.min(cut, j);
        return body.substring(0, cut);
    }

    /**
     * 剔除**本模块写的、已完成**的任务行（{@code - [x]} / {@code - [X]}）。
     *
     * <p>用户要求：每次写入前清掉已取件的项，避免取件码越积越多（与 nubia 侧同策略）。</p>
     *
     * <p>⚠️ 归属判据是本方法的关键。此前只看「这一行是不是已完成复选框」，于是
     * 用户在同一个笔记里的 {@code - [x] 买菜} 会被一起删掉 —— 而本后端支持把目标设成
     * 「每日笔记」（{@code yyyy-MM-dd.md}），那条笔记就是用户当天的日记。
     * 现在只删本模块认得的行：<b>含取件码形态</b>且<b>含「取件码」字样或模块标签</b>
     * （见 {@link #isOwnTaskBody}），**或者它的缩进子块里有这样的行**（分组父任务本身不带码）。
     * 认不出就不删（宁可留一条，也不删错一行）。</p>
     *
     * <p>⚠️ 另外**不能删掉还带着未完成子任务的父任务** —— 任务按货柜分组后，
     * 父任务下面挂着多个快递子任务；父任务被勾完成、子任务还没取完时整段删掉，
     * 会把没取的快递一起弄丢。这种情况只把父任务自己的复选框改回未完成（保留它作为分组标题）。</p>
     *
     * @param text 文件全文
     * @param tags 模块标签（逗号分隔亦可，内部会规范化）；空串 = 只看「取件码」字样
     */
    public static PurgeResult purgeDone(String text, String tags) {
        PurgeResult r = new PurgeResult();
        if (text == null) { r.text = ""; return r; }
        String[] lines = text.split("\n", -1);
        boolean[] own = new boolean[lines.length];
        boolean[] drop = new boolean[lines.length];

        // ① 直接归属：自己带取件码 / 标签
        for (int i = 0; i < lines.length; i++) {
            String t = lines[i].trim();
            if (!(t.startsWith(TODO.trim()) || t.startsWith(DONE.trim()) || t.startsWith(DONE_UPPER.trim()))) continue;
            String body = t.substring(TODO.trim().length()).trim();
            own[i] = isOwnTaskBody(body, tags);
        }
        // ② 继承归属：分组父任务本身不带取件码（标题就是「N号柜」），
        //    只要它的缩进子块里有本模块的任务，这一行也算本模块的。
        //    从下往上扫，保证多层嵌套时子层先算完。
        for (int i = lines.length - 1; i >= 0; i--) {
            String t = lines[i].trim();
            if (!(t.startsWith(TODO.trim()) || t.startsWith(DONE.trim()) || t.startsWith(DONE_UPPER.trim()))) continue;
            if (own[i]) continue;
            int indent = indentOf(lines[i]);
            for (int j = i + 1; j < lines.length; j++) {
                if (lines[j].trim().isEmpty()) continue;
                if (indentOf(lines[j]) <= indent) break;   // 子块结束
                if (own[j]) { own[i] = true; break; }
            }
        }
        // ③ 只标出「本模块写的 + 已完成」的行；别人的 - [x] 一行都不动
        for (int i = 0; i < lines.length; i++) {
            String t = lines[i].trim();
            boolean done = t.startsWith("- [x]") || t.startsWith("- [X]");
            if (done && own[i]) drop[i] = true;
        }
        // ② 已完成的父任务若还有未完成子任务 → 不删，只把父任务改回未完成
        for (int i = 0; i < lines.length; i++) {
            if (!drop[i]) continue;
            int indent = indentOf(lines[i]);
            boolean hasOpenChild = false;
            for (int j = i + 1; j < lines.length; j++) {
                if (lines[j].trim().isEmpty()) continue;   // 空行不算子块结束
                int ci = indentOf(lines[j]);
                if (ci <= indent) break;                   // 同级或更低 → 子块结束
                if (lines[j].trim().startsWith("- [ ]")) { hasOpenChild = true; break; }
            }
            if (hasOpenChild) {
                drop[i] = false;
                lines[i] = lines[i].replaceFirst("- \\[[xX]\\]", "- [ ]");
            }
        }

        StringBuilder sb = new StringBuilder();
        int removed = 0;
        for (int i = 0; i < lines.length; i++) {
            if (drop[i]) { removed++; continue; }
            sb.append(lines[i]);
            if (i < lines.length - 1) sb.append('\n');
        }
        r.text = sb.toString();
        r.removed = removed;
        // changed 还要覆盖「父任务从 [x] 改回 [ ]」这种只改内容不删行的情况
        r.changed = removed > 0 || !r.text.equals(text);
        return r;
    }

    /** 兼容旧调用点：不带标签，只按「取件码形态 + 取件码字样」判断归属 */
    public static PurgeResult purgeDone(String text) {
        return purgeDone(text, "");
    }

    /** 行首缩进宽度（空格与 Tab 都算，Tab 记 4）；与 {@link #indentWidth} 同一实现 */
    private static int indentOf(String line) {
        return indentWidth(line);
    }

    /** {@link #purgeDone} 的返回值 */
    public static class PurgeResult {
        public boolean changed;
        public int removed;
        public String text = "";
    }

    // ==================== 按货柜分组（父任务 + 缩进子任务）====================

    /** 子任务缩进（Obsidian 标准；两个空格） */
    public static final String SUB_INDENT = "  ";

    /**
     * 按货柜组织一条待办：<b>父任务 = 货柜标题，子任务 = 该货柜的各个快递</b>。
     *
     * <pre>
     * - [ ] 1号柜
     *   - [ ] 📦 取件码 99-9-1789｜菜鸟驿站｜XX小区1号柜 📅 2026-10-11 #取件
     *   - [ ] 📦 取件码 99-9-3491｜菜鸟驿站｜XX小区1号柜 📅 2026-10-11 #取件
     * </pre>
     *
     * <p>用户要的就是这个：同一个货柜的快递收在一条待办下面，
     * 取件时按货柜走一趟即可，不用在几个货柜之间来回跑。</p>
     *
     * @param text        文件现有内容
     * @param groupTitle  货柜标题（如「1号柜」）
     * @param subtask     子任务行内容（不含前缀与缩进，如「📦 取件码 …」）
     * @return {@link GroupResult}：inserted=有没有写入；alreadyExisted=该码已在组里；
     *         text=新文本
     */
    public static GroupResult groupTask(String text, String groupTitle, String subtask) {
        GroupResult r = new GroupResult();
        r.text = text == null ? "" : text;
        if (groupTitle == null || groupTitle.trim().isEmpty()
                || subtask == null || subtask.trim().isEmpty()) {
            return r;
        }
        // 防御：调用方应传裸正文，但历史 bug 曾把带 "- [ ] " 前缀的整行传来，
        // 写出 "  - [ ] - [ ] …" 双前缀并破坏 fillBlankInText。这里统一再剥一次。
        String bare = subtask.trim();
        if (bare.startsWith(TODO.trim())) bare = bare.substring(TODO.trim().length()).trim();
        subtask = bare;

        String[] lines = r.text.split("\n", -1);

        // ① 找「父任务」：顶层（无缩进）的任务行，去掉前缀后以货柜标题开头。
        //
        // 不能要求「整行正文恰好等于货柜标题」：用户或 Tasks 插件会给父任务补
        // 📅 到期日 / #标签，那样每来一个新包裹都会再建一个同名父任务，
        // 同一个货柜被拆成好几段。这里只要求「以标题开头，且标题后是边界」。
        String gt = groupTitle.trim();
        int parent = -1;
        for (int i = 0; i < lines.length; i++) {
            String t = lines[i].trim();
            if (!t.startsWith(TODO)) continue;   // 已勾选的父任务不复用
            if (indentWidth(lines[i]) != 0) continue;          // 父任务必须在顶层
            String body = t.substring(TODO.length()).trim();
            if (!body.startsWith(gt)) continue;
            if (body.length() == gt.length() || isBoundary(body.charAt(gt.length()))) {
                parent = i;
                break;
            }
        }

        if (parent < 0) {
            // 没有该货柜的父任务 → 新建「父 + 子」
            StringBuilder sb = new StringBuilder(r.text);
            if (sb.length() > 0 && !r.text.endsWith("\n")) sb.append('\n');
            sb.append(TODO).append(gt).append('\n');
            sb.append(SUB_INDENT).append(TODO).append(subtask.trim()).append('\n');
            r.text = sb.toString();
            r.inserted = true;
            r.createdParent = true;
            return r;
        }

        // ② 父任务已存在：先在该父任务下找子任务，判重（按取件码，带边界）
        String code = firstCode(subtask);
        int parentIndent = indentWidth(lines[parent]);
        int lastChild = parent;
        for (int j = parent + 1; j < lines.length; j++) {
            if (lines[j].trim().isEmpty()) continue;
            if (indentWidth(lines[j]) <= parentIndent) break;   // 子块结束
            lastChild = j;
            String ct = lines[j].trim();
            if (!ct.startsWith(TODO)) continue;  // 已完成子任务不算「已存在」
            String cbody = ct.substring(TODO.length()).trim();
            // 「该码已在这个柜子下面」的判据：能取到码就按码比（带边界），
            // 取不到才退回整行包含（模板里可能没有标准码形态）。
            boolean dup = code.isEmpty() ? cbody.contains(subtask.trim()) : containsCode(cbody, code);
            if (dup) {
                r.alreadyExisted = true;
                return r;
            }
        }

        // ③ 追加到父任务子块末尾
        java.util.List<String> out = new java.util.ArrayList<String>();
        for (int i = 0; i < lines.length; i++) {
            out.add(lines[i]);
            if (i == lastChild) {
                out.add(SUB_INDENT + TODO + subtask.trim());
            }
        }
        r.text = String.join("\n", out);
        r.inserted = true;
        return r;
    }

    /** {@link #groupTask} 的返回值 */
    public static class GroupResult {
        public boolean inserted;
        public boolean alreadyExisted;
        public boolean createdParent;
        public String text = "";
    }

    /** 行首缩进宽度（空格与 Tab） */
    static int indentWidth(String line) {
        if (line == null) return 0;
        int n = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') n++;
            else if (c == '\t') n += 4;
            else break;
        }
        return n;
    }

    // ==================== 精简标题（「几号柜」）====================

    /**
     * 从地点里提出**柜号**，用作 nubia 待办的标题，例如
     * 「中卫沙坡头区天翼公共服务站1号兔喜快递柜」→「1号柜」。
     *
     * <p>用户要求：标题精简为「几号柜」（也可能没有柜号）。</p>
     *
     * <p>识别顺序（先具体后宽泛）：</p>
     * <ol>
     *   <li>{@code N号柜} / {@code N号快递柜} —— 最直接；</li>
     *   <li>{@code N柜} / {@code N号}；</li>
     *   <li>{@code A-12} 这类「字母-数字」格口号（丰巢常见）；</li>
     *   <li>都没有 → 返回空串，调用方决定用什么兜底。</li>
     * </ol>
     * 同时会把中文数字（一~十、十一~九十九）转成阿拉伯数字。
     */
    public static String extractLockerLabel(String place) {
        if (place == null || place.trim().isEmpty()) return "";
        String s = place.trim();

        // ① N号…柜：「号」与「柜」之间常夹着品牌名，例如
        //    「1号兔喜快递柜」「2号丰巢智能柜」——所以中间允许最多 6 个字。
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("([0-9]{1,4}|[一二三四五六七八九十]{1,3})\\s*号[^，。;；]{0,6}?柜")
                .matcher(s);
        if (m.find()) return cnNum(m.group(1)) + "号柜";

        // ② N柜 / N号柜（紧邻，无中间词）
        m = java.util.regex.Pattern
                .compile("([0-9]{1,4}|[一二三四五六七八九十]{1,3})\\s*柜")
                .matcher(s);
        if (m.find()) return cnNum(m.group(1)) + "号柜";

        // ③ 丰巢常见格口号：A-12 / B2-05（字母后面可以跟两段数字）
        //
        // ⚠️ 不能只要求「字母 + 1~3 位数字出现在任意位置」：
        //    「万科A3栋」「T2航站楼」都会被当成格口号，父任务标题变成 A3 / T2，
        //    包裹被分到完全错误的分组里。这里逐个人工判定上下文：
        //      · 紧邻 ASCII 字母/数字 → 是更长编号的一部分（AB12 / A1234），跳过；
        //      · 前后是地址词（栋/单元/楼/区/航…）→ 楼栋号或航站楼号，跳过；
        //      · 其余（「格口A-12」「丰巢 A-12」「A-12」）接受。
        m = java.util.regex.Pattern.compile("([A-Za-z]-?[0-9]{1,3}(?:-[0-9]{1,3})?)").matcher(s);
        while (m.find()) {
            char before = m.start() > 0 ? s.charAt(m.start() - 1) : '\0';
            char after = m.end() < s.length() ? s.charAt(m.end()) : '\0';
            if (isAsciiAlnum(before) || isAsciiAlnum(after)) continue;
            if (before != '\0' && ADDRESS_WORDS.indexOf(before) >= 0) continue;
            if (after != '\0' && ADDRESS_WORDS.indexOf(after) >= 0) continue;
            return m.group(1).replaceAll("[\\s]", "").toUpperCase(java.util.Locale.ROOT);
        }

        return "";
    }

    /** 中文数字 → 阿拉伯数字（覆盖 1~99；认不出就原样返回） */
    public static String cnNum(String s) {
        if (s == null) return "";
        if (s.matches("\\d+")) return s;
        String digits = "零一二三四五六七八九";
        // 单字：十 单独出现是 10（必须先于「单字直接映射」判定，
        // 因为 digits.indexOf('十') 是 -1，会走成"原样返回"）
        if ("十".equals(s)) return "10";
        if (s.length() == 1) {
            int i = digits.indexOf(s.charAt(0));
            return i > 0 ? String.valueOf(i) : s;
        }
        int idx = s.indexOf('十');
        if (idx < 0) return s;
        int tens = 1;
        if (idx > 0) {
            int t = digits.indexOf(s.charAt(idx - 1));
            if (t > 0) tens = t;
        }
        int ones = 0;
        if (idx + 1 < s.length()) {
            int o = digits.indexOf(s.charAt(idx + 1));
            if (o >= 0) ones = o;
        }
        return String.valueOf(tens * 10 + ones);
    }

    // ==================== 诊断文案 ====================

    /** 供体检项展示的一句话 */
    public static String describe(Context ctx) {
        if (!isConfigured(ctx)) {
            return "未配置库路径 → 设置页「写入目标」里点「配置 Obsidian 库…」手填库根目录";
        }
        String target = targetPath(ctx);
        return "库：" + vaultPath(ctx) + " → 文件：" + relFile(ctx)
                + (target == null ? "（路径校验未通过）" : "");
    }
}
