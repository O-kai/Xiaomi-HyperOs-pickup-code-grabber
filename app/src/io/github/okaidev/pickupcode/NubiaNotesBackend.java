package io.github.okaidev.pickupcode;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * nubia / 红魔（MyOS）记事本后端。
 *
 * <h2>目标库（真机确认过的形态）</h2>
 * <pre>
 * 库：/data/user/0/cn.nubia.notepad.preset/databases/notepad.db
 * 表：notes      —— classify=-10000 是待办、0 是普通笔记
 * 正文：content 列存的是**文件名**，真正的内容在
 *       /data/user/0/cn.nubia.notepad.preset/files/user-0/&lt;hash&gt;_&lt;ts&gt;.xml
 * 完成态：db 里没有完成列，只在正文 XML 的
 *       &lt;nubia-note todo_title_checked="0"&gt;&lt;item type="text" checked="0" content="…" /&gt;
 * </pre>
 *
 * <h2>为什么写入是「先落 XML、再插 db 行」</h2>
 * 只插 db 会得到一条「有标题、点进去空白」的坏记录。所以
 * {@link #buildWrite} 一次产出 XML 内容 + INSERT 语句，调用方
 * （{@code TodoWriter.writeNubia}）先写 XML，成功后才插行。
 *
 * <h2>适配其它 MyOS 版本</h2>
 * {@link #recon} / {@link #discover} 保留了「列包名、列库、读建表语句」的只读侦察能力，
 * 用于其它机型/其它 MyOS 版本。侦察结果通过 {@link #saveProfile} 落盘，
 * 之后的写入用 {@link #knownProfile} 给出的固定 profile —— 也就是
 * <b>运行时不再做探测</b>：探测本身要跑 su，失败时还会把「su 不可用」
 * 伪装成「库里没有表」。
 *
 * <h2>⚠️ 写入语句是固定的</h2>
 * {@link #buildWrite} 里的 INSERT 写死了 {@code notes} 表与 14 个列名（都来自真机导出的
 * 建表语句）。换机型若列不全，写入会报 {@code no such column} —— 这是刻意的取舍：
 * 与其按猜测拼列名把数据写脏，不如明确失败。
 */
public class NubiaNotesBackend {

    /** 与主配置一致 */
    private static final String PREFS = "dedup";

    // ==================== 候选集合（侦察用）====================

    /**
     * 疑似「nubia/中兴 记事本」的包名候选。
     * 前缀匹配 + 关键字匹配双管齐下（见 {@link #isCandidatePkg}），因为红魔/nubia/中兴
     * 三个品牌的包名并不统一，且部分机型会把记事本并入「便签/备忘录」。
     */
    static final String[] PKG_PREFIXES = {"cn.nubia", "com.nubia", "com.zte", "nubia"};

    /** {@link #looksLikeNubia()} 的缓存（null = 还没算） */
    private static volatile Boolean nubiaRom;

    /**
     * 本机是不是 nubia / 红魔 / 中兴系（不需要 Context，可在任意进程调用）。
     *
     * <p>用途：{@code availableTodoTargets()} 用它决定「写入目标」里要不要露出 nubia 这一项。
     * 之前是无条件露出，小米机上也能勾——勾了必然失败（那台机器上根本没有这个库），
     * 等于把「本机没这个功能」做成了「功能坏了」。</p>
     *
     * <p>只决定「要不要主动露出」：已经不显示时，用户历史勾选仍保留在
     * {@code normalize()} 里，不会因为换了判定条件就把设置清掉。</p>
     */
    public static boolean looksLikeNubia() {
        Boolean c = nubiaRom;
        if (c != null) return c;
        boolean v;
        try {
            String brand = (Build.BRAND + " " + Build.MANUFACTURER).toLowerCase(Locale.ROOT);
            v = brand.contains("nubia") || brand.contains("redmagic") || brand.contains("zte");
        } catch (Throwable t) {
            v = false;
        }
        nubiaRom = v;
        return v;
    }

    /** 包名里出现任一关键字就认为是候选（配合上面的前缀） */
    static final String[] PKG_KEYWORDS = {"note", "notes", "notepad", "memo", "todo", "task", "记事", "便签"};

    /** databases 目录下的库名候选（notepad.db 居首：真机确认） */
    static final String[] DB_CANDIDATES = {
            "notepad.db",
            "note.db", "notes.db", "nubia_note.db", "note_pad.db", "notedb.db",
            "memo.db", "todo.db", "tasks.db", "task.db", "record.db",
    };

    /**
     * 表名候选，按「像待办的概率」排序。
     *
     * <p>⭐ 真机确认（nubia 记事本 14.07.55，用户导出 notepad.db 实测）：
     * 库名 <b>notepad.db</b>、表名 <b>notes</b>，建表语句为
     * {@code CREATE TABLE notes (_id INTEGER PRIMARY KEY,title TEXT,content TEXT,created LONG,
     * modified LONG,classify INTEGER,resource TEXT,remind INTEGER,remind_time LONG,mode INTEGER,
     * top INTEGER,deleted INTEGER NOT NULL DEFAULT 0,attachment INTEGER NOT NULL DEFAULT 1,
     * server_id LONG NOT NULL DEFAULT 0,modify INTEGER NOT NULL DEFAULT 1,
     * extra_1 INTEGER NOT NULL DEFAULT 0,second_title TEXT)}。</p>
     *
     * <p>应用里有独立的待办模块（{@code cn/nubia/notepad/todo/CreateOrEditTodoDialog}、
     * {@code TodoRecyclerAdapter}、{@code CompleteTodoItem}），待办与笔记**共用 notes 表**。</p>
     *
     * <p>待办的写入形态另有两道证据（见 {@link #buildNoteXml} 与 {@link #markItemChecked}）：
     * 作者在真机上抓到的待办样本为
     * {@code <nubia-note todo_title_checked="0"><item type="text" checked="0" content="…" /></nubia-note>}，
     * 完成态只体现在正文 XML、db 里没有完成列。早先这里写过「库里一行待办都没有、
     * 完成语义没有证据」，那是导出样本阶段的结论，已被后续真机抓包推翻，别再据此判断。</p>
     */
    static final String[][] TABLE_CANDIDATES = {
            {"notes", "note"},
            {"todo", "todo"},
            {"todos", "todo"},
            {"task", "todo"},
            {"tasks", "todo"},
            {"note_todo", "todo"},
            {"notepad_todo", "todo"},
            {"note", "note"},
            {"memo", "note"},
            {"memos", "note"},
            {"notepad", "note"},
            {"notepad_note", "note"},
            {"nubia_note", "note"},
            {"record", "note"},
    };

    /**
     * 正文列候选（按优先级）。
     *
     * <p>⭐ 真机确认：nubia 记事本的**显示正文是 {@code title}**，不是 {@code content}。
     * 证据：应用自己的 INSERT 语句是
     * {@code INSERT INTO notes(title, content, created, modified, top, classify) VALUES (...)}；
     * 且真实数据里 {@code content} 常是 {@code 297a8fa00d6a7f8d98d06780c0bf7545_1770620}
     * 这种「哈希_数字」外部文件指针，而可读文本在 {@code title}。</p>
     */
    static final String[] CONTENT_COLS = {
            "title",          // ← nubia 的真实显示列，放首位
            "content", "text", "note_content", "body", "detail", "summary", "name", "note",
    };

    /** 完成标志列候选（nubia 的待办是 title 前缀标记，没有独立完成列） */
    static final String[] DONE_COLS = {
            "is_finish", "finished", "is_done", "is_done_flag", "is_finished",
            "done", "isdone", "isfinish", "done_flag", "completed", "is_complete", "status",
    };

    /**
     * 排序/置顶列候选（越大越靠前，用于「新码置顶」）。
     * ⭐ nubia 的真实置顶列就叫 {@code top}（0/1），放首位。
     */
    static final String[] SORT_COLS = {
            "top", "custom_sort_id", "sort_id", "sort_order", "sortorder", "sort_index",
            "sortindex", "order_index", "orderindex", "order_num", "ordernum", "sort",
            "top_time", "weight", "seq", "position", "priority",
    };

    /**
     * 时间列候选。
     * ⭐ nubia 用的是 {@code created} / {@code modified}（不是 create_time），两者都放前面。
     */
    static final String[] TIME_COLS = {
            "created", "modified", "create_time", "created_time", "create_at", "ctime",
            "gmt_create", "modify_time", "update_time", "mtime",
    };

    /** 删除标志列候选（nubia 用 deleted，软删除） */
    static final String[] DELETED_COLS = {"deleted", "is_deleted", "is_del", "del_flag"};

    /**
     * ⭐ nubia 特有的 NOT NULL 列（建表语句里带 DEFAULT，但显式给值更稳）。
     * 这些列名不在上面的通用候选里，插入时要一并补上。
     */
    static final String[] EXTRA_INT_COLS = {"attachment", "modify", "extra_1", "server_id"};

    /** 已知 nubia 后端标识（写进 backend_override 用） */
    public static final String BACKEND_NUBIA = "nubia_notes";

    // ==================== 侦察结果模型 ====================

    /** 一次侦察的全部发现 */
    public static class Recon {
        /** 候选包 */
        public final List<String> pkgs = new ArrayList<String>();
        /** 包 → databases 目录下的文件列表 */
        public final List<String[]> dbLists = new ArrayList<String[]>();
        /** 包 → data 目录可读性 */
        public final List<String> notes = new ArrayList<String>();
        /** 原始命令输出（原样进诊断报告，供作者分析） */
        public final StringBuilder raw = new StringBuilder();

        public boolean isEmpty() { return pkgs.isEmpty(); }
    }

    /** 对某个库的 schema 发现结果 */
    public static class Discovery {
        public String pkg = "";
        public String dbPath = "";
        public String table = "";
        public String kind = "";              // todo / note
        public String contentCol = "";
        public String doneCol = "";           // 可能为空（note 型）
        public String sortCol = "";           // 可能为空
        public String timeCol = "";           // 可能为空
        public String deletedCol = "";        // 可能为空
        public final List<String> allTables = new ArrayList<String>();
        public final List<String> tableInfo = new ArrayList<String>();
        /** 目标表**实际存在**的列名集合（用来决定要不要补 attachment/modify/extra_1/server_id） */
        public final List<String> tableCols = new ArrayList<String>();
        /** `.schema` 的原始输出（排查用：能直接看出库到底长什么样） */
        public String rawSchema = "";
        /** 侦察过程中的提示（降级说明等），会进诊断报告 */
        public final List<String> notes = new ArrayList<String>();
        public String problem = "";           // 非空 = 为什么不能用

        public boolean usable() { return problem.isEmpty() && !table.isEmpty() && !contentCol.isEmpty(); }
    }

    private NubiaNotesBackend() { }

    // ==================== 1) 包 / 库侦察 ====================

    /**
     * 列出疑似记事本包及其数据库文件。
     *
     * <p>为什么不用 {@code pm list packages}：{@link Diagnostics#suExecPublic} 会执行
     * {@code cmd.replace("\"","'")}，而包名/路径本身不含双引号，
     * 所以这条路是安全的；但仍然**不复用** suExecPublic，改用本类自己的 exec，
     * 以免日后上游改 suExec 的引号策略时这里静默失效。</p>
     *
     * <p>命令一次跑完：{@code pm list packages} 过滤 → 对每个包列 files/databases → 收尾哨兵。</p>
     */
    public static Recon recon() {
        Recon r = new Recon();
        String[] pkgs = allPackages();
        for (String p : pkgs) {
            if (!isCandidatePkg(p)) continue;
            r.pkgs.add(p);
        }
        if (r.pkgs.isEmpty()) {
            r.notes.add("未发现任何 nubia/中兴 记事本候选包（前缀 "
                    + java.util.Arrays.toString(PKG_PREFIXES) + " + 关键字 "
                    + java.util.Arrays.toString(PKG_KEYWORDS) + "）");
            return r;
        }
        for (String p : r.pkgs) {
            String dir = "/data/user/0/" + p + "/databases";
            String[] out = su(new String[]{"ls -l " + dir + " 2>&1; echo " + OBS_MARK});
            String text = out == null || out[0] == null ? "" : out[0].replace(OBS_MARK, "").trim();
            r.raw.append("### ").append(p).append("\n").append(text).append("\n\n");
            if (text.contains("No such file") || text.contains("Permission denied") || text.isEmpty()) {
                r.notes.add(p + "：databases 目录读不到（" + firstLine(text) + "）");
            } else {
                r.dbLists.add(new String[]{p, text});
            }
        }
        return r;
    }

    /** 全部已安装包名（含 system） */
    static String[] allPackages() {
        String[] out = su(new String[]{"pm list packages 2>/dev/null; echo " + OBS_MARK});
        if (out == null || out[0] == null) return new String[0];
        List<String> list = new ArrayList<String>();
        for (String line : out[0].split("\n")) {
            line = line.trim();
            // 两种形态都兼容：pm 输出的 "package:xxx" 与直接列目录得到的 "xxx"
            if (line.startsWith("package:")) line = line.substring("package:".length());
            if (line.isEmpty() || line.contains("/") || line.contains(" ")) continue;
            if (line.equals(OBS_MARK)) continue;
            if (line.indexOf('.') < 0) continue;
            list.add(line);
        }
        return list.toArray(new String[0]);
    }

    /** 包名候选判定：前缀命中，或（前缀 + 关键字共同命中） */
    static boolean isCandidatePkg(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        // 已确认的干扰包直接排除（游戏笔记里没有 notes 表，别再列出来当噪音）
        if (isExcludedPkg(pkg)) return false;
        boolean prefixHit = false;
        for (String p : PKG_PREFIXES) {
            if (pkg.startsWith(p)) { prefixHit = true; break; }
        }
        if (!prefixHit) return false;
        String lower = pkg.toLowerCase(java.util.Locale.ROOT);
        for (String k : PKG_KEYWORDS) {
            if (lower.contains(k)) return true;
        }
        // 纯前缀 + 以 .note/.memo 结尾这类也放进来（例如 cn.nubia.notepad 已覆盖）
        return lower.endsWith(".note") || lower.endsWith(".notes") || lower.endsWith(".memo");
    }

    // ==================== 2) schema 发现 ====================

    /**
     * 对指定库做 schema 发现。**只读，不写任何东西。**
     *
     * @param dbPath 如 /data/user/0/cn.nubia.notepad/databases/note.db
     */
    public static Discovery discover(String dbPath) {
        Discovery d = new Discovery();
        d.dbPath = dbPath;
        String pathError = ObsidianStore.validateShellSafe(dbPath);
        if (pathError != null) {
            d.problem = "库路径非法：" + pathError;
            return d;
        }
        // 一次性取回：表清单 + 建表语句。
        //
        // ⚠️ 约束一：整条命令**不得出现双引号**（`sh -c` → `su -c` 两层会剥掉它，
        //    实测把 `/system/bin/sh、sqlite3、inaccessible…` 当成了表名）。
        // ⚠️ 约束二：只用**最基础、所有 sqlite3 构建都有**的能力。
        //    之前这里用了 `sqlite3 -cmd .mode -cmd list -cmd .separator -cmd '|'`，
        //    多重 -cmd 并非所有构建都支持；一旦不支持，PRAGMA 就不执行，
        //    表现恰好是「库里没有表（空库）」—— 一个会把人带偏的假象。
        //    现在只用 `.tables` 与 `.schema`：前者拿表名，后者拿建表语句（列名从里面解析）。
        StringBuilder cmd = new StringBuilder();
        cmd.append("sqlite3 ").append(dbPath).append(" '.tables' 2>&1; ");
        cmd.append("echo ###SCHEMA###; ");
        cmd.append("sqlite3 ").append(dbPath).append(" '.schema' 2>&1; ");
        cmd.append("echo ").append(OBS_MARK);
        String[] out = su(new String[]{cmd.toString()});
        String text = out == null || out[0] == null ? "" : out[0].replace(OBS_MARK, "").trim();
        d.tableInfo.add(text);
        if (text.isEmpty()) {
            d.problem = "探测命令没有输出（su 没跑起来，或库被 WAL 独占）";
            return d;
        }
        if (text.contains("unable to open")) {
            d.problem = "打不开库：" + firstLine(text);
            return d;
        }
        if (text.contains("no such table") || text.contains("Error")) {
            d.problem = "sqlite3 报错：" + firstLine(text);
            return d;
        }

        // 解析输出：
        //   第 1 段（`###SCHEMA###` 之前）= `.tables` 的空格分隔表名
        //   第 2 段 = `.schema` 的建表语句（列名从里面解析）
        int sepIdx = text.indexOf("###SCHEMA###");
        String tablesPart = sepIdx >= 0 ? text.substring(0, sepIdx) : text;
        String schemaPart = sepIdx >= 0 ? text.substring(sepIdx + "###SCHEMA###".length()) : "";
        d.rawSchema = schemaPart.trim();
        for (String t : tablesPart.split("\\s+")) {
            t = t.trim();
            // 表名白名单：只允许字母数字下划线（防止把 shell 报错文本当成表名，
            // 那个坑实际发生过：界面上显示过「实际表: [sh:;, sqlite3;, inaccessible…]」）
            if (t.isEmpty() || !t.matches("[A-Za-z_][A-Za-z0-9_]*")) continue;
            d.allTables.add(t);
        }
        if (d.allTables.isEmpty()) {
            // 区分「真空库」和「.tables 没输出」：把原始输出带出来，免得又是假结论
            d.problem = "库里没有表（空库）。.tables 原始输出=["
                    + clip(tablesPart, 120) + "]"
                    + (d.rawSchema.isEmpty() ? "，.schema 也为空" : "");
            return d;
        }

        // 收集全部列名（跨表并集，从建表语句里解析）
        Set<String> allCols = new LinkedHashSet<String>();
        for (String t : d.allTables) allCols.addAll(colsOfTable(schemaPart, t));

        // 选表：优先 todo 型，其次 note 型；先按候选顺序匹配表名
        for (String[] cand : TABLE_CANDIDATES) {
            String t = cand[0];
            if (d.allTables.contains(t)) { d.table = t; d.kind = cand[1]; break; }
        }
        if (d.table.isEmpty()) {
            // 退一步：表名里含 note/todo/task/memo 的也认。
            // ⚠️ 必须先扫完所有表再定：只认第一个命中的话，
            //    "库里同时有 note 和 todo 表、且 note 在 table_info 里排前面" 时会错选 note 表，
            //    于是「新码置顶」和「已取件写完成列」两个能力都被白白降级。
            //    优先级：todo 型 > note 型。
            String noteFallback = "";
            String noteFallbackKind = "";
            for (String t : d.allTables) {
                String lower = t.toLowerCase(java.util.Locale.ROOT);
                if (lower.contains("todo") || lower.contains("task")) {
                    d.table = t;
                    d.kind = "todo";
                    break;
                }
                if (noteFallback.isEmpty()
                        && (lower.contains("note") || lower.contains("memo") || lower.contains("record"))) {
                    noteFallback = t;
                    noteFallbackKind = "note";
                }
            }
            if (d.table.isEmpty() && !noteFallback.isEmpty()) {
                d.table = noteFallback;
                d.kind = noteFallbackKind;
            }
        }
        if (d.table.isEmpty()) {
            d.problem = "库里没有像「记事/待办」的表，实际表：" + d.allTables;
            return d;
        }

        // 选列（只在该表的列集合里选；上面 collect 的是并集，这里收紧到目标表）
        Set<String> cols = colsOfTable(text, d.table);
        if (cols.isEmpty()) cols = allCols;   // 解析失败时退回并集，宁可多认不可漏
        d.tableCols.addAll(cols);
        d.contentCol = firstMatch(cols, CONTENT_COLS);
        d.doneCol = firstMatch(cols, DONE_COLS);
        d.sortCol = firstMatch(cols, SORT_COLS);
        d.timeCol = firstMatch(cols, TIME_COLS);
        d.deletedCol = firstMatch(cols, DELETED_COLS);

        if (d.contentCol.isEmpty()) {
            d.problem = "表 " + d.table + " 里找不到正文列（候选："
                    + java.util.Arrays.toString(CONTENT_COLS) + "），实际列：" + cols;
            return d;
        }
        if ("todo".equals(d.kind) && d.doneCol.isEmpty()) {
            // 待办型但没有完成标志列 → 降级成笔记型，仍可写但无法「已取件」
            d.notes.add("表 " + d.table + " 没有完成标志列，「已取件」将降级为在文本后追加标记");
        }
        return d;
    }

    /**
     * 从 {@code .schema} 输出里解析出指定表的列名。
     *
     * <p>为什么解析建表语句而不是用 {@code PRAGMA table_info}：
     * 后者要按表名拼 SQL（表名不能当字符串参数，只能拼），而拼进去的命令又要穿过
     * {@code sh -c} → {@code su -c} 两层，任何引号/特殊字符都会被剥 ——
     * 实测踩过两次。{@code .schema} 一条命令就能拿到所有表的定义，最省事也最稳。</p>
     *
     * <p>解析的是 {@code CREATE TABLE <名> (COL TYPE …, COL TYPE …)} 里的列名；
     * 会跳过约束关键字（PRIMARY/UNIQUE/CHECK/FOREIGN/CONSTRAINT）。</p>
     */
    static Set<String> colsOfTable(String schemaText, String table) {
        Set<String> cols = new LinkedHashSet<String>();
        if (schemaText == null || table == null || table.isEmpty()) return cols;
        // 大小写不敏感地找 CREATE TABLE <table> (  … )
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "CREATE\\s+TABLE\\s+[`\"\\[]?" + java.util.regex.Pattern.quote(table)
                        + "[`\"\\]]?\\s*\\(([^;]*)",
                java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL)
                .matcher(schemaText);
        if (!m.find()) return cols;
        String body = m.group(1);
        // 按顶层逗号切分（跳过括号内的逗号，例如 DECIMAL(10,2)）
        java.util.List<String> parts = new ArrayList<String>();
        int depth = 0;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < body.length(); i++) {
            char ch = body.charAt(i);
            if (ch == '(') depth++;
            else if (ch == ')') depth--;
            if (ch == ',' && depth == 0) {
                parts.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        if (cur.length() > 0) parts.add(cur.toString());

        String[] skip = {"PRIMARY", "UNIQUE", "CHECK", "FOREIGN", "CONSTRAINT"};
        for (String raw : parts) {
            String s = raw.trim();
            if (s.isEmpty()) continue;
            boolean isConstraint = false;
            String upper = s.toUpperCase(java.util.Locale.ROOT);
            for (String k : skip) {
                if (upper.startsWith(k)) { isConstraint = true; break; }
            }
            if (isConstraint) continue;
            // 列名 = 第一个 token，去掉反引号/双引号/方括号
            String name = s.split("\\s+")[0].trim();
            name = name.replace("`", "").replace("\"", "").replace("[", "").replace("]", "");
            if (!name.isEmpty()) cols.add(name);
        }
        return cols;
    }

    static String firstMatch(Set<String> cols, String[] candidates) {
        for (String c : candidates) {
            // 大小写不敏感匹配（sqlite 列名常见 camelCase 混用）
            for (String actual : cols) {
                if (actual.equalsIgnoreCase(c)) return actual;
            }
        }
        return "";
    }

    // ==================== 3) SQL 生成（只在发现成功后）====================

    /**
     * 把正文 XML 写进应用数据目录的 shell 命令（走 su）。
     *
     * <p>内容先 Base64（{@code NO_WRAP}）再经 heredoc 送入 —— 与 ObsidianStore 同一套
     * 防引号事故的做法。XML 里必然含 {@code "}，
     * 内联进 shell 命令会被 {@code Diagnostics.suExec} 的引号替换毁掉，所以**必须** Base64。</p>
     *
     * <p>附带 {@code chown}/{@code chmod}：XML 是给记事本 App（另一个 UID）读的，
     * root 直接创建的文件默认属主是 root，不改就可能被应用读不到。</p>
     */
    public static String xmlWriteCommand(String absPath, String xml) {
        String b64;
        try {
            b64 = android.util.Base64.encodeToString(xml.getBytes("UTF-8"),
                    android.util.Base64.NO_WRAP);
        } catch (Throwable t) {
            return null;
        }
        if (b64 == null || b64.isEmpty()) return null;
        // 路径来自 SharedPreferences，拼进 root 命令前必须过同一套校验
        String bad = shellUnsafe(absPath);
        if (bad != null) return null;
        int dir = absPath.lastIndexOf('/');
        String parent = dir > 0 ? absPath.substring(0, dir) : "/";
        String tmp = parent + "/.pickup_xml_$$.tmp";
        // 成败判据：整条走 && 链 + 原子 tmp/mv，只有写入与 mv 均成功才回显 OBS_MARK；
        // 末尾故意不加分号，以免上层拼 `; echo ...` 时形成 `;;` 触发 sh 语法错误。
        return "mkdir -p " + parent
                + " && printf '%s' '" + b64 + "' | base64 -d > " + tmp
                // 应用数据目录属主必须用 uid:gid（冒号连接）；否则 chown 会把 gid 当成文件名，
                // 报错被吞掉后 chmod 600 会让记事本 App 读不到 XML（表现为列表有标题、点进去空白）。
                + " && chown $(stat -c %u " + parent + "):$(stat -c %g " + parent + ") " + tmp
                + " && { restorecon " + tmp + " 2>/dev/null || true; }"
                + " && chmod 600 " + tmp
                + " && mv " + tmp + " " + absPath
                + " && echo " + OBS_MARK
                + " || { rm -f " + tmp + "; echo " + OBS_FAIL_MARK + "; }";
    }

    /**
     * 路径能否安全拼进 root shell 命令。
     *
     * @return null = 可以；非 null = 不安全的原因
     */
    static String shellUnsafe(String p) {
        return ObsidianStore.validateShellSafe(p);
    }

    /**
     * 查出「已完成的取件待办」的候选（id + 正文文件名），供清理使用。
     *
     * <p>用户要求：每次写入前清掉已取件的项，避免取件码越积越多。</p>
     *
     * <p>⚠️ 归属判据必须是「本模块写出来的<b>标题形态</b>」，不能是「标题里含某个中文词」。
     * 早先写的是 {@code LIKE '%号柜%'}（前后都有通配符），于是用户自己建的
     * 「去 1 号柜取快递」也会被当成我们的条目 —— 而后续动作是物理删除。
     * 现在改成 {@code LIKE '%号柜'}：<b>要求以「号柜」结尾</b>，
     * 「3号柜钥匙」「1号柜区」都不会命中。另一半是默认模板里的「取件码」字样。</p>
     *
     * <p>是否「已完成」要看正文 XML（db 里没有完成列），所以这里只返回候选，
     * 逐个判 checked 在 Java 侧做（读 XML 也走 ObsidianStore 的原语，避免 shell 引号问题）。</p>
     */
    public static String cleanupDoneQuerySql() {
        // 纯 SQL，由 TodoWriter.runSqlForPath 走「应用私有临时文件 + sqlite3 db < file」下发。
        return "SELECT n._id || '|' || n.content FROM notes n"
                + " WHERE n.deleted=0 AND n.classify=" + CLASSIFY_TODO
                + " AND (n.title LIKE " + sq("%" + LOCKER_TAG)
                + " OR n.title LIKE " + sq("%取件码%") + ")"
                + " AND n.content LIKE " + sq("%.xml") + " LIMIT 200";
    }

    /** 我们自己的条目在标题里的后缀（「N号柜」） */
    public static final String LOCKER_TAG = "号柜";

    /**
     * 软删除若干条记录（{@code deleted=1}）。
     *
     * <p>用软删而不是 {@code DELETE}：<b>判错了还能恢复</b>。记事本自己也是靠
     * {@code deleted=1} 隐藏条目的。正文 XML 也<b>不删</b>，留着可捞。</p>
     */
    public static String softDeleteSql(java.util.List<String> ids) {
        if (ids == null || ids.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (String id : ids) {
            if (id == null || !id.matches("\\d+")) continue;
            sb.append("UPDATE notes SET deleted=1 WHERE _id=").append(id)
              .append(" AND classify=").append(CLASSIFY_TODO).append(";\n");
        }
        return sb.length() == 0 ? null : sb.toString();
    }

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
     * 正文文件名白名单：只允许 {@code [A-Za-z0-9._-]} 且以 {@code .xml} 结尾。
     *
     * <p>这些文件名会被拼进 root 命令（{@code cat} / {@code mv}），而它们来自数据库的
     * {@code content} 列 —— 同步 / 恢复 / 第三方改库都可能写进意外内容。
     * 没有白名单就等于把 root 命令注入面开在数据库上。</p>
     */    public static boolean safeXmlName(String s) {
        if (s == null || s.isEmpty() || s.length() > 128 || !s.endsWith(".xml")) return false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9') || ch == '.' || ch == '_' || ch == '-';
            if (!ok) return false;
        }
        return true;
    }

    /** 从清理查询的输出里解析出 {@code <id>|<文件名>} 列表（文件名过白名单） */
    public static java.util.List<String[]> parseCleanupRows(String stdout) {
        java.util.List<String[]> out = new ArrayList<String[]>();
        if (stdout == null) return out;
        for (String raw : stdout.split("\n")) {
            String s = raw.trim();
            if (s.isEmpty() || s.contains("__PICKUP")) continue;
            int bar = s.indexOf('|');
            if (bar <= 0) continue;
            String id = s.substring(0, bar).trim();
            String file = s.substring(bar + 1).trim();
            if (!id.matches("\\d+")) continue;
            if (!safeXmlName(file)) continue;      // ← 关键：进 root 命令前必须过白名单
            out.add(new String[]{id, file});
        }
        return out;
    }

    /**
     * 「已取件」的候选查询 —— 只取出本模块写的待办，具体匹配交给 Java 侧。
     *
     * <p>早先是 {@code WHERE title LIKE '%<code>%'}，但只要提取到柜号，
     * 标题就被精简成「N号柜」，取件码只存在于正文 XML 的 item 里 ——
     * 那条 SQL 必然查不到，而调用方把「没找到」当成成功上报，用户以为标记了其实没有。</p>
     */
    public static String markDoneCandidateQuerySql() {
        String db = configuredDbPath();
        if (db == null || db.isEmpty()) return null;
        return "SELECT content FROM notes WHERE deleted=0 AND classify=" + CLASSIFY_TODO
                + " AND content LIKE " + sq("%.xml")
                + " ORDER BY modified DESC LIMIT 20;\n";
    }

    /** 从候选查询的输出里取出合法的正文文件名（去重、保序） */
    public static java.util.List<String> parseCandidateRows(String stdout) {
        java.util.List<String> out = new ArrayList<String>();
        if (stdout == null) return out;
        for (String raw : stdout.split("\n")) {
            String s = raw.trim();
            if (s.isEmpty() || s.contains("__PICKUP") || s.startsWith("Error:")) continue;
            if (!safeXmlName(s)) continue;
            if (!out.contains(s)) out.add(s);
        }
        return out;
    }

    /** 兼容旧调用点：从查询输出里取第一个合法正文文件名 */
    public static String parseXmlFileName(String stdout) {
        java.util.List<String> all = parseCandidateRows(stdout);
        return all.isEmpty() ? null : all.get(0);
    }

    /**
     * 把值包成 SQL 字符串字面量。
     *
     * <p>⚠️ <b>不做转义</b>：调用方必须自己先过 {@code TodoWriter.sqlEscapePub}（单引号 → 两个单引号）。
     * 名字里带 {@code sq} 只是因为本文件里出现得多，别拿它去包 shell 参数 ——
     * 那是另一套转义规则。</p>
     */
    static String sq(String s) {
        return "'" + s + "'";
    }

    /** 由库路径推出应用数据目录 */
    public static String filesDirOf(String dbPath) {
        int i = dbPath.lastIndexOf("/databases/");
        String base = i > 0 ? dbPath.substring(0, i) : dbPath;
        return base + "/" + FILES_SUBDIR;
    }

    /** 体检探针 */
    public static String countProbeSql(Discovery d) {
        if (d == null || !d.usable()) return null;
        return "SELECT COUNT(*) FROM " + d.table + ";\n";
    }

    private static void addCol(StringBuilder cols, StringBuilder vals, String name, String value) {
        if (name == null || name.isEmpty()) return;
        if (cols.length() > 0) { cols.append(", "); vals.append(", "); }
        cols.append(name);
        vals.append(value);
    }

    // ==================== 4) 配置读写 ====================

    /**
     * 保存用户在设置页确认过的 profile（库路径 + 表 + 各列），
     * 使后续写入不必每次都重新发现。
     */
    public static void saveProfile(Context ctx, Discovery d) {
        if (d == null || !d.usable()) return;
        if (ctx == null || ObsidianStore.validateShellSafe(d.dbPath) != null) return;
        cachedProfile = d;
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("nubia_db", d.dbPath)
                .putString("nubia_table", d.table)
                .putString("nubia_kind", d.kind)
                .putString("nubia_col_content", d.contentCol)
                .putString("nubia_col_done", d.doneCol)
                .putString("nubia_col_sort", d.sortCol)
                .putString("nubia_col_time", d.timeCol)
                .putString("nubia_col_deleted", d.deletedCol)
                .apply();
    }

    /** 读取已保存的 profile；未保存则回落到**内置已确认 profile**（若本机命中） */
    public static Discovery loadProfile(Context ctx) {
        if (ctx == null) {
            // 无 Context 的入口（体检里的 dbPath、NotesBackend 的 *Of 系列）：
            // 直接用内置 profile（它不需要 Context）
            return knownProfile(null);
        }
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String db = p.getString("nubia_db", "");
        if (db != null && !db.isEmpty()) {
            String pathError = ObsidianStore.validateShellSafe(db);
            if (pathError != null) {
                Discovery bad = new Discovery();
                bad.dbPath = db;
                bad.problem = "已保存的库路径非法：" + pathError;
                cachedProfile = bad;
                return bad;
            }
        }
        if (db == null || db.isEmpty()) {
            // schema 已通过真机 db + APK 双重确认，所以不必强迫用户先跑一次侦察。
            // 命中内置 profile 就直接可用，侦察按钮退化为「换机型/版本时的复查手段」。
            Discovery d = knownProfile(ctx);
            // 缓存由**加载器**负责写（knownProfile 本身是纯函数，不碰全局状态）
            cachedProfile = d;
            return d;
        }
        Discovery d = new Discovery();
        d.dbPath = db;
        d.table = p.getString("nubia_table", "");
        d.kind = p.getString("nubia_kind", "note");
        d.contentCol = p.getString("nubia_col_content", "");
        d.doneCol = p.getString("nubia_col_done", "");
        d.sortCol = p.getString("nubia_col_sort", "");
        d.timeCol = p.getString("nubia_col_time", "");
        d.deletedCol = p.getString("nubia_col_deleted", "");
        if (d.table.isEmpty() || d.contentCol.isEmpty()) {
            d.problem = "已保存的 profile 不完整，请重新侦察";
        }
        // 填进程内缓存：NotesBackend 的 *Of() 是无 Context 的，靠这个缓存拿到 profile
        cachedProfile = d;
        return d;
    }

    // ==================== 真机确认的取值常量 ====================
    //
    // 全部来自用户导出的**真实应用数据**（cn.nubia.notepad.preset.zip）：
    //   · classify = -10000 → 待办（在「待办」页显示）
    //   · classify = 0      → 普通笔记（在「记事本」页显示）
    //   · classify = 1000   → 标签定义（notepad_label_tip_*）
    //   · 正文不在 db 里，而在 files/user-0/<md5>_<时间戳>.xml 里；
    //     db 的 content 列存该**文件名**，resource 列存 `'<文件名|text>'`。
    //   · 待办的勾选状态只在 XML 的 checked 属性里（todo_title_checked），db 没有对应列。
   
    /** 待办的 classify 取值 */
    public static final int CLASSIFY_TODO = -10000;
    /** 普通笔记的 classify 取值 */
    public static final int CLASSIFY_NOTE = 0;

    /** 笔记正文的容器目录（相对应用数据目录） */
    public static final String FILES_SUBDIR = "files/user-0";

    /** 待办勾选态：由 XML 里的 checked / todo_title_checked 承载 */
    public static class TodoConfig {
        /** true = 写成待办（classify=-10000），false = 普通笔记（classify=0） */
        public boolean todo = true;
        /** 置顶（top=1） */
        public boolean top = true;

        public static TodoConfig todoPinned() {
            TodoConfig c = new TodoConfig();
            c.todo = true;
            c.top = true;
            return c;
        }

        public static TodoConfig note() {
            TodoConfig c = new TodoConfig();
            c.todo = false;
            c.top = false;
            return c;
        }
    }

    /**
     * 构建一条 nubia 笔记/待办的**完整写入方案**：SQL + 需要创建的正文 XML。
     *
     * <p>为什么不能只生成 SQL：{@code content} 列里存的是**文件名**，
     * 真正的正文在 {@code files/user-0/<md5>_<时间戳>.xml}。
     * 只写 db 会得到一条「有标题、点进去空白」的坏记录。</p>
     */
    public static WritePlan buildWrite(String content, TodoConfig cfg) {
        return buildWrite(content, content, cfg);
    }

    // ==================== 按货柜聚合（同柜的快递合并成一条待办）====================

    /**
     * 查「标题正好等于 groupTitle」的同柜待办，返回 {@code [id, 正文文件名]} 候选。
     *
     * <p>用途：**按货柜聚合**。同一货柜（标题相同）的新快递不新建待办，
     * 而是把条目追加进已有那条待办的正文 XML —— nubia 的一条待办可以含多个
     * {@code <item>}（用户导出的真实样本证实了这点：
     * {@code <nubia-note todo_title_checked="0"><item … 快递1 /><item … 快递2 /></nubia-note>}），
     * 这样清单里一个货柜只占一行，不用在几个货柜之间来回跑。</p>
     *
     * <p>只找我们自己写的（{@code classify=-10000} 且 title 精确匹配），
     * 不会误并到用户自建的待办上。</p>
     *
     * <p>⚠️ 完成状态在正文 XML 里，db 查不出来，所以这里只能给候选；
     * 调用方必须读出 XML 确认「还没整条完成」再追加，否则新包裹会被塞进一条已完成待办里。</p>
     */
    public static String findGroupQuerySql(String groupTitle) {
        // 纯 SQL 走文件下发，避免 `|| '|' ||` 在 shell 单引号里把查询截断。
        // 等值比较用 sqlEscapePub（只转义单引号）：LIKE 语境的转义会把 % _ \ 前面加反斜杠，
        // 用在 `=` 上会让标题里真含这些字符的待办永远匹配不上。
        String esc = TodoWriter.sqlEscapePub(groupTitle == null ? "" : groupTitle);
        return "SELECT n._id || '|' || n.content FROM notes n"
                + " WHERE n.deleted=0 AND n.classify=" + CLASSIFY_TODO
                + " AND n.title = " + sq(esc)
                + " AND n.content LIKE " + sq("%.xml")
                + " ORDER BY n._id DESC LIMIT 5";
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
     * 同上，但可分别指定「条目文本」与「列表标题」。
     *
     * <p>为什么要分开：用户要求 nubia 的标题**精简为「几号柜」**，而条目正文
     * 仍用待办模板（码+来源+地点+时间）。所以两处文本不同：
     * 列表里一眼看到「1号柜」，展开才看到完整信息。</p>
     *
     * @param content  条目正文（待办模板渲染结果）
     * @param title    列表标题（精简后的柜号；为空则退回用 content）
     */
    public static WritePlan buildWrite(String content, String title, TodoConfig cfg) {
        if (content == null) content = "";
        if (title == null || title.trim().isEmpty()) title = content;
        WritePlan p = new WritePlan();
        p.itemText = content;
        p.titleText = title;
        if (cfg == null) cfg = TodoConfig.todoPinned();
        p.classify = cfg.todo ? CLASSIFY_TODO : CLASSIFY_NOTE;

        // 文件名沿用应用自己的形态：<32 位 hex>_<毫秒或 0>.xml
        String hash = md5Hex(content + "|" + System.nanoTime());
        p.xmlFileName = hash + "_" + System.currentTimeMillis() + ".xml";
        p.xmlRelativeDir = FILES_SUBDIR;
        // ⚠️ 待办必须带 item 的 checked 属性，且默认**未完成**（false）。
        //    之前这里传的是 isTodo=false，生成的 XML 少了 checked：
        //      <nubia-note todo_title_checked="0"><item type="text" content="…" /></nubia-note>
        //    应用对「缺该属性」的条目按自己的默认值渲染 —— 用户实测表现为
        //    **标题显示成已完成、内容未完成**。真实待办样本一定带它：
        //      <nubia-note todo_title_checked="0"><item type="text" checked="0" content="测试" /></nubia-note>
        p.xmlContent = buildNoteXml(content, cfg.todo, false);

        String escTitle = TodoWriter.sqlEscapePub(title);
        String escFile = TodoWriter.sqlEscapePub(p.xmlFileName);
        String escResource = TodoWriter.sqlEscapePub("<" + p.xmlFileName + "|text>");
        String now = "(strftime('%s','now')*1000)";
        // title = 精简标题（列表显示）；second_title 也放它（应用用它做副标题）
        p.sql = "INSERT INTO notes (title, content, resource, created, modified, top, classify,"
                + " deleted, attachment, modify, extra_1, second_title, mode, remind)"
                + " VALUES ('" + escTitle + "', '" + escFile + "', '" + escResource + "', "
                + now + ", " + now + ", " + (cfg.top ? "1" : "0") + ", " + p.classify + ","
                + " 0, 1, 1, 3, '" + escTitle + "', 0, 0);\n";
        return p;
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

    /** 写一条 nubia 记录需要的东西 */
    public static class WritePlan {
        public String sql = "";
        public String xmlFileName = "";
        public String xmlRelativeDir = FILES_SUBDIR;
        public String xmlContent = "";
        /** 条目正文（待办模板渲染结果） */
        public String itemText = "";
        /** 列表标题（精简后的柜号；为空时等于 itemText） */
        public String titleText = "";
        public int classify = CLASSIFY_TODO;

        /** 库内正文 xml 的绝对路径 */
        public String xmlAbsPath(String dbPath) {
            // dbPath 形如 /data/user/0/<pkg>/databases/notepad.db → 取 /data/user/0/<pkg>
            int i = dbPath.lastIndexOf("/databases/");
            String base = i > 0 ? dbPath.substring(0, i) : dbPath;
            return base + "/" + xmlRelativeDir + "/" + xmlFileName;
        }
    }

    /** 32 位小写 hex（MD5 的形态，与应用自己的文件名一致；不用它做安全用途） */
    static String md5Hex(String s) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            // 兜底：用随机 hex 造一个 32 位串
            StringBuilder sb = new StringBuilder();
            java.util.Random r = new java.util.Random();
            while (sb.length() < 32) sb.append(Integer.toHexString(r.nextInt(16)));
            return sb.toString();
        }
    }

    /**
     * nubia 记事本的**已确认 schema**（无需侦察即可用）。
     *
     * <p>证据来源（两道，互相独立）：</p>
     * <ol>
     *   <li>用户导出的真实 {@code notepad.db}：建表语句为
     *       {@code CREATE TABLE notes (_id INTEGER PRIMARY KEY,title TEXT,content TEXT,created LONG,
     *       modified LONG,classify INTEGER,resource TEXT,remind INTEGER,remind_time LONG,mode INTEGER,
     *       top INTEGER,deleted INTEGER NOT NULL DEFAULT 0,attachment INTEGER NOT NULL DEFAULT 1,
     *       server_id LONG NOT NULL DEFAULT 0,modify INTEGER NOT NULL DEFAULT 1,
     *       extra_1 INTEGER NOT NULL DEFAULT 0,second_title TEXT)}；</li>
     *   <li>记事本 APK 的 dex 里应用自己的 SQL：
     *       {@code INSERT INTO notes(title, content, created, modified, top, classify) VALUES (...)}
     *       —— 证明**显示正文是 title**、置顶列是 {@code top}。</li>
     * </ol>
     *
     * <p>⚠️ 仍未确认的两点（都用保守做法，不猜）：</p>
     * <ul>
     *   <li>待办的 {@code title} 可以是空串 —— 用户确认「建立待办时标题是可选输入」，
     *       没填就得到 {@code title=''}。所以本模块**总会写入标题**（取件码文本），
     *       不会产生空标题条目。</li>
     *   <li>{@code top=1} 对**待办**是否等价于置顶，没有直接证据
     *       （真实待办样本都是 {@code top=0}，而应用自己的 INSERT 里 top 与 classify 同现）。
     *       写 1 是刻意让取件码尽量靠前；若真机上表现为异常，改成 0 即可。</li>
     * </ul>
     *
     * @return 内置的、已真机确认的 profile（<b>总是返回</b>；不做任何存在性探测）
     */
    public static Discovery knownProfile(Context ctx) {
        return knownProfile(ctx, null);
    }

    /** 同上，{@code log} 参数只为兼容旧调用点保留（不再做探测，故不用） */
    public static Discovery knownProfile(Context ctx, StringBuilder log) {
        String db = primaryDbPath();
        Discovery d = new Discovery();
        d.dbPath = db;
        d.table = "notes";
        d.kind = "todo";            // 实际写入 classify=-10000（待办），别写成 note
        d.contentCol = "content";   // 正文列存的是 XML 文件名
        d.doneCol = "";             // 没有完成标志列（完成态在正文 XML 里）
        d.sortCol = "top";          // 置顶位 0/1
        d.timeCol = "created";      // 毫秒时间戳；另有 modified
        d.deletedCol = "deleted";
        // 真机确认过的列集合（来自用户导出的建表语句）
        for (String c : new String[]{
                "_id", "title", "content", "created", "modified", "classify", "resource",
                "remind", "remind_time", "mode", "top", "deleted", "attachment",
                "server_id", "modify", "extra_1", "second_title"}) {
            d.tableCols.add(c);
        }
        // ⚠️ 这里**不写 cachedProfile**：cachedProfile 表示「本进程已确认过 profile」，
        // 是 existsSqlOfConfigured / countProbeSqlOfConfigured / isReadyFromSnapshot
        // 用来走保守分支的依据。若这里顺手写缓存，任何一个「取个路径」的调用都会
        // 把「未就绪」变成「就绪」，把那条保守分支悄悄废掉。
        return d;
    }

    /**
     * 本机记事本库路径 —— <b>直接返回已确认的路径，不做任何探测</b>。
     *
     * <p>这个类一度在每次调用时都跑「File 存在性 + sqlite3 查表」来「确认」库，
     * 而那次确认本身要执行 su 命令。它成了死循环：确认失败 → 体检说「还没给出目标库路径」
     * → 以为是 su 的问题 → 越查越远。而路径与表结构其实**早已从用户导出的真实数据里确认**。</p>
     *
     * <p>所以不再探测。库打不开时由调用方如实报错（体检里也有专门一项），
     * <b>不会自动换库重试</b> —— 换一个库写进去比明确失败危险得多。</p>
     */
    public static String primaryDbPath() {
        return "/data/user/0/" + NUBIA_PKG_CANDIDATES[0] + "/databases/notepad.db";
    }

    private static String clip(String s, int n) {
        if (s == null) return "";
        s = s.replace("\n", " ").trim();
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }

    /**
     * 记事本包名候选，**按可能性排序**。
     *
     * <p>首位是真机确认的预装版包名——
     * {@link #primaryDbPath()} 直接取首位，不再探测。其余为其它机型/渠道的变体，
     * 只在「真实写入失败」时作为兜底依次尝试。</p>
     */
    public static final String[] NUBIA_PKG_CANDIDATES = {
            "cn.nubia.notepad.preset",   // ← 本机实测（预装版）
            "cn.nubia.notepad",
            "com.zte.notepad",
            "com.nubia.notepad",
    };

    /**
     * ⛔ 已确认的干扰包，**永久排除，不再纳入探测**。
     *
     * <p>用户实测：{@code cn.nubia.gamenotes}（游戏笔记）里根本没有 {@code notes} 表，
     * 也不含记事本数据。它此前被包名关键字匹配（"note"）误纳入候选，导致侦察结果里
     * 反复出现一条无意义的失败项，纯噪音。</p>
     */
    public static final String[] NUBIA_PKG_EXCLUDE = {
            "cn.nubia.gamenotes",
    };

    /** 该包是否在排除名单里 */
    static boolean isExcludedPkg(String pkg) {
        if (pkg == null) return false;
        for (String e : NUBIA_PKG_EXCLUDE) {
            if (e.equals(pkg)) return true;
        }
        return false;
    }

    // ==================== 供 NotesBackend 无 Context 分派用的便捷方法 ====================
    //
    // 背景：NotesBackend 的 *Of(String backend, ...) 系列是**无 Context** 设计的
    // （要给 Hook 所在系统进程用）。但 nubia 的表结构是「按设备侦察后存在
    // SharedPreferences 里」的，系统进程又读不到模块的 SharedPreferences。
    // 折中办法：本类把最后一次成功加载的 profile 缓存成静态字段，
    //  - 模块 App 进程：TodoWriter 写库前会先 loadProfile(ctx) 把它填上；
    //  - 系统进程兜底通道：正常情况下会因为没填过而返回 null → 兜底通道跳过直写
    //    （宁可漏一条兜底，也不写错库；见 SystemDirectWriter 的后端守卫）。

    /** 进程内缓存的 profile（由 loadProfile / saveProfile 填充） */
    private static volatile Discovery cachedProfile;

    /**
     * 库路径（只读；用于拼 SQL / 体检）。
     *
     * <p>缓存为空时回落到内置 profile 的路径 —— 只是为了让体检能拼出一条**完整**命令
     * （空路径会退化成 {@code sqlite3 '<sql>'}，开内存库再报 no such table，
     * 把「没配好」伪装成「表不对」）。</p>
     *
     * <p>注意这<b>不等于</b>「已就绪」：就绪判据只看 {@link #cachedProfile}
     * （见 {@link #countProbeSqlOfConfigured}），而内置 profile 不会再往缓存里写。</p>
     */
    public static String configuredDbPath() {
        Discovery d = cachedProfile;
        if (d == null) {
            d = knownProfile(null);
        }
        return (d != null && d.dbPath != null) ? d.dbPath : "";
    }

    /**
     * 体检探针（{@code COUNT(*)}）。
     *
     * @return 未加载 profile 时返回 null —— 调用方不得把 null 拼进 shell 命令
     */
    public static String countProbeSqlOfConfigured() {
        Discovery d = cachedProfile;
        return (d != null && d.usable()) ? countProbeSql(d) : null;
    }

    // 这里曾有一个 markDoneSqlOfConfigured()，现在**故意没有**。
    // 「已取件」不是一条 SQL，而是「查出 content 文件名 → 改正文 XML」，
    // 见 markDoneCandidateQuerySql()；调用方 TodoWriter.markDoneNubia() 直接走那条路。
    // 留一个返回 SQL 的入口只会诱使别人误用（改了 db 也不会显示为已完成）。

    // ==================== 5) exec ====================

    /**
     * 与 ObsidianStore 同一枚哨兵语义：stdout 含它 = su 至少一条路径跑起来了。
     * （保留常量是为了兼容本类已有的拼接写法；实际执行一律走
     * {@link ObsidianStore#runShell}，见 {@link #su}。）
     */
    static final String OBS_MARK = "__PICKUP_NUBIA_END__";

    /** 失败哨兵：写入命令跑起来了但业务失败（与 {@link #OBS_MARK} 互斥） */
    static final String OBS_FAIL_MARK = "__PICKUP_NUBIA_FAIL__";

    /**
     * 执行 su 命令。
     *
     * <p>⭐ 这里**委托**给 {@link ObsidianStore#runShell(String)}，不再自己维护一份 su 清单。
     * 血泪教训：本类原先自己抄了一份 {@code {"su","/product/bin/su","/system/bin/su",
     * "/sbin/su","/su/bin/su"}} 并用 {@code -M -c} 硬拼 —— 在用户的 nubia + Magisk alpha 上
     * 这些路径**全都不存在**，于是侦察命令根本没跑起来，而报错文本
     * （{@code sh: /system/bin/su: inaccessible or not found}）还被后面的表名解析器
     * 按空格切成了「表名」，界面上显示成
     * 「库里没有像记事/待办的表，实际表：[sh:;, inaccessible, or, not, found]」——
     * 一个彻头彻尾的假结论。而同一时刻 Obsidian 那条路（已改用运行时探测）是好的。</p>
     *
     * <p>所以：**su 的候选清单与探测逻辑必须只有一份**，避免两处漂移。</p>
     *
     * @return {stdout, stderr}；彻底不可用时 stdout 为空串
     */
    static String[] su(String[] cmds) {
        StringBuilder sb = new StringBuilder();
        for (String c : cmds) sb.append(c);
        return ObsidianStore.runShell(sb.toString());
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        int i = s.indexOf('\n');
        String l = (i < 0 ? s : s.substring(0, i)).trim();
        return l.length() <= 160 ? l : l.substring(0, 160);
    }
}
