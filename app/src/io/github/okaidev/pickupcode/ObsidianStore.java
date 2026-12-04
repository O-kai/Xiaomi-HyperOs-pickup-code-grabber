package io.github.okaidev.pickupcode;

import android.util.Log;

/**
 * Obsidian 库文件读写层（nubia XML 与 Obsidian 共用）。
 *
 * <h3>为什么单独一层</h3>
 * 小米笔记 / ColorOS 日历这些后端都是「su + sqlite3 直写私有库」。Obsidian 完全是另一类目标：
 * <ul>
 *   <li>目标不是数据库而是**共享存储里的 .md 文件**（库目录，如
 *       {@code /storage/emulated/0/Documents/Obsidian/MyVault}）；</li>
 *   <li>所以**不需要 sqlite3**，也不需要给系统进程授权 root；只需要「能写这个文件」。</li>
 * </ul>
 *
 * <h3>为什么走 root 而不是直接 File</h3>
 * 模块 App 与系统 Hook 进程都已有 su（模块本来就依赖它），走 root 可以同时覆盖
 * app 私有目录（nubia 的正文 XML）与共享存储两条路径，且不受 scoped storage 影响。
 * 若将来改为 App 进程内直接 {@code FileOutputStream}，只需换掉 {@link #runSu} 的实现，
 * {@link #appendText} 的语义不变。
 *
 * <h3>⚠️ 两条硬规则</h3>
 * <ol>
 *   <li><b>内容必须先 Base64</b>：本类只允许 Base64 字符集（{@code A-Za-z0-9+/=}）进入命令串 ——
 *       它不含引号、反斜杠、$、反引号，可以安全穿过 {@code sh -c} → {@code su -M -c} 两层引号处理。</li>
 *   <li><b>成败只认哨兵，且哨兵必须在 {@code &&} 链末尾</b>：任何一步失败都不能回显成功哨兵。
 *       命令跑在 RootShell 的<b>常驻</b> shell 里，所以脚本里<b>绝对不允许出现 {@code exit}</b> ——
 *       那会杀掉 shell，哨兵永远回不来，调用方白等到超时。</li>
 * </ol>
 */
public class ObsidianStore {

    private static final String TAG = "PICKUPDEBUG";


    private ObsidianStore() { }

    // ==================== 路径校验 ====================

    /**
     * 允许的库根目录前缀。**故意收紧**：库路径最终会拼进 shell 命令，
     * 必须硬性拒绝 {@code /data/adb}、{@code /system} 这类位置，避免用户误填后
     * 模块往系统区/模块区追加文本。
     */
    private static final String[] ALLOWED_ROOTS = {
            "/storage/emulated/0/",
            "/storage/emulated/",
            "/sdcard/",
            "/storage/self/primary/",
    };

    /**
     * 校验用户填写的库路径。
     * @return null = 通过；非 null = 不可用的原因（中文，可直接弹给用户）
     */
    public static String validateVaultPath(String path) {
        // 基础校验（shell 安全 + 高危目录黑名单）抽成
        // validateShellSafe，本方法只额外叠加「共享存储白名单」。
        // 白名单只约束**用户配置的 Obsidian 库根目录**，不再约束每一次 writeText ——
        // 否则 nubia 正文 XML（/data/user/0/<pkg>/files/...）永远写不进去，
        // 「按货柜聚合」「已取件」静默失效。
        String err = validateShellSafe(path);
        if (err != null) return err;
        String p = path.trim();
        boolean ok = false;
        for (String root : ALLOWED_ROOTS) {
            if (p.startsWith(root)) { ok = true; break; }
        }
        if (!ok) {
            return "只允许共享存储下的目录（/storage/emulated/0/… 或 /sdcard/…），当前：" + p;
        }
        return null;
    }

    /** 高危目录黑名单：系统区 / 模块区 / 虚拟文件系统，绝不写入（保留原「故意收紧」的意图） */
    private static final String[] DENIED_ROOTS = {
            "/system/", "/vendor/", "/product/", "/apex/",
            "/data/adb/", "/proc/", "/sys/", "/dev/",
    };

