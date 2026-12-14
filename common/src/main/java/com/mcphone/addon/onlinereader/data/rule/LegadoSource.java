package com.mcphone.addon.onlinereader.data.rule;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;

/**
 * legado 书源 JSON —— 字段解析 + 最小合法性校验。
 *
 * <h2>认哪些字段</h2>
 *
 * 顶层：{@code bookSourceName}、{@code bookSourceUrl}（兼作稳定 id）、{@code bookSourceType}、
 * {@code enabled}、{@code searchUrl}，以及四组规则 {@code ruleSearch}/{@code ruleBookInfo}/
 * {@code ruleToc}/{@code ruleContent}（各取其常用子字段）。未知字段忽略——legado 的字段表
 * 很长，现成书源里多出来的东西不该成为拒绝导入的理由。
 *
 * <h2>不认的字段去哪了</h2>
 *
 * 登录、发现页、自定义请求头、响应解码这些保留在原始 JSON 文本里（{@link #raw()}），
 * 本版 UI 不暴露；将来补能力时从 raw 读，不用重导书源。
 *
 * <h2>校验标准是"能不能搜"，不是"合不合 schema"</h2>
 *
 * 只要求：有名字、URL 合法、且至少有一条搜索相关的规则。其余缺什么，运行到那一步再报
 * "这一本没抓到"。导入 500 本书源时逐条严格 schema 校验，只会把玩家挡在门外。
 */
public final class LegadoSource {

    private static final Gson GSON = new Gson();

    /** 导入时的非法原因。UI 按这个给用户人话 */
    public enum Reject { NONE, NOT_JSON, NO_NAME, BAD_URL, NO_SEARCH_RULE }

    private final String name;
    private final String url;
    private final int type;              // 0 文本 1 音频 2 图片/漫画 3 文件/API
    private final boolean enabled;
    private final String group;
    private final String header;
    private final String jsLib;
    private final String searchUrl;
    private final String searchBookUrl;
    private final String bookInfoInit;
    private final String concurrentRate;
    private final String loginUrl;
    private final String loginUi;
    private final String loginCheckJs;
    private final boolean enabledExplore;
    private final String exploreUrl;
    private final String exploreBookUrl;
    private final String tocIsVolume;
    private final boolean modSource;
    private final String customSourceKey;
    private final String description;
    private final boolean modLoginSupport;
    private final RuleSet search;
    private final RuleSet explore;
    private final RuleSet bookInfo;
    private final RuleSet toc;
    private final RuleSet content;
    private final String raw;

    private LegadoSource(String name, String url, int type, boolean enabled,
                         String group, String header, String jsLib,
                         String searchUrl, String searchBookUrl, String bookInfoInit,
                         String concurrentRate, String loginUrl, String loginUi, String loginCheckJs,
                         boolean enabledExplore, String exploreUrl, String exploreBookUrl,
                         String tocIsVolume,
                         RuleSet search, RuleSet explore, RuleSet bookInfo, RuleSet toc, RuleSet content, String raw) {
        this(name, url, type, enabled, group, header, jsLib, searchUrl, searchBookUrl, bookInfoInit,
                concurrentRate, loginUrl, loginUi, loginCheckJs, enabledExplore, exploreUrl, exploreBookUrl,
                tocIsVolume, false, "", "", false, search, explore, bookInfo, toc, content, raw);
    }

