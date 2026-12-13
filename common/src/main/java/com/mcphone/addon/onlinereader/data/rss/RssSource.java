package com.mcphone.addon.onlinereader.data.rss;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcphone.addon.onlinereader.data.rule.LegadoJsRuntime;
import com.mcphone.addon.onlinereader.data.rule.LegadoSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Legado 订阅源（RssSource）JSON 解析模型 —— 兼容原版 Legado / legado-with-MD3 订阅源格式，
 * 同时支持从标准 RSS / Atom 网址快捷包装为订阅源。
 */
public final class RssSource {

    private static final Gson GSON = new Gson();

    public enum Reject { NONE, NOT_JSON, IS_BOOK_SOURCE, NO_NAME, BAD_URL }

    public record SortEntry(String name, String url) {
        public SortEntry {
            name = name == null ? "" : name.trim();
            url = url == null ? "" : url.trim();
        }
    }

    public record Parse(RssSource source, Reject reject) {
        public boolean ok() {
            return source != null && reject == Reject.NONE;
        }
    }

    private final String name;
    private final String url;
    private final String icon;
    private final String group;
    private final String comment;
    private final boolean enabled;
    private final boolean singleUrl;
    private final boolean enableJs;
    private final String sortUrl;
    private final String header;
    private final String jsLib;
    private final String ruleArticles;
    private final String ruleNextPage;
    private final String ruleTitle;
    private final String rulePubDate;
    private final String ruleDescription;
    private final String ruleImage;
    private final String ruleLink;
    private final String ruleContent;
    private final String raw;

    private RssSource(String name, String url, String icon, String group, String comment,
                      boolean enabled, boolean singleUrl, boolean enableJs,
                      String sortUrl, String header, String jsLib,
                      String ruleArticles, String ruleNextPage, String ruleTitle,
                      String rulePubDate, String ruleDescription, String ruleImage,
                      String ruleLink, String ruleContent, String raw) {
        this.name = name;
        this.url = url;
        this.icon = icon;
        this.group = group;
        this.comment = comment;
        this.enabled = enabled;
        this.singleUrl = singleUrl;
        this.enableJs = enableJs;
        this.sortUrl = sortUrl;
        this.header = header;
        this.jsLib = jsLib;
        this.ruleArticles = ruleArticles;
        this.ruleNextPage = ruleNextPage;
        this.ruleTitle = ruleTitle;
        this.rulePubDate = rulePubDate;
        this.ruleDescription = ruleDescription;
        this.ruleImage = ruleImage;
        this.ruleLink = ruleLink;
        this.ruleContent = ruleContent;
        this.raw = raw;
    }

    public String name() { return name; }
    public String url() { return url; }
    public String icon() { return icon; }
    public String group() { return group; }
    public String comment() { return comment; }
    public boolean enabled() { return enabled; }
    public boolean singleUrl() { return singleUrl; }
    public boolean enableJs() { return enableJs; }
    public String sortUrl() { return sortUrl; }
    public String header() { return header; }
    public String jsLib() { return jsLib; }
    public String ruleArticles() { return ruleArticles; }
    public String ruleNextPage() { return ruleNextPage; }
    public String ruleTitle() { return ruleTitle; }
    public String rulePubDate() { return rulePubDate; }
    public String ruleDescription() { return ruleDescription; }
    public String ruleImage() { return ruleImage; }
    public String ruleLink() { return ruleLink; }
    public String ruleContent() { return ruleContent; }
    public String raw() { return raw; }

    public String sourceKey() {
        return LegadoSource.normalizeUrl(url);
    }

    /** 是否含 JS 脚本规则（用于在 UI 上打 JS 徽标）。 */
    public boolean usesJs() {
        return hasJs(sortUrl) || hasJs(ruleArticles) || hasJs(ruleTitle)
                || hasJs(ruleLink) || hasJs(ruleContent) || hasJs(ruleDescription)
                || !jsLib.isBlank();
    }

    /** 是否为无自定义规则的标准 RSS/Atom 订阅源。 */
    public boolean isStandardFeed() {
        return !singleUrl && ruleArticles.isBlank();
    }

    public String host() {
        String u = url.replaceFirst("(?i)^https?://", "");
        int hash = u.indexOf('#');
        if (hash >= 0) u = u.substring(0, hash);
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        int slash = u.indexOf('/');
        return slash > 0 ? u.substring(0, slash) : u;
    }

    /** 解析分类列表（支持静态 "分类::URL" 行/&& 分隔，以及 @js:/<js> 动态生成）。 */
    public List<SortEntry> resolveSorts(LegadoJsRuntime.EvalContext ctx) {
        if (sortUrl.isBlank()) return List.of();
        String expanded = sortUrl.trim();
        if (expanded.startsWith("@js:") || expanded.startsWith("<js>")) {
            String code = expanded.startsWith("@js:")
                    ? expanded.substring(4)
                    : stripJsTags(expanded);
            expanded = LegadoJsRuntime.evalToString(code, "", ctx);
        }
        List<SortEntry> out = new ArrayList<>();
        if (expanded == null || expanded.isBlank()) return out;
        String normalized = expanded.replace("&&", "\n");
        for (String line : normalized.split("\\r?\\n")) {
            String item = line.trim();
            if (item.isEmpty()) continue;
            int sep = item.indexOf("::");
            if (sep > 0) {
                String n = item.substring(0, sep).trim();
                String u = item.substring(sep + 2).trim();
                if (!n.isEmpty() && !u.isEmpty()) {
                    out.add(new SortEntry(n, u));
                }
            } else if (item.startsWith("http://") || item.startsWith("https://")) {
                out.add(new SortEntry(name, item));
            }
        }
        return out;
    }