    /**
     * 读-改-写互斥锁表，以目标路径为键。
     *
     * <p>「读旧内容 → 在 Java 里改 → 整体写回」这类操作（Obsidian 分组/purge/追加、
     * nubia 正文 XML 追加与置 checked）若被两条短信线程交错执行，后写者会拿
     * 先写者的旧读快照覆盖回去 → 丢条目。以路径为键做进程内互斥即可消除。
     * 键的数量有界（Obsidian 目标就 1 个 .md；nubia XML 随待办生灭、
     * cleanupDone 会删），不会无界增长。</p>
     */
    private static final java.util.concurrent.ConcurrentHashMap<String, Object> WRITE_LOCKS =
            new java.util.concurrent.ConcurrentHashMap<String, Object>();

    /** 取目标路径对应的写锁；调用方用 {@code synchronized (writeLockFor(path))} 包住整个读-改-写 */
    public static Object writeLockFor(String absPath) {
        Object n = new Object();
        Object cur = WRITE_LOCKS.putIfAbsent(absPath, n);
        return cur != null ? cur : n;
    }

    /**
     * shell 安全校验（从 validateVaultPath 拆出）。
     *
     * <p>任何要拼进 su shell 命令的路径都必须过这关：绝对路径、无反斜杠、
     * 无 shell 元字符、无 {@code ..}、不在高危目录黑名单里。
     * 与 {@link #validateVaultPath} 的唯一区别是**不做共享存储白名单** ——
     * 本校验用于 writeText/appendText 的最终落盘路径（含 nubia 私有数据目录）。</p>
     *
     * @return null = 通过；非 null = 不可用的原因
     */
    public static String validateShellSafe(String path) {
        if (path == null || path.trim().isEmpty()) return "路径为空";
        String p = path.trim();
        // Android 的 shell 里没有 Windows 风格反斜杠，一律拒绝（也能顺带挡住转义注入）
        if (p.indexOf('\\') >= 0) return "路径不能包含反斜杠 \\";
        if (!p.startsWith("/")) return "请填写以 / 开头的绝对路径";
        // shell 元字符一票否决：路径要拼进 su 命令
        String bad = "\"'`$;&|<>(){}[]*?!#~\n\r\t ";
        for (int i = 0; i < bad.length(); i++) {
            char c = bad.charAt(i);
            if (p.indexOf(c) >= 0) {
                return c == ' ' ? "路径不能包含空格（请把库移到不含空格的目录，或用符号链接）"
                        : "路径不能包含字符 " + c;
            }
        }
        // 防目录穿越
        for (String seg : p.split("/")) {
            if ("..".equals(seg)) return "路径不能包含 ..";
        }
        // 高危目录黑名单（规范化成以 / 结尾再比前缀，避免 /systemx 被误伤）
        String d = p.endsWith("/") ? p : p + "/";
        for (String root : DENIED_ROOTS) {
            if (d.startsWith(root)) return "禁止写入高危目录：" + root;
        }
        return null;
    }

    /** 规范化：去掉尾部斜杠 */
    public static String normalize(String path) {
        if (path == null) return "";
        String p = path.trim();
        while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p;
    }

    /**
     * 拼接「库路径 + 库内相对文件」并做二次校验。
     * 相对路径同样做字符白名单（允许子目录与 .md），禁止 .. 与 shell 元字符。
     * @return 绝对路径；校验不通过返回 null
     */
    public static String joinSafe(String vaultPath, String relFile) {
        String v = normalize(vaultPath);
        if (validateVaultPath(v) != null) return null;
        if (relFile == null || relFile.trim().isEmpty()) return null;
        String r = relFile.trim().replace('\\', '/');
        // 允许中文、字母数字、下划线、横线、点、斜杠；其余（含引号/空格/$/&）一律拒绝
        for (int i = 0; i < r.length(); i++) {
            char c = r.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '-' || c == '.' || c == '/'
                    || Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN;
            if (!ok) return null;
        }
        if (r.startsWith("/")) r = r.substring(1);
        for (String seg : r.split("/")) {
            if (seg.isEmpty() || "..".equals(seg)) return null;
        }
        return v + "/" + r;
    }

