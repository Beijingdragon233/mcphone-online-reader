package com.mcphone.addon.onlinereader.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcphone.addon.onlinereader.api.ModBookSource;
import com.mcphone.addon.onlinereader.api.ModBookSourceRegistry;
import com.mcphone.addon.onlinereader.data.rule.LegadoJsRuntime;
import com.mcphone.addon.onlinereader.data.rule.LegadoSource;

import java.util.ArrayList;
import java.util.List;

/**
 * 书城 / 发现引擎（通用 Legado {@code exploreUrl} + {@code ruleExplore}）：
 * <ul>
 *   <li>支持文本格式（{@code 分类名::URL}，按换行或 {@code &&} 分隔）、JSON 数组格式
 *       （{@code [{"title":"...","url":"..."}]}）以及 {@code @js:} / {@code <js>} 动态生成分类；</li>
 *   <li>字段缺失时遵循 Legado 规范自动回退至同书源 {@code ruleSearch} 对应字段；</li>
 *   <li>支持分页拉取（{@code {{page}}}）并复用搜索管线的请求头、登录态 Cookie、限流与解析能力。</li>
 * </ul>
 */
public final class OnlineExplore {

    private static final int EXPLORE_TIMEOUT_MS = 10_000;
    private static final int MAX_CATEGORIES = 240;

    private OnlineExplore() {}

    /** 一条发现分类条目；{@code header == true} 表示仅作分组标题（无抓取地址）。 */
    public record Category(String title, String url, boolean header) {
        public Category {
            title = title == null ? "" : title.trim();
            url = url == null ? "" : url.trim();
            header = header || url.isEmpty();
        }
    }

    /** 返回当前已启用且包含发现页规则的小说书源列表。 */
    public static List<LegadoSource> exploreSources() {
        List<LegadoSource> out = new ArrayList<>();
        for (LegadoSource src : OnlineSourceLibrary.enabledSources()) {
            if (src != null && src.hasExplore()) {
                out.add(src);
            }
        }
        return out;
    }

    /** 解析指定书源的发现分类列表（支持模组书源与 Legado 文本/JSON/JS 规则）。 */
    public static List<Category> parseCategories(LegadoSource src) {
        if (src == null) return List.of();
        if (src.isModSource()) {
            ModBookSource mod = ModBookSourceRegistry.getByKey(src.sourceKey());
            if (mod == null || !mod.supportsExplore()) return List.of();
            try {
                List<ModBookSource.ExploreCategory> modCats = mod.exploreCategories();
                if (modCats == null || modCats.isEmpty()) return List.of();
                List<Category> out = new ArrayList<>(modCats.size());
                for (ModBookSource.ExploreCategory c : modCats) {
                    if (c == null || c.title().isBlank()) continue;
                    out.add(new Category(c.title(), c.id(), c.header()));
                    if (out.size() >= MAX_CATEGORIES) break;
                }
                return out;
            } catch (Exception ignored) {
                return List.of();
            }
        }
        if (src.exploreUrl().isBlank()) return List.of();
        String raw = src.exploreUrl().trim();

        if (raw.contains("@js:") || raw.contains("<js>")) {
            if (!LegadoJsRuntime.isAvailable()) return List.of();
            LegadoJsRuntime.EvalContext ctx = OnlineSearch.buildJsContext(src, src.url(), "", 1);
            String evaluated = OnlineSearch.evalUrlJs(raw, "", 1, ctx);
            if (evaluated == null || evaluated.isBlank()) return List.of();
            raw = evaluated.trim();
        }

        if (raw.startsWith("[")) {
            List<Category> jsonCats = parseJsonCategories(raw);
            if (!jsonCats.isEmpty()) return jsonCats;
        }
        return parseTextCategories(raw);
    }

