package io.github.okaidev.pickupcode;

import android.content.Context;
import android.util.Log;

import java.util.ArrayList;

/**
 * Nubia 记事本写入 / 已取件 / 分组（P2-5 拆分：从 TodoWriter 独立出来）。
 * 依赖 TodoWriter 的 SQL 执行入口与诊断字段，对外入口仍在 TodoWriter 保留转调。
 */
final class TodoNubia {

    private static final String TAG = "PICKUPDEBUG";

    private TodoNubia() { }

    /**
     * nubia 文件级去重：候选待办里是否还有一条承载该码、且**未勾选**的 item。
     *
     * <p>为什么不能用 SQL：写入侧把带柜号条目的标题精简成「N号柜」，
     * {@code content} 列存的是 XML 文件名 —— 取件码只存在于正文 XML 的 item 里。</p>
     */
    static boolean hasOpenItem(Context ctx, String code) {
        try {
            NubiaNotesBackend.loadProfile(ctx);
            String query = NubiaNotesBackend.markDoneCandidateQuerySql();
            if (query == null) return false;
            String db = NubiaNotesBackend.configuredDbPath();
            String out = TodoWriter.runSqlForPath(ctx, NotesBackend.BACKEND_NUBIA, db, ".timeout 5000\n" + query);
            if (out == null) return false;
            String filesDir = NubiaNotesBackend.filesDirOf(db);
            for (String f : NubiaNotesBackend.parseCandidateRows(out)) {
                String xml = ObsidianStore.readText(filesDir + "/" + f);
                if (xml == null) continue;
                if (NubiaNotesBackend.hasOpenItemForCode(xml, code)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "nubia dedupe 异常: " + t);
        }
        return false;
    }

    /** nubia：先写正文 XML，成功后再插 db 行；group/cleanup 失败不影响主写入 */
    static boolean write(Context ctx, String content, String place) {
        NubiaNotesBackend.Discovery d = NubiaNotesBackend.loadProfile(ctx);
        if (d == null || !d.usable()) {
            TodoWriter.setLastWriteDiag("nubia 记事本库未就绪：" + (d == null ? "profile 为空" : d.problem));
            Log.e(TAG, "nubia not ready: " + TodoWriter.getLastWriteDiag());
            return false;
        }
        // 还没有用户确认过的 profile：用内置已确认 profile 并落盘一次；不覆盖已有自定义 dbPath。
        if (d.dbPath == null || d.dbPath.isEmpty()) {
            NubiaNotesBackend.Discovery known = NubiaNotesBackend.knownProfile(ctx);
            if (known == null || !known.usable()) {
                TodoWriter.setLastWriteDiag("nubia 内置 profile 不可用");
                return false;
            }
            NubiaNotesBackend.saveProfile(ctx, known);
            d = known;
        }
        cleanupDone(ctx);
        String locker = ObsidianBackend.extractLockerLabel(place);
        String title = locker.isEmpty() ? content : locker;
        if (!locker.isEmpty() && appendToExistingNubiaGroup(ctx, d, locker, content)) return true;
        NubiaNotesBackend.WritePlan plan = NubiaNotesBackend.buildWrite(
                content, title, NubiaNotesBackend.TodoConfig.todoPinned());
        if (plan == null) {
            TodoWriter.setLastWriteDiag("nubia：写入方案构建失败（内部错误）");
            return false;
        }
        String xmlPath = plan.xmlAbsPath(d.dbPath);
        String xmlCmd = NubiaNotesBackend.xmlWriteCommand(xmlPath, plan.xmlContent);
        if (xmlCmd == null) {
            TodoWriter.setLastWriteDiag("nubia：正文 XML 编码失败（内部错误）");
            return false;
        }
        // nubia 专用通道：与体检同源的 suExecPublic，避免 RootShell 在 MyOS 上吞输出
        String[] xr = ObsidianStore.runShellForNubia(xmlCmd, 15_000L);
        boolean xmlOk = xr != null && xr[0] != null && xr[0].contains(NubiaNotesBackend.OBS_MARK);
        if (!xmlOk) {
            // v4.3.2：把 stdout / stderr / 是否拿到命令回显 三个来源全打出来。
            // 前两轮报告里 xr[0] 和 xr[1] 都是空，说明失败发生在更早的一步——
            // 连 su 回显都没拿到。打出「通道状态」才能区分「命令失败」和「命令没跑」。
            String so = xr == null ? "" : (xr[0] == null ? "" : xr[0]);
            String se = xr == null ? "" : (xr[1] == null ? "" : xr[1]);
            TodoWriter.setLastWriteDiag("nubia：写正文 XML 失败 → 文件=" + Privacy.path(xmlPath)
                    + " | 通道=" + (xr == null ? "无返回" : "有返回")
                    + " | stdout=" + (so.trim().isEmpty() ? "(空)" : TodoWriter.tail(so, 200))
                    + " | stderr=" + (se.trim().isEmpty() ? "(空)" : TodoWriter.tail(se, 200)));
            return false;
        }
        boolean ok = TodoWriter.runSqlForPath(ctx, NotesBackend.BACKEND_NUBIA, d.dbPath,
                ".timeout 5000\n" + plan.sql) != null;
        TodoWriter.setLastWriteDiag(ok ? "OK（nubia 待办，文件=" + Privacy.path(plan.xmlFileName) + "）"
                : "nubia：db 插入失败（正文 XML 已写入文件=" + Privacy.path(xmlPath) + "）");
        return ok;
    }

    /**
     * nubia 按货柜聚合：同柜的快递追加进已有待办的 XML item 列表。
     *
     * <p>候选可能有多条（同柜的历史待办）。必须挑一条**还没整条完成**的：
     * 完成状态只在正文 XML 里，SQL 筛不出来；往一条已完成的待办里追加，
     * 新包裹会挂在一个「已完成」的标题下面，用户根本看不到。</p>
     */
    private static boolean appendToExistingNubiaGroup(Context ctx, NubiaNotesBackend.Discovery d,
                                                      String locker, String itemText) {
        try {
            String out = TodoWriter.runSqlForPath(ctx, NotesBackend.BACKEND_NUBIA, d.dbPath,
                    ".timeout 5000\n" + NubiaNotesBackend.findGroupQuerySql(locker));
            if (out == null) return false;
            java.util.List<String[]> rows = NubiaNotesBackend.parseCleanupRows(out);
            if (rows.isEmpty()) return false;
            String filesDir = NubiaNotesBackend.filesDirOf(d.dbPath);
            for (String[] row : rows) {
                String xmlPath = filesDir + "/" + row[1];
                synchronized (ObsidianStore.writeLockFor(xmlPath)) {
                    String xml = ObsidianStore.readText(xmlPath);
                    if (xml == null) continue;
                    // 整条已完成 → 不能往里塞，换下一条候选（都没有就新建）
                    if (NubiaNotesBackend.allItemsChecked(xml)) continue;
                    if (NubiaNotesBackend.xmlHasItemLike(xml, itemText)) {
                        TodoWriter.setLastWriteDiag("OK（nubia → " + locker + " 已有该条目）");
                        return true;
                    }
                    String merged = NubiaNotesBackend.addItemToXml(xml, itemText);
                    if (merged == null) continue;
                    ObsidianStore.Result w = ObsidianStore.writeAppOwnedText(xmlPath, merged);
                    if (!w.ok) {
                        Log.w(TAG, "nubia group: 写回失败，改为新建。" + w.detail);
                        return false;
                    }
                    TodoWriter.runSqlForPath(ctx, NotesBackend.BACKEND_NUBIA, d.dbPath,
                            ".timeout 5000\nUPDATE notes SET modify=1,"
                                    + " modified=strftime('%s','now')*1000 WHERE _id=" + row[0] + ";\n");
                    TodoWriter.setLastWriteDiag("OK（nubia 追加到同柜待办，文件=" + Privacy.path(row[1]) + "）");
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "nubia group 异常（改为新建）: " + t);
            return false;
        }
    }

    /**
     * nubia 清理已完成条目：SQL 只查出**本模块写的**候选，逐条读 XML 判「全部 item 都已勾选」，
     * 再**软删除**（{@code deleted=1}）。
     *
     * <p>相比早先的实现有三处收紧：</p>
     * <ol>
     *   <li>归属判据不再用「标题里含某中文词」，见 {@link NubiaNotesBackend#cleanupDoneQuerySql}；</li>
     *   <li>必须所有 item 都勾选才算完成（只勾了其中一个包裹时不能整条删掉）；</li>
     *   <li>软删除 + 保留正文 XML：应用自己就是软删，且这样还能恢复。
     *       硬 DELETE + {@code rm} 一旦判错就彻底没了。</li>
     * </ol>
     */
    private static void cleanupDone(Context ctx) {
        try {
            String db = NubiaNotesBackend.configuredDbPath();
            if (db == null || db.isEmpty()) return;
            String out = TodoWriter.runSqlForPath(ctx, NotesBackend.BACKEND_NUBIA, db,
                    ".timeout 5000\n" + NubiaNotesBackend.cleanupDoneQuerySql());
            if (out == null) return;
            java.util.List<String[]> rows = NubiaNotesBackend.parseCleanupRows(out);
            if (rows.isEmpty()) return;
            // filesDir 必须由**同一个** db 路径推出来（早先这里用的是内置 primaryDbPath，
            // 换机型/换包名时会读到别的目录）
            String filesDir = NubiaNotesBackend.filesDirOf(db);
            java.util.List<String> ids = new ArrayList<String>();
            for (String[] row : rows) {
                String xmlPath = filesDir + "/" + row[1];
                String xml;
                synchronized (ObsidianStore.writeLockFor(xmlPath)) {
                    xml = ObsidianStore.readText(xmlPath);
                }
                if (xml != null && NubiaNotesBackend.allItemsChecked(xml)) {
                    ids.add(row[0]);
                }
            }
            if (ids.isEmpty()) return;
            String del = NubiaNotesBackend.softDeleteSql(ids);
            if (del != null) {
                TodoWriter.runSqlForPath(ctx, NotesBackend.BACKEND_NUBIA, db, ".timeout 5000\n" + del);
            }
        } catch (Throwable t) {
            Log.w(TAG, "nubia cleanupDone 异常（不影响本次写入）: " + t);
        }
    }

    /**
     * nubia 已取件。
     *
     * <p>不能按标题找取件码：带柜号的待办标题是「N号柜」，码只存在于正文 XML 的 item 里。
     * 所以先按 {@code classify=-10000 + content LIKE '%.xml'} 取候选，再逐个读 XML
     * 在 Java 侧按 item 匹配，命中后**只把那一个 item** 置为已勾选；
     * 只有当整条都勾完时才把 {@code todo_title_checked} 置 1。</p>
     */
    static boolean markDone(Context ctx, String code) {
        NubiaNotesBackend.loadProfile(ctx);
        String query = NubiaNotesBackend.markDoneCandidateQuerySql();
        if (query == null) {
            TodoWriter.setLastWriteDiag("nubia：库未就绪，无法标记已取件");
            return false;
        }
        String db = NubiaNotesBackend.configuredDbPath();
        String out = TodoWriter.runSqlForPath(ctx, NotesBackend.BACKEND_NUBIA, db,
                ".timeout 5000\n" + query);
        if (out == null) {
            TodoWriter.setLastWriteDiag("nubia 已取件：查询没跑起来（su/sqlite3 不可用）");
            return false;
        }
        java.util.List<String> files = NubiaNotesBackend.parseCandidateRows(out);
        String filesDir = NubiaNotesBackend.filesDirOf(db);
        for (String fileName : files) {
            String xmlPath = filesDir + "/" + fileName;
            synchronized (ObsidianStore.writeLockFor(xmlPath)) {
                String xml = ObsidianStore.readText(xmlPath);
                if (xml == null) continue;
                if (!NubiaNotesBackend.xmlHasItemLike(xml, code)) continue;
                String done = NubiaNotesBackend.markItemChecked(xml, code);
                if (done == null) continue;
                if (done.equals(xml)) {
                    TodoWriter.setLastWriteDiag("OK（nubia：该包裹已是已完成状态）");
                    return true;
                }
                ObsidianStore.Result w = ObsidianStore.writeAppOwnedText(xmlPath, done);
                TodoWriter.setLastWriteDiag(w.ok ? "OK（nubia 已取件：只勾选该包裹，其余不动）"
                        : "nubia 已取件写入失败：" + w.detail);
                return w.ok;
            }
        }
        // 找不到不是「成功」：让上层如实显示失败，否则用户以为已经标记了
        TodoWriter.setLastWriteDiag("nubia 已取件：没找到含该取件码的待办（" + Privacy.code(code) + "）");
        return false;
    }

}
