package com.mcphone.addon.onlinereader.data.audio;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.data.AppPaths;
import com.mcphone.addon.onlinereader.data.AtomicWrite;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 跨客户端重启的听书进度持久化存储（{@code config/mcphone-online-reader/audio_progress.json}）：
 * <ul>
 *   <li>同时记录每本书听到的<b>章节序号</b>、<b>TTS 朗读段落序号</b>、<b>原生音频毫秒位置 / 总时长 / 比例</b>，
 *       无论番茄原生 AI 听书、Legado 有声源还是任意文字书源 TTS 均统一适用；</li>
 *   <li>播放中按节流间隔低频落盘，暂停 / 停止 / 拖拽 / 切章 / 关闭界面 / 退出游戏时立即原子写盘。</li>
 * </ul>
 */
public final class AudioProgressStore {

    /**
     * 一本书的听书断点。
     *
     * @param chapter     上次听到的章节下标（0-based）
     * @param segment     TTS 分段朗读序号（0-based）
     * @param positionMs  原生音频播放位置（毫秒）
     * @param durationMs  原生音频总时长（毫秒）
     * @param fraction    原生音频进度比例（0..1，倍速变更时仍可按比例精准定位）
     * @param updatedAtMs 最近更新时间戳（毫秒）
     */
    public record Spot(int chapter, int segment, long positionMs, long durationMs, float fraction, long updatedAtMs) {
        public static final Spot NONE = new Spot(-1, 0, 0L, 0L, 0f, 0L);

        public Spot {
            segment = Math.max(0, segment);
            positionMs = Math.max(0L, positionMs);
            durationMs = Math.max(0L, durationMs);
            if (Float.isNaN(fraction) || Float.isInfinite(fraction)) {
                fraction = 0f;
            } else {
                fraction = Math.max(0f, Math.min(1f, fraction));
            }
            updatedAtMs = Math.max(0L, updatedAtMs);
        }

        public boolean isPresent() {
            return chapter >= 0;
        }

        /** 计算在给定音频总时长（已应用当前倍速）下的续播起始毫秒，带少量回退缓冲防止丢字。 */
        public long resolveResumePositionMs(long targetDurationMs, long rewindMs) {
            if (targetDurationMs <= 2_000L) return 0L;
            long pos;
            if (fraction > 0.002f && fraction < 0.985f) {
                pos = Math.round(targetDurationMs * (double) fraction);
            } else if (positionMs > 0L && positionMs < targetDurationMs - 1_500L) {
                pos = positionMs;
            } else {
                return 0L;
            }
            if (pos >= targetDurationMs - 1_500L) return 0L;
            return Math.max(0L, pos - Math.max(0L, rewindMs));
        }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final int MAX_BOOKS = 128;

    private static Path customFile;
    private static LinkedHashMap<String, Spot> cache;

    private AudioProgressStore() {}

    /** 供单元测试隔离持久化文件路径（传 null 恢复默认路径）。 */
    public static synchronized void configureStorage(Path file) {
        customFile = file;
        cache = null;
    }

    private static Path storeFile() {
        return customFile != null ? customFile : AppPaths.audioProgressFile();
    }

    public static synchronized Spot get(String bookKey) {
        if (bookKey == null || bookKey.isBlank()) return Spot.NONE;
        return ensureLoaded().getOrDefault(bookKey.trim(), Spot.NONE);
    }

