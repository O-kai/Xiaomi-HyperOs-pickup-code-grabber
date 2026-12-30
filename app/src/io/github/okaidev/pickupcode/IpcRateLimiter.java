package io.github.okaidev.pickupcode;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * 跨进程入口的轻量速率限制（P2-2）。
 *
 * <p>调用方白名单只能挡住「谁可以调用」，挡不住白名单内身份被反复触发或异常循环。
 * 这里按调用方 UID 做一个 60 秒滑动窗口计数：超过阈值直接返回 rate_limited，
 * 避免 Provider 被高频调用拖慢短信处理与写库。
 *
 * <p>纯 Java 实现，方便离线单测；不依赖 Android。
 */
final class IpcRateLimiter {

    static final int DEFAULT_MAX_CALLS = 120;
    static final long DEFAULT_WINDOW_MS = 60_000L;

    private static final class Bucket {
        long windowStart;
        int count;
    }

    private final int maxCalls;
    private final long windowMs;
    private final Map<Integer, Bucket> buckets = new HashMap<>();

    IpcRateLimiter() {
        this(DEFAULT_MAX_CALLS, DEFAULT_WINDOW_MS);
    }

    IpcRateLimiter(int maxCalls, long windowMs) {
        this.maxCalls = Math.max(1, maxCalls);
        this.windowMs = Math.max(1L, windowMs);
    }

    /** 返回 true 表示本次调用允许通过。 */
    synchronized boolean allow(int uid, long nowMs) {
        Bucket b = buckets.get(uid);
        if (b == null || nowMs < b.windowStart || nowMs - b.windowStart >= windowMs) {
            b = new Bucket();
            b.windowStart = nowMs;
            b.count = 1;
            buckets.put(uid, b);
            pruneIfNeeded(nowMs);
            return true;
        }
        if (b.count >= maxCalls) return false;
        b.count++;
        return true;
    }

    private void pruneIfNeeded(long nowMs) {
        if (buckets.size() <= 64) return;
        Iterator<Map.Entry<Integer, Bucket>> it = buckets.entrySet().iterator();
        while (it.hasNext()) {
            Bucket b = it.next().getValue();
            if (nowMs < b.windowStart || nowMs - b.windowStart >= windowMs) it.remove();
        }
    }

    synchronized void clear() {
        buckets.clear();
    }
}
