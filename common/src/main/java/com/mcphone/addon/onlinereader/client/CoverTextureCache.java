package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.compat.ReaderPlatform;
import com.mcphone.addon.onlinereader.data.BookOrigin;
import com.mcphone.addon.onlinereader.data.CoverStore;
import com.mcphone.addon.onlinereader.data.OnlineHttpClient;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 线程安全的封面 GPU 纹理缓存（包装 {@link CoverStore} 磁盘缓存）：
 * <ul>
 *   <li>磁盘读取与 PNG 解码全部在后台线程执行，零主线程卡顿</li>
 *   <li>纹理注册（线性过滤）与 LRU 淘汰释放严格在渲染线程执行，零 GL 线程违例、零显存泄漏</li>
 *   <li>上限 64 张（≤96×128 RGBA ≈ 3MB），加载中或失败时静默回退至莫奈拟物封面</li>
 * </ul>
 */
final class CoverTextureCache {

    static final int MAX_TEXTURES = 64;
    private static final int MAX_FALLBACK_CANDIDATES = 8;

    /** {@code id} 的实际类型由 {@link ReaderPlatform#id(String, String)} 决定，common 不关心。 */
    record Entry(Object id, int width, int height) {}

    private static final Object LOCK = new Object();
    private static final LinkedHashMap<String, Entry> CACHE = new LinkedHashMap<>(32, 0.75f, true);
    private static final Set<String> PENDING = new HashSet<>();
    private static final Set<String> FAILED_DECODE = new HashSet<>();

    private CoverTextureCache() {}

    /**
     * 多源顺序兜底获取封面：优先复用已命中的任意来源纹理；若首选封面下载/解码失败，
     * 按顺序逐个尝试其余书源的备用封面（同一本书同时仅拉取 1 张，不并发浪费带宽）。
     */
    static Entry getOrRequest(String primaryUrl, String primaryReferer, java.util.List<BookOrigin> origins) {
        if (origins == null || origins.isEmpty()) {
            return getOrRequest(primaryUrl, primaryReferer);
        }
        java.util.List<CoverStore.Candidate> candidates =
                CoverStore.collectCandidates(primaryUrl, primaryReferer, origins, MAX_FALLBACK_CANDIDATES);
        if (candidates.isEmpty()) return null;

        CoverStore.Candidate nextToTry = null;
        synchronized (LOCK) {
            for (CoverStore.Candidate cand : candidates) {
                Entry hit = CACHE.get(cand.url());
                if (hit != null) return hit;
            }
            for (CoverStore.Candidate cand : candidates) {
                String norm = cand.url();
                if (FAILED_DECODE.contains(norm) || CoverStore.isFailed(norm)) continue;
                nextToTry = cand;
                break;
            }
        }
        if (nextToTry == null) return null;
        return getOrRequest(nextToTry.url(), nextToTry.referer());
    }

    /**
     * 非阻塞获取封面纹理；未加载时异步拉取 / 解码并上传，本帧返回 {@code null} 以便平滑显示莫奈封面。
     */
    static Entry getOrRequest(String coverUrl, String referer) {
        String norm = CoverStore.normalizeUrl(coverUrl);
        if (norm.isEmpty()) return null;

        synchronized (LOCK) {
            Entry hit = CACHE.get(norm);
            if (hit != null) return hit;
            if (FAILED_DECODE.contains(norm) || CoverStore.isFailed(norm)) return null;
            if (!PENDING.add(norm)) return null;
        }

        Path cached = CoverStore.cachedPng(norm);
        if (cached != null) {
            runBackground(norm, () -> decodeAndUpload(norm, cached));
        } else {
            try {
                CoverStore.request(norm, referer,
                        pngPath -> runBackground(norm, () -> decodeAndUpload(norm, pngPath)),
                        () -> clearPending(norm, false));
            } catch (Throwable err) {
                clearPending(norm, false);
            }
        }
        return null;
    }

    private static void runBackground(String norm, Runnable task) {
        try {
            // 使用阅读器自带的守护 I/O 线程池，避免依赖版本间包路径不同的 Minecraft Util。
            OnlineHttpClient.ioExecutor().execute(task);
        } catch (Throwable err) {
            clearPending(norm, false);
        }
    }

    private static void decodeAndUpload(String norm, Path pngPath) {
        if (pngPath == null || !Files.isRegularFile(pngPath)) {
            clearPending(norm, true);
            return;
        }
        NativeImage image;
        try (InputStream in = Files.newInputStream(pngPath)) {
            image = NativeImage.read(in);
        } catch (Throwable err) {
            OnlineReaderAddon.warn("解码本地封面 PNG 失败 {}: {}", pngPath.getFileName(), err.toString());
            clearPending(norm, true);
            return;
        }

        int w = image.getWidth();
        int h = image.getHeight();
        if (w <= 0 || h <= 0) {
            safeClose(image);
            clearPending(norm, true);
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            safeClose(image);
            clearPending(norm, false);
            return;
        }

        try {
            mc.execute(() -> uploadOnRenderThread(mc, norm, image, w, h));
        } catch (Throwable err) {
            safeClose(image);
            clearPending(norm, false);
        }
    }

    private static void uploadOnRenderThread(Minecraft mc, String norm, NativeImage image, int w, int h) {
        if (image == null || mc.getTextureManager() == null) {
            safeClose(image);
            clearPending(norm, false);
            return;
        }

        ReaderPlatform platform = ReaderPlatform.get();
        Object id = platform.id(OnlineReaderAddon.MODID, "cover/" + hexKey(norm));
        try {
            platform.registerLinearTexture(mc, id, image);
        } catch (Throwable err) {
            OnlineReaderAddon.warn("上传封面纹理失败 {}: {}", id, err.toString());
            safeClose(image);
            clearPending(norm, true);
            return;
        }

        Object evicted = null;
        synchronized (LOCK) {
            PENDING.remove(norm);
            FAILED_DECODE.remove(norm);
            Entry prev = CACHE.put(norm, new Entry(id, w, h));
            if (prev != null && !prev.id().equals(id)) {
                evicted = prev.id();
            } else if (CACHE.size() > MAX_TEXTURES) {
                Iterator<Map.Entry<String, Entry>> it = CACHE.entrySet().iterator();
                if (it.hasNext()) {
                    Map.Entry<String, Entry> oldest = it.next();
                    it.remove();
                    if (!oldest.getValue().id().equals(id)) {
                        evicted = oldest.getValue().id();
                    }
                }
            }
        }
        if (evicted != null) {
            try {
                platform.releaseTexture(mc, evicted);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void clearPending(String norm, boolean markDecodeFailed) {
        synchronized (LOCK) {
            PENDING.remove(norm);
            if (markDecodeFailed) {
                FAILED_DECODE.add(norm);
            }
        }
    }

    private static void safeClose(NativeImage image) {
        try {
            if (image != null) image.close();
        } catch (Throwable ignored) {
        }
    }

    private static String hexKey(String norm) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(norm.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                int b = digest[i] & 0xFF;
                sb.append(Character.forDigit(b >>> 4, 16));
                sb.append(Character.forDigit(b & 0x0F, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(norm.hashCode());
        }
    }
}
