package io.github.okaidev.pickupcode;

import android.content.Context;
import android.os.Bundle;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 短信/通知事件的持久队列（P1-2）。
 *
 * <p>为什么需要：{@code TodoProvider.onSms} 原来在 Binder 线程同步执行 Room 事务、
 * su/sqlite 写库与通知构建，一次 root 授权未处理就能把调用方（telephony/短信进程）
 * 和 Provider 的 Binder 线程池一起拖住。现在 {@code onSms} 只做参数校验 + 特征词预检 +
 * 落盘入队，立即返回 {@code queued}；真正的处理由本类的单线程消费者按入队顺序执行。
 *
 * <p>可靠性：
 * <ul>
 *   <li>每条事件一个 JSON 文件，先写 {@code .tmp} 再 rename，避免半截文件；</li>
 *   <li>消费者处理完（无论成功失败）删除文件；进程被杀时文件仍在，下次 {@code onSms}
 *       入队会先按顺序恢复积压；</li>
 *   <li>处理结果在进程内保留最近 256 条，供链路测试通过 {@code ingestResult} 轮询；</li>
 *   <li>上限 100 条 / 7 天，超出丢最旧并记录，避免异常场景无限占空间。</li>
 * </ul>
 *
 * <p>启动约束：不在 {@code Application.onCreate}/{@code Provider.onCreate} 自动 drain，
 * 避免用户只是打开 App 就触发 su 授权弹窗；只有新事件入队或用户主动 root 操作
 * （{@code TodoWriter.runViaRootShell} 成功后）才消费积压。
 */
final class SmsIngestQueue {

    private static final String TAG = "PICKUPDEBUG";
    private static final String DIR_NAME = "sms_queue";
    private static final int MAX_PENDING = 100;
    private static final long MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final int MAX_RESULTS = 256;
    private static final Object LOCK = new Object();
    private static final AtomicBoolean DRAIN_SCHEDULED = new AtomicBoolean(false);

