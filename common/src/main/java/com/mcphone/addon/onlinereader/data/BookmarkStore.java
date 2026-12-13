package com.mcphone.addon.onlinereader.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcphone.addon.onlinereader.OnlineReaderAddon;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 书籍阅读书签持久化存储（{@code config/mcphone-online-reader/bookmarks.json}）：
 * 按 {@code cacheKey} 分组保存章节索引、页码、章节标题与摘录，支持切换、跳转与删除。
 */
public final class BookmarkStore {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static Path storageFile = AppPaths.bookmarksFile();
    private static Map<String, List<Bookmark>> store;

    private BookmarkStore() {}

    public record Bookmark(String id, int chapterIndex, int pageIndex,
                           String chapterTitle, String excerpt, long createdAt) {
        public Bookmark {
            id = (id == null || id.isBlank()) ? UUID.randomUUID().toString() : id.trim();
            chapterIndex = Math.max(0, chapterIndex);
            pageIndex = Math.max(0, pageIndex);
            chapterTitle = chapterTitle == null ? "" : chapterTitle.trim();
            excerpt = excerpt == null ? "" : excerpt.trim();
            createdAt = createdAt <= 0 ? System.currentTimeMillis() : createdAt;
        }
    }

    /** 供单元测试隔离持久化路径。 */
    public static synchronized void configureStorage(Path file) {
        storageFile = file != null ? file : AppPaths.bookmarksFile();
        store = null;
    }

    public static synchronized List<Bookmark> list(String cacheKey) {
        if (cacheKey == null || cacheKey.isBlank()) return List.of();
        List<Bookmark> list = ensureLoaded().get(cacheKey);
        if (list == null || list.isEmpty()) return List.of();
        List<Bookmark> sorted = new ArrayList<>(list);
        sorted.sort(Comparator.comparingInt(Bookmark::chapterIndex)
                .thenComparingInt(Bookmark::pageIndex)
                .thenComparingLong(Bookmark::createdAt));
        return List.copyOf(sorted);
    }

    public static synchronized boolean hasBookmark(String cacheKey, int chapterIndex, int pageIndex) {
        return find(cacheKey, chapterIndex, pageIndex) != null;
    }

    /** 判断指定章节的闭区间页码范围（例如双页模式的 [page, page+1]）是否存在书签。 */
    public static synchronized boolean hasBookmarkInRange(String cacheKey, int chapterIndex, int pageFrom, int pageTo) {
        if (cacheKey == null || cacheKey.isBlank()) return false;
        List<Bookmark> list = ensureLoaded().get(cacheKey);
        if (list == null) return false;
        for (Bookmark b : list) {
            if (b.chapterIndex() == chapterIndex && b.pageIndex() >= pageFrom && b.pageIndex() <= pageTo) {
                return true;
            }
        }
        return false;
    }

    public static synchronized Bookmark find(String cacheKey, int chapterIndex, int pageIndex) {
        if (cacheKey == null || cacheKey.isBlank()) return null;
        List<Bookmark> list = ensureLoaded().get(cacheKey);
        if (list == null) return null;
        for (Bookmark b : list) {
            if (b.chapterIndex() == chapterIndex && b.pageIndex() == pageIndex) {
                return b;
            }
        }
        return null;
    }

    /**
     * 切换当前位置书签：若已存在则移除并返回 {@code false}；否则添加并返回 {@code true}。
     */
    public static synchronized boolean toggle(String cacheKey, int chapterIndex, int pageIndex,
                                              String chapterTitle, String excerpt) {
        if (cacheKey == null || cacheKey.isBlank()) return false;
        Map<String, List<Bookmark>> map = ensureLoaded();
        List<Bookmark> list = map.computeIfAbsent(cacheKey, k -> new ArrayList<>());
        for (int i = 0; i < list.size(); i++) {
            Bookmark b = list.get(i);
            if (b.chapterIndex() == chapterIndex && b.pageIndex() == pageIndex) {
                list.remove(i);
                if (list.isEmpty()) map.remove(cacheKey);
                save();
                return false;
            }
        }
        String cleanExcerpt = excerpt == null ? "" : excerpt.replaceAll("\\s+", " ").trim();
        if (cleanExcerpt.length() > 64) {
            cleanExcerpt = cleanExcerpt.substring(0, 64) + "…";
        }
        list.add(new Bookmark(UUID.randomUUID().toString(), chapterIndex, pageIndex,
                chapterTitle, cleanExcerpt, System.currentTimeMillis()));
        save();
        return true;
    }

