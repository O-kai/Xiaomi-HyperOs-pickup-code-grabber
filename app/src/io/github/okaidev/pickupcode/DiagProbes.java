package io.github.okaidev.pickupcode;

import android.content.Context;

/**
 * 诊断探针：待办库检查、链路预演、深度探测与候选扫描（P2-5 拆分：从 Diagnostics 独立出来）。
 * 体检入口仍在 Diagnostics.healthCheck()，这里只放只读探针实现。
 */
final class DiagProbes {

    private DiagProbes() { }

    static Diagnostics.Check checkNotesDb(Context ctx) {
        String db = NotesBackend.dbPath(ctx);
        String backend = NotesBackend.detect(ctx);
        // 魅族等未适配 ROM：没有系统待办后端，这项本来就不适用。
        // 以前会拿空路径去跑 su，把「没有这个功能」报成「root 命令没跑起来」，
        // 让人以为是权限问题去折腾 Magisk。
        if (NotesBackend.BACKEND_NONE.equals(backend) || db == null || db.isEmpty()) {
            // v4.3.2：vivo 已经适配（Todos 表），这句「还没适配」是 4.3.1 的旧结论。
            // 正常路径下 vivo 走不到这里，但文案留着就是错的——万一将来回退到 NONE，
            // 用户会看到一句与事实相反的话。
            String why = NotesBackend.isVivoRom()
                    ? "vivo / iQOO 的系统待办当前没启用（可在「取件码写入目标」里勾选「vivo 待办」）"
                    : "本机没有适配的系统待办后端";
            return new Diagnostics.Check("待办库访问", true,
                    "不适用：" + why + "，取件码只写模块内部记录 ✓"
                            + "（抓取与列表不受影响）");
        }
        // v4.1.0：荣耀有 task.db / calendar.db 两个候选库，表名也不固定，
        // 通用分支的「一个路径 + 一个表名」模型套不上，单独一条探测。
        if (NotesBackend.BACKEND_HONOR_TODO.equals(backend)) {
            return checkHonorDb(ctx, backend);
        }
        // 两个 opt-in 后端不是 sqlite 目标，必须在这里早退：
        //  · Obsidian 的 dbPathOf 返回空串 → 命令退化成 `sqlite3 '…'`（内存库），
        //    必然报 no such table，把配好的后端误判成红的；
        //  · nubia 的库是 notes 表，用通用分支的 `todo` 表名探测同样必然失败。
        // 它们各自的体检在 checkObsidianVault / checkNubiaDb 里，这里不该再报一条。
        if (NotesBackend.BACKEND_OBSIDIAN.equals(backend)
                || NotesBackend.BACKEND_NUBIA.equals(backend)) {
            return new Diagnostics.Check("待办库访问", true,
                    "当前主目标是「" + NotesBackend.targetAppNameOf(backend)
                            + "」，不走 sqlite3；本项对其不适用（见下方该项体检）");
        }
        String table = NotesBackend.BACKEND_COLOROS_TODO.equals(backend) ? "Tasks"
                : NotesBackend.BACKEND_COLOROS_NOTE.equals(backend) ? "rich_notes"
                : NotesBackend.BACKEND_VIVO_TODO.equals(backend) ? NotesBackend.TABLE_VIVO_TODO : "todo";
        String dbFile = db.substring(db.lastIndexOf('/') + 1);
        // v4.0.5：先判文件在不在。sqlite3 打开一个不存在的路径会「创建」空库，
        // 然后必然报 no such table——把「路径不对」误报成「表不存在」，
        // 还会在别的 App 目录里留下一个 0 字节的 tasks.db（真机上踩到过）。
        String[] exist = Diagnostics.suExecPublic("[ -f " + db + " ] && echo YES || echo NO; echo " + Diagnostics.PROBE_MARK, 15);
        if (Diagnostics.hasMark(exist) && "NO".equals(Diagnostics.stdoutOf(exist))) {
            String targetApp = NotesBackend.targetAppNameOf(backend);
            return new Diagnostics.Check("待办库访问", false,
                    "找不到 " + db + "。先在「" + targetApp + "」里手动建一条待办再看："
                            + "系统待办是懒创建的，建过才会生成这张库。" + discoverTodoDbs()
                            + "建过仍然没有，就是这台机器的路径不同——把这一行发给开发者即可适配"
                            + "（不影响短信与通知抓取）");
        }
        // v3.2.0：同 checkSqlite3，改走 suExecPublic 多路径 + 2>&1/哨兵。
        // 这里对 stdout 的依赖是【必须的】（靠纯数字判断 count 成功），
        // 所以更依赖哨兵：没有哨兵就说明 5 条 su 路径全没跑起来，
        // 此时若还去读 stdout，只会读到空串并误判成「库打不开」。
        String[] r = Diagnostics.sqliteSnap(db, NotesBackend.countProbeSql(ctx), 15);
        if (!Diagnostics.hasMark(r)) {
            return new Diagnostics.Check("待办库访问", false, "root 命令没跑起来：" + Diagnostics.tail(Diagnostics.suErr(r), 140));
        }
        // 摘掉哨兵后再判 count：命令成功时 stdout 就是那个纯数字，
        // 失败时 stdout 是 sqlite 的报错文本（2>&1 收过来的），不会误判成 count。
        String out = Diagnostics.stdoutOf(r);
        if (out.matches("\\d+")) {
            return new Diagnostics.Check("待办库访问", true,
                    table + " 表可读，当前 " + out + " 条 ✓");
        }
        String e = out + " " + Diagnostics.suErr(r);
        if (e.contains("unable to open")) {
            return new Diagnostics.Check("待办库访问", false,
                    "打不开 " + dbFile + "（权限不足）→ 正常情况模块写入时会自动处理；"
                            + "可先跑一次「一键测试」让它自愈，再导出报告");
        }
        if (e.contains("no such table")) {
            // 文件在、表名不对：把这张库里真实存在的表名列出来，
            // 下次一看就知道该适配成什么名字，不用再让用户来回跑。
            String targetApp = NotesBackend.targetAppNameOf(backend);
            return new Diagnostics.Check("待办库访问", false,
                    db + " 里没有 " + table + " 表。"
                            + "如果还没在「" + targetApp + "」里建过待办，先建一条（表是懒创建的）；"
                            + "建过仍然如此，就是这版 ROM 换了表名。" + tablesOf(db)
                            + "把这一行发给开发者即可适配（不影响短信与通知抓取）");
        }
        if (e.contains(Diagnostics.PROBE_MARK)) {   // 理论上到不了，留着防以后有人改命令把哨兵吃掉
            e = e.replace(Diagnostics.PROBE_MARK, "").trim();
        }
        return new Diagnostics.Check("待办库访问", false, "探测失败：" + Diagnostics.tail(e, 140));
    }

