package io.github.okaidev.pickupcode;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;


/**
 * 小米笔记排序计数器在进程内的修正（v4.4.0，替代「改文件 + 强杀进程」）。
 *
 * <p><b>背景</b>：小米笔记「手动新增」待办的排序值来自它自己的计数器
 * （`m7.v7.b()`：读 prefs `todo_max_sort_id` → +0x100000 → 写回，返回新值）。
 * 本模块用 SQL 直写待办，把 `custom_sort_id` 顶到未完成 MAX + 0x100000，
 * 而笔记进程的计数器可能是旧缓存 / 滞后值 → 下次手动新增拿到的值 ≤ 我们的
 * 取件码 → 新手动待办排不到最上面。
 *
 * <p><b>为什么要注入进程内</b>：改 dbpref.db 文件后，笔记进程内存里缓存的旧值
 * 不会重读（实测：文件已 161，手动新增仍是 161）。杀进程/重启进程会打断用户正在写的内容，
 * 属于越界操作。这里在进程内 hook 它自己的取号函数：
 * 取完号若 ≤ 库内未完成最大 custom_sort_id，就顺延到「库内最大 + 一步」，
 * 并用它自己的写入函数 `mn.a.I(long)` 同步回计数器（内存 + 磁盘一致）。
 *
 * <p><b>降级</b>：类名不命中（小米笔记改版/混淆变化）时只记日志，不做任何破坏；
 * 功能退回改动前行为（可能偶发排序不置顶），不影响读写。
 */
final class XiaomiTodoSortHook {

    private static final String TAG = "PICKUPDEBUG";
    private static final long STEP = 0x100000L; // 小米笔记的排序步长
    private static final String TODO_DB = "/data/user/0/com.miui.notes/databases/todo.db";

    private XiaomiTodoSortHook() { }

    static void install(ClassLoader loader) {
        try {
            Class<?> v7 = Reflect.findClass("m7.v7", loader);
            HookRuntime.intercept(v7.getDeclaredMethod("b"), chain -> {
                Object result = chain.proceed();
                if (!(result instanceof Long)) return result;
                long max = unfinishedMaxSort();
                if (max <= 0 || (Long) result > max || max > Long.MAX_VALUE - STEP) return result;
                long fixed = max + STEP;
                try {
                    java.lang.reflect.Method save = Reflect.findClass("mn.a", loader)
                            .getDeclaredMethod("I", long.class);
                    save.setAccessible(true);
                    save.invoke(null, fixed);
                } catch (Throwable t) {
                    log("persist fail: " + t.getClass().getSimpleName());
                }
                return fixed;
            });
            log("X-NOTES OK (m7.v7.b)");
        } catch (Throwable t) {
            log("X-NOTES unavailable: " + t.getClass().getSimpleName());
        }
    }

    private static long unfinishedMaxSort() {
        SQLiteDatabase db = null;
        Cursor c = null;
        try {
            db = SQLiteDatabase.openDatabase(TODO_DB, null, SQLiteDatabase.OPEN_READONLY);
            c = db.rawQuery(
                    "SELECT COALESCE(MAX(custom_sort_id),0) FROM todo WHERE is_finish=0", null);
            if (c.moveToFirst()) return c.getLong(0);
        } catch (Throwable ignored) {
            // 读不到就当没有（不拦）
        } finally {
            try { if (c != null) c.close(); } catch (Throwable ignored) { }
            try { if (db != null) db.close(); } catch (Throwable ignored) { }
        }
        return 0;
    }

    private static void log(String s) {
        try { ModuleLog.log(TAG + ": " + s); } catch (Throwable ignored) { }
    }
}