    /** 供 UI 展示的父目录（mkdir -p 用） */
    public static String parentOf(String absPath) {
        int i = absPath.lastIndexOf('/');
        return i <= 0 ? "/" : absPath.substring(0, i);
    }

    // ==================== shell 命令构建 ====================

    /**
     * 原子化的「读现有内容 → 追一行 → 写回」命令。
     *
     * <p>为什么不是 {@code echo >> file}：需要处理三种情况
     * （文件不存在 / 文件已存在但没有换行结尾 / 需要先写日期标题）。
     * 纯 shell 实现，一次 su 调用完成，避免「读一次 su、写一次 su」的双次往返与竞态。</p>
     *
     * <p>base64 数据经 heredoc 送入：heredoc 用 {@code <<'PICKUP_B64_EOF'}（引号版）保证
     * 内容绝不被 shell 展开。base64 字符集本身也不含任何 shell 元字符，双保险。</p>
     *
     * @param absPath  目标 .md 绝对路径（已过 {@link #joinSafe}）
     * @param b64Text  要追加的文本的 Base64（NO_WRAP）
     * @param b64Head  文件不存在时要先写入的头部文本的 Base64；空串 = 不写头
     */
    public static String appendCommand(String absPath, String b64Text, String b64Head) {
        String dir = parentOf(absPath);
        // 临时文件用目标同目录 + 同分区，mv 才是 rename；$$ 由常驻 shell 展开，
        // RootShell 全局串行，因此不会与另一条命令撞名。
        String tmp = dir + "/.pickup_append_$$.tmp";
        // 「确保文件以换行结尾」的小组：条件不成立是正常情况，所以整组用 || true 吞退出码。
        String ensureNewline = "{ [ -s " + tmp + " ] && [ \"$(tail -c 1 " + tmp
                + " | od -An -c | tr -d ' \\n')\" != '\\n' ] && echo >> " + tmp + " || true; }";
        StringBuilder sb = new StringBuilder();
        sb.append("mkdir -p ").append(dir).append(" && ");
        // 把现有内容复制到临时文件。cp 失败**必须中止**：
        // 旧写法 `cp … || : > tmp` 会在复制失败时退化成「拿空临时文件继续」，
        // 最终 mv 覆盖目标 → 原有笔记全部丢失。
        //
        // 两个坑：
        //  1) 不能用 `exit` —— 命令跑在 RootShell 的**常驻** sh 里，exit 会杀掉那个 shell，
        //     哨兵永远回不来，调用方白等到超时，下次写入重建 shell 时 Magisk 还会再弹一次授权。
        //  2) 不能用 `: > tmp` —— `:` 是 POSIX **特殊内建**，重定向失败（只读挂载 / FUSE 拒绝 /
        //     SELinux）会让非交互 shell 直接退出，后果同 (1)。改用 `printf`（普通命令，
        //     失败只返回非 0），并且整条链靠 && 中止。
        sb.append("{ if [ -f ").append(absPath).append(" ]; then cp ").append(absPath)
          .append(' ').append(tmp).append("; else printf '' > ").append(tmp).append("; fi; } && ");
        // 首次创建时补头部（H1 说明）；已有内容就不写
        if (b64Head != null && !b64Head.isEmpty()) {
            sb.append("{ [ -s ").append(tmp).append(" ] || printf '%s' '").append(b64Head)
              .append("' | base64 -d >> ").append(tmp).append("; } && ");
        }
        // 写正文之前先保证以换行结尾，否则新任务会粘在上一行（或粘在头部）末尾。
        // 放在补头之后，这样「新建文件 + 头部不带换行」也能被兜住。
        sb.append(ensureNewline).append(" && ");
        // ★ 追加正文：这一步的成败决定整条命令的成败（&& 链）
        sb.append("printf '%s' '").append(b64Text).append("' | base64 -d >> ").append(tmp)
          // 正文之后再兜一次换行：调用方传不传结尾 \n 都只留一个，
          // 否则每条任务后面会多出一个空行（Markdown 里会把列表拆成多段）。
          .append(" && ").append(ensureNewline)
          .append(" && mv ").append(tmp).append(' ').append(absPath)
          // chmod 只做「尽量保留权限」，不能当成败判据：/storage/emulated 的
          // sdcardfs/FUSE 上 root 也可能被拒，而 mv 其实已经成功。
          .append(" && { chmod 644 ").append(absPath).append(" 2>/dev/null || true; }")
          .append(" && echo ").append(SU_MARK)
          .append(" || { rm -f ").append(tmp).append("; echo ").append(FAIL_MARK).append("; };");
        return sb.toString();
    }