    /**
     * 荣耀专属体检项（v4.1.0）：把两个候选库的真实表/列写进报告。
     *
     * <p>为什么不能套通用分支：荣耀的待办库是 {@code task.db}（不是 calendar.db），
     * 表名也未必叫 {@code Tasks}，一条「路径 + 表名」的探针根本不成立。
     *
     * <p>判绿的条件是「找到一个有正文列 + 有完成列的待办表」——缺一样，
     * 写入或标记已取件就会降级；这时候报告里的列名就是适配依据。
     */
    static Diagnostics.Check checkHonorDb(Context ctx, String backend) {
        java.util.Map<String, HonorSql.Schema> probes;
        try {
            probes = HonorWriter.probeAll(ctx, backend);
        } catch (Throwable t) {
            return new Diagnostics.Check("待办库访问", false, "探测异常：" + Diagnostics.tail(String.valueOf(t), 140));
        }
        StringBuilder all = new StringBuilder();
        String bestDb = null;
        HonorSql.Schema best = null;
        for (java.util.Map.Entry<String, HonorSql.Schema> e : probes.entrySet()) {
            String name = e.getKey().substring(e.getKey().lastIndexOf('/') + 1);
            HonorSql.Schema s = e.getValue();
            all.append(name).append(" → ").append(s.describe()).append("\n");
            if (best == null && s.usable() && s.textColumn() != null && s.doneColumn() != null) {
                best = s;
                bestDb = e.getKey();
            }
        }
        if (best == null) {
            return new Diagnostics.Check("待办库访问", false,
                    "两个候选库里都没有能写待办的表。\n" + all
                            + "把这几行发给开发者即可适配（不影响短信与通知抓取）");
        }
        String count = TodoWriter.runSqlForPath(ctx, backend, bestDb, HonorSql.countSql(best));
        String countText = count == null ? "读不到条数" : count.trim();
        return new Diagnostics.Check("待办库访问", true,
                best.describe() + "，当前 " + countText + " 条 ✓（库：" 
                        + bestDb.substring(bestDb.lastIndexOf('/') + 1) + "）");
    }