    private LegadoSource(String name, String url, int type, boolean enabled,
                         String group, String header, String jsLib,
                         String searchUrl, String searchBookUrl, String bookInfoInit,
                         String concurrentRate, String loginUrl, String loginUi, String loginCheckJs,
                         boolean enabledExplore, String exploreUrl, String exploreBookUrl,
                         String tocIsVolume,
                         boolean modSource, String customSourceKey, String description, boolean modLoginSupport,
                         RuleSet search, RuleSet explore, RuleSet bookInfo, RuleSet toc, RuleSet content, String raw) {
        this.name = name; this.url = url; this.type = type; this.enabled = enabled;
        this.group = group == null ? "" : group.trim();
        this.header = header == null ? "" : header;
        this.jsLib = jsLib == null ? "" : jsLib;
        this.searchUrl = searchUrl;
        this.searchBookUrl = searchBookUrl == null ? "" : searchBookUrl.trim();
        this.bookInfoInit = bookInfoInit == null ? "" : bookInfoInit.trim();
        this.concurrentRate = concurrentRate == null ? "" : concurrentRate.trim();
        this.loginUrl = loginUrl == null ? "" : loginUrl.trim();
        this.loginUi = loginUi == null ? "" : loginUi.trim();
        this.loginCheckJs = loginCheckJs == null ? "" : loginCheckJs.trim();
        this.enabledExplore = enabledExplore;
        this.exploreUrl = exploreUrl == null ? "" : exploreUrl.trim();
        this.exploreBookUrl = exploreBookUrl == null ? "" : exploreBookUrl.trim();
        this.tocIsVolume = tocIsVolume == null ? "" : tocIsVolume.trim();
        this.modSource = modSource;
        this.customSourceKey = customSourceKey == null ? "" : customSourceKey.trim();
        this.description = description == null ? "" : description.trim();
        this.modLoginSupport = modLoginSupport;
        this.search = search; this.explore = explore; this.bookInfo = bookInfo;
        this.toc = toc; this.content = content; this.raw = raw;
    }

    public String name() { return name; }
    public String url() { return url; }
    public int type() { return type; }
    public boolean enabled() { return enabled; }
    public String group() { return group; }
    public String header() { return header; }
    public String jsLib() { return jsLib; }
    public String searchUrl() { return searchUrl; }
    public String searchBookUrl() { return searchBookUrl; }
    public String bookInfoInit() { return bookInfoInit; }
    public String concurrentRate() { return concurrentRate; }
    public String loginUrl() { return loginUrl; }
    public String loginUi() { return loginUi; }
    public String loginCheckJs() { return loginCheckJs; }
    public boolean enabledExplore() { return enabledExplore; }
    public String exploreUrl() { return exploreUrl; }
    public String exploreBookUrl() { return exploreBookUrl; }
    public String tocIsVolume() { return tocIsVolume; }
    public boolean isModSource() { return modSource; }
    public boolean isAudioSource() { return type == 1; }
    public String description() { return description; }
    public boolean hasExplore() { return modSource ? enabledExplore : (enabledExplore && !exploreUrl.isEmpty() && (type == 0 || type == 1 || type == 3)); }
    public boolean hasLoginSupport() { return modLoginSupport || !loginUi.isEmpty() || !loginUrl.isEmpty(); }
    public boolean hasLoginUrlHttp() { return loginUrl.startsWith("http://") || loginUrl.startsWith("https://"); }
    public RuleSet search() { return search; }
    public RuleSet explore() { return explore; }
    public RuleSet bookInfo() { return bookInfo; }
    public RuleSet toc() { return toc; }
    public RuleSet content() { return content; }
    public String raw() { return raw; }

    /** 拆分 Legado {@code bookSourceGroup}（支持逗号、分号、顿号分隔）为去重分组名列表。 */
    public List<String> groups() {
        if (group.isEmpty()) return List.of();
        String[] parts = group.split("[,;，；、\\s]+");
        List<String> out = new ArrayList<>();
        for (String p : parts) {
            String t = p.trim();
            if (!t.isEmpty() && !out.contains(t)) out.add(t);
        }
        return out;
    }

    public boolean inGroup(String targetGroup) {
        if (targetGroup == null || targetGroup.isBlank()) return true;
        String want = targetGroup.trim();
        for (String g : groups()) {
            if (g.equalsIgnoreCase(want)) return true;
        }
        return false;
    }

    /** 稳定标识：普通源用 bookSourceUrl 归一化键，模组源用 {@code mod://<id>}。 */
    public String sourceKey() {
        return !customSourceKey.isEmpty() ? customSourceKey : normalizeUrl(url);
    }

    /** 一条规则集：取用到的子字段都在这 */
    public record RuleSet(String bookList, String name, String author, String kind, String wordCount,
                          String lastChapter, String intro, String coverUrl, String tocUrl,
                          String chapterList, String chapterName, String chapterUrl,
                          String content, String nextContentUrl, String replaceRegex) {

        /** ruleSearch 里没有 detailUrl 这个字段——legado 用 checkKeyWord/bookUrl 组合表达"点进去去哪"。
         *  本版约定：条目里第一个可跳转链接即详情链接（{@code OnlineSearch#firstLinkIn} 兜底）。 */
    }