    /**
     * 只读命令：把文件内容以 **Base64 单行** 回传。
     *
     * <p>不能直接 {@code cat}：RootShell 是按行经一个容量 256 的队列传输出的
     * （队满会丢行），大文件会被**静默截断**，而调用方拿到的仍是非 null 文本，
     * 随后整体覆盖写就把用户笔记截断后写回去。Base64 + {@code -w 0} 保证输出只有一行；
     * {@code -w} 不被支持时退回 {@code base64 | tr -d '\n'}，同样只有一行。</p>
     */
    public static String readCommand(String absPath) {
        return "{ [ -f " + absPath + " ] && { base64 -w 0 " + absPath
                + " 2>/dev/null || base64 " + absPath + " | tr -d '\\n'; }; }"
                + " && echo " + SU_MARK + " || { echo " + FAIL_MARK + "; };";
    }

    /**
     * 整体覆盖写一个文件（「已取件」改完文本后写回用）。
     *
     * <p>与 {@link #appendCommand} 的区别：这里是**替换**而不是追加。
     * 用「先写临时文件、再 mv」保证原子性 —— 中途失败时原文件保持完好，
     * 不会出现半截文件把用户的库写坏。</p>
     */
    public static String writeCommand(String absPath, String text) {
        String dir = parentOf(absPath);
        String b64 = b64(text);
        if (!isSafeB64(b64)) return null;
        String tmp = dir + "/.pickup_write_$$.tmp";
        return "mkdir -p " + dir + " && "
                + "printf '%s' '" + b64 + "' | base64 -d > " + tmp
                + " && mv " + tmp + " " + absPath
                // 同 appendCommand：chmod 只是尽力而为，绝不能当成败判据
                + " && { chmod 644 " + absPath + " 2>/dev/null || true; }"
                + " && echo " + SU_MARK
                + " || { rm -f " + tmp + "; echo " + FAIL_MARK + "; };";
    }

    /**
     * 应用私有目录下文件的覆盖写：先写 tmp、按父目录属主 chown + chmod 600，再 mv 原子替换。
     *
     * <p>nubia 正文 XML 属于记事本 App（另一个 UID）。普通 writeCommand 由 root 写出
     * 的文件是 root:root 0644，记事本 App 会失去写权限。这里还原属主和权限。</p>
     */
    public static String writeAppOwnedCommand(String absPath, String text) {
        if (validateShellSafe(absPath) != null) return null;
        String b64 = b64(text);
        if (!isSafeB64(b64)) return null;
        int slash = absPath.lastIndexOf('/');
        String parent = slash > 0 ? absPath.substring(0, slash) : "/";
        String tmp = parent + "/.pickup_appowned_$$.tmp";
        return "mkdir -p " + parent + " && "
                + "printf '%s' '" + b64 + "' | base64 -d > " + tmp
                + " && { chown $(stat -c %u " + parent + ") $(stat -c %g " + parent + ") " + tmp
                + " 2>/dev/null || true; }"
                + " && { chmod 600 " + tmp + " 2>/dev/null || true; }"
                + " && mv " + tmp + " " + absPath
                + " && echo " + SU_MARK
                + " || { rm -f " + tmp + "; echo " + FAIL_MARK + "; }";
    }

