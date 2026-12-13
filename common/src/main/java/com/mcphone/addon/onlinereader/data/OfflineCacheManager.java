package com.mcphone.addon.onlinereader.data;

import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.data.rule.LegadoSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 书籍离线批量缓存与目录追更管理器：
 * <ul>
 *   <li>支持从当前阅读进度起缓存后续 N 章（如 50 章）或缓存全本，已缓存章节自动跳过；</li>
 *   <li>后台限速串行抓取（尊重书源 {@code concurrentRate} 且自带礼貌间隔），支持随时取消；</li>
 *   <li>提供高速内存缓存的已缓存章节计数（供 UI 60fps 零磁盘 I/O 渲染）与一键检查目录更新。</li>
 * </ul>
 */
public final class OfflineCacheManager {

    private static final long COUNT_CACHE_TTL_MS = 1_500L;
    private static final long POLITE_DELAY_MS = 150L;

    private static final AtomicInteger WORKER_SEQ = new AtomicInteger(1);
    private static final ExecutorService DOWNLOAD_POOL = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "mcphone-reader-cache-" + WORKER_SEQ.getAndIncrement());
        t.setDaemon(true);
        return t;
    });

    private static final Map<String, ActiveTask> ACTIVE_TASKS = new ConcurrentHashMap<>();
    private static final Map<String, CachedCount> COUNT_CACHE = new ConcurrentHashMap<>();

    private OfflineCacheManager() {}

    /** 单本缓存任务进度快照。 */
    public record TaskStatus(boolean running, int done, int total, int failed) {
        public static final TaskStatus IDLE = new TaskStatus(false, 0, 0, 0);

        public float progress() {
            return total <= 0 ? 0f : Math.max(0f, Math.min(1f, done / (float) total));
        }
    }

    /** 检查目录更新结果。 */
    public record UpdateResult(int oldCount, int newCount, int added, OnlineBook.Opened opened) {}

    private record CachedCount(int count, long tsMs) {}

    private static final class ActiveTask {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        volatile int done;
        volatile int total;
        volatile int failed;
        volatile boolean running = true;

        TaskStatus snapshot() {
            return new TaskStatus(running, done, total, failed);
        }
    }

    /** 查询指定书籍的缓存任务状态；无活动任务时返回 {@link TaskStatus#IDLE}。 */
    public static TaskStatus statusOf(String cacheKey) {
        if (cacheKey == null || cacheKey.isBlank()) return TaskStatus.IDLE;
        ActiveTask task = ACTIVE_TASKS.get(cacheKey);
        return task == null ? TaskStatus.IDLE : task.snapshot();
    }

    public static boolean isRunning(String cacheKey) {
        if (cacheKey == null || cacheKey.isBlank()) return false;
        ActiveTask task = ACTIVE_TASKS.get(cacheKey);
        return task != null && task.running;
    }

    /** 取消指定书籍正在进行的批量缓存任务。 */
    public static boolean cancel(String cacheKey) {
        if (cacheKey == null || cacheKey.isBlank()) return false;
        ActiveTask task = ACTIVE_TASKS.get(cacheKey);
        if (task == null) return false;
        task.cancelled.set(true);
        return true;
    }

    /** 使指定书籍的已缓存章节计数缓存失效。 */
    public static void invalidateCount(String cacheKey) {
        if (cacheKey != null && !cacheKey.isBlank()) {
            COUNT_CACHE.remove(cacheKey);
        }
    }

    /**
     * 快速获取书籍已缓存章节数（带 1.5s 内存缓存，适合 UI 渲染帧直接调用）。
     */
    public static int cachedChapterCountFast(BookStore.CachedBook book) {
        if (book == null || book.dir() == null) return 0;
        String key = book.cacheKey();
        long now = System.currentTimeMillis();
        CachedCount cached = COUNT_CACHE.get(key);
        if (cached != null && (now - cached.tsMs) < COUNT_CACHE_TTL_MS) {
            return cached.count;
        }
        String sourceKey = book.source() != null ? book.source().sourceKey() : "";
        int count = countCachedChapters(book.dir(), sourceKey, book.chapters().size());
        COUNT_CACHE.put(key, new CachedCount(count, now));
        return count;
    }

    /**
     * 统计指定书籍在当前书源下已缓存到磁盘的章节数量（扫描目录，不读文件内容）。
     */
    public static int countCachedChapters(Path bookDir, String sourceKey, int totalChapters) {
        if (bookDir == null || totalChapters <= 0 || !Files.isDirectory(bookDir)) return 0;
        Path chaptersRoot = bookDir.resolve("chapters");
        if (!Files.isDirectory(chaptersRoot)) return 0;

        java.util.BitSet seen = new java.util.BitSet(totalChapters);
        if (sourceKey != null && !sourceKey.isBlank()) {
            scanChapterDir(chaptersRoot.resolve(OnlineBook.hash8(sourceKey)), totalChapters, seen);
            Path parent = bookDir.getParent();
            if (parent != null && parent.getFileName() != null
                    && parent.getFileName().toString().equals(OnlineBook.hash8(sourceKey))) {
                scanChapterDir(chaptersRoot, totalChapters, seen);
            }
        } else {
            scanChapterDir(chaptersRoot, totalChapters, seen);
        }
        return seen.cardinality();
    }

    private static void scanChapterDir(Path dir, int totalChapters, java.util.BitSet seen) {
        if (dir == null || !Files.isDirectory(dir)) return;
        try (var stream = Files.list(dir)) {
            stream.forEach(p -> {
                if (!Files.isRegularFile(p)) return;
                Path fn = p.getFileName();
                if (fn == null) return;
                String name = fn.toString();
                if (!name.endsWith(".txt") || name.length() < 5) return;
                try {
                    int idx = Integer.parseInt(name.substring(0, name.length() - 4));
                    if (idx >= 0 && idx < totalChapters) {
                        seen.set(idx);
                    }
                } catch (NumberFormatException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    /**
     * 启动离线批量缓存任务。
     *
     * @param book        目标书架书籍
     * @param fromChapter 起始章节（含）
     * @param maxChapters 最大缓存章数；{@code <= 0} 表示缓存到末章（全本）
     * @param onComplete  任务结束回调（传入最终 {@link TaskStatus}；在后台线程调用）
     * @return 若成功启动返回 {@code true}；若已在缓存或无有效书源则返回 {@code false}
     */
    public static boolean startDownload(BookStore.CachedBook book, int fromChapter, int maxChapters,
                                        Consumer<TaskStatus> onComplete) {
        if (book == null || book.dir() == null || book.chapters().isEmpty()) return false;
        LegadoSource src = book.source();
        if (src == null || src.url().startsWith("https://removed.invalid/")) return false;

        String cacheKey = book.cacheKey();
        ActiveTask fresh = new ActiveTask();
        ActiveTask existing = ACTIVE_TASKS.putIfAbsent(cacheKey, fresh);
        if (existing != null && existing.running) {
            return false;
        }
        if (existing != null) {
            ACTIVE_TASKS.put(cacheKey, fresh);
        }

        List<OnlineBook.Chapter> chapters = book.chapters();
        int totalChaps = chapters.size();
        int start = Math.max(0, Math.min(totalChaps - 1, fromChapter));
        int endExclusive = maxChapters <= 0 ? totalChaps : Math.min(totalChaps, start + maxChapters);
        fresh.total = Math.max(0, endExclusive - start);

        Path dir = book.dir();
        String sourceKey = src.sourceKey();

        DOWNLOAD_POOL.execute(() -> {
            try {
                for (int i = start; i < endExclusive; i++) {
                    if (fresh.cancelled.get()) break;
                    if (OnlineBook.loadChapter(dir, sourceKey, i) != null) {
                        fresh.done++;
                        continue;
                    }
                    try {
                        String text = OnlineBook.fetchChapter(src, chapters.get(i));
                        OnlineBook.saveChapter(dir, sourceKey, i, text);
                        fresh.done++;
                        COUNT_CACHE.remove(cacheKey);
                    } catch (Throwable t) {
                        fresh.failed++;
                        OnlineReaderAddon.warn("离线缓存第 {} 章失败 ({}): {}", i + 1, book.title(), t.toString());
                    }
                    if (!fresh.cancelled.get() && i + 1 < endExclusive) {
                        try {
                            Thread.sleep(POLITE_DELAY_MS);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
            } finally {
                fresh.running = false;
                COUNT_CACHE.remove(cacheKey);
                TaskStatus fin = fresh.snapshot();
                ACTIVE_TASKS.remove(cacheKey, fresh);
                if (onComplete != null) {
                    try {
                        onComplete.accept(fin);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        return true;
    }

    /**
     * 检查书籍目录更新并持久化最新目录（同步阻塞，后台线程专用）。
     */
    public static UpdateResult checkUpdates(BookStore.CachedBook book) throws IOException {
        if (book == null || book.source() == null || book.detailUrl().isBlank()) {
            throw new IOException("书籍缺少有效详情地址或书源");
        }
        int oldCount = book.chapters().size();
        OnlineBook.Opened opened = OnlineBook.openDetail(
                book.source(),
                book.detailUrl(),
                "",
                book.coverUrl(),
                book.author(),
                book.origins(),
                book.dir()
        );
        if (opened.chapterCount() == 0) {
            throw new IOException("目录拉取为空");
        }
        OnlineBook.saveToc(book.dir(), opened.chapters);
        BookStore.saveMeta(book.dir(), opened.detailUrl, opened.title, opened.coverUrl(),
                opened.author(), opened.source.sourceKey(), opened.origins(), opened.intro());
        BookStore.saveSource(book.dir(), opened.source);
        TocStore.remember(opened);
        COUNT_CACHE.remove(book.cacheKey());
        int newCount = opened.chapterCount();
        return new UpdateResult(oldCount, newCount, Math.max(0, newCount - oldCount), opened);
    }
}
