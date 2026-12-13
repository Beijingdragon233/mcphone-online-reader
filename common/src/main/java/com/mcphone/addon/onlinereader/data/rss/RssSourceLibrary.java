package com.mcphone.addon.onlinereader.data.rss;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.data.AppPaths;
import com.mcphone.addon.onlinereader.data.AtomicWrite;
import com.mcphone.addon.onlinereader.data.rule.LegadoJsRuntime;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 订阅源库 —— 持久化在 {@code config/mcphone-online-reader/rss_sources.json}，
 * 源变量持久化在 {@code config/mcphone-online-reader/rss_vars.json}。
 */
public final class RssSourceLibrary {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private RssSourceLibrary() {}

    public static final class Entry {
        public final RssSource source;
        public boolean enabled;

        Entry(RssSource source, boolean enabled) {
            this.source = source;
            this.enabled = enabled;
        }
    }

    private static final Path FILE = AppPaths.rssSourcesFile();
    private static final Path VARS_FILE = AppPaths.rssVarsFile();

    private static List<Entry> cached;
    private static int revision;
    private static Map<String, String> sourceVars;

    public static final LegadoJsRuntime.VariableStore VARIABLE_STORE = new LegadoJsRuntime.VariableStore() {
        @Override
        public String get(String sourceKey) {
            return getVariable(sourceKey);
        }

        @Override
        public void set(String sourceKey, String value) {
            setVariable(sourceKey, value);
        }
    };

    public static synchronized List<Entry> all() {
        if (cached != null) return cached;
        refresh();
        return cached;
    }

    public static synchronized List<RssSource> enabledSources() {
        List<Entry> list = all();
        List<RssSource> out = new ArrayList<>(list.size());
        for (Entry e : list) {
            if (e.enabled && e.source.enabled()) out.add(e.source);
        }
        return List.copyOf(out);
    }

    public static synchronized int revision() {
        return revision;
    }

    public static synchronized void refresh() {
        cached = loadFromFile(FILE);
        revision++;
    }

    /** 扫描 {@code config/mcphone-online-reader/rss/} 与 {@code sources/} 目录中所有订阅源 JSON。 */
    public static int ingestLocalFiles() {
        int total = 0;
        total += ingestDirectory(AppPaths.rssImports());
        total += ingestDirectory(AppPaths.sourceImports());
        return total;
    }

    private static int ingestDirectory(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return 0;
        int imported = 0;
        try (var stream = Files.list(dir)) {
            for (Path p : stream.filter(Files::isRegularFile).toList()) {
                String name = p.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                if (!name.endsWith(".json") && !name.endsWith(".txt")) continue;
                try {
                    String content = Files.readString(p, StandardCharsets.UTF_8);
                    imported += importJson(content);
                } catch (Exception e) {
                    OnlineReaderAddon.warn("读取本地订阅源文件失败 {}: {}", p, e.toString());
                }
            }
        } catch (IOException e) {
            OnlineReaderAddon.warn("扫描本地订阅源目录失败 {}: {}", dir, e.toString());
        }
        return imported;
    }

    public static synchronized int importJson(String json) {
        List<RssSource> parsed = RssSource.parseArray(json);
        if (parsed.isEmpty()) return 0;
        return upsertAll(parsed);
    }

    public static synchronized int importSource(RssSource source) {
        if (source == null) return 0;
        return upsertAll(List.of(source));
    }

    private static int upsertAll(List<RssSource> incoming) {
        List<Entry> merged = new ArrayList<>(all());
        Map<String, Integer> index = new LinkedHashMap<>();
        for (int i = 0; i < merged.size(); i++) {
            index.put(merged.get(i).source.sourceKey(), i);
        }
        for (RssSource s : incoming) {
            Integer at = index.get(s.sourceKey());
            if (at != null) {
                merged.set(at, new Entry(s, true));
            } else {
                index.put(s.sourceKey(), merged.size());
                merged.add(new Entry(s, true));
            }
        }
        cached = List.copyOf(merged);
        revision++;
        save(FILE, cached);
        return incoming.size();
    }