    /** 扫一遍常见的待办库路径（只读）。用来在「默认路径不存在」时给出线索。 */
    static String discoverTodoDbs() {
        String[] r = Diagnostics.suExecPublic("ls -1 /data/user/0/*/databases/*.db 2>/dev/null"
                + " | grep -Ei 'calendar|task|note|todo' | head -6; echo " + Diagnostics.PROBE_MARK, 20);
        if (!Diagnostics.hasMark(r)) return "";
        String out = Diagnostics.stdoutOf(r);
        if (out.isEmpty()) return "也没在常见目录里扫到 tasks / calendar / note 库。";
        return "已扫到候选：" + out.replace('\n', '、') + "。";
    }

    /**
     * 扫描「可能承载待办」的第三方库，给未适配 ROM 用（vivo / 其它）。
     *
     * <p>为什么放进诊断报告而不是做个新按钮：使用方不一定有终端，
     * 让他跑命令不现实；报告本来就是「导出一次、发回来」的通道。
     * 这里只做只读查询（列包名、列库、列表、抓 task/todo 建表语句），
     * 不改任何文件，也不读表里的内容。</p>
     *
     * <p>输出有上限：包/库多的时候截断到 6000 字符，避免报告过大。</p>
     */
    /**
     * 链路预演（只读，零副作用）：用内置样例跑一遍识别，再查目标库能不能写。
     *
     * <p>为什么要它：以前一份报告回答不了「这台机器上识别引擎正不正常」——
     * 得让用户手动点一次「一键链路测试」，而那一步会真往库里写一条记录。
     * 这里改用纯函数 + 只读探测：不写内部库、不写系统待办，
     * 但足以判断「规则命中 / 后端选对 / 库可写」三件事。
     *
     * <p>真正写入是否生效（系统 App 会不会显示）仍然只能在真机上验一次，
     * 那是适配后的第二轮，不是这一轮能替代的。
     */
    static String pipelinePreview(Context ctx) {
        StringBuilder sb = new StringBuilder();
        // ① 识别引擎：短信与通知两种形态各一条，与内置规则同源
        String[][] cases = {
                {"1069888877", "取件码 4-3-5120，请到菜鸟驿站领取"},
                {"通知:com.taobao.taobao", "您的包裹已到站，取件码 4-3-5120，请及时领取"},
        };
        for (String[] c : cases) {
            String got;
            try {
                java.util.List<String> codes = PickupExtractor.extract(c[0], c[1]);
                got = (codes == null || codes.isEmpty()) ? "未识别" : codes.toString();
            } catch (Throwable t) {
                got = "异常：" + t;
            }
            sb.append("样例[").append(c[0].startsWith("通知:") ? "通知" : "短信").append("] ")
              .append(Diagnostics.tail(c[1], 40)).append(" → ").append(got).append("\n");
        }
        // ② 后端选择：这台机器到底会写去哪
        String backend = NotesBackend.detect(ctx);
        sb.append("后端: ").append(backend).append("（")
          .append(NotesBackend.targetAppNameOf(backend)).append("）\n");
        String db = NotesBackend.dbPathOf(backend);
        if (db == null || db.isEmpty()) {
            sb.append("目标库: 无（写入只会落到内部记录）\n");
        } else {
            sb.append("目标库: ").append(db).append("\n");
            // ③ 只读探测：文件在不在、root 能不能写（不建表、不插数据）
            String[] r = Diagnostics.suExecPublic("[ -f " + db + " ] && echo F1 || echo F0; "
                    + "[ -w " + db + " ] && echo W1 || echo W0; echo " + Diagnostics.PROBE_MARK, 10);
            if (Diagnostics.hasMark(r)) {
                String o = Diagnostics.stdoutOf(r);
                sb.append("库文件: ").append(o.contains("F1") ? "存在 ✓" : "不存在 ✗")
                  .append(" / 可写: ").append(o.contains("W1") ? "是 ✓" : "否 ✗").append("\n");
            } else {
                sb.append("库文件: 探测失败（su 没跑起来）\n");
            }
        }
        sb.append("内部记录: ").append(NotesBackend.localSelected(ctx) ? "开" : "关").append("\n");
        return sb.toString();
    }

