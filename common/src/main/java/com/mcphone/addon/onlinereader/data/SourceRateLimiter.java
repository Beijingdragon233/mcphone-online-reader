package com.mcphone.addon.onlinereader.data;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按书源独立节流器（对齐 Legado {@code concurrentRate} 字段）：
 * <ul>
 *   <li>支持 {@code "1000"}（单次请求最小间隔 1000ms）与 {@code "5/1000"}（每 1000ms 最多 5 次）两种写法；</li>
 *   <li>不同书源完全独立，互不阻塞；</li>
 *   <li>单次等待设上限 {@code maxWaitMs}，防止异常大数值卡死整轮搜索或翻页。</li>
 * </ul>
 */
public final class SourceRateLimiter {

    private static final Map<String, Bucket> BUCKETS = new ConcurrentHashMap<>();

    private SourceRateLimiter() {}

    /** 解析后的限速规则：每 {@code windowMs} 毫秒允许 {@code permits} 次请求。 */
    public record RateSpec(int permits, long windowMs) {
        public boolean isUnlimited() {
            return permits <= 0 || windowMs <= 0L;
        }
    }

    /** 解析 Legado {@code concurrentRate} 字符串，非法或空返回无限制。 */
    public static RateSpec parse(String raw) {
        if (raw == null || raw.isBlank()) return new RateSpec(0, 0L);
        String s = raw.trim();
        int slash = s.indexOf('/');
        try {
            if (slash > 0) {
                int permits = Integer.parseInt(s.substring(0, slash).trim());
                long windowMs = Long.parseLong(s.substring(slash + 1).trim());
                if (permits <= 0 || windowMs <= 0L) return new RateSpec(0, 0L);
                return new RateSpec(permits, windowMs);
            }
            long intervalMs = Long.parseLong(s);
            if (intervalMs <= 0L) return new RateSpec(0, 0L);
            return new RateSpec(1, intervalMs);
        } catch (NumberFormatException ignored) {
            return new RateSpec(0, 0L);
        }
    }

    /**
     * 为指定书源申请一次请求配额，按需休眠等待（不超过 {@code maxWaitMs}）。
     *
     * @return 实际等待的毫秒数（用于单测验证）
     */
    public static long acquire(String sourceKey, String concurrentRate, long maxWaitMs) {
        if (sourceKey == null || sourceKey.isBlank()) return 0L;
        RateSpec spec = parse(concurrentRate);
        if (spec.isUnlimited()) return 0L;
        long cap = Math.max(0L, maxWaitMs);
        Bucket bucket = BUCKETS.computeIfAbsent(sourceKey, k -> new Bucket());
        long waitMs = bucket.reserveWaitMs(spec, System.currentTimeMillis());
        if (waitMs <= 0L) return 0L;
        long actualWait = cap > 0L ? Math.min(waitMs, cap) : waitMs;
        if (actualWait > 0L) {
            try {
                Thread.sleep(actualWait);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return 0L;
            }
        }
        return actualWait;
    }

    /** 清理全部书源限速状态（供单测隔离使用）。 */
    public static void clearForTest() {
        BUCKETS.clear();
    }

    private static final class Bucket {
        private long windowStartMs;
        private int usedInWindow;

        synchronized long reserveWaitMs(RateSpec spec, long nowMs) {
            if (windowStartMs == 0L || nowMs - windowStartMs >= spec.windowMs()) {
                windowStartMs = nowMs;
                usedInWindow = 1;
                return 0L;
            }
            if (usedInWindow < spec.permits()) {
                usedInWindow++;
                return 0L;
            }
            long nextWindowStart = windowStartMs + spec.windowMs();
            long wait = Math.max(0L, nextWindowStart - nowMs);
            windowStartMs = nextWindowStart;
            usedInWindow = 1;
            return wait;
        }
    }
}