    /** 同 writeText，但保持应用属主（用于 nubia 正文 XML 的后续更新） */
    public static Result writeAppOwnedText(String absPath, String text) {
        String vErr = validateShellSafe(absPath);
        if (vErr != null) return new Result(false, "路径不可用：" + vErr);
        String cmd = writeAppOwnedCommand(absPath, text);
        if (cmd == null) return new Result(false, "内部错误：内容编码异常");
        String[] r = runSu(cmd);
        if (r == null) return new Result(false, "su 执行异常（无返回）");
        if (r[0] != null && r[0].contains(SU_MARK)) return new Result(true, absPath);
        return new Result(false, (r[2] == null || r[2].isEmpty() ? "写入失败" : r[2])
                + "\n[目标] " + absPath);
    }

    /**
     * 覆盖写之前先留一份 {@code <file>.bak}。
     *
     * <p>清理已完成项、批量改写都属不可逆操作；留一份副本，
     * 用户改错了还能自己捞回来。文件不存在时视为成功（没有可备份的东西）。</p>
     */
    public static boolean backup(String absPath) {
        if (validateShellSafe(absPath) != null) return false;
        String cmd = "{ if [ -f " + absPath + " ]; then cp " + absPath + ' ' + absPath + ".bak; fi; }"
                + " && echo " + SU_MARK + " || { echo " + FAIL_MARK + "; };";
        String[] r = runSu(cmd);
        return r != null && r[0] != null && r[0].contains(SU_MARK);
    }

    /** 整体覆盖写文件；返回 Result */
    public static Result writeText(String absPath, String text) {
        // 落盘路径要整体过一遍 shell 安全校验（此前只校验了父目录，
        // 文件名部分会原样拼进 mv/printf；nubia 的文件名来自数据库，不能只靠上游校验）
        String vErr = validateShellSafe(absPath);
        if (vErr != null) return new Result(false, "路径不可用：" + vErr);
        String cmd = writeCommand(absPath, text);
        if (cmd == null) return new Result(false, "内部错误：内容编码异常");
        String[] r = runSu(cmd);
        if (r == null) return new Result(false, "su 执行异常（无返回）");
        if (r[0] != null && r[0].contains(SU_MARK)) return new Result(true, absPath);
        return new Result(false, (r[2] == null || r[2].isEmpty() ? "写入失败" : r[2])
                + "\n[目标] " + absPath);
    }