    /**
     * ROM 待办深度探测（标记法，只读）。
     *
     * <p>为什么不再猜库名/表名：公开资料确认 OriginOS 的待办在「原子笔记」的私有存储里，
     * 没有公开表结构，也没有 Provider；之前按包名 + *.db 猜了三轮都没命中。
     * 换一个不依赖厂商实现的问题：让用户建一条内容为固定标记的待办，
     * 然后在所有 Android 用户、所有候选 App 目录里【只读取】搜这个标记。
     * 命中哪个文件就是它真正的落点；是 SQLite 就顺便 dump 命中表的 DDL 和那一行。
     *
     * <p>不写任何文件（除了 /data/local/tmp 下的临时命中清单，跑完即删），
     * 不发网络请求，不碰系统设置。标记由用户自己输入，报告里只出现这条自造的待办。
     *
     * <p>这套方法对未来的 ROM 也通用：换一个标记字符串就能复用，
     * 不需要先知道对方把待办存在哪里。
     */
    static String deepTodoProbe() {
        final String marker = "PCDIAG7788";
        // v4.3.2 修正：用户 ID 必须【从 pm list users 动态取】，不能写死。
        // vivo V2606A 实际有 0 / 666(XSpace) / 999(应用分身) 三个用户，
        // 上一版写死 0/10/11/12/13，正好把 666、999 全漏了——报告里 HITS 为空是探针的锅，
        // 不是"标记不存在"。这一版同时搜 /data/user 与 /data/user_de 的所有用户、所有候选目录。
        String script = "q() { LD_LIBRARY_PATH=" + Diagnostics.LIBS + " " + Diagnostics.SQLITE + " \"$@\"; }; "
                + "echo \"MARKER=" + marker + "\"; "
                + "U=$(pm list users 2>/dev/null | grep -o 'UserInfo{[0-9][0-9]*:' "
                + "| sed 's/UserInfo{\\([0-9][0-9]*\\):/\\1/' | tr '\\n' ' '); "
                + "[ -z \"$U\" ] && U=0; "
                + "echo \"UIDS=$U\"; "
                // v4.3.2 隐私修复：原来这里是 `pm list users` 的整行原样输出，
                // 而它的格式是 `UserInfo{0:用户名:4c13} running` —— 报告里直接带出
                // 手机主人的真实姓名。诊断报告是要发给别人看的，这一行必须只留编号。
                // 上面 USERS 段的用途只是「这台机器有哪些用户（XSpace/分身）」，
                // 编号足够，名字没有任何排查价值。
                + "echo \"USERS=$(pm list users 2>/dev/null "
                + "| grep -o 'UserInfo{[0-9][0-9]*:' | sed 's/UserInfo{//; s/://' "
                + "| tr '\\n' ' ')\"; "
                + "echo \"== PKGS ==\"; "
                + "for u in $U; do "
                + "pm list packages --user $u 2>/dev/null | sed 's/^package://' "
                + "| grep -Ei 'note|calendar|todo|memo|task|remind' | head -12 "
                + "| sed \"s/^/U$u:/\"; done; "
                + "echo \"== PROVIDERS ==\"; "
                + "for p in com.android.notes com.bbk.calendar com.vivo.notes; do "
                + "echo \"P=$p\"; dumpsys package $p 2>/dev/null "
                + "| grep -Ei 'authority|content://' | head -12; done; "
                + "echo \"== HITS ==\"; "
                + "H=/data/local/tmp/pc_hits.txt; : > $H; "
                + "for u in $U; do "
                + "for base in /data/user/$u /data/user_de/$u; do "
                + "[ -d \"$base\" ] || continue; "
                // 目录名匹配候选（含 clone / xspace 这类改名包），不依赖 pm 能否列出
                + "for d in $(find \"$base\" -mindepth 1 -maxdepth 1 -type d 2>/dev/null "
                + "| grep -Ei 'note|calendar|todo|memo|task|clone|xspace'); do "
                + "grep -ral '" + marker + "' \"$d\" 2>/dev/null | head -4 >> $H; "
                + "done; "
                + "for p in com.android.notes com.bbk.calendar com.vivo.notes com.android.providers.calendar; do "
                + "[ -d \"$base/$p\" ] && grep -ral '" + marker
                + "' \"$base/$p\" 2>/dev/null | head -4 >> $H; "
                + "done; done; done; "
                + "sort -u $H | head -12 > $H.u; cat $H.u; "
                + "for f in $(cat $H.u); do "
                + "echo \"HIT=$f\"; "
                + "if head -c 16 \"$f\" | grep -q SQLite; then "
                + "T=$(q \"file:$f?immutable=1\" .tables 2>/dev/null | tr '\\n' ' '); "
                + "echo \"TABLES=$(echo $T | cut -c1-300)\"; "
                + "for t in $(echo $T | tr ' ' '\\n' | head -25); do "
                + "if q -separator '|' \"file:$f?immutable=1\" \"select * from $t\" 2>/dev/null "
                + "| grep -qm1 '" + marker + "'; then "
                + "echo \"HITTABLE=$t\"; "
                + "echo \"DDL=$(q \"file:$f?immutable=1\" \".schema $t\" 2>/dev/null | tr '\\n' ' ' | cut -c1-900)\"; "
                + "echo \"ROW=$(q -separator '|' \"file:$f?immutable=1\" \"select * from $t\" 2>/dev/null "
                + "| grep -m1 '" + marker + "' | cut -c1-400)\"; "
                + "fi; done; "
                + "else echo NONSQLITE; fi; done; "
                + "echo \"== GLOBAL ==\"; "
                + "for u in $U; do "
                + "F=$(find /data/user/$u /data/user_de/$u -maxdepth 6 -type f "
                + "\\( -name '*.db' -o -name '*.json' -o -name '*.xml' \\) "
                + "-size -30M 2>/dev/null | head -200); "
                + "[ -n \"$F\" ] && echo \"$F\" | xargs grep -al '" + marker
                + "' 2>/dev/null | head -6; "
                + "done; "
                + "rm -f $H $H.u; echo " + Diagnostics.PROBE_MARK;

        RootShell.Result r = RootShell.execResult(script, 60_000L);
        if (r == null) return "(root 常驻通道不可用，跳过深度探测)\n";
        String out = r.output == null ? "" : r.output.trim().replace(Diagnostics.PROBE_MARK, "").trim();
        if (out.isEmpty()) return "(深度探测没有输出" + (r.ok() ? "" : "；exit=" + r.code) + ")\n";
        if (out.length() > 12000) out = out.substring(0, 12000) + "\n…(已截断)";
        return out + "\n";
    }

