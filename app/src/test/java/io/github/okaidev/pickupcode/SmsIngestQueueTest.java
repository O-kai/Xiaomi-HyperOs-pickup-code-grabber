package io.github.okaidev.pickupcode;

import android.Manifest;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.os.Process;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Set;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/**
 * P1-2：onSms 异步入队 + ingestResult 查询 + 队列恢复/坏文件处理。
 * 使用 HONOR 日历后端，不碰 root/su。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE)
public class SmsIngestQueueTest {

    private Context context;
    private HonorProviderSafetyTest.Tasks tasks;
    private TodoProvider provider;

    @Before public void setUp() {
        context = RuntimeEnvironment.getApplication();
        org.robolectric.shadows.ShadowBuild.setManufacturer("HONOR");
        shadowOf((Application) context).grantPermissions(
                Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR);
        context.getSharedPreferences("dedup", Context.MODE_PRIVATE).edit().clear().commit();
        context.getSharedPreferences("todo_links", Context.MODE_PRIVATE).edit().clear().commit();
        context.getSharedPreferences("dedup", Context.MODE_PRIVATE).edit()
                .putStringSet("backend_targets", Set.of("honor_todo")).commit();
        NotesBackend.invalidateCache();
        SmsIngestQueue.resetForTest(context);
        tasks = Robolectric.buildContentProvider(HonorProviderSafetyTest.Tasks.class)
                .create("com.android.calendar.task").get();
        provider = Robolectric.buildContentProvider(TodoProvider.class).create().get();
        ShadowBinder.setCallingUid(Process.myUid());
    }

    @After public void tearDown() {
        SmsIngestQueue.resetForTest(context);
        if (tasks != null && tasks.db != null) tasks.db.close();
    }

    private static Bundle event(String sender, String body, long ts) {
        Bundle b = new Bundle();
        b.putString("sender", sender);
        b.putString("body", body);
        b.putLong("ts", ts);
        return b;
    }

    private Bundle awaitResult(String id, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Bundle r = provider.call("ingestResult", id, null);
            if (r != null && r.getBoolean("done", false)) return r;
            Thread.sleep(100);
        }
        return null;
    }

    private static int openTaskCount(HonorProviderSafetyTest.Tasks tasks) {
        try (android.database.Cursor c = tasks.db.rawQuery(
                "SELECT COUNT(*) FROM Tasks WHERE complete=0", null)) {
            assertTrue(c.moveToFirst());
            return c.getInt(0);
        }
    }

    @Test public void onSmsQueuesImmediatelyAndResultBecomesAvailable() throws Exception {
        long ts = System.currentTimeMillis();
        long t0 = System.nanoTime();
        Bundle res = provider.call("onSms", null,
                event("1060000", "快递已到测试站，请凭取件码 1-2-3456 取件", ts));
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        assertEquals(0, res.getInt("rc"));
        assertEquals("queued", res.getString("status"));
        assertTrue(res.getBoolean("queued"));
        String id = res.getString("event_id");
        assertNotNull(id);
        assertTrue("onSms 应快速返回，实际 " + elapsedMs + "ms", elapsedMs < 2000);

        Bundle done = awaitResult(id, 10_000);
        assertNotNull("后台处理应在 10 秒内完成", done);
        assertEquals("written", done.getString("status"));
        assertTrue(done.getInt("written_count") >= 1);
        assertTrue(done.getString("result", "").contains("1-2-3456"));
        assertEquals(0, SmsIngestQueue.pendingCount(context));
        assertEquals(1, openTaskCount(tasks));
    }

    @Test public void duplicateEventIsDeduplicated() throws Exception {
        long ts = System.currentTimeMillis();
        Bundle first = provider.call("onSms", null,
                event("1060000", "快递已到测试站，请凭取件码 2-3-4567 取件", ts));
        Bundle firstDone = awaitResult(first.getString("event_id"), 10_000);
        assertNotNull(firstDone);
        assertEquals("written", firstDone.getString("status"));

        Bundle second = provider.call("onSms", null,
                event("1060000", "快递已到测试站，请凭取件码 2-3-4567 取件", ts));
        Bundle secondDone = awaitResult(second.getString("event_id"), 10_000);
        assertNotNull(secondDone);
        assertEquals("deduplicated", secondDone.getString("status"));
        assertTrue(secondDone.getInt("dedup_count") >= 1);
        assertEquals(1, openTaskCount(tasks));
    }

    @Test public void badQueueFileIsSkippedAndNormalEventStillRuns() throws Exception {
        File dir = new File(context.getFilesDir(), "sms_queue");
        assertTrue(dir.exists() || dir.mkdirs());
        File bad = new File(dir, "0000000000000-0000-bad.json");
        try (FileOutputStream fo = new FileOutputStream(bad)) {
            fo.write("{not-json".getBytes("UTF-8"));
        }
        Bundle res = provider.call("onSms", null,
                event("1060000", "快递已到测试站，请凭取件码 3-4-5678 取件", System.currentTimeMillis()));
        Bundle done = awaitResult(res.getString("event_id"), 10_000);
        assertNotNull(done);
        assertEquals("written", done.getString("status"));
        assertFalse(bad.exists());
        assertEquals(0, SmsIngestQueue.pendingCount(context));
    }

    @Test public void ingestResultRejectsNonSelfCaller() {
        ShadowBinder.setCallingUid(2000);
        Bundle r = provider.call("ingestResult", "whatever", null);
        assertEquals("unauthorized", r.getString("error"));
    }

    @Test public void syncFlagIsIgnoredForNonSelfCaller() throws Exception {
        // 1001 = PHONE_UID：可信短信调用方，但不是模块自身（Robolectric 的 myUid 为 1000）
        ShadowBinder.setCallingUid(1001);
        Bundle b = event("1060000", "快递已到测试站，请凭取件码 4-5-6789 取件",
                System.currentTimeMillis());
        b.putBoolean("sync", true);
        Bundle res = provider.call("onSms", null, b);
        assertEquals("queued", res.getString("status"));
        assertTrue(res.getBoolean("queued"));
        // ingestResult 只允许模块自身查询：切回 self UID 再轮询。
        ShadowBinder.setCallingUid(Process.myUid());
        Bundle done = awaitResult(res.getString("event_id"), 10_000);
        assertNotNull(done);
        assertEquals("written", done.getString("status"));
    }
}
