package com.mcphone.addon.onlinereader.data;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.data.rule.LegadoSource;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 在线书源库 —— {@code config/mcphone-online-reader/sources.json}。
 *
 * <h2>存的是原始 JSON，不是解析后的字段</h2>
 *
 * 每条记录保留导入时的完整 legado JSON（{@link LegadoSource#raw()}），解析结果只是缓存。
 * 理由与 {@code ShelfStore} 相反那边一致：书架记 id 是因为书名每次都能现拿；书源的"每次"
 * 是网络——离线时玩家还得看见自己收过哪些源，所以整份存着。代价是文件大一点，几百本书源
 * 也就几 MB，与本地小说的体量比可以忽略。
 *
 * <h2>顺序就是列表顺序</h2>
 *
 * 用 List 不用 Map：玩家可以拖着排（将来），而搜索按这个顺序并发问。去重按
 * {@link LegadoSource#sourceKey()}——同一个站点重复导入时新的顶掉旧的，但保持旧的位置，
 * "我把它排在第一个，更新完它不该跳到最后"。
 *
 * <h2>只在客户端线程读写</h2>
 *
 * 与阅读模块其余存储一致：界面绘制与点击在同一条线程，不加锁也不用 volatile。
 */
public final class OnlineSourceLibrary {

    private OnlineSourceLibrary() {}

    private static final Path FILE = AppPaths.sourcesFile();

    /** 全部书源，含 disabled 的那些（列表页要显示开关状态）。null 表示还没读过盘 */
    private static List<Entry> cached;

    /** 改了几次，界面拿它当缓存凭据，与 ShelfStore.revision 同一套路 */
    private static int revision;

    /** 一条书源记录：解析结果 + 启用态 */
    public static final class Entry {
        public final LegadoSource source;
        public boolean enabled;

        Entry(LegadoSource source, boolean enabled) {
            this.source = source;
            this.enabled = enabled;
        }
    }

    /** 当前全部书源（含未启用的）。便宜，界面每帧问都行 */
    public static synchronized List<Entry> all() {
        List<Entry> list = cached;
        if (list != null) return list;
        refresh();
        return cached;
    }

    /** 启用的那些——搜索只问这些 */
    public static synchronized List<LegadoSource> enabledSources() {
        List<Entry> list = all();
        List<LegadoSource> out = new ArrayList<>(list.size());
        for (Entry e : list) if (e.enabled && e.source.enabled()) out.add(e.source);
        return List.copyOf(out);
    }

    /** 列出所有已启用小说书源（type 0/3）的分组及各组数量（按数量降序、名称升序）。 */
    public static synchronized List<GroupCount> enabledGroups() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (LegadoSource src : enabledSources()) {
            if (src.type() != 0 && src.type() != 3) continue;
            for (String g : src.groups()) {
                counts.merge(g, 1, Integer::sum);
            }
        }
        List<GroupCount> out = new ArrayList<>(counts.size());
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            out.add(new GroupCount(e.getKey(), e.getValue()));
        }
        out.sort((a, b) -> {
            int cmp = Integer.compare(b.count(), a.count());
            return cmp != 0 ? cmp : a.name().compareToIgnoreCase(b.name());
        });
        return List.copyOf(out);
    }

    public record GroupCount(String name, int count) {}

    /** 按分组筛选已启用的书源；group 为空时返回全部启用源。 */
    public static synchronized List<LegadoSource> enabledSourcesInGroup(String group) {
        if (group == null || group.isBlank()) return enabledSources();
        List<LegadoSource> out = new ArrayList<>();
        for (LegadoSource src : enabledSources()) {
            if (src.inGroup(group)) out.add(src);
        }
        return List.copyOf(out);
    }

    public static synchronized int revision() {
        return revision;
    }

    /** 重新读盘。文件不存在＝空库，不算错 */
    public static synchronized void refresh() {
        List<Entry> out = new ArrayList<>();
        if (Files.isRegularFile(FILE)) {
            try (Reader r = Files.newBufferedReader(FILE, StandardCharsets.UTF_8)) {
                var arr = JsonParser.parseReader(r).getAsJsonArray();
                for (var el : arr) {
                    if (!el.isJsonObject()) continue;
                    JsonObject o = el.getAsJsonObject();
                    String raw = o.has("json") ? o.get("json").getAsString() : o.toString();
                    boolean enabled = !o.has("enabled") || o.get("enabled").getAsBoolean();
                    LegadoSource.Parse p = LegadoSource.parse(raw);
                    if (p.ok()) out.add(new Entry(p.source(), enabled));
                }
            } catch (Exception e) {
                OnlineReaderAddon.warn("读取在线书源库失败，这次按空库处理: {}", e.toString());
            }
        }
        cached = List.copyOf(out);
        revision++;
    }

    /**
     * 批量导入。
     *
     * @return 成功条数。坏条目跳过并计数交给调用方提示；全坏时返回 0，UI 说"没有可用的书源"
     */
    public static synchronized int importJson(String json) {
        List<LegadoSource> parsed = LegadoSource.parseArray(json);
        if (parsed.isEmpty()) {
            LegadoSource.Parse single = LegadoSource.parse(json);
            if (single.ok()) parsed = List.of(single.source());
        }
        if (parsed.isEmpty()) return 0;

        List<Entry> merged = new ArrayList<>(all());
        Map<String, Integer> index = new LinkedHashMap<>();
        for (int i = 0; i < merged.size(); i++) index.put(merged.get(i).source.sourceKey(), i);

        // 单批少量新源（<= 10 条，如网络导入单个书源）置顶，方便玩家立即看到；大批量仍保持原顺序
        boolean prependNew = parsed.size() <= 10;
        List<Entry> freshToPrepend = prependNew ? new ArrayList<>() : null;

        for (LegadoSource s : parsed) {
            Integer at = index.get(s.sourceKey());
            if (at != null) {
                merged.set(at, new Entry(s, true));      // 顶掉旧的、留在原位
            } else if (prependNew) {
                freshToPrepend.add(new Entry(s, true));
            } else {
                index.put(s.sourceKey(), merged.size());
                merged.add(new Entry(s, true));
            }
        }
        if (freshToPrepend != null && !freshToPrepend.isEmpty()) {
            merged.addAll(0, freshToPrepend);
        }

        cached = List.copyOf(merged);
        revision++;
        save();
        return parsed.size();
    }

    /** 删除一本书源（按 sourceKey） */
    public static synchronized boolean remove(String sourceKey) {
        List<Entry> cur = new ArrayList<>(all());
        boolean changed = cur.removeIf(e -> e.source.sourceKey().equals(sourceKey));
        if (!changed) return false;
        cached = List.copyOf(cur);
        revision++;
        save();
        return true;
    }

    /** 批量删除书源（按 sourceKey 集合，一次原子写盘）。返回实际删除条数。 */
    public static synchronized int removeBatch(java.util.Collection<String> sourceKeys) {
        if (sourceKeys == null || sourceKeys.isEmpty()) return 0;
        java.util.Set<String> targets = new java.util.HashSet<>(sourceKeys);
        List<Entry> cur = new ArrayList<>(all());
        int before = cur.size();
        cur.removeIf(e -> targets.contains(e.source.sourceKey()));
        int removed = before - cur.size();
        if (removed <= 0) return 0;
        cached = List.copyOf(cur);
        revision++;
        save();
        return removed;
    }

    /** 启用/停用 */
    public static synchronized boolean setEnabled(String sourceKey, boolean enabled) {
        for (Entry e : all()) {
            if (e.source.sourceKey().equals(sourceKey)) {
                e.enabled = enabled;
                revision++;
                save();
                return true;
            }
        }
        return false;
    }

    /** 批量启用/停用（按 sourceKey 集合，一次原子写盘）。返回实际发生状态变更的条数。 */
    public static synchronized int setEnabledBatch(java.util.Collection<String> sourceKeys, boolean enabled) {
        if (sourceKeys == null || sourceKeys.isEmpty()) return 0;
        java.util.Set<String> targets = new java.util.HashSet<>(sourceKeys);
        int changed = 0;
        for (Entry e : all()) {
            if (targets.contains(e.source.sourceKey()) && e.enabled != enabled) {
                e.enabled = enabled;
                changed++;
            }
        }
        if (changed > 0) {
            revision++;
            save();
        }
        return changed;
    }

    /** 按 key 找源，找不到返回 null */
    public static synchronized LegadoSource byKey(String sourceKey) {
        for (Entry e : all()) if (e.source.sourceKey().equals(sourceKey)) return e.source;
        return null;
    }

    private static void save() {
        List<Entry> list = cached;
        try {
            AtomicWrite.replace(FILE, w -> {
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
            OnlineReaderAddon.warn("写入在线书源库失败: {}", e.toString());
        }
    }

    /** 人话拒绝原因，给导入失败的提示用 */
    public static String rejectMessage(LegadoSource.Reject r) {
        return switch (r) {
            case NOT_JSON -> "内容不是合法的 JSON";
            case NO_NAME -> "缺少书名或书源地址";
            case BAD_URL -> "书源地址必须以 http(s):// 开头";
            case NO_SEARCH_RULE -> "没有任何搜索规则，这本书源搜不出东西";
            case NONE -> "";
        };
    }

    /** 归一化比较用的小写键 */
    public static String normalizeKey(String url) {
        return LegadoSource.normalizeUrl(url).toLowerCase(Locale.ROOT);
    }
}
