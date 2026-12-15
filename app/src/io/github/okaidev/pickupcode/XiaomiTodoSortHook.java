package io.github.okaidev.pickupcode;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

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
 * 不会重读（实测：文件已 161，手动新增仍是 161）。强制 force-stop 会丢用户
 * 正在编辑的笔记，过于粗暴。这里改为在进程内 hook 它自己的取号函数：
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

    static void install(XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> v7 = XposedHelpers.findClass("m7.v7", lp.classLoader);
            XposedHelpers.findAndHookMethod(v7, "b", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object r = param.getResult();
                        if (!(r instanceof Long)) return;
                        long got = (Long) r;
                        long dbMax = unfinishedMaxSort();
                        if (dbMax <= 0 || got > dbMax) return;
                        long fixed = dbMax + STEP;
                        param.setResult(fixed);
                        // 用它自己的写入 API 把计数器推到 fixed（同步更新内存缓存）
                        try {
                            Class<?> mn = XposedHelpers.findClass("mn.a", lp.classLoader);
                            XposedHelpers.callStaticMethod(mn, "I",
                                    new Class<?>[]{long.class}, new Object[]{fixed});
                        } catch (Throwable t) {
                            log("persist fail: " + t);
                        }
                        log("X-NOTES sort fix: " + got + " -> " + fixed + " (dbMax=" + dbMax + ")");
                    } catch (Throwable t) {
                        log("X-NOTES after err: " + t);
                    }
                }
            });
            log("X-NOTES OK (m7.v7.b) @" + lp.packageName);
        } catch (Throwable t) {
            log("X-NOTES NOT FOUND @" + lp.packageName + ": " + t);
        }
    }

    /** 读库内「未完成」待办的最大 custom_sort_id（笔记进程自己 uid 可读自己的库） */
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
        try { XposedBridge.log(TAG + ": " + s); } catch (Throwable ignored) { }
    }
}
