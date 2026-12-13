package com.mcphone.addon.onlinereader.data;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.api.ModBookSource;
import com.mcphone.addon.onlinereader.api.ModBookSourceRegistry;
import com.mcphone.addon.onlinereader.data.rule.LegadoJsRuntime;
import com.mcphone.addon.onlinereader.data.rule.LegadoSource;
import com.mcphone.addon.onlinereader.data.rule.OnlineUrl;
import com.mcphone.addon.onlinereader.data.rule.RuleEngine;
import com.mcphone.addon.onlinereader.data.rule.html.HtmlElement;

import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 在线书源并发搜索引擎（对齐 Legado MD3 搜索管线）：
 * <ul>
 *   <li>支持按全部启用源 / 书源分组（{@code bookSourceGroup}）/ 单一书源限定搜索范围；</li>
 *   <li>支持 GET / POST JSON 选项、GBK/UTF-8 编码、自定义 {@code header}、以及 {@code @js:}/{@code <js>} 拼装 {@code searchUrl}；</li>
 *   <li>支持 HTML（CSS / XPath）、JSON API（JSONPath / 裸字段）与 JS 规则解析 {@code ruleSearch}，
 *       优先使用 {@code ruleSearch.bookUrl}（空时回退首个链接），并提取分类、字数与最新章节；</li>
 *   <li>实时流式回调命中结果与已完成书源进度（{@code completed / total}）。</li>
 * </ul>
 */
public final class OnlineSearch {

    private static final int SEARCH_THREADS = 16;
    /** 搜索单源超时略短于正文抓取，避免少数死源拖慢整轮搜索进度。 */
    private static final int SEARCH_TIMEOUT_MS = 6_000;
    private static final Gson GSON = new Gson();
    private static final AtomicInteger SEARCH_THREAD_SEQ = new AtomicInteger(1);
    private static final ExecutorService SEARCH_POOL = createSearchPool();