    public static synchronized boolean remove(String cacheKey, String bookmarkId) {
        if (cacheKey == null || cacheKey.isBlank() || bookmarkId == null || bookmarkId.isBlank()) return false;
        Map<String, List<Bookmark>> map = ensureLoaded();
        List<Bookmark> list = map.get(cacheKey);
        if (list == null) return false;
        boolean removed = list.removeIf(b -> bookmarkId.equals(b.id()));
        if (removed) {
            if (list.isEmpty()) map.remove(cacheKey);
            save();
        }
        return removed;
    }

    public static synchronized void clearBook(String cacheKey) {
        if (cacheKey == null || cacheKey.isBlank()) return;
        if (ensureLoaded().remove(cacheKey) != null) {
            save();
        }
    }

    private static Map<String, List<Bookmark>> ensureLoaded() {
        if (store != null) return store;
        Map<String, List<Bookmark>> loaded = new LinkedHashMap<>();
        if (Files.isRegularFile(storageFile)) {
            try {
                String raw = Files.readString(storageFile, StandardCharsets.UTF_8);
                JsonElement root = JsonParser.parseString(raw);
                if (root != null && root.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject().entrySet()) {
                        if (!entry.getValue().isJsonArray()) continue;
                        List<Bookmark> items = new ArrayList<>();
                        for (JsonElement el : entry.getValue().getAsJsonArray()) {
                            if (!el.isJsonObject()) continue;
                            JsonObject o = el.getAsJsonObject();
                            items.add(new Bookmark(
                                    str(o, "id"),
                                    num(o, "chapterIndex", 0),
                                    num(o, "pageIndex", 0),
                                    str(o, "chapterTitle"),
                                    str(o, "excerpt"),
                                    longNum(o, "createdAt", System.currentTimeMillis())
                            ));
                        }
                        if (!items.isEmpty()) {
                            loaded.put(entry.getKey(), items);
                        }
                    }
                }
            } catch (Exception e) {
                OnlineReaderAddon.warn("读取书签失败 {}: {}", storageFile, e.toString());
            }
        }
        store = loaded;
        return store;
    }

    private static void save() {
        Map<String, List<Bookmark>> map = ensureLoaded();
        JsonObject root = new JsonObject();
        for (Map.Entry<String, List<Bookmark>> entry : map.entrySet()) {
            if (entry.getValue() == null || entry.getValue().isEmpty()) continue;
            JsonArray arr = new JsonArray();
            for (Bookmark b : entry.getValue()) {
                JsonObject o = new JsonObject();
                o.addProperty("id", b.id());
                o.addProperty("chapterIndex", b.chapterIndex());
                o.addProperty("pageIndex", b.pageIndex());
                o.addProperty("chapterTitle", b.chapterTitle());
                o.addProperty("excerpt", b.excerpt());
                o.addProperty("createdAt", b.createdAt());
                arr.add(o);
            }
            root.add(entry.getKey(), arr);
        }
        try {
            AtomicWrite.replace(storageFile, w -> w.write(GSON.toJson(root)));
        } catch (IOException e) {
            OnlineReaderAddon.warn("写入书签失败 {}: {}", storageFile, e.toString());
        }
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return "";
        try { return e.getAsString(); } catch (RuntimeException ignored) { return ""; }
    }

    private static int num(JsonObject o, String key, int def) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
        try { return e.getAsInt(); } catch (RuntimeException ignored) { return def; }
    }

    private static long longNum(JsonObject o, String key, long def) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
        try { return e.getAsLong(); } catch (RuntimeException ignored) { return def; }
    }
}
