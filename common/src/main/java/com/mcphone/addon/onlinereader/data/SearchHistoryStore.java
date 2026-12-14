package com.mcphone.addon.onlinereader.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcphone.addon.onlinereader.OnlineReaderAddon;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 搜索历史与搜索偏好（如精确搜索开关）持久化存储：{@code config/mcphone-online-reader/search_history.json}。
 */
public final class SearchHistoryStore {

    private static final int MAX_HISTORY = 20;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static List<String> cached;
    private static boolean precisionSearch;
    private static boolean loaded;

    private SearchHistoryStore() {}

    public static synchronized List<String> list() {
        ensureLoaded();
        return List.copyOf(cached);
    }

    public static synchronized boolean isPrecisionSearch() {
        ensureLoaded();
        return precisionSearch;
    }

    public static synchronized void setPrecisionSearch(boolean enabled) {
        ensureLoaded();
        if (precisionSearch == enabled) return;
        precisionSearch = enabled;
        save();
    }

    public static synchronized void record(String keyword) {
        if (keyword == null) return;
        String q = keyword.trim();
        if (q.isEmpty()) return;
        ensureLoaded();
        List<String> next = new ArrayList<>(cached);
        next.removeIf(item -> item.equalsIgnoreCase(q));
        next.add(0, q);
        while (next.size() > MAX_HISTORY) {
            next.remove(next.size() - 1);
        }
        cached = next;
        save();
    }

    public static synchronized void remove(String keyword) {
        if (keyword == null || keyword.isBlank()) return;
        ensureLoaded();
        if (cached.removeIf(item -> item.equalsIgnoreCase(keyword.trim()))) {
            save();
        }
    }

    public static synchronized void clear() {
        ensureLoaded();
        if (cached.isEmpty()) return;
        cached = new ArrayList<>();
        save();
    }

    private static void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        cached = new ArrayList<>();
        Path file = AppPaths.searchHistoryFile();
        if (!Files.isRegularFile(file)) return;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            JsonElement root = JsonParser.parseReader(r);
            if (root != null && root.isJsonObject()) {
                JsonObject obj = root.getAsJsonObject();
                if (obj.has("precisionSearch") && obj.get("precisionSearch").isJsonPrimitive()) {
                    precisionSearch = obj.get("precisionSearch").getAsBoolean();
                }
                if (obj.has("history") && obj.get("history").isJsonArray()) {
                    for (JsonElement el : obj.getAsJsonArray("history")) {
                        if (el.isJsonPrimitive()) {
                            String s = el.getAsString().trim();
                            if (!s.isEmpty() && !cached.contains(s) && cached.size() < MAX_HISTORY) {
                                cached.add(s);
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            OnlineReaderAddon.warn("读取搜索历史失败: {}", e.toString());
        }
    }

    private static void save() {
        JsonObject obj = new JsonObject();
        obj.addProperty("precisionSearch", precisionSearch);
        JsonArray arr = new JsonArray();
        for (String s : cached) arr.add(s);
        obj.add("history", arr);
        try {
            AtomicWrite.replace(AppPaths.searchHistoryFile(), w -> w.write(GSON.toJson(obj)));
        } catch (IOException e) {
            OnlineReaderAddon.warn("写入搜索历史失败: {}", e.toString());
        }
    }
}