    private static ExecutorService createSearchPool() {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                SEARCH_THREADS, SEARCH_THREADS, 30L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                r -> {
                    Thread t = new Thread(r, "mcphone-reader-search-" + SEARCH_THREAD_SEQ.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private OnlineSearch() {}

    /** 搜索范围：全部已启用书源 / 指定书源分组 / 指定单个书源。 */
    public record SearchScope(Kind kind, String value, String displayName) {
        public enum Kind { ALL, GROUP, SINGLE }

        public SearchScope {
            kind = kind == null ? Kind.ALL : kind;
            value = value == null ? "" : value.trim();
            displayName = displayName == null ? "" : displayName.trim();
        }

        public static SearchScope all() {
            return new SearchScope(Kind.ALL, "", "");
        }

        public static SearchScope group(String groupName) {
            if (groupName == null || groupName.isBlank()) return all();
            String g = groupName.trim();
            return new SearchScope(Kind.GROUP, g, g);
        }

        public static SearchScope single(String sourceKey, String sourceName) {
            if (sourceKey == null || sourceKey.isBlank()) return all();
            return new SearchScope(Kind.SINGLE, sourceKey.trim(),
                    sourceName == null || sourceName.isBlank() ? sourceKey.trim() : sourceName.trim());
        }

        public boolean isAll() {
            return kind == Kind.ALL;
        }
    }

    /** 一条命中：来源、书名、作者、简介、详情地址、封面、分类、字数与最新章节。 */
    public record Hit(String sourceKey, String sourceName, String title, String author,
                      String intro, String detailUrl, String coverUrl,
                      String kind, String wordCount, String lastChapter) {
        public Hit(String sourceKey, String sourceName, String title, String author,
                   String intro, String detailUrl) {
            this(sourceKey, sourceName, title, author, intro, detailUrl, "", "", "", "");
        }

        public Hit(String sourceKey, String sourceName, String title, String author,
                   String intro, String detailUrl, String coverUrl) {
            this(sourceKey, sourceName, title, author, intro, detailUrl, coverUrl, "", "", "");
        }

        public Hit {
            sourceKey = sourceKey == null ? "" : sourceKey;
            sourceName = sourceName == null ? "" : sourceName;
            title = title == null ? "" : title.trim();
            author = author == null ? "" : author.trim();
            intro = intro == null ? "" : intro.trim();
            detailUrl = detailUrl == null ? "" : detailUrl.trim();
            coverUrl = coverUrl == null ? "" : coverUrl.trim();
            kind = kind == null ? "" : kind.trim();
            wordCount = wordCount == null ? "" : wordCount.trim();
            lastChapter = lastChapter == null ? "" : lastChapter.trim();
        }
    }

    /** 进度回调：每完成一个书源调一次（由调用方切回主线程）。stopped 为 true 时不再启动新书源。 */
    public interface Sink {
        void onHits(List<Hit> hits);
        boolean stopped();
        default void onProgress(int completedSources, int totalSources) {}
        default void onFailure(SourceDiagnostics.Failure failure) {}
    }

    /** 换源补搜回调：逐源推送匹配同一本书的新 {@link BookOrigin}。 */
    public interface OriginSink {
        void onOrigins(List<BookOrigin> origins);
        boolean stopped();
    }

    /**
     * 面向单本书的“搜索更多书源”：用书名并发检索全部启用源，
     * 仅保留通过 {@link BookIdentity#sameBook} 判定的匹配来源并去重流式回调。
     */
    public static int searchOrigins(String title, String author, OriginSink sink) {
        String query = BookIdentity.cleanDisplayTitle(title);
        if (query.isBlank() || sink == null) return 0;
        java.util.Set<String> seen = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
        return run(query, 0, SearchScope.all(), new Sink() {
            @Override
            public void onHits(List<Hit> hits) {
                if (hits == null || hits.isEmpty() || sink.stopped()) return;
                List<BookOrigin> matched = new ArrayList<>();
                for (Hit hit : hits) {
                    if (!BookIdentity.sameBook(title, author, hit.title(), hit.author())) continue;
                    BookOrigin origin = BookOrigin.fromHit(hit);
                    if (origin.isValid() && seen.add(origin.originId())) {
                        matched.add(origin);
                    }
                }
                if (!matched.isEmpty() && !sink.stopped()) {
                    sink.onOrigins(matched);
                }
            }

            @Override
            public boolean stopped() {
                return sink.stopped();
            }
        });
    }

    /** 并发搜索全部启用的小说书源（type == 0 或 3）。后台线程专用。 */
    public static int run(String keyword, int pageIndex, Sink sink) {
        return run(keyword, pageIndex, SearchScope.all(), sink);
    }

    /** 按指定范围并发搜索小说书源。后台线程专用。 */
    public static int run(String keyword, int pageIndex, SearchScope scope, Sink sink) {
        List<LegadoSource> candidates = resolveCandidates(scope);
        List<LegadoSource> runnable = new ArrayList<>(candidates.size());
        boolean jsReady = LegadoJsRuntime.isAvailable();
        for (LegadoSource src : candidates) {
            if (src.type() != 0 && src.type() != 1 && src.type() != 3) continue; // 允许文本(0)/有声(1)/API(3)，跳过漫画(2)
            String su = src.searchUrl();
            if (!jsReady && (su.contains("@js:") || su.contains("<js>"))) continue;
            runnable.add(src);
        }
        if (runnable.isEmpty()) {
            if (sink != null) sink.onProgress(0, 0);
            return 0;
        }
        int total = runnable.size();
        if (sink != null) sink.onProgress(0, total);

        int workers = Math.min(SEARCH_THREADS, total);
        AtomicInteger nextIndex = new AtomicInteger(0);
        AtomicInteger completed = new AtomicInteger(0);
        AtomicInteger contributed = new AtomicInteger(0);
        AtomicInteger failed = new AtomicInteger(0);
        List<Future<?>> futures = new ArrayList<>(workers);
        for (int w = 0; w < workers; w++) {
            futures.add(SEARCH_POOL.submit(() -> {
                while (!sink.stopped()) {
                    int i = nextIndex.getAndIncrement();
                    if (i >= total) break;
                    LegadoSource src = runnable.get(i);
                    try {
                        List<Hit> hits = searchOne(src, keyword, pageIndex);
                        SourceDiagnostics.recordSuccess(src.sourceKey());
                        if (!hits.isEmpty() && !sink.stopped()) {
                            contributed.incrementAndGet();
                            sink.onHits(hits);
                        }
                    } catch (Throwable t) {
                        failed.incrementAndGet();
                        SourceDiagnostics.Failure failure = SourceDiagnostics.recordFailure(
                                src.sourceKey(), src.name(), SourceDiagnostics.Stage.SEARCH, t);
                        OnlineReaderAddon.warn("书源 {} 搜索失败 ({}): {}",
                                src.name(), failure.summary(), failure.detail());
                        if (!sink.stopped()) {
                            sink.onFailure(failure);
                        }
                    } finally {
                        int done = completed.incrementAndGet();
                        if (!sink.stopped()) {
                            sink.onProgress(done, total);
                        }
                    }
                }
            }));
        }
        for (Future<?> f : futures) {
            try {
                f.get();
            } catch (Throwable ignored) {
            }
        }
        if (completed.get() > 0) {
            SourceDiagnostics.logRunSummary(
                    "搜索 \"" + (keyword == null ? "" : keyword) + "\" (第" + (pageIndex + 1) + "页)",
                    completed.get(), contributed.get(), failed.get());
        }
        return contributed.get();
    }

    private static List<LegadoSource> resolveCandidates(SearchScope scope) {
        if (scope == null || scope.isAll()) {
            return OnlineSourceLibrary.enabledSources();
        }
        return switch (scope.kind()) {
            case GROUP -> OnlineSourceLibrary.enabledSourcesInGroup(scope.value());
            case SINGLE -> {
                LegadoSource one = OnlineSourceLibrary.byKey(scope.value());
                yield one != null ? List.of(one) : List.of();
            }
            default -> OnlineSourceLibrary.enabledSources();
        };
    }

    /** 单源搜索：解析 JS/模板 URL → 合并请求头 → 抓取 → 解析 HTML/JSON/JS 结果（亦支持模组书源直调）。 */
    public static List<Hit> searchOne(LegadoSource src, String keyword, int page) throws Exception {
        if (src != null && src.isModSource()) {
            return searchModSource(src, keyword, page);
        }
        String template = src.searchUrl().isEmpty() ? src.url() + "/search.html?keyword={{key}}" : src.searchUrl().trim();
        return fetchBookList(src, template, src.search(), src.searchBookUrl(), keyword, page, SEARCH_TIMEOUT_MS);
    }

    private static List<Hit> searchModSource(LegadoSource src, String keyword, int page) throws Exception {
        ModBookSource mod = ModBookSourceRegistry.getByKey(src.sourceKey());
        if (mod == null) {
            throw new java.io.IOException("模组书源未注册: " + src.name());
        }
        List<ModBookSource.BookEntry> entries = mod.search(keyword == null ? "" : keyword, Math.max(0, page));
        return fromModEntries(src, entries);
    }

    /** 将模组书源返回的 {@link ModBookSource.BookEntry} 转为阅读器统一 {@link Hit}。 */
    public static List<Hit> fromModEntries(LegadoSource src, List<ModBookSource.BookEntry> entries) {
        if (src == null || entries == null || entries.isEmpty()) return List.of();
        List<Hit> out = new ArrayList<>(entries.size());
        for (ModBookSource.BookEntry e : entries) {
            if (e == null || e.title().isBlank() || e.bookUrl().isBlank()) continue;
            out.add(new Hit(src.sourceKey(), src.name(), e.title(), e.author(), e.intro(),
                    e.bookUrl(), e.coverUrl(), e.kind(), e.wordCount(), e.lastChapter()));
        }
        return out;
    }

    /**
     * 通用书单抓取管线（供搜索 {@code ruleSearch} 与发现书城 {@code ruleExplore} 共同复用）：
     * 支持 @js:/&lt;js&gt;/模板 URL、UrlOption、请求头合并、data: URI、限流与 HTML/JSON/JS 解析。
     */
    public static List<Hit> fetchBookList(LegadoSource src, String rawTemplate,
                                          LegadoSource.RuleSet ruleSet, String bookUrlRule,
                                          String keyword, int page, int timeoutMs) throws Exception {
        if (src == null || rawTemplate == null || rawTemplate.isBlank()) {
            return List.of();
        }
        String template = rawTemplate.trim();
        int pageNum = Math.max(1, page + 1);
        LegadoJsRuntime.EvalContext jsCtx = buildJsContext(src, src.url(), keyword, pageNum);

        // 1. 若地址模板本身含 @js: / <js> / 复杂 {{...}} 表达式，交由 JS 沙箱展开
        if (template.contains("@js:") || template.contains("<js>")) {
            template = evalUrlJs(template, keyword, pageNum, jsCtx);
            if (template == null || template.isBlank()) {
                throw new java.io.IOException("JS 地址规则返回为空");
            }
        } else if (hasComplexTemplate(template)) {
            template = LegadoJsRuntime.evalTemplate(template, keyword == null ? "" : keyword, jsCtx);
            if (template == null || template.isBlank()) {
                throw new java.io.IOException("JS 模板地址返回为空");
            }
        }

        String urlPart = template;
        OnlineHttpClient.HttpOptions options = OnlineHttpClient.HttpOptions.NONE;
        Charset keyCharset = StandardCharsets.UTF_8;

        // 2. 解析 Legado URL 附加 JSON 选项：兼容 ",{"、", {" 以及 ",\n{" 等空白分隔写法
        int optIdx = LegadoJsRuntime.findUrlOptionComma(template);
        if (optIdx > 0) {
            urlPart = template.substring(0, optIdx).trim();
            String optJson = template.substring(optIdx + 1).trim();
            ParsedOption parsed = parseUrlOption(optJson, keyword, pageNum);
            if (parsed != null) {
                options = parsed.options;
                if (parsed.charset != null) keyCharset = parsed.charset;
            }
        }

        // 合并书源顶层 header 与登录态请求头
        options = mergeSourceHeaders(src, options, jsCtx);

        String expanded = expandWithCharset(urlPart, keyword, pageNum, keyCharset).trim();

        // 3. 支持 Legado 合成 data: URI 地址（如 data:;base64,...，真正请求在 bookList JS 中）
        if (expanded.toLowerCase(Locale.ROOT).startsWith("data:")) {
            String decodedBody = decodeDataUri(expanded);
            return parseBookListResponse(src, ruleSet, bookUrlRule, decodedBody, cleanBaseUrl(src.url()), keyword, pageNum);
        }

        String baseForResolve = cleanBaseUrl(src.url());
        String url = expanded.startsWith("http://") || expanded.startsWith("https://")
                ? expanded
                : OnlineUrl.abs(baseForResolve, expanded);
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new java.io.IOException("非法 URL: " + url);
        }

        SourceRateLimiter.acquire(src.sourceKey(), src.concurrentRate(), 1_500L);
        OnlineHttpClient.Response resp = OnlineHttpClient.fetch(url, options, Math.max(2_000, timeoutMs));
        if (resp.status() >= 400) {
            throw new SourceDiagnostics.HttpStatusException(resp.status(), resp.url());
        }
        if (resp.body() == null || resp.body().isBlank()) {
            throw new java.io.IOException("站点返回空响应");
        }
        return parseBookListResponse(src, ruleSet, bookUrlRule, resp.body(), resp.url(), keyword, pageNum);
    }

    private static String cleanBaseUrl(String rawUrl) {
        if (rawUrl == null) return "";
        String s = rawUrl.trim();
        int hash = s.indexOf('#');
        if (hash >= 0) s = s.substring(0, hash).trim();
        return s;
    }

    private static String decodeDataUri(String uri) {
        String s = uri == null ? "" : uri.trim();
        int opt = LegadoJsRuntime.findUrlOptionComma(s);
        if (opt > 0) s = s.substring(0, opt).trim();
        int comma = s.indexOf(',');
        if (comma < 0) return "";
        String meta = s.substring(0, comma).toLowerCase(Locale.ROOT);
        String payload = s.substring(comma + 1).trim();
        if (meta.contains(";base64")) {
            try {
                byte[] decoded = java.util.Base64.getDecoder().decode(payload);
                return new String(decoded, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ignored) {
                return payload;
            }
        }
        return payload;
    }

    /**
     * 纯离线解析单源搜索响应（支持 HTML、JSON API 与 JS 规则），便于无头单测直接验证。
     */
    public static List<Hit> parseSearchResponse(LegadoSource src, String body, String baseUrl,
                                                String keyword, int pageNum) {
        if (src == null) return List.of();
        return parseBookListResponse(src, src.search(), src.searchBookUrl(), body, baseUrl, keyword, pageNum);
    }

    /**
     * 通用书单响应解析（同时支持搜索与发现书城）。
     */
    public static List<Hit> parseBookListResponse(LegadoSource src, LegadoSource.RuleSet r, String bookUrlRule,
                                                  String body, String baseUrl, String keyword, int pageNum) {
        if (src == null || r == null || body == null || body.isBlank()) return List.of();
        String url = (baseUrl == null || baseUrl.isBlank()) ? src.url() : baseUrl;
        String listRule = r.bookList().isEmpty() ? "class.result-list.0@tag.a" : r.bookList();

        boolean needsJs = needsJsEvaluation(src, r, bookUrlRule, listRule);
        LegadoJsRuntime.EvalContext jsCtx = needsJs ? buildJsContext(src, url, keyword, pageNum) : null;
        RuleEngine.Page doc = looksLikeJson(body)
                ? RuleEngine.Page.ofJson(body, url)
                : RuleEngine.Page.ofHtml(body, url);

        List<Object> items = RuleEngine.evalList(doc, listRule, jsCtx);
        if (items.isEmpty()) return List.of();

        List<Hit> out = new ArrayList<>();
        for (Object item : items) {
            Hit hit = extractHit(src, r, bookUrlRule, item, url, jsCtx);
            if (hit != null) {
                out.add(hit);
                if (out.size() >= 40) break;
            }
        }
        return out;
    }

    private static Hit extractHit(LegadoSource src, LegadoSource.RuleSet r, String bookUrlRule, Object item,
                                  String baseUrl, LegadoJsRuntime.EvalContext jsCtx) {
        RuleEngine.Page scope;
        JsonObject itemJson = null;
        HtmlElement itemEl = null;

        if (item instanceof HtmlElement el) {
            itemEl = el;
            scope = new RuleEngine.Page(el, baseUrl, el.outerHtml());
        } else if (item instanceof JsonElement je) {
            String raw = je.toString();
            scope = RuleEngine.Page.ofJson(raw, baseUrl);
            if (je.isJsonObject()) itemJson = je.getAsJsonObject();
        } else if (item instanceof Map<?, ?> map) {
            String raw = GSON.toJson(map);
            scope = RuleEngine.Page.ofJson(raw, baseUrl);
            try {
                JsonElement je = JsonParser.parseString(raw);
                if (je.isJsonObject()) itemJson = je.getAsJsonObject();
            } catch (RuntimeException ignored) {
            }
        } else {
            String s = LegadoJsRuntime.stringify(item);
            if (s.isBlank()) return null;
            scope = RuleEngine.Page.ofHtml(s, baseUrl);
        }

        String title = evalItemField(scope, itemJson, r.name(), jsCtx, "name", "title", "bookName");
        if (title.isBlank() && itemEl != null && r.name().isBlank()) {
            title = itemEl.text().trim();
        }
        if (title.isBlank()) return null;

        String author = evalItemField(scope, itemJson, r.author(), jsCtx, "author", "authorName");
        String intro = evalItemField(scope, itemJson, r.intro(), jsCtx, "intro", "desc", "description");
        String kind = evalItemField(scope, itemJson, r.kind(), jsCtx, "kind", "category", "tags");
        String wordCount = evalItemField(scope, itemJson, r.wordCount(), jsCtx, "wordCount", "words");
        String lastChapter = evalItemField(scope, itemJson, r.lastChapter(), jsCtx, "lastChapter", "latestChapter");

        // 优先使用规则声明的 bookUrl，空或无效时再回退条目内首个链接
        String detail = "";
        if (bookUrlRule != null && !bookUrlRule.isBlank()) {
            detail = evalItemField(scope, itemJson, bookUrlRule, jsCtx);
            if (!detail.isBlank()) {
                detail = normalizeSingleBookUrl(baseUrl, detail);
            }
        }
        if (detail.isBlank() && itemEl != null) {
            detail = firstLinkIn(itemEl, baseUrl);
        }
        if (detail.isBlank() && itemJson != null) {
            String fallbackUrl = firstJsonField(itemJson, "bookUrl", "detailUrl", "url", "link");
            if (!fallbackUrl.isBlank()) detail = OnlineUrl.abs(baseUrl, fallbackUrl);
        }
        if (detail.isBlank()) return null;

        String coverUrl = extractItemCover(scope, itemJson, r.coverUrl(), baseUrl, jsCtx);
        return new Hit(src.sourceKey(), src.name(), title, author, intro, detail, coverUrl,
                kind, wordCount, lastChapter);
    }

    private static String extractItemCover(RuleEngine.Page scope, JsonObject itemJson,
                                           String coverRule, String baseUrl,
                                           LegadoJsRuntime.EvalContext jsCtx) {
        if (coverRule != null && !coverRule.isBlank()) {
            if (itemJson != null && isSimpleJsonKey(coverRule.trim())) {
                String v = firstJsonField(itemJson, coverRule.trim());
                if (!v.isBlank()) return OnlineUrl.abs(baseUrl, v);
            }
            if (jsCtx != null && (coverRule.contains("@js:") || coverRule.contains("<js>") || coverRule.contains("{{"))) {
                String v = RuleEngine.eval(scope, coverRule, jsCtx);
                if (!v.isBlank()) return OnlineUrl.abs(baseUrl, v.trim());
            }
        }
        String htmlCover = OnlineBook.extractCoverUrl(scope, coverRule, baseUrl);
        if (!htmlCover.isBlank()) return htmlCover;
        if (itemJson != null) {
            String fallback = firstJsonField(itemJson, "coverUrl", "cover", "img", "image");
            if (!fallback.isBlank()) return OnlineUrl.abs(baseUrl, fallback);
        }
        return "";
    }

    private static String evalItemField(RuleEngine.Page scope, JsonObject itemJson, String rule,
                                        LegadoJsRuntime.EvalContext jsCtx, String... fallbackJsonKeys) {
        if (rule != null && !rule.isBlank()) {
            String trimmed = rule.trim();
            if (itemJson != null && isSimpleJsonKey(trimmed)) {
                return firstJsonField(itemJson, trimmed);
            }
            String v = RuleEngine.eval(scope, trimmed, jsCtx);
            if (v != null && !v.isBlank()) return v.trim();
        }
        if (itemJson != null && fallbackJsonKeys != null && fallbackJsonKeys.length > 0) {
            return firstJsonField(itemJson, fallbackJsonKeys);
        }
        return "";
    }

    private static String firstJsonField(JsonObject obj, String... keys) {
        for (String k : keys) {
            if (obj.has(k) && !obj.get(k).isJsonNull()) {
                JsonElement el = obj.get(k);
                String s = el.isJsonPrimitive() ? el.getAsString() : el.toString();
                if (s != null && !s.isBlank()) return s.trim();
            }
        }
        return "";
    }

    private static boolean isSimpleJsonKey(String s) {
        if (s.isEmpty() || s.length() > 32) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '_')) return false;
        }
        return true;
    }

