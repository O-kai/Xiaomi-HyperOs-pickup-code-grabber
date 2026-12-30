package io.github.okaidev.pickupcode;

import android.Manifest;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import org.junit.Test;
import org.junit.Before;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Actual ContentResolver -> provider -> SQLite path; never invokes root. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE)
public class HonorProviderSafetyTest {
    @Before public void clearSettings() {
        Context context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("dedup", Context.MODE_PRIVATE).edit().clear().commit();
        context.getSharedPreferences("todo_links", Context.MODE_PRIVATE).edit().clear().commit();
        NotesBackend.invalidateCache();
    }

    public static class Tasks extends ContentProvider {
        SQLiteDatabase db;
        @Override public boolean onCreate() {
            db = SQLiteDatabase.create(null);
            db.execSQL("CREATE TABLE Tasks(_id INTEGER PRIMARY KEY,uuid TEXT,title TEXT,complete INTEGER DEFAULT 0,delete_flag INTEGER DEFAULT 0,date_completed INTEGER,modify_time INTEGER,dirty INTEGER)");
            return true;
        }
        @Override public Uri insert(Uri uri, ContentValues values) {
            ContentValues kept = new ContentValues();
            kept.put("uuid", values.getAsString("uuid"));
            kept.put("title", values.getAsString("title"));
            return ContentUris.withAppendedId(uri, db.insertOrThrow("Tasks", null, kept));
        }
        @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
            if (uri.getPathSegments().size() > 1) {
                selection = "_id=?"; args = new String[]{uri.getLastPathSegment()};
            }
            return db.query("Tasks", projection, selection, args, null, null, order);
        }
        @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
            return db.update("Tasks", values, selection, args);
        }
        @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
        @Override public String getType(Uri uri) { return null; }
    }

    @Test public void providerUsesInsertedIdEvenForIdenticalCustomText() {
        Context context = RuntimeEnvironment.getApplication();
        shadowOf((Application) context).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR);
        context.getSharedPreferences("todo_links", Context.MODE_PRIVATE).edit().clear().commit();
        Tasks provider = Robolectric.buildContentProvider(Tasks.class).create("com.android.calendar.task").get();
        try {
            provider.db.execSQL("INSERT INTO Tasks(title) VALUES('同名自定义待办'),('取件码 11-2-3456｜菜鸟｜测试站'),('普通备注：1-2-3456')");
            assertTrue(HonorWriter.write(context, NotesBackend.BACKEND_HONOR_TODO, "1-2-3456", "同名自定义待办", "ignored"));
            assertTrue(HonorWriter.markDone(context, NotesBackend.BACKEND_HONOR_TODO, "1-2-3456"));
            try (Cursor cursor = provider.db.rawQuery("SELECT _id,complete FROM Tasks ORDER BY _id", null)) {
                for (int id = 1; id <= 4; id++) {
                    assertTrue(cursor.moveToNext());
                    assertEquals(id, cursor.getInt(0));
                    assertEquals(id == 4 ? 1 : 0, cursor.getInt(1));
                }
            }
        } finally { provider.db.close(); }
    }

    @Test public void legacyTasksWithoutReceiptsAreLeftUntouched() {
        Context context = RuntimeEnvironment.getApplication();
        shadowOf((Application) context).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR);
        context.getSharedPreferences("todo_links", Context.MODE_PRIVATE).edit().clear().commit();
        Tasks provider = Robolectric.buildContentProvider(Tasks.class).create("com.android.calendar.task").get();
        try {
            provider.db.execSQL("INSERT INTO Tasks(title) VALUES('1-2-3456'),('取件码 1-2-3456｜菜鸟｜测试站'),('普通备注：1-2-3456')");
            assertFalse(HonorWriter.markDone(context, NotesBackend.BACKEND_HONOR_TODO, "1-2-3456"));
            try (Cursor cursor = provider.db.rawQuery("SELECT COUNT(*) FROM Tasks WHERE complete=1", null)) {
                assertTrue(cursor.moveToFirst()); assertEquals(0, cursor.getInt(0));
            }
        } finally { provider.db.close(); }
    }

    @Test public void yesterdayOrEvictedFingerprintStillDeduplicatesExistingCustomTodo() {
        org.robolectric.shadows.ShadowBuild.setManufacturer("HONOR");
        Context context = RuntimeEnvironment.getApplication();
        shadowOf((Application) context).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR);
        context.getSharedPreferences("dedup", Context.MODE_PRIVATE).edit()
                .putStringSet("backend_targets", java.util.Set.of("honor_todo"))
                .putStringSet("seen", java.util.Set.of("1-2-3456|2000-01-01")).commit();
        Tasks provider = Robolectric.buildContentProvider(Tasks.class).create("com.android.calendar.task").get();
        try {
            assertTrue(HonorWriter.write(context, "honor_todo", "1-2-3456", "自定义取件提醒", "ignored"));
            AppParcelData.Event event = new AppParcelData.Event("1-2-3456", "测试站");
            assertEquals("deduplicated", TodoWriter.handleAppParcel(context, AppParcelData.PINDUODUO, event).status);
            // Fingerprint pruning must not cause a duplicate either.
            context.getSharedPreferences("dedup", Context.MODE_PRIVATE).edit().remove("seen").commit();
            assertEquals("deduplicated", TodoWriter.handleAppParcel(context, AppParcelData.PINDUODUO, event).status);
            assertTaskCount(provider, 1);
            // Removing the old task should allow a subsequent report to recreate it.
            provider.db.execSQL("DELETE FROM Tasks");
            assertEquals("written", TodoWriter.handleAppParcel(context, AppParcelData.PINDUODUO, event).status);
            assertTaskCount(provider, 1);
        } finally { provider.db.close(); }
    }

    private static void assertTaskCount(Tasks provider, int expected) {
        try (Cursor cursor = provider.db.rawQuery("SELECT COUNT(*) FROM Tasks WHERE complete=0", null)) {
            assertTrue(cursor.moveToFirst()); assertEquals(expected, cursor.getInt(0));
        }
    }

    @Test public void completedHonorTodoAllowsReusedCodeButCompletedEventsStaySuppressed() throws Exception {
        org.robolectric.shadows.ShadowBuild.setManufacturer("HONOR");
        Context context = RuntimeEnvironment.getApplication();
        shadowOf((Application) context).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR);
        context.getSharedPreferences("dedup", Context.MODE_PRIVATE).edit()
                .putStringSet("backend_targets", java.util.Set.of("local", "honor_todo")).commit();
        Tasks tasks = Robolectric.buildContentProvider(Tasks.class).create("com.android.calendar.task").get();
        TodoProvider ingress = Robolectric.buildContentProvider(TodoProvider.class).create().get();
        java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            worker.submit(() -> {
                // P1-2：sync=true 仅模块自身 UID 生效；测试直接走同步分支保持原断言。
                ShadowBinder.setCallingUid(android.os.Process.myUid());
                String code = "1-2-3456";
                PickupRepository repository = PickupRepository.get(context);
                PickupDao dao = PickupDatabase.get(context).pickupDao();
                dao.deleteAll();
                long now = System.currentTimeMillis();
                long oldTime = now - java.util.concurrent.TimeUnit.DAYS.toMillis(2);
                android.os.Bundle event = new android.os.Bundle();
                event.putString("sender", "1060000");
                event.putString("body", "快递已到测试站，请凭取件码 1-2-3456 取件");
                event.putLong("ts", oldTime);
                event.putBoolean("sync", true);
                assertEquals("written", ingress.call("onSms", null, event).getString("status"));
                PickupRecord old = repository.findPendingByCodeSync(code);
                assertNotNull(old);
                assertEquals(1, TodoWriter.markDoneAll(context, code));
                dao.markDone(old.id, now - java.util.concurrent.TimeUnit.HOURS.toMillis(25));
                assertTaskCount(tasks, 0);
                // Restoring the old message keeps its original date and must not write a task.
                assertEquals("completed_replay", ingress.call("onSms", null, event).getString("status"));
                assertTaskCount(tasks, 0);
                event.putLong("ts", now);
                assertEquals("written", ingress.call("onSms", null, event).getString("status"));
                assertNotEquals(old.id, repository.findPendingByCodeSync(code).id);
                assertTaskCount(tasks, 1);
                try (Cursor cursor = tasks.db.rawQuery("SELECT COUNT(*) FROM Tasks WHERE complete=1", null)) {
                    assertTrue(cursor.moveToFirst()); assertEquals(1, cursor.getInt(0));
                }
                assertEquals("deduplicated", ingress.call("onSms", null, event).getString("status"));
                assertTaskCount(tasks, 1);
                // Completing the new parcel must still suppress its subsequent reloads.
                repository.markDoneByCodeSync(code);
                assertEquals(1, TodoWriter.markDoneAll(context, code));
                assertEquals("completed_replay", ingress.call("onSms", null, event).getString("status"));
                assertTaskCount(tasks, 0);
                assertNull(repository.findPendingByCodeSync(code));
                assertEquals(2, repository.countAllSync());
                return null;
            }).get(10, java.util.concurrent.TimeUnit.SECONDS);
        } finally { worker.shutdownNow(); tasks.db.close(); }
    }
}