    /** 校验 base64 串只含合法字符（写入端自检，防有人以后改坏） */
    static boolean isSafeB64(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '+' || c == '/' || c == '=' || c == '\n';
            if (!ok) return false;
        }
        return true;
    }

    // ==================== 执行 ====================

    /** 追加结果 */
    public static class Result {
        public final boolean ok;
        public final String detail;   // 成功 = 实际写入的路径；失败 = 原因
        public Result(boolean ok, String detail) { this.ok = ok; this.detail = detail; }
    }

    /**
     * 在模块 App 进程内执行一次追加。
     * 供 TodoWriter（写待办）与设置页「测试写入」共用。
     */
    public static Result appendText(android.content.Context ctx, String absPath, String text, String head) {
        String vErr = validateShellSafe(absPath);
        if (vErr != null) return new Result(false, "路径不可用：" + vErr);
        String b64 = b64(text);
        String b64Head = (head == null || head.isEmpty()) ? "" : b64(head);
        if (!isSafeB64(b64) || !isSafeB64(b64Head)) {
            return new Result(false, "内部错误：待写入内容编码异常");
        }
        String cmd = appendCommand(absPath, b64, b64Head);
        String[] r = runSu(cmd);
        if (r == null) return new Result(false, "su 执行异常（无返回）");
        // 成功的判据：stdout 里出现成功哨兵。appendCommand 整条是 && 链，
        // 任一步失败都只会打 FAIL 哨兵，不会出现「失败也回显成功哨兵」。
        if (r[0] != null && r[0].contains(SU_MARK)) {
            return new Result(true, absPath);
        }
        String why = r[2] == null || r[2].isEmpty() ? "写入失败（原因未记录）" : r[2];
        // 把执行细节一并返回：出问题时用户直接复制这段就能定位
        return new Result(false, why + "\n[目标] " + absPath
                + "\n[输出] " + trim(r[0] == null ? "" : r[0]));
    }

    /**
     * 读文本。
     *
     * @return 文件内容；<b>null = 没读到</b>（不存在 / 无权限 / Base64 解码失败）。
     *         注意 null 有歧义，调用方必须再用 {@link #fileExists} 区分
     *         「文件不存在」与「读失败」——见 {@code ObsidianBackend.mustRefuseWrite}。
     */
    public static String readText(String absPath) {
        if (validateShellSafe(absPath) != null) return null;
        String[] r = runSu(readCommand(absPath));
        if (r == null || r[0] == null || !r[0].contains(SU_MARK)) return null;
        String b64 = r[0].replace(SU_MARK, "").replaceAll("[\\r\\n\\s]", "");
        if (b64.isEmpty()) return "";                 // 空文件
        if (!isSafeB64(b64)) return null;
        try {
            byte[] raw = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
            return new String(raw, "UTF-8");
        } catch (Throwable t) {
            // 解码失败说明传输被截断/污染 —— 当作读失败，宁可拒绝写入也不要覆盖
            return null;
        }
    }

    /** 文件存在性标记（不要与 SU_MARK 混用） */
    private static final String EXISTS_MARK = "__PICKUP_OBS_EXISTS__";

    /**
     * 文件存在性探针。
     *
     * <p>{@link #readText} 返回 null 有两种含义：「文件不存在」与「读失败」。
     * 调用方在 null 时若无法区分，就可能对**真实存在**的文件触发整体覆盖写。
     * 本探针只在该 null 分支里被调用（罕见路径），代价是一次额外的 su 往返。</p>
     */
    public static boolean fileExists(String absPath) {
        if (validateShellSafe(absPath) != null) return false;
        String[] r = runSu("[ -f " + absPath + " ] && echo " + EXISTS_MARK + "; echo " + SU_MARK);
        return r != null && r[0] != null && r[0].contains(EXISTS_MARK);
    }

    /** 探针：库目录是否存在、真正能不能写 */
    public static Result probe(String vaultPath) {
        String v = normalize(vaultPath);
        String err = validateVaultPath(v);
        if (err != null) return new Result(false, err);
        // 「可写」用真的建一个探针文件来判断，不看权限位：
        // 命令以 root 执行，[ -w ] 对 root 几乎恒真，那个判断等于没做；
        // 而在 /storage/emulated 的 sdcardfs/FUSE 上，权限位与实际可写性也常不一致。
        String probeFile = v + "/.pickup_probe_$$";
        String cmd = "[ -d " + v + " ] && echo DIR_OK; "
                + "{ touch " + probeFile + " && rm -f " + probeFile + " && echo W_OK; } 2>/dev/null; "
                + "ls " + v + " 2>&1 | head -n 5; echo " + SU_MARK;
        String[] r = runSu(cmd);
        if (r == null || r[0] == null || !r[0].contains(SU_MARK)) {
            return new Result(false, "su 命令没跑起来：" + (r == null ? "无返回" : nz(r[2])));
        }
        String out = r[0].replace(SU_MARK, "").trim();
        boolean dirOk = out.contains("DIR_OK");
        boolean wOk = out.contains("W_OK");
        StringBuilder d = new StringBuilder();
        d.append(dirOk ? "目录存在 ✓" : "目录不存在 ✗（请检查路径）");
        d.append(wOk ? " · 可写 ✓" : " · 写探测未通过 ✗（root 直写通常仍可成功，但请留意）");
        int nl = out.indexOf('\n');
        if (nl > 0) d.append("\n目录内容前几项：").append(out.substring(0, Math.min(nl + 200, out.length())));
        // 只用「目录存在」判定 ok，可写只做提示：真正的写测试交给「测试写入」。
        return new Result(dirOk, d.toString());
    }

    // ==================== su 执行器 ====================

    /** 命令收尾哨兵：stdout 里出现它 = su 真的跑起来且命令成功 */
    private static final String SU_MARK = "__PICKUP_OBS_END__";
    /** 失败哨兵：命令跑起来了但业务失败（用来区分「su 不可用」和「命令失败」） */
    private static final String FAIL_MARK = "__PICKUP_OBS_FAIL__";

    /**
     * 一次性 su（真机验证过的 fork 实现）。
     *
     * <p>上游 RootShell 的常驻 {@code su -M -c sh} 在本机（Magisk Alpha）起不来：
     * su 日志显示「允许」、命令也执行了，但握手标记 __PC_READY__ 读不到，
     * execResult 超时返回 null。fork 里的一次性 su 从没这个问题 —— 因为
     * ① 覆盖 /debug_ramdisk/su、/data/adb/ksu/bin/su、/data/adb/ap/bin/su 等路径；
     * ② 用 {@code Runtime.exec(argv[])} 把整条命令作为**单个参数**传给 su -c，
     *    而不是拼成 {@code sh -c "su -M -c \"…\""}（后者会让外层 shell 先展开
     *    {@code $()}、吃掉引号与 {@code ;}，把命令截断）。</p>
     *
     * @return {stdout, stderr, why, exitCode}；shell 不可用时返回 {null,null,原因,"-1"}
     */
    public static String[] runSu(String cmd) {
        return runSu(cmd, SU_TIMEOUT_MS);
    }

    /** 同上，可指定超时 */
    public static String[] runSu(String cmd, long timeoutMs) {
        String[] win = suResolve();
        if (win == null) {
            return new String[]{null, null,
                    "找不到可用的 su（已试 " + SU_BINS.length + " 路径 × " + SU_FLAGS.length + " 旗标）", "-1"};
        }
        String[] argv = new String[win.length + 1];
        argv[0] = win[0];
        System.arraycopy(win, 1, argv, 1, win.length - 1);
        argv[argv.length - 1] = cmd;
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(argv);
            StringBuilder out = new StringBuilder();
            StringBuilder err = new StringBuilder();
            Thread t1 = drainThread(p.getInputStream(), out);
            Thread t2 = drainThread(p.getErrorStream(), err);
            boolean done = p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            int exit = -1;
            if (!done) { p.destroyForcibly(); } else { exit = p.exitValue(); }
            joinBounded(t1); joinBounded(t2);
            String so = out.toString();
            String why = err.length() > 0 ? err.toString() : so;
            return new String[]{so, err.toString(), why.trim(), String.valueOf(exit)};
        } catch (Throwable t) {
            if (p != null) { try { p.destroyForcibly(); } catch (Throwable ignored) { } }
            return new String[]{null, null, "su 执行异常：" + t, "-1"};
        }
    }

    private static final String[] SU_BINS = {
            "su", "/system/bin/su", "/debug_ramdisk/su", "/product/bin/su",
            "/sbin/su", "/su/bin/su", "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su",
            "/system/xbin/su"
    };
    private static final String[][] SU_FLAGS = {{"-M", "-c"}, {"-c"}};
    private static final long SU_TIMEOUT_MS = 15_000L;
    private static volatile String[] suWorking;

    /** 探测可用 su（成功组合缓存）；授权后可调 suInvalidate 清除 */
    public static synchronized String[] suResolve() {
        String[] cached = suWorking;
        if (cached != null) return cached;
        String probe = "id && echo " + SU_MARK + " || echo " + FAIL_MARK;
        for (String suBin : SU_BINS) {
            for (String[] flags : SU_FLAGS) {
                String[] argv = new String[flags.length + 2];
                argv[0] = suBin;
                System.arraycopy(flags, 0, argv, 1, flags.length);
                argv[argv.length - 1] = probe;
                Process p = null;
                try {
                    p = Runtime.getRuntime().exec(argv);
                    StringBuilder out = new StringBuilder();
                    StringBuilder err = new StringBuilder();
                    Thread t1 = drainThread(p.getInputStream(), out);
                    Thread t2 = drainThread(p.getErrorStream(), err);
                    boolean done = p.waitFor(8_000, java.util.concurrent.TimeUnit.MILLISECONDS);
                    if (!done) { p.destroyForcibly(); continue; }
                    joinBounded(t1); joinBounded(t2);
                    if (out.indexOf(SU_MARK) >= 0) {
                        String[] win = new String[flags.length + 1];
                        win[0] = suBin;
                        System.arraycopy(flags, 0, win, 1, flags.length);
                        suWorking = win;
                        return win;
                    }
                } catch (Throwable ignored) {
                    if (p != null) { try { p.destroyForcibly(); } catch (Throwable t2) { } }
                }
            }
        }
        return null;
    }

    public static void suInvalidate() { suWorking = null; }

    private static Thread drainThread(java.io.InputStream in, StringBuilder sb) {
        Thread t = new Thread(() -> {
            try {
                byte[] buf = new byte[2048];
                int n;
                while ((n = in.read(buf)) != -1) sb.append(new String(buf, 0, n, "UTF-8"));
            } catch (Throwable ignored) { }
        }, "pickup-obs-drain");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static void joinBounded(Thread t) {
        try { t.join(1000L); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
    /** 去掉命令末尾多余的分号，避免再拼 \; echo ...\ 时产生 \;;\ 触发 sh 语法错误 */
    private static String stripTrailingSemis(String cmd) {
        String s = cmd == null ? "" : cmd.trim();
        while (s.endsWith(";")) s = s.substring(0, s.length() - 1).trim();
        return s;
    }

    /** 一条独立命令（诊断用）：跑完返回 {stdout, stderr} */
    public static String[] runShell(String cmd) {
        // 这里可以安全地用 `;` 追加哨兵：调用方只关心「命令有没有跑起来」，
        // 不把哨兵当作业务成功的判据（业务命令各自带自己的哨兵）。
        String[] r = runSu(stripTrailingSemis(cmd) + "; echo " + SU_MARK);
        if (r == null) return new String[]{"", ""};
        String so = r[0] == null ? "" : r[0].replace(SU_MARK, "");
        return new String[]{so, r[1] == null ? "" : r[1]};
    }

    /**
     * 诊断用：跑一条命令并返回 <b>{stdout(已去哨兵), why, exit}</b>。
     *
     * <p>与 {@link #runShell} 的唯一区别是**保留退出码与失败原因**。
     * 这一点很关键：{@code RootShell} 把 stderr 已经 {@code 2>&1} 并进 stdout，
     * 所以 {@code runShell} 返回的第二个元素**永远是空串** —— 拿它拼错误提示，
     * 用户只能看到一句「写入失败 → 路径」，既分不清「root 起不来」还是「命令失败」，
     * 也看不到真实报错。真机排查必须用这个。</p>
     */
    public static String[] runShellDetailed(String cmd) {
        String[] r = runSu(stripTrailingSemis(cmd) + "; echo " + SU_MARK);
        if (r == null) return new String[]{"", "root shell unavailable", "-1"};
        String so = r[0] == null ? "" : r[0].replace(SU_MARK, "");
        String why = r[2] == null ? "" : r[2];
        String exit = r[3] == null ? "?" : r[3];
        return new String[]{so, why, exit};
    }

    // ==================== 小工具 ====================

    /**
     * Base64 编码（NO_WRAP）。
     *
     * @return 编码结果；<b>失败返回 null</b>（不要返回空串 —— 空串是「合法空内容」，
     *         一旦上游异常就会把用户笔记写成 0 字节文件）
     */
    static String b64(String s) {
        if (s == null) return null;
        try {
            return android.util.Base64.encodeToString(
                    s.getBytes("UTF-8"), android.util.Base64.NO_WRAP);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private static String trim(String s) {
        if (s == null) return "";
        s = s.trim();
        return s.length() <= 160 ? s : s.substring(s.length() - 160);
    }
}