    private static boolean looksLikeJson(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || c == '\uFEFF') continue;
            return c == '{' || c == '[';
        }
        return false;
    }

    private static boolean needsJsEvaluation(LegadoSource src, LegadoSource.RuleSet r, String bookUrlRule, String listRule) {
        if (!LegadoJsRuntime.isAvailable()) return false;
        return hasJsMarker(listRule)
                || hasJsMarker(r.name())
                || hasJsMarker(r.author())
                || hasJsMarker(r.intro())
                || hasJsMarker(r.kind())
                || hasJsMarker(r.wordCount())
                || hasJsMarker(r.lastChapter())
                || hasJsMarker(r.coverUrl())
                || hasJsMarker(bookUrlRule)
                || !src.jsLib().isBlank();
    }

    private static boolean hasJsMarker(String rule) {
        return rule != null && (rule.contains("@js:") || rule.contains("<js>") || rule.contains("{{"));
    }

    private static boolean hasComplexTemplate(String template) {
        if (template == null || !template.contains("{{")) return false;
        String stripped = template
                .replace("{{key}}", "")
                .replace("{{page}}", "")
                .replace("{{pageIndex}}", "");
        return stripped.contains("{{");
    }

    public static LegadoJsRuntime.EvalContext buildJsContext(LegadoSource src, String baseUrl,
                                                             String keyword, int pageNum) {
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("key", keyword == null ? "" : keyword);
        vars.put("page", String.valueOf(Math.max(1, pageNum)));
        return new LegadoJsRuntime.EvalContext(
                src.sourceKey(),
                src.url(),
                src.name(),
                baseUrl == null ? cleanBaseUrl(src.url()) : baseUrl,
                src.header(),
                src.jsLib(),
                "",
                "",
                "",
                vars,
                SourceAuthStore.VARIABLE_STORE,
                null
        );
    }

    public static String evalUrlJs(String template, String keyword, int pageNum,
                                   LegadoJsRuntime.EvalContext jsCtx) {
        if (!LegadoJsRuntime.isAvailable()) return "";
        String t = template.trim();
        int atJs = t.indexOf("@js:");
        if (atJs >= 0) {
            String prefix = t.substring(0, atJs).trim();
            String script = t.substring(atJs + 4);
            Object seed = prefix.isEmpty() ? (keyword == null ? "" : keyword) : prefix;
            return LegadoJsRuntime.evalToString(script, seed, jsCtx).trim();
        }
        int start = t.indexOf("<js>");
        int end = t.indexOf("</js>", start + 4);
        if (start >= 0 && end > start) {
            String prefix = t.substring(0, start);
            String script = t.substring(start + 4, end);
            String suffix = t.substring(end + 5);
            String out = LegadoJsRuntime.evalToString(script, keyword == null ? "" : keyword, jsCtx).trim();
            if (!prefix.isBlank() && !out.startsWith("http://") && !out.startsWith("https://")) {
                out = prefix + out;
            }
            if (!suffix.isBlank()) out = out + suffix;
            return out.trim();
        }
        return LegadoJsRuntime.evalTemplate(t, keyword == null ? "" : keyword, jsCtx).trim();
    }

    /**
     * 归一化书源条目提取出的 bookUrl：
     * <ul>
     *   <li>若尾部含 Legado UrlOption（如 {@code url,{"method":"POST","body":...}}），仅对前半 URL 解析绝对地址并原样保留选项；</li>
     *   <li>若多匹配规则拼出了多行/空格分隔 URL，仅取首条有效地址，避免整段串发请求 404。</li>
     * </ul>
     */
    static String normalizeSingleBookUrl(String baseUrl, String raw) {
        if (raw == null || raw.isBlank()) return "";
        String trimmed = raw.trim();
        int optIdx = LegadoJsRuntime.findUrlOptionComma(trimmed);
        if (optIdx > 0) {
            String urlPart = firstNonEmptyToken(trimmed.substring(0, optIdx));
            if (urlPart.isEmpty()) return "";
            String optPart = trimmed.substring(optIdx);
            return OnlineUrl.abs(baseUrl, urlPart) + optPart;
        }
        String first = firstNonEmptyToken(trimmed);
        return first.isEmpty() ? "" : OnlineUrl.abs(baseUrl, first);
    }

    private static String firstNonEmptyToken(String s) {
        if (s == null || s.isBlank()) return "";
        String[] lines = s.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (String line : lines) {
            String t = line.trim();
            if (!t.isEmpty()) return t;
        }
        return "";
    }

    private static OnlineHttpClient.HttpOptions mergeSourceHeaders(LegadoSource src,
                                                                   OnlineHttpClient.HttpOptions opt,
                                                                   LegadoJsRuntime.EvalContext jsCtx) {
        if (src == null) return opt;
        Map<String, String> merged = new LinkedHashMap<>();
        if (!src.header().isBlank()) {
            String rawHeader = src.header().trim();
            if ((rawHeader.startsWith("@js:") || rawHeader.contains("<js>")) && LegadoJsRuntime.isAvailable()) {
                rawHeader = evalUrlJs(rawHeader, "", 1, jsCtx);
            }
            if (rawHeader != null && rawHeader.startsWith("{")) {
                JsonObject obj = LegadoJsRuntime.parseLenientJsonObject(rawHeader);
                if (obj != null) {
                    for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                        if (e.getValue().isJsonPrimitive()) {
                            merged.put(e.getKey(), e.getValue().getAsString());
                        }
                    }
                }
            }
        }
        Map<String, String> loginHdrs = SourceAuthStore.getLoginHeaderMap(src.sourceKey());
        if (!loginHdrs.isEmpty()) {
            merged.putAll(loginHdrs);
        }
        if (opt.headers() != null) {
            merged.putAll(opt.headers());
        }
        if (merged.isEmpty()) return opt;
        return new OnlineHttpClient.HttpOptions(opt.method(), opt.body(), merged, opt.cookies(), opt.charset());
    }

    private record ParsedOption(OnlineHttpClient.HttpOptions options, Charset charset) {}

    private static ParsedOption parseUrlOption(String json, String keyword, int pageNum) {
        try {
            JsonObject obj = LegadoJsRuntime.parseLenientJsonObject(json);
            if (obj == null) return null;

            Charset cs = null;
            if (obj.has("charset") && obj.get("charset").isJsonPrimitive()) {
                cs = resolveCharset(obj.get("charset").getAsString());
            }
            Charset encodeCs = cs != null ? cs : StandardCharsets.UTF_8;

            String method = obj.has("method") && obj.get("method").isJsonPrimitive()
                    ? obj.get("method").getAsString().trim()
                    : null;
            String body = null;
            if (obj.has("body") && obj.get("body").isJsonPrimitive()) {
                body = expandWithCharset(obj.get("body").getAsString(), keyword, pageNum, encodeCs);
            }

            Map<String, String> headers = null;
            if (obj.has("headers")) {
                JsonElement he = obj.get("headers");
                if (he.isJsonObject()) {
                    headers = new LinkedHashMap<>();
                    for (Map.Entry<String, JsonElement> e : he.getAsJsonObject().entrySet()) {
                        if (e.getValue().isJsonPrimitive()) {
                            headers.put(e.getKey(), e.getValue().getAsString());
                        }
                    }
                }
            }

            return new ParsedOption(new OnlineHttpClient.HttpOptions(method, body, headers, null, cs), cs);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String expandWithCharset(String template, String keyword, int pageNum, Charset cs) {
        if (cs == null || StandardCharsets.UTF_8.equals(cs)) {
            return OnlineUrl.expand(template, new OnlineUrl.Ctx(keyword, null, null, pageNum));
        }
        String encodedKey = keyword == null ? "" : URLEncoder.encode(keyword, cs).replace("+", "%20");
        return template
                .replace("{{key}}", encodedKey)
                .replace("<%key%>", encodedKey)
                .replace("{{page}}", String.valueOf(pageNum))
                .replace("{page}", String.valueOf(pageNum))
                .replace("{{pageIndex}}", String.valueOf(pageNum));
    }

    private static Charset resolveCharset(String name) {
        if (name == null || name.isBlank()) return null;
        String lower = name.trim().toLowerCase(Locale.ROOT);
        try {
            if (lower.equals("gbk") || lower.equals("gb2312") || lower.equals("gb18030")) {
                return Charset.forName("GB18030");
            }
            return Charset.forName(name.trim());
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 条目里没有显式的链接规则时，取它内部第一个 href 当详情页 */
    private static String firstLinkIn(HtmlElement item, String baseUrl) {
        HtmlElement a = item.selectFirst("a[href]");
        if (a == null && item.tagName().equals("a")) a = item;
        return a == null ? "" : OnlineUrl.abs(baseUrl, a.attr("href"));
    }
}