    public static synchronized boolean remove(String sourceKey) {
        List<Entry> cur = new ArrayList<>(all());
        boolean changed = cur.removeIf(e -> e.source.sourceKey().equals(sourceKey));
        if (!changed) return false;
        cached = List.copyOf(cur);
        revision++;
        save(FILE, cached);
        return true;
    }

    public static synchronized boolean setEnabled(String sourceKey, boolean enabled) {
        for (Entry e : all()) {
            if (e.source.sourceKey().equals(sourceKey)) {
                e.enabled = enabled;
                revision++;
                save(FILE, cached);
                return true;
            }
        }
        return false;
    }

    public static synchronized RssSource byKey(String sourceKey) {
        for (Entry e : all()) {
            if (e.source.sourceKey().equals(sourceKey)) return e.source;
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 源变量持久化（支持 Legado source.getVariable() / source.setVariable()）
    // ------------------------------------------------------------------

    public static String getVariable(String sourceKey) {
        if (sourceKey == null || sourceKey.isBlank()) return "";
        return varsMap().getOrDefault(sourceKey, "");
    }

    public static void setVariable(String sourceKey, String value) {
        if (sourceKey == null || sourceKey.isBlank()) return;
        Map<String, String> map = varsMap();
        if (value == null || value.isEmpty()) {
            map.remove(sourceKey);
        } else {
            map.put(sourceKey, value);
        }
        saveVars(VARS_FILE, map);
    }

    private static synchronized Map<String, String> varsMap() {
        if (sourceVars != null) return sourceVars;
        Map<String, String> map = new ConcurrentHashMap<>();
        if (Files.isRegularFile(VARS_FILE)) {
            try (Reader r = Files.newBufferedReader(VARS_FILE, StandardCharsets.UTF_8)) {
                JsonElement el = JsonParser.parseReader(r);
                if (el != null && el.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                        if (e.getValue().isJsonPrimitive()) {
                            map.put(e.getKey(), e.getValue().getAsString());
                        }
                    }
                }
            } catch (Exception e) {
                OnlineReaderAddon.warn("读取订阅源变量失败: {}", e.toString());
            }
        }
        sourceVars = map;
        return sourceVars;
    }

    private static void saveVars(Path file, Map<String, String> map) {
        try {
            JsonObject obj = new JsonObject();
            for (Map.Entry<String, String> e : map.entrySet()) {
                obj.addProperty(e.getKey(), e.getValue());
            }
            AtomicWrite.replace(file, w -> w.write(GSON.toJson(obj)));
        } catch (IOException e) {
            OnlineReaderAddon.warn("保存订阅源变量失败: {}", e.toString());
        }
    }

    private static List<Entry> loadFromFile(Path file) {
        List<Entry> out = new ArrayList<>();
        if (Files.isRegularFile(file)) {
            try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                JsonElement root = JsonParser.parseReader(r);
                if (root != null && root.isJsonArray()) {
                    for (JsonElement el : root.getAsJsonArray()) {
                        if (!el.isJsonObject()) continue;
                        JsonObject o = el.getAsJsonObject();
                        String raw = o.has("json") ? o.get("json").getAsString() : o.toString();
                        boolean enabled = !o.has("enabled") || o.get("enabled").getAsBoolean();
                        RssSource.Parse p = RssSource.parse(raw);
                        if (p.ok()) out.add(new Entry(p.source(), enabled));
                    }
                }
            } catch (Exception e) {
                OnlineReaderAddon.warn("读取订阅源库失败，按空库处理: {}", e.toString());
            }
        }
        return List.copyOf(out);
    }

    private static void save(Path file, List<Entry> list) {
        try {
            AtomicWrite.replace(file, w -> {
                w.write("[\n");
                for (int i = 0; i < list.size(); i++) {
                    Entry e = list.get(i);
                    JsonObject o = new JsonObject();
                    o.addProperty("enabled", e.enabled);
                    o.addProperty("json", e.source.toJson());
                    w.write(o + (i == list.size() - 1 ? "" : ",\n"));
                }
                w.write("\n]");
            });
        } catch (IOException e) {
            OnlineReaderAddon.warn("保存订阅源库失败: {}", e.toString());
        }
    }
}
