package io.github.okaidev.pickupcode;

import android.content.Context;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;

import static org.junit.Assert.*;

/** 2026-12-31 审批加固回归：锁拆分并发去重、命令转义、chmod 包裹。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE)
public class AuditHardeningTest {

    @Test public void noTodoConcurrentEventsAreDeduplicated() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        LinkedHashSet<String> targets = new LinkedHashSet<>();
        targets.add(NotesBackend.TARGET_LOCAL);
        app.getSharedPreferences("dedup", Context.MODE_PRIVATE).edit()
                .putStringSet("backend_targets", targets)
                .putString("blacklist", "")
                .commit();
        NotesBackend.invalidateCache();

        final String body = "【菜鸟驿站】取件码为12-3-4567，请到XX驿站取件";
        assertEquals("测试样本应能提取一个取件码",
                Collections.singletonList("12-3-4567"), PickupExtractor.extract("1069", body));

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<TodoWriter.HandleResult>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return TodoWriter.handleDetailed(app, "1069", body,
                        Collections.emptyList(), 0L);
            }));
        }
        start.countDown();
        int localOnly = 0;
        int dedup = 0;
        int written = 0;
        for (Future<TodoWriter.HandleResult> f : futures) {
            TodoWriter.HandleResult r = f.get(10, TimeUnit.SECONDS);
            if ("local_only".equals(r.status)) {
                localOnly++;
                written += r.written.size();
            } else if ("deduplicated".equals(r.status)) {
                dedup++;
            }
        }
        pool.shutdownNow();
        assertEquals("并发同码只应有一个事件进入 local_only", 1, localOnly);
        assertEquals("其余并发事件应命中去重", threads - 1, dedup);
        assertEquals("只写入一次", 1, written);

        TodoWriter.HandleResult again = TodoWriter.handleDetailed(app, "1069", body,
                Collections.emptyList(), 0L);
        assertEquals("deduplicated", again.status);
    }

    @Test public void shellQuoteAndChmodWrap() {
        assertEquals("'a'\\''b'", Diagnostics.shellSingleQuote("a'b"));
        assertEquals("''", Diagnostics.shellSingleQuote(null));

        String xiaomi = NotesBackend.wrapChmodOf(NotesBackend.BACKEND_XIAOMI, "CMD");
        assertTrue(xiaomi.contains("chmod 666"));
        assertTrue("写后必须恢复 660", xiaomi.contains("chmod 660"));
        assertTrue("子 shell 必须返回原退出码", xiaomi.endsWith("exit $__pc_rc )"));
        assertTrue(xiaomi.contains("CMD"));
        assertEquals("非小米后端不加 chmod 包裹",
                "CMD", NotesBackend.wrapChmodOf(NotesBackend.BACKEND_COLOROS_TODO, "CMD"));
    }
}