    private static List<Category> parseJsonCategories(String json) {
        List<Category> out = new ArrayList<>();
        try {
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonArray()) return out;
            JsonArray arr = root.getAsJsonArray();
            for (JsonElement el : arr) {
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                String title = jsonStr(o, "title");
                if (title.isEmpty()) title = jsonStr(o, "name");
                String url = jsonStr(o, "url");
                if (title.isEmpty() && url.isEmpty()) continue;
                if (title.isEmpty()) title = url;
                out.add(new Category(title, url, url.isEmpty()));
                if (out.size() >= MAX_CATEGORIES) break;
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    private static List<Category> parseTextCategories(String text) {
        List<Category> out = new ArrayList<>();
        if (text == null || text.isBlank()) return out;
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        for (String line : normalized.split("\n")) {
            String trimmedLine = line.trim();
            if (trimmedLine.isEmpty()) continue;
            // Legado 允许用 && 在同一行拼多个 "分类::URL"，使用前瞻避免误拆 URL 参数里的 &
            String[] parts = trimmedLine.split("&&(?=[^\\n]*::)");
            for (String rawPart : parts) {
                String part = rawPart.trim();
                if (part.isEmpty()) continue;
                int sep = part.indexOf("::");
                if (sep < 0) {
                    out.add(new Category(part, "", true));
                } else {
                    String title = part.substring(0, sep).trim();
                    String url = part.substring(sep + 2).trim();
                    if (title.isEmpty() && url.isEmpty()) continue;
                    if (title.isEmpty()) title = url;
                    out.add(new Category(title, url, url.isEmpty()));
                }
                if (out.size() >= MAX_CATEGORIES) return out;
            }
        }
        return out;
    }

    /** 取第一个可抓取（非纯分组标题）的分类，无则返回 null。 */
    public static Category firstFetchable(List<Category> categories) {
        if (categories == null) return null;
        for (Category c : categories) {
            if (c != null && !c.header() && !c.url().isBlank()) return c;
        }
        return null;
    }

    /** 合并 {@code ruleExplore} 与 {@code ruleSearch}（发现规则留空字段自动回退搜索规则）。 */
    public static LegadoSource.RuleSet effectiveRuleSet(LegadoSource src) {
        LegadoSource.RuleSet e = src.explore();
        LegadoSource.RuleSet s = src.search();
        return new LegadoSource.RuleSet(
                pick(e.bookList(), s.bookList()),
                pick(e.name(), s.name()),
                pick(e.author(), s.author()),
                pick(e.kind(), s.kind()),
                pick(e.wordCount(), s.wordCount()),
                pick(e.lastChapter(), s.lastChapter()),
                pick(e.intro(), s.intro()),
                pick(e.coverUrl(), s.coverUrl()),
                "", "", "", "", "", "", ""
        );
    }

    public static String effectiveBookUrl(LegadoSource src) {
        return pick(src.exploreBookUrl(), src.searchBookUrl());
    }

    /** 按指定分类与页码（0 基）拉取发现书单（后台线程专用；同时支持模组书源与 Legado 书源）。 */
    public static List<OnlineSearch.Hit> fetchPage(LegadoSource src, Category cat, int pageIndex) throws Exception {
        if (src == null || cat == null || cat.header() || cat.url().isBlank()) {
            return List.of();
        }
        if (src.isModSource()) {
            ModBookSource mod = ModBookSourceRegistry.getByKey(src.sourceKey());
            if (mod == null || !mod.supportsExplore()) return List.of();
            ModBookSource.ExploreCategory modCat = new ModBookSource.ExploreCategory(cat.url(), cat.title(), cat.header());
            return OnlineSearch.fromModEntries(src, mod.explore(modCat, Math.max(0, pageIndex)));
        }
        return OnlineSearch.fetchBookList(
                src,
                cat.url(),
                effectiveRuleSet(src),
                effectiveBookUrl(src),
                "",
                pageIndex,
                EXPLORE_TIMEOUT_MS
        );
    }

    /** 纯离线解析发现响应，供单元测试验证。 */
    public static List<OnlineSearch.Hit> parseResponse(LegadoSource src, String body, String baseUrl, int pageNum) {
        if (src == null) return List.of();
        return OnlineSearch.parseBookListResponse(
                src,
                effectiveRuleSet(src),
                effectiveBookUrl(src),
                body,
                baseUrl,
                "",
                pageNum
        );
    }

    private static String pick(String primary, String fallback) {
        if (primary != null && !primary.isBlank()) return primary;
        return fallback == null ? "" : fallback;
    }

    private static String jsonStr(JsonObject o, String key) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return "";
        try {
            return e.getAsString().trim();
        } catch (RuntimeException ignored) {
            return "";
        }
    }
}