    static String scanTodoCandidates() {
        // ⚠️ suExec() 会把命令里的双引号全部替换成单引号（防止外层 sh 提前展开），
        // 所以这里【不能出现双引号】：一旦写了 "\"$p\"" 就会变成 '$p'，整段脚本静默失效。
        // 包名与库路径都不含空格，直接不加引号即可；SQL 一律用 .tables / .schema 点命令。
        // RootShell 直接把脚本喂给 root shell 的 stdin，不做引号替换，
        // 所以这里可以正常用双引号：$(...) 必须加引号，否则输出会被再次分词/通配展开
        // （schema 里的 `strftime('%s','now') * 1000` 会被当成通配符，把根目录文件列进去）。
        //
        // v4.3.2 第二轮：这份扫描的定位是「发一次报告就能适配一个新 ROM」，
        // 所以不能只列表名——要一次给全：文件属主/权限/SELinux 标签（决定能不能直写）、
        // 每张表的行数（判断哪张是真在用的）、待办表的完整建表语句、以及一条样例值
        // （时间戳是秒还是毫秒、状态位怎么表示，光看 DDL 猜不出来）。
        //
        // 上一版只打整库 .schema 的前 600 字，notes.db 里 notestable 排第一，
        // notes_todo / memo_todo 永远被截掉——vivo 那份报告就是这样：知道有表，看不到字段。
        // v4.3.2 第三轮：vivo 报告里待办明明建好了，notes_todo 却是 0 行——
        // 说明数据不在我们猜的那张表里，也可能不在 databases/ 目录、甚至文件名不带 .db。
        // 光靠「包名关键字 + *.db 通配」永远找不到，所以加一段【按修改时间找】：
        // 刚建的待办必然让某个库在最近被写过，不管它叫什么、在哪个目录。
        // 这一段不依赖包名，是兜底；找到路径后再看表名，下一轮就能精准适配。
        String script = "echo \"VIVO_PKGS=$(pm list packages 2>/dev/null | sed 's/^package://' "
                + "| grep -Ei 'com\\.vivo|com\\.bbk' | tr '\\n' ' ' | cut -c1-600)\"; "
                // ① 近 24 小时被写过的库（全应用），只列路径 + 表名，省额度
                + "echo \"== RECENT ==\"; "
                + "for f in $(find /data/user/0/*/databases /data/user_de/0/*/databases "
                + "-maxdepth 1 -type f -mmin -1440 2>/dev/null | head -40); do "
                + "T=$(LD_LIBRARY_PATH=" + Diagnostics.LIBS + " " + Diagnostics.SQLITE
                + " \"file:$f?immutable=1\" .tables 2>/dev/null | tr '\\n' ' '); "
                + "[ -z \"$T\" ] && continue; "
                + "echo \"R=$f | $(echo $T | cut -c1-200)\"; "
                // 只对含待办表的库展开结构 + 样例，避免把额度吃光
                + "for t in $(echo $T | tr ' ' '\\n' | grep -Ei 'todo|task' | head -3); do "
                + "echo \"RDDL[$t]=$(LD_LIBRARY_PATH=" + Diagnostics.LIBS + " " + Diagnostics.SQLITE
                + " \"file:$f?immutable=1\" \".schema $t\" 2>/dev/null | tr '\\n' ' ' | cut -c1-700)\"; "
                + "echo \"RSAMPLE[$t]=$(LD_LIBRARY_PATH=" + Diagnostics.LIBS + " " + Diagnostics.SQLITE
                + " -separator '|' \"file:$f?immutable=1\" \"select * from $t limit 1\" 2>/dev/null"
                + " | tr '\\n' ' ' | cut -c1-300)\"; "
                + "done; "
                + "done; "
                // ② 原有：按包名找候选库，看结构/行数/样例
                + "for p in $(pm list packages 2>/dev/null | sed 's/^package://' "
                + "| grep -Ei 'note|calendar|todo|memo|task|remind' | head -14); do "
                + "echo PKG=$p; "
                + "for db in /data/user/0/$p/databases/*.db; do "
                + "[ -f \"$db\" ] || continue; "
                + "echo DB=$db; "
                + "echo \"LS=$(ls -lZ \"$db\" 2>/dev/null | awk '{print $1, $3, $4, $5}')\"; "
                + "T=$(LD_LIBRARY_PATH=" + Diagnostics.LIBS + " " + Diagnostics.SQLITE
                + " \"file:$db?immutable=1\" .tables 2>/dev/null | tr '\\n' ' '); "
                + "echo \"TABLES=$(echo $T | cut -c1-400)\"; "
                // 只有含待办表的库才展开：行数 + 建表语句 + 样例值。
                // 否则日历库那十几张表的行数就能把 12KB 额度吃光，轮不到 notes.db。
                + "if echo \"$T\" | grep -Eqi 'todo|task'; then "
                + "for t in $(echo $T | tr ' ' '\\n' | head -20); do "
                + "echo \"N[$t]=$(LD_LIBRARY_PATH=" + Diagnostics.LIBS + " " + Diagnostics.SQLITE
                + " \"file:$db?immutable=1\" \"select count(*) from $t\" 2>/dev/null)\"; "
                + "done; "
                + "for t in $(echo $T | tr ' ' '\\n' | grep -Ei 'todo|task' | head -4); do "
                + "echo \"DDL[$t]=$(LD_LIBRARY_PATH=" + Diagnostics.LIBS + " " + Diagnostics.SQLITE
                + " \"file:$db?immutable=1\" \".schema $t\" 2>/dev/null | tr '\\n' ' ' | cut -c1-900)\"; "
                + "echo \"SAMPLE[$t]=$(LD_LIBRARY_PATH=" + Diagnostics.LIBS + " " + Diagnostics.SQLITE
                + " -separator '|' \"file:$db?immutable=1\" \"select * from $t limit 1\" 2>/dev/null"
                + " | tr '\\n' ' ' | cut -c1-400)\"; "
                + "done; "
                + "fi; "
                + "done; done; echo " + Diagnostics.PROBE_MARK;
        // ⚠️ 必须走常驻 RootShell，不能走 suExecPublic：后者把命令塞进
        // `sh -c "su -M -c \"<script>\""`，脚本里的 $(...) 会被【外层】shell
        // 以 App 的 uid 先展开一遍——`pm list packages` 在 App 身份下拿不到列表，
        // 于是整段扫描静默返回空（真机踩到过，报告里显示「没有匹配到候选包」）。
        // RootShell 是把脚本直接喂给 root shell 的 stdin，不存在外层展开。
        // 行数 + 结构 + 样例比原来多出十几倍查询，超时放宽到 45 秒。
        RootShell.Result r = RootShell.execResult(script, 45_000L);
        if (r == null) return "(root 常驻通道不可用，跳过扫描)\n";
        String out = r.output == null ? "" : r.output.trim();
        out = out.replace(Diagnostics.PROBE_MARK, "").trim();
        if (out.isEmpty()) {
            return "(没有匹配到候选包：note / calendar / todo / memo / task"
                    + (r.ok() ? "" : "；exit=" + r.code) + ")\n";
        }
        // 上限放宽：一份完整证据大概 6-10KB，截太早又会漏掉后面的包
        if (out.length() > 16000) out = out.substring(0, 16000) + "\n…(已截断)";
        return out + "\n";
    }

    /** 列出库里真实存在的表名（只读，走快照副本，不在原库目录留下任何附属文件）。 */
    static String tablesOf(String db) {
        String[] r = Diagnostics.sqliteSnap(db, ".tables", 15);
        if (!Diagnostics.hasMark(r)) return "";
        String out = Diagnostics.stdoutOf(r).replace('\n', ' ').trim();
        if (out.isEmpty()) return "";
        if (out.length() > 240) out = out.substring(0, 240) + "…";
        return "库里的表：" + out + "。";
    }

}
