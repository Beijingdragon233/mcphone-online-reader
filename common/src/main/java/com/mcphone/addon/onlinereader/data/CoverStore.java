package com.mcphone.addon.onlinereader.data;

import com.mcphone.addon.onlinereader.OnlineReaderAddon;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 纯 Java 异步封面下载器与磁盘缓存（不依赖任何 Minecraft 客户端渲染类）。
 *
 * <ul>
 *   <li>缓存键：归一化 {@code coverUrl} 的 SHA-256 十六进制串 → {@code config/mcphone-online-reader/covers/<sha256>.png}；</li>
 *   <li>并发控制：3 线程守护池 + 按 URL 的 in-flight 去重，避免列表/详情同时重复下载同一张图；</li>
 *   <li>负缓存：下载或解码失败的 URL 记入内存负缓存，避免 UI 每帧重试坏链；</li>
 *   <li>统一规格：下载后的 JPG/PNG/GIF/BMP 居中裁切并高质量缩放到 3:4（默认最大 96×128）32-bit ARGB PNG，
 *       保证客户端 {@code NativeImage.read(...)} 稳定加载，并经 {@link AtomicWrite#replaceBytes} 原子落盘。</li>
 * </ul>
 */
public final class CoverStore {

    public static final int DEFAULT_MAX_WIDTH = 96;
    public static final int DEFAULT_MAX_HEIGHT = 128;

    private static final int WORKER_THREADS = 3;
    private static final int MAX_DECODE_DIMENSION = 4096;
    private static final long MAX_DECODE_PIXELS = 16_000_000L;
    private static final long FAILURE_TTL_MS = 10L * 60L * 1000L;
    private static final int MAX_FAILED_ENTRIES = 1024;

    private static final AtomicInteger THREAD_SEQ = new AtomicInteger(1);
    private static final ExecutorService POOL = Executors.newFixedThreadPool(WORKER_THREADS, r -> {
        Thread t = new Thread(r, "mcphone-reader-cover-" + THREAD_SEQ.getAndIncrement());
        t.setDaemon(true);
        return t;
    });

    private static final ConcurrentHashMap<String, InFlight> IN_FLIGHT = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> FAILED = new ConcurrentHashMap<>();

    private record Listener(Consumer<Path> onReady, Runnable onFail) {}

    private static final class InFlight {
        final List<Listener> listeners = new ArrayList<>();
    }

    private CoverStore() {}

    /** 一条候选封面（归一化 URL + 对应反盗链 Referer）。 */
    public record Candidate(String url, String referer) {}

    /**
     * 按优先级收集去重后的候选封面链（首选封面 → 各 {@link BookOrigin} 备用封面，最多 {@code maxCount} 条）。
     * 用于在首选图床失效/403 防盗链时按顺序逐个顺延兜底，不并发浪费带宽。
     */
    public static List<Candidate> collectCandidates(String primaryUrl, String primaryReferer,
                                                    List<BookOrigin> origins, int maxCount) {
        int cap = Math.max(1, maxCount);
        List<Candidate> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        String pNorm = normalizeUrl(primaryUrl);
        if (!pNorm.isEmpty() && seen.add(pNorm)) {
            out.add(new Candidate(pNorm, primaryReferer == null ? "" : primaryReferer));
        }
        if (origins != null) {
            for (BookOrigin o : origins) {
                if (out.size() >= cap) break;
                if (o == null) continue;
                String oNorm = normalizeUrl(o.coverUrl());
                if (!oNorm.isEmpty() && seen.add(oNorm)) {
                    String ref = o.detailUrl() != null && !o.detailUrl().isBlank() ? o.detailUrl() : "";
                    out.add(new Candidate(oNorm, ref));
                }
            }
        }
        return out;
    }

    /** 归一化封面 URL：去除首尾空白并校验 http(s) 协议，非法返回空串。 */
    public static String normalizeUrl(String coverUrl) {
        if (coverUrl == null) return "";
        String trimmed = coverUrl.trim();
        if (trimmed.isEmpty()) return "";
        if (!trimmed.regionMatches(true, 0, "http://", 0, 7)
                && !trimmed.regionMatches(true, 0, "https://", 0, 8)) {
            return "";
        }
        return trimmed;
    }

    /** 计算封面 URL 对应的目标缓存文件路径；URL 非法返回 null。 */
    public static Path cachePath(String coverUrl) {
        String normalized = normalizeUrl(coverUrl);
        if (normalized.isEmpty()) return null;
        return AppPaths.coversDir().resolve(sha256Hex(normalized) + ".png");
    }

    /** 快速非阻塞查询：磁盘上已有非空缓存 PNG 时返回其路径，否则返回 null。 */
    public static Path cachedPng(String coverUrl) {
        Path path = cachePath(coverUrl);
        if (path == null) return null;
        try {
            if (Files.isRegularFile(path) && Files.size(path) > 0) {
                return path;
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    /** 检查该 URL 是否处于失败负缓存中（非法 URL 也视为不可加载）。 */
    public static boolean isFailed(String coverUrl) {
        String normalized = normalizeUrl(coverUrl);
        if (normalized.isEmpty()) return true;
        Long failedAt = FAILED.get(normalized);
        if (failedAt == null) return false;
        if (System.currentTimeMillis() - failedAt > FAILURE_TTL_MS) {
            FAILED.remove(normalized, failedAt);
            return false;
        }
        return true;
    }

    /** 清除指定 URL 的失败负缓存（例如手动刷新书籍时）。 */
    public static void clearFailed(String coverUrl) {
        String normalized = normalizeUrl(coverUrl);
        if (!normalized.isEmpty()) {
            FAILED.remove(normalized);
        }
    }

    /** 异步请求封面（无自定义请求头简化重载）。回调可能在调用线程或后台下载线程触发。 */
    public static void request(String coverUrl, String referer,
                               Consumer<Path> onReady, Runnable onFail) {
        request(coverUrl, referer, null, onReady, onFail);
    }

    /**
     * 异步请求封面：
     * <ul>
     *   <li>若已缓存于磁盘：立即回调 {@code onReady}；</li>
     *   <li>若 URL 非法或处于负缓存：立即回调 {@code onFail}；</li>
     *   <li>若同 URL 正在下载：挂载到同一个 in-flight 任务，不重复发 HTTP；</li>
     *   <li>否则提交到 3 线程守护池下载 → PNG 归一化 → 原子落盘 → 通知所有监听者。</li>
     * </ul>
     * 回调可能在调用线程或后台线程执行；UI 层如需操作 GL/客户端状态请自行切回主线程。
     */
    public static void request(String coverUrl, String referer, Map<String, String> headers,
                               Consumer<Path> onReady, Runnable onFail) {
        String normalized = normalizeUrl(coverUrl);
        if (normalized.isEmpty()) {
            fireFail(onFail);
            return;
        }

        Path existing = cachedPng(normalized);
        if (existing != null) {
            fireReady(onReady, existing);
            return;
        }

        if (isFailed(normalized)) {
            fireFail(onFail);
            return;
        }

        Listener listener = new Listener(onReady, onFail);
        boolean[] started = {false};
        IN_FLIGHT.compute(normalized, (key, cur) -> {
            if (cur == null) {
                InFlight fresh = new InFlight();
                fresh.listeners.add(listener);
                started[0] = true;
                return fresh;
            }
            cur.listeners.add(listener);
            return cur;
        });

        if (!started[0]) return;

        Map<String, String> safeHeaders = headers == null || headers.isEmpty() ? null : Map.copyOf(headers);
        try {
            POOL.execute(() -> fetchAndStore(normalized, referer, safeHeaders));
        } catch (Throwable rejected) {
            finishFailure(normalized, "提交封面任务失败: " + rejected);
        }
    }

    private static void fetchAndStore(String normalizedUrl, String referer, Map<String, String> headers) {
        try {
            Path existing = cachedPng(normalizedUrl);
            if (existing != null) {
                finishSuccess(normalizedUrl, existing);
                return;
            }

            byte[] raw = OnlineHttpClient.getBytes(
                    normalizedUrl, referer, headers, OnlineHttpClient.MAX_IMAGE_BYTES);
            byte[] png = normalizeToPng(raw, DEFAULT_MAX_WIDTH, DEFAULT_MAX_HEIGHT);
            if (png == null || png.length == 0) {
                finishFailure(normalizedUrl, "无法解码或归一化封面图片");
                return;
            }

            Path target = cachePath(normalizedUrl);
            if (target == null) {
                finishFailure(normalizedUrl, "封面缓存路径无效");
                return;
            }
            AtomicWrite.replaceBytes(target, png);
            FAILED.remove(normalizedUrl);
            finishSuccess(normalizedUrl, target);
        } catch (Throwable error) {
            finishFailure(normalizedUrl, error.toString());
        }
    }

    private static void finishSuccess(String normalizedUrl, Path target) {
        InFlight flight = IN_FLIGHT.remove(normalizedUrl);
        if (flight == null) return;
        for (Listener l : flight.listeners) {
            fireReady(l.onReady(), target);
        }
    }

    private static void finishFailure(String normalizedUrl, String reason) {
        if (FAILED.size() >= MAX_FAILED_ENTRIES) {
            long now = System.currentTimeMillis();
            FAILED.entrySet().removeIf(e -> now - e.getValue() > FAILURE_TTL_MS);
            if (FAILED.size() >= MAX_FAILED_ENTRIES) {
                FAILED.clear();
            }
        }
        FAILED.put(normalizedUrl, System.currentTimeMillis());
        OnlineReaderAddon.warn("封面下载/转码失败 {}: {}", normalizedUrl, reason);

        InFlight flight = IN_FLIGHT.remove(normalizedUrl);
        if (flight == null) return;
        for (Listener l : flight.listeners) {
            fireFail(l.onFail());
        }
    }

    private static void fireReady(Consumer<Path> onReady, Path path) {
        if (onReady == null) return;
        try {
            onReady.accept(path);
        } catch (Throwable ignored) {
        }
    }

    private static void fireFail(Runnable onFail) {
        if (onFail == null) return;
        try {
            onFail.run();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 将任意受 ImageIO 支持的原始图片字节（JPG/PNG/GIF/BMP）解码，居中裁切为
     * {@code maxW : maxH}（通常为 3:4 竖版封面）并高质量缩放到不超过 {@code maxW × maxH}，
     * 最终编码为标准 32-bit ARGB PNG 字节数组。
     *
     * <p>遇到损坏字节、HTML 错误页、解压炸弹或不受支持的格式（如无插件时的 WebP）时
     * 静默返回 {@code null}，不抛异常。
     */
    public static byte[] normalizeToPng(byte[] rawBytes, int maxW, int maxH) {
        if (rawBytes == null || rawBytes.length == 0 || maxW <= 0 || maxH <= 0) {
            return null;
        }
        BufferedImage src = decodeSafely(rawBytes);
        if (src == null) return null;

        int sw = src.getWidth();
        int sh = src.getHeight();
        if (sw <= 0 || sh <= 0) return null;

        try {
            double targetRatio = (double) maxW / (double) maxH;
            double srcRatio = (double) sw / (double) sh;

            int cropX;
            int cropY;
            int cropW;
            int cropH;
            if (srcRatio > targetRatio) {
                cropH = sh;
                cropW = Math.max(1, Math.min(sw, (int) Math.round(sh * targetRatio)));
                cropX = Math.max(0, (sw - cropW) / 2);
                cropY = 0;
            } else {
                cropW = sw;
                cropH = Math.max(1, Math.min(sh, (int) Math.round(sw / targetRatio)));
                cropX = 0;
                cropY = Math.max(0, (sh - cropH) / 2);
            }

            BufferedImage cropped = (cropX == 0 && cropY == 0 && cropW == sw && cropH == sh)
                    ? src
                    : src.getSubimage(cropX, cropY, cropW, cropH);

            int outW;
            int outH;
            if (cropW >= maxW || cropH >= maxH) {
                outW = maxW;
                outH = maxH;
            } else {
                outW = Math.max(1, cropW);
                outH = Math.max(1, cropH);
            }

            BufferedImage scaled = scaleProgressiveArgb(cropped, outW, outH);
            ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.max(1024, outW * outH / 2));
            if (!ImageIO.write(scaled, "png", baos)) {
                return null;
            }
            byte[] encoded = baos.toByteArray();
            return encoded.length > 0 ? encoded : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 先经 ImageReader 校验尺寸避免解压炸弹，再解码为 BufferedImage。 */
    private static BufferedImage decodeSafely(byte[] rawBytes) {
        try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(rawBytes))) {
            if (iis == null) return null;
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) return null;
            ImageReader reader = readers.next();
            try {
                reader.setInput(iis, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                if (w <= 0 || h <= 0 || w > MAX_DECODE_DIMENSION || h > MAX_DECODE_DIMENSION
                        || (long) w * (long) h > MAX_DECODE_PIXELS) {
                    return null;
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 两段渐进缩放并统一输出 TYPE_INT_ARGB，保证缩略图锐利且 NativeImage 稳定读取。 */
    private static BufferedImage scaleProgressiveArgb(BufferedImage src, int targetW, int targetH) {
        BufferedImage cur = src;
        int cw = src.getWidth();
        int ch = src.getHeight();
        while (cw / 2 >= targetW && ch / 2 >= targetH) {
            cw = Math.max(targetW, cw / 2);
            ch = Math.max(targetH, ch / 2);
            cur = drawArgb(cur, cw, ch);
        }
        if (cur.getWidth() != targetW || cur.getHeight() != targetH
                || cur.getType() != BufferedImage.TYPE_INT_ARGB) {
            cur = drawArgb(cur, targetW, targetH);
        }
        return cur;
    }

    private static BufferedImage drawArgb(BufferedImage src, int w, int h) {
        BufferedImage dst = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = dst.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(src, 0, 0, w, h, null);
        } finally {
            g.dispose();
        }
        return dst;
    }

    private static String sha256Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception never) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