    /** 解析结果：要么拿到对象，要么拿到拒绝原因，不存在半残品 */
    public record Parse(LegadoSource source, Reject reject) {
        public boolean ok() { return source != null && reject == Reject.NONE; }
    }

    /**
     * 解析一段 JSON（单本书源对象或数组均可）。永不抛异常。
     */
    public static Parse parse(String json) {
        JsonElement root;
        try {
            root = JsonParser.parseString(json);
        } catch (RuntimeException bad) {
            return new Parse(null, Reject.NOT_JSON);
        }
        if (root == null || !root.isJsonObject()) return new Parse(null, Reject.NOT_JSON);
        return fromObject(root.getAsJsonObject(), json);
    }

    /** 数组 → 逐个解析，坏的跳过。批量导入用这条 */
    public static List<LegadoSource> parseArray(String json) {
        List<LegadoSource> out = new ArrayList<>();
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
            // 坏 JSON 就当空列表：调用方拿 size()==0 去提示"没有可用的书源"
        }
        return out;
    }

    private static Parse fromObject(JsonObject o, String raw) {
        String name = str(o, "bookSourceName");
        String url = str(o, "bookSourceUrl");
        if (name.isEmpty() && !url.isEmpty()) name = hostOf(url);
        if (name.isEmpty()) return new Parse(null, Reject.NO_NAME);
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return new Parse(null, Reject.BAD_URL);
        }

        JsonObject rs = obj(o, "ruleSearch");
        RuleSet search = new RuleSet(
                str(rs, "bookList"), str(rs, "name"), str(rs, "author"), str(rs, "kind"),
                str(rs, "wordCount"), str(rs, "lastChapter"), str(rs, "intro"), str(rs, "coverUrl"),
                "", "", "", "", "", "", "");
        JsonObject re = obj(o, "ruleExplore");
        RuleSet explore = new RuleSet(
                str(re, "bookList"), str(re, "name"), str(re, "author"), str(re, "kind"),
                str(re, "wordCount"), str(re, "lastChapter"), str(re, "intro"), str(re, "coverUrl"),
                "", "", "", "", "", "", "");
        JsonObject bi = obj(o, "ruleBookInfo");
        RuleSet bookInfo = new RuleSet("", str(bi, "name"), str(bi, "author"), str(bi, "kind"),
                str(bi, "wordCount"), str(bi, "lastChapter"), str(bi, "intro"), str(bi, "coverUrl"),
                str(bi, "tocUrl"), "", "", "", "", "", "");
        JsonObject tc = obj(o, "ruleToc");
        RuleSet toc = new RuleSet("", "", "", "", "", "", "", "", "",
                str(tc, "chapterList"), str(tc, "chapterName"), str(tc, "chapterUrl"), "", "", "");
        JsonObject ct = obj(o, "ruleContent");
        RuleSet content = new RuleSet("", "", "", "", "", "", "", "", "", "", "", "",
                str(ct, "content"), str(ct, "nextContentUrl"), str(ct, "replaceRegex"));

        String searchUrl = str(o, "searchUrl");
        String searchBookUrl = str(rs, "bookUrl");
        String exploreUrl = strOrJson(o, "exploreUrl");
        String exploreBookUrl = str(re, "bookUrl");
        String bookInfoInit = str(bi, "init");
        String tocIsVolume = str(tc, "isVolume");
        boolean hasSearch = !searchUrl.isEmpty() || !search.bookList().isEmpty()
                || !search.name().isEmpty() || !exploreUrl.isEmpty();
        if (!hasSearch) return new Parse(null, Reject.NO_SEARCH_RULE);

        int type = num(o, "bookSourceType", 0);
        boolean enabled = o.has("enabled") && o.get("enabled").isJsonPrimitive() ? o.get("enabled").getAsBoolean() : true;
        boolean enabledExplore = !o.has("enabledExplore") || !o.get("enabledExplore").isJsonPrimitive()
                || o.get("enabledExplore").getAsBoolean();
        String group = str(o, "bookSourceGroup");
        String header = str(o, "header");
        String jsLib = str(o, "jsLib");
        String concurrentRate = str(o, "concurrentRate");
        String loginUrl = str(o, "loginUrl");
        String loginUi = strOrJson(o, "loginUi");
        String loginCheckJs = str(o, "loginCheckJs");

        return new Parse(new LegadoSource(name, url, type, enabled,
                group, header, jsLib, searchUrl, searchBookUrl, bookInfoInit,
                concurrentRate, loginUrl, loginUi, loginCheckJs,
                enabledExplore, exploreUrl, exploreBookUrl, tocIsVolume,
                search, explore, bookInfo, toc, content, raw), Reject.NONE);
    }

    /** 拼进书架第二行的"出自哪个书源"展示串 */
    public String ownerLine() {
        if (modSource) return name + " · Mod";
        return name + " · " + hostOf(url);
    }

    /** URL 归一化：去协议差异（大小写都算）、尾斜杠、小写。用于 sourceKey 与去重 */
    public static String normalizeUrl(String url) {
        String u = url == null ? "" : url.trim();
        u = u.replaceFirst("(?i)^https?://", "");
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u.toLowerCase(java.util.Locale.ROOT);
    }

    private static String hostOf(String url) {
        String u = url.replaceFirst("^https?://", "");
        int slash = u.indexOf('/');
        return slash > 0 ? u.substring(0, slash) : u;
    }

    private static JsonObject obj(JsonObject parent, String key) {
        JsonElement e = parent.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) return "";
        try { return e.getAsString(); } catch (RuntimeException not) { return ""; }
    }

    private static String strOrJson(JsonObject o, String key) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) return "";
        try {
            return e.isJsonPrimitive() ? e.getAsString() : e.toString();
        } catch (RuntimeException not) {
            return "";
        }
    }

    private static int num(JsonObject o, String key, int fallback) {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive()) return fallback;
        try { return e.getAsInt(); } catch (NumberFormatException bad) { return fallback; }
    }

    /** 导出回 legado 兼容格式（备份/分享用） */
    public String toJson() {
        return raw;
    }

    /**
     * 占位源 —— 书源被删了、它的缓存书还在书架上时用。
     *
     * 名字写着"（原书源已删除）"，规则全空：目录照常显示，正文抓不到（调用方会走
     * "这一本没抓到"的提示路径）。存在意义是别让删一个源把读了一半的书从架上抹掉。
     */
    public static LegadoSource placeholder(String cacheKey) {
        RuleSet empty = new RuleSet("", "", "", "", "", "", "", "", "", "", "", "", "", "", "");
        return new LegadoSource("（原书源已删除）", "https://removed.invalid/" + cacheKey,
                0, false, "", "", "", "", "", "", "", "", "", "", false, "", "", "", empty, empty, empty, empty, empty, "{}");
    }

    /** 为第三方模组注册的 {@code ModBookSource} 构建内部只读适配器。 */
    public static LegadoSource forModSource(String sourceKey, String name, String url,
                                            String group, String description,
                                            boolean supportsExplore, boolean supportsLogin,
                                            String loginUrl, String loginUi) {
        return forModSource(sourceKey, name, url, group, description,
                supportsExplore, supportsLogin, loginUrl, loginUi, false);
    }

    /** 为第三方模组注册的 {@code ModBookSource} 构建内部只读适配器（支持声明有声书源）。 */
    public static LegadoSource forModSource(String sourceKey, String name, String url,
                                            String group, String description,
                                            boolean supportsExplore, boolean supportsLogin,
                                            String loginUrl, String loginUi, boolean audioSource) {
        RuleSet empty = new RuleSet("", "", "", "", "", "", "", "", "", "", "", "", "", "", "");
        return new LegadoSource(name, url, audioSource ? 1 : 0, true,
                group, "", "", "", "", "", "",
                loginUrl, loginUi, "",
                supportsExplore, "", "", "",
                true, sourceKey, description, supportsLogin,
                empty, empty, empty, empty, empty, "{}");
    }

    /** 一组源合并成一个数组 JSON，供"导出全部书源" */
    public static String toJsonArray(List<LegadoSource> sources) {
        JsonArray arr = new JsonArray();
        for (LegadoSource s : sources) {
            try { arr.add(JsonParser.parseString(s.raw)); } catch (RuntimeException ignored) {}
        }
        return GSON.toJson(arr);
    }
}