    private static final LinkedHashMap<String, Bundle> RESULTS =
            new LinkedHashMap<String, Bundle>(64, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, Bundle> eldest) {
                    return size() > MAX_RESULTS;
                }
            };

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pickup-sms-ingest");
        t.setDaemon(true);
        return t;
    });

    private static volatile Context appContext;
    private static long seq;

    private SmsIngestQueue() {
    }

    /**
     * 落盘一条待处理事件并触发后台消费。
     *
     * @return 事件 id；入队失败返回 null（调用方应回退同步处理，保证不丢）
     */
    static String enqueue(Context ctx, String sender, String body, long ts, boolean test) {
        if (ctx == null || body == null) return null;
        Context app = ctx.getApplicationContext();
        if (app == null) app = ctx;
        appContext = app;
        File dir = queueDir(app);
        String id;
        synchronized (LOCK) {
            if (!dir.exists() && !dir.mkdirs()) {
                Log.w(TAG, "queue dir unavailable");
                return null;
            }
            cleanupLocked(dir);
            long now = System.currentTimeMillis();
            id = String.format(Locale.ROOT, "%013d-%04d-%s", now, (seq++ % 10000),
                    UUID.randomUUID().toString().substring(0, 8));
            File tmp = new File(dir, id + ".tmp");
            File dst = new File(dir, id + ".json");
            try {
                JSONObject o = new JSONObject();
                o.put("id", id);
                o.put("sender", sender == null ? JSONObject.NULL : sender);
                o.put("body", body);
                o.put("ts", ts);
                o.put("test", test);
                o.put("enqAt", now);
                writeText(tmp, o.toString());
                if (!tmp.renameTo(dst)) {
                    writeText(dst, o.toString());
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            } catch (Throwable t) {
                Log.w(TAG, "enqueue failed: " + Privacy.error(t));
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                //noinspection ResultOfMethodCallIgnored
                dst.delete();
                return null;
            }
        }
        drainAsync();
        return id;
    }

    /** 调度后台消费者；已有任务在跑时由它在 finally 中重新检查积压。 */
    static void drainAsync() {
        if (appContext == null) return;
        if (!DRAIN_SCHEDULED.compareAndSet(false, true)) return;
        try {
            WORKER.execute(SmsIngestQueue::drain);
        } catch (Throwable t) {
            DRAIN_SCHEDULED.set(false);
            Log.w(TAG, "drain schedule failed: " + Privacy.error(t));
        }
    }

    /** 查询某条事件的处理结果；未完成/已过期返回 null。 */
    static Bundle resultOf(String id) {
        if (id == null || id.isEmpty()) return null;
        synchronized (LOCK) {
            Bundle b = RESULTS.get(id);
            return b == null ? null : new Bundle(b);
        }
    }

    /** 当前积压条数（诊断/测试用；只数 .json 文件）。 */
    static int pendingCount(Context ctx) {
        if (ctx == null) return 0;
        File[] files = queueDir(ctx).listFiles((d, name) -> name.endsWith(".json"));
        return files == null ? 0 : files.length;
    }

    /** 测试用：等待当前消费者空闲并清空队列/结果缓存。 */
    static void resetForTest(Context ctx) {
        try {
            WORKER.submit(() -> { }).get(3, TimeUnit.SECONDS);
        } catch (Throwable ignored) {
        }
        synchronized (LOCK) {
            RESULTS.clear();
            if (ctx != null) {
                File dir = queueDir(ctx);
                File[] files = dir.listFiles();
                if (files != null) {
                    for (File f : files) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
                //noinspection ResultOfMethodCallIgnored
                dir.delete();
            }
            appContext = ctx == null ? null : ctx.getApplicationContext();
        }
        DRAIN_SCHEDULED.set(false);
    }

    private static void drain() {
        try {
            int guard = 0;
            while (guard++ < 64) {
                Context ctx = appContext;
                if (ctx == null) return;
                File dir = queueDir(ctx);
                File[] files = dir.listFiles((d, name) -> name.endsWith(".json"));
                if (files == null || files.length == 0) return;
                Arrays.sort(files, Comparator.comparing(File::getName));
                boolean progressed = false;
                for (File f : files) {
                    if (!f.exists()) continue;
                    processFile(ctx, f);
                    progressed = true;
                }
                if (!progressed) return;
            }
        } catch (Throwable t) {
            Log.w(TAG, "drain failed: " + Privacy.error(t));
        } finally {
            DRAIN_SCHEDULED.set(false);
            Context ctx = appContext;
            // 防止“列目录之后、退出之前”入队的事件被漏掉。
            if (ctx != null && pendingCount(ctx) > 0) drainAsync();
        }
    }

    private static void processFile(Context ctx, File f) {
        String id = f.getName().endsWith(".json")
                ? f.getName().substring(0, f.getName().length() - 5) : f.getName();
        Bundle result;
        try {
            JSONObject o = new JSONObject(readText(f));
            id = o.optString("id", id);
            String sender = o.isNull("sender") ? null : o.optString("sender", null);
            String body = o.optString("body", "");
            long ts = o.optLong("ts", 0L);
            boolean test = o.optBoolean("test", false);
            result = SmsIngest.process(ctx, sender, body, ts, test);
        } catch (Throwable t) {
            Log.w(TAG, "ingest file failed: " + Privacy.error(t));
            result = new Bundle();
            result.putInt("rc", -2);
            result.putString("status", "process_failed");
            result.putString("error", "process_failed");
            result.putString("diag", "处理异常: " + Privacy.error(t));
            result.putString("result", "[]");
        }
        recordResult(id, result);
        if (!f.delete()) {
            File skip = new File(f.getParentFile(), f.getName() + ".skip");
            if (!f.renameTo(skip)) {
                Log.w(TAG, "queue file not removed: " + f.getName());
            }
        }
    }

    private static void recordResult(String id, Bundle result) {
        if (id == null || id.isEmpty()) return;
        synchronized (LOCK) {
            RESULTS.put(id, new Bundle(result));
        }
    }

    private static void cleanupLocked(File dir) {
        File[] all = dir.listFiles();
        if (all == null) return;
        long now = System.currentTimeMillis();
        List<File> queue = new ArrayList<>();
        for (File f : all) {
            String n = f.getName();
            if (n.endsWith(".tmp")) {
                if (now - f.lastModified() > 3600_000L) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            } else if (n.endsWith(".json")) {
                if (now - f.lastModified() > MAX_AGE_MS) {
                    Log.w(TAG, "queue expired: " + n);
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                } else {
                    queue.add(f);
                }
            }
        }
        if (queue.size() >= MAX_PENDING) {
            queue.sort(Comparator.comparing(File::getName));
            int remove = queue.size() - MAX_PENDING + 1;
            for (int i = 0; i < remove && i < queue.size(); i++) {
                Log.w(TAG, "queue full, drop oldest: " + queue.get(i).getName());
                //noinspection ResultOfMethodCallIgnored
                queue.get(i).delete();
            }
        }
    }

    private static File queueDir(Context ctx) {
        return new File(ctx.getFilesDir(), DIR_NAME);
    }

    private static void writeText(File f, String text) throws Exception {
        FileOutputStream fo = new FileOutputStream(f, false);
        try {
            fo.write(text.getBytes("UTF-8"));
            fo.flush();
        } finally {
            fo.close();
        }
    }

    private static String readText(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }
}