    public static synchronized void save(String bookKey, int chapter, int segment,
                                         long positionMs, long durationMs, float fraction) {
        if (bookKey == null || bookKey.isBlank() || chapter < 0) return;
        String key = bookKey.trim();
        float normFrac = fraction;
        if ((Float.isNaN(normFrac) || normFrac <= 0f) && durationMs > 0L && positionMs > 0L) {
            normFrac = Math.max(0f, Math.min(1f, (float) ((double) positionMs / (double) durationMs)));
        }
        Spot next = new Spot(chapter, segment, positionMs, durationMs, normFrac, System.currentTimeMillis());
        LinkedHashMap<String, Spot> map = ensureLoaded();
        Spot prev = map.get(key);
        if (prev != null
                && prev.chapter() == next.chapter()
                && prev.segment() == next.segment()
                && Math.abs(prev.positionMs() - next.positionMs()) < 500L
                && Math.abs(prev.fraction() - next.fraction()) < 0.002f) {
            return;
        }
        // 刷新 LRU 顺序（最近听的排最后）
        map.remove(key);
        map.put(key, next);
        while (map.size() > MAX_BOOKS) {
            var it = map.entrySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            } else {
                break;
            }
        }
        writeDiskLocked(map);
    }

    public static synchronized void remove(String bookKey) {
        if (bookKey == null || bookKey.isBlank()) return;
        LinkedHashMap<String, Spot> map = ensureLoaded();
        if (map.remove(bookKey.trim()) != null) {
            writeDiskLocked(map);
        }
    }

    private static LinkedHashMap<String, Spot> ensureLoaded() {
        if (cache != null) return cache;
        LinkedHashMap<String, Spot> map = new LinkedHashMap<>();
        Path file = storeFile();
        if (file != null && Files.isRegularFile(file)) {
            try {
                String raw = Files.readString(file, StandardCharsets.UTF_8);
                JsonElement root = JsonParser.parseString(raw);
                if (root != null && root.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> e : root.getAsJsonObject().entrySet()) {
                        if (e.getKey() == null || e.getKey().isBlank() || !e.getValue().isJsonObject()) continue;
                        JsonObject o = e.getValue().getAsJsonObject();
                        int chap = intOf(o, "chapter", -1);
                        if (chap < 0) continue;
                        int seg = intOf(o, "segment", 0);
                        long pos = longOf(o, "positionMs", 0L);
                        long dur = longOf(o, "durationMs", 0L);
                        float frac = floatOf(o, "fraction", 0f);
                        long ts = longOf(o, "updatedAtMs", 0L);
                        map.put(e.getKey().trim(), new Spot(chap, seg, pos, dur, frac, ts));
                    }
                }
            } catch (Exception err) {
                OnlineReaderAddon.warn("读取听书进度失败: {}", err.toString());
            }
        }
        cache = map;
        return cache;
    }

    private static void writeDiskLocked(Map<String, Spot> map) {
        Path file = storeFile();
        if (file == null) return;
        JsonObject root = new JsonObject();
        for (Map.Entry<String, Spot> e : map.entrySet()) {
            Spot s = e.getValue();
            if (s == null || !s.isPresent()) continue;
            JsonObject o = new JsonObject();
            o.addProperty("chapter", s.chapter());
            if (s.segment() > 0) o.addProperty("segment", s.segment());
            if (s.positionMs() > 0L) o.addProperty("positionMs", s.positionMs());
            if (s.durationMs() > 0L) o.addProperty("durationMs", s.durationMs());
            if (s.fraction() > 0f) o.addProperty("fraction", Math.round(s.fraction() * 10_000f) / 10_000f);
            if (s.updatedAtMs() > 0L) o.addProperty("updatedAtMs", s.updatedAtMs());
            root.add(e.getKey(), o);
        }
        try {
            AtomicWrite.replace(file, w -> w.write(GSON.toJson(root)));
        } catch (IOException err) {
            OnlineReaderAddon.warn("写入听书进度失败: {}", err.toString());
        }
    }

    private static int intOf(JsonObject o, String key, int def) {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive()) return def;
        try { return e.getAsInt(); } catch (RuntimeException bad) { return def; }
    }

    private static long longOf(JsonObject o, String key, long def) {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive()) return def;
        try { return e.getAsLong(); } catch (RuntimeException bad) { return def; }
    }

    private static float floatOf(JsonObject o, String key, float def) {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive()) return def;
        try { return e.getAsFloat(); } catch (RuntimeException bad) { return def; }
    }
}