    /** 快捷包装一个标准 RSS / Atom 链接为订阅源。 */
    public static RssSource fromFeedUrl(String feedUrl, String title, String group) {
        String cleanUrl = feedUrl == null ? "" : feedUrl.trim();
        String cleanTitle = (title == null || title.isBlank()) ? hostOf(cleanUrl) : title.trim();
        String cleanGroup = group == null ? "RSS" : group.trim();
        JsonObject o = new JsonObject();
        o.addProperty("sourceName", cleanTitle);
        o.addProperty("sourceUrl", cleanUrl);
        o.addProperty("sourceGroup", cleanGroup);
        o.addProperty("enabled", true);
        o.addProperty("singleUrl", false);
        o.addProperty("enableJs", true);
        return fromObject(o, GSON.toJson(o)).source();
    }

    /** 解析单条订阅源 JSON。永不抛异常。 */
    public static Parse parse(String json) {
        if (json == null || json.isBlank()) return new Parse(null, Reject.NOT_JSON);
        JsonElement root;
        try {
            root = JsonParser.parseString(json);
        } catch (RuntimeException bad) {
            return new Parse(null, Reject.NOT_JSON);
        }
        if (root == null || !root.isJsonObject()) return new Parse(null, Reject.NOT_JSON);
        return fromObject(root.getAsJsonObject(), json);
    }

    /** 批量解析 JSON（数组或单对象均可），跳过坏条目与书源条目。 */
    public static List<RssSource> parseArray(String json) {
        List<RssSource> out = new ArrayList<>();
        if (json == null || json.isBlank()) return out;
        try {
            JsonElement root = JsonParser.parseString(json);
            if (root.isJsonArray()) {
                for (JsonElement e : root.getAsJsonArray()) {
                    if (!e.isJsonObject()) continue;
                    Parse p = fromObject(e.getAsJsonObject(), e.toString());
                    if (p.ok()) out.add(p.source());
                }
            } else if (root.isJsonObject()) {
                Parse p = fromObject(root.getAsJsonObject(), json);
                if (p.ok()) out.add(p.source());
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    public String toJson() {
        return raw;
    }

    public static String toJsonArray(List<RssSource> sources) {
        JsonArray arr = new JsonArray();
        for (RssSource s : sources) {
            try { arr.add(JsonParser.parseString(s.raw)); } catch (RuntimeException ignored) {}
        }
        return GSON.toJson(arr);
    }

    private static Parse fromObject(JsonObject o, String raw) {
        // 明确排除书源 JSON（书源用 bookSourceUrl / bookSourceName）
        if (o.has("bookSourceUrl") && !o.has("sourceUrl")) {
            return new Parse(null, Reject.IS_BOOK_SOURCE);
        }
        String url = str(o, "sourceUrl");
        String name = str(o, "sourceName");
        if (name.isEmpty() && !url.isEmpty()) name = hostOf(url);
        if (name.isEmpty()) return new Parse(null, Reject.NO_NAME);
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return new Parse(null, Reject.BAD_URL);
        }

        boolean enabled = bool(o, "enabled", true);
        boolean singleUrl = bool(o, "singleUrl", false);
        boolean enableJs = bool(o, "enableJs", true);

        return new Parse(new RssSource(
                name,
                url,
                str(o, "sourceIcon"),
                str(o, "sourceGroup"),
                str(o, "sourceComment"),
                enabled,
                singleUrl,
                enableJs,
                str(o, "sortUrl"),
                str(o, "header"),
                str(o, "jsLib"),
                str(o, "ruleArticles"),
                str(o, "ruleNextPage"),
                str(o, "ruleTitle"),
                str(o, "rulePubDate"),
                str(o, "ruleDescription"),
                str(o, "ruleImage"),
                str(o, "ruleLink"),
                str(o, "ruleContent"),
                raw
        ), Reject.NONE);
    }

    private static boolean hasJs(String s) {
        if (s == null || s.isEmpty()) return false;
        String lower = s.toLowerCase(Locale.ROOT);
        return lower.contains("<js>") || lower.contains("@js:") || lower.contains(":js:") || lower.contains("{{");
    }

    private static String stripJsTags(String s) {
        String t = s.trim();
        if (t.startsWith("<js>")) t = t.substring(4);
        int end = t.lastIndexOf("</js>");
        if (end >= 0) t = t.substring(0, end);
        return t.trim();
    }

    private static String hostOf(String url) {
        String u = url == null ? "" : url.replaceFirst("(?i)^https?://", "");
        int hash = u.indexOf('#');
        if (hash >= 0) u = u.substring(0, hash);
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        int slash = u.indexOf('/');
        return slash > 0 ? u.substring(0, slash) : u;
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) return "";
        try { return e.isJsonPrimitive() ? e.getAsString() : e.toString(); } catch (RuntimeException bad) { return ""; }
    }

    private static boolean bool(JsonObject o, String key, boolean def) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
        try { return e.getAsBoolean(); } catch (RuntimeException bad) { return def; }
    }
}
