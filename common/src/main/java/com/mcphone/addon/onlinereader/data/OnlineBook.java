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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 一本在线书 —— 详情页、目录、正文、按源隔离缓存、换源与智能章节对齐。
 */
public final class OnlineBook {

    private OnlineBook() {}

    /** 单章正文的上限。正常网文一章几千字，超过 1 MB 的多半是整页 HTML 没剥干净 */
    public static final int MAX_CHAPTER_BYTES = 1024 * 1024;

    private static final int MAX_NEXT_PAGES = 20;
    private static final Gson GSON = new Gson();

    private static final Pattern CHAPTER_NUM_PRIMARY = Pattern.compile(
            "(?:第\\s*([0-9]+|[零〇一二两三四五六七八九十百千万]+)\\s*[章节回话幕])"
            + "|(?:(?:chapter|ch\\.?)\\s*([0-9]+))",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern VOLUME_PREFIX = Pattern.compile(
            "第\\s*(?:[0-9]+|[零〇一二两三四五六七八九十百千万]+)\\s*[卷集篇部]\\s*");

    private static final Pattern SPECIAL_PREFIX = Pattern.compile(
            "^(?:正文卷?|序章|楔子|引子|尾声|番外|后记|前言|终章)\\s*[:：\\-—]?\\s*");

    private static final Pattern LEADING_NUMBER = Pattern.compile(
            "^[\\[【(（\\s]*([0-9]{1,6})(?:[\\s.、:：\\-—)）】\\]]+|$)");

    private static final Pattern CHAPTER_STRIP_NOISE = Pattern.compile(
            "[\\s\\p{P}\\p{S}\\u200B\\u200C\\u200D\\uFEFF]+");

    /** 一本书的目录条目（可选携带所属分卷名 {@code volume}，空串表示未分卷） */
    public record Chapter(String title, String url, String volume) {
        public Chapter(String title, String url) {
            this(title, url, "");
        }

        public Chapter {
            title = title == null ? "" : title.trim();
            url = url == null ? "" : url.trim();
            volume = volume == null ? "" : volume.trim();
        }

        public boolean hasVolume() {
            return !volume.isEmpty();
        }
    }

    /** 单章原生音频资源（来自有声书源或模组书源的原生听书流）。 */
    public record ChapterAudio(
            String audioUrl,
            byte[] audioBytes,
            String format,
            Map<String, String> headers,
            String transcript,
            int sampleRate,
            int channels
    ) {
        public ChapterAudio {
            audioUrl = audioUrl == null ? "" : audioUrl.trim();
            audioBytes = audioBytes == null ? new byte[0] : audioBytes;
            format = format == null ? "" : format.trim().toLowerCase(Locale.ROOT);
            headers = headers == null ? Map.of() : Map.copyOf(headers);
            transcript = transcript == null ? "" : transcript;
            sampleRate = sampleRate <= 0 ? 24000 : sampleRate;
            channels = channels <= 0 ? 1 : channels;
        }

        public boolean hasContent() {
            return !audioUrl.isEmpty() || audioBytes.length > 0;
        }
    }

    /** 换源结果：新的已打开书籍上下文 + 智能对齐后的目标章节索引。 */
    public record SwitchResult(Opened opened, int alignedChapterIndex) {}

    /** 打开一本书所需的全部上下文：激活源、详情地址、目录、封面、作者、全部候选源与稳定缓存目录 */
    public static final class Opened {
        public final LegadoSource source;
        public final String detailUrl;
        public final String title;
        public final List<Chapter> chapters;
        public final String coverUrl;
        public final String author;
        public final String intro;
        public final List<BookOrigin> origins;
        private final Path storageDir;

        public Opened(LegadoSource source, String detailUrl, String title, List<Chapter> chapters) {
            this(source, detailUrl, title, chapters, "", "", "", List.of(), null);
        }

        public Opened(LegadoSource source, String detailUrl, String title, List<Chapter> chapters, String coverUrl) {
            this(source, detailUrl, title, chapters, coverUrl, "", "", List.of(), null);
        }

        public Opened(LegadoSource source, String detailUrl, String title, List<Chapter> chapters,
                      String coverUrl, String author, List<BookOrigin> origins, Path storageDir) {
            this(source, detailUrl, title, chapters, coverUrl, author, "", origins, storageDir);
        }

        public Opened(LegadoSource source, String detailUrl, String title, List<Chapter> chapters,
                      String coverUrl, String author, String intro, List<BookOrigin> origins, Path storageDir) {
            this.source = source;
            this.detailUrl = detailUrl == null ? "" : detailUrl;
            this.title = title == null ? "" : title;
            this.chapters = List.copyOf(chapters);
            this.coverUrl = coverUrl == null ? "" : coverUrl;
            this.author = author == null ? "" : author;
            this.intro = intro == null ? "" : intro.trim();
            this.origins = origins == null ? List.of() : List.copyOf(origins);
            this.storageDir = storageDir;
        }

        public static Opened fromCached(BookStore.CachedBook cached) {
            LegadoSource src = cached.source() != null
                    ? cached.source()
                    : LegadoSource.placeholder(cached.cacheKey());
            return new Opened(src, cached.detailUrl(), cached.title(), cached.chapters(),
                    cached.coverUrl(), cached.author(), cached.intro(), cached.origins(), cached.dir());
        }

        public int chapterCount() { return chapters.size(); }
        public Chapter chapter(int i) { return chapters.get(Math.max(0, Math.min(i, chapters.size() - 1))); }
        public String coverUrl() { return coverUrl; }
        public String author() { return author; }
        public String intro() { return intro; }
        public List<BookOrigin> origins() { return origins; }

        /** 这本书在磁盘上的稳定缓存目录（换源后仍保持不变，不丢进度与目录身份） */
        public Path dir() {
            return storageDir != null ? storageDir : dirOf(source.sourceKey(), detailUrl);
        }

        /** 与 {@link BookStore.CachedBook#cacheKey()} / {@link ProgressStore} 对齐的稳定键 */
        public String cacheKey() {
            return BookStore.cacheKeyOf(dir());
        }
    }

    // ============================================================
    //  抓取与换源（全部同步阻塞，后台线程专用）
    // ============================================================

    public static Opened openDetail(LegadoSource src, String detailUrl, String tocUrlOverride) throws IOException {
        return openDetail(src, detailUrl, tocUrlOverride, "");
    }

    public static Opened openDetail(LegadoSource src, String detailUrl, String tocUrlOverride,
                                    String fallbackCoverUrl) throws IOException {
        return openDetail(src, detailUrl, tocUrlOverride, fallbackCoverUrl, "", List.of(), null);
    }

    /**
     * 拉详情页并解析目录、封面与作者。
     *
     * @param existingBookDir 若此书已在书架存在（跨源合并或换源场景），传入既有缓存目录以保持目录身份稳定
     */
    public static Opened openDetail(LegadoSource src, String detailUrl, String tocUrlOverride,
                                    String fallbackCoverUrl, String fallbackAuthor,
                                    List<BookOrigin> extraOrigins, Path existingBookDir) throws IOException {
        if (src != null && src.isModSource()) {
            return openModDetail(src, detailUrl, fallbackCoverUrl, fallbackAuthor, extraOrigins, existingBookDir);
        }
        boolean explicitToc = tocUrlOverride != null && !tocUrlOverride.isBlank();
        String url = sanitizeRequestUrl(explicitToc ? tocUrlOverride : detailUrl);
        OnlineHttpClient.Response resp;
        try {
            resp = fetchWithSource(src, url);
            if (resp.status() >= 400) {
                throw new SourceDiagnostics.HttpStatusException(resp.status(), resp.url());
            }
        } catch (IOException e) {
            SourceDiagnostics.recordFailure(src.sourceKey(), src.name(), SourceDiagnostics.Stage.DETAIL, e);
            throw e;
        }
        RuleEngine.Page detailPage = buildPage(resp.body(), resp.url());
        String detailBaseUrl = LegadoJsRuntime.findUrlOptionComma(url) > 0 ? url : resp.url();
        LegadoJsRuntime.EvalContext detailJsCtx = buildBookJsContext(src, detailBaseUrl);
        if (!src.bookInfoInit().isBlank()) {
            detailPage = applyBookInfoInit(detailPage, src.bookInfoInit(), detailJsCtx, resp.url());
        }

        // 若详情页规则声明了独立目录地址 ruleBookInfo.tocUrl（例如「查看目录」链接或 POST 目录接口），抓取目录页
        RuleEngine.Page tocPage = detailPage;
        String tocBaseUrl = resp.url();
        LegadoJsRuntime.EvalContext tocJsCtx = detailJsCtx;
        if (!explicitToc && !src.bookInfo().tocUrl().isBlank()) {
            String rawToc = RuleEngine.eval(detailPage, src.bookInfo().tocUrl(), detailJsCtx);
            String resolvedToc = OnlineSearch.normalizeSingleBookUrl(resp.url(), rawToc);
            if (!resolvedToc.isBlank() && !resolvedToc.equals(url) && !resolvedToc.equals(resp.url())) {
                try {
                    OnlineHttpClient.Response tocResp = fetchWithSource(src, resolvedToc);
                    if (tocResp.status() >= 400) {
                        throw new SourceDiagnostics.HttpStatusException(tocResp.status(), tocResp.url());
                    }
                    tocPage = buildPage(tocResp.body(), tocResp.url());
                    tocBaseUrl = tocResp.url();
                    String tocJsBase = LegadoJsRuntime.findUrlOptionComma(resolvedToc) > 0 ? resolvedToc : tocBaseUrl;
                    tocJsCtx = buildBookJsContext(src, tocJsBase);
                } catch (IOException e) {
                    SourceDiagnostics.recordFailure(src.sourceKey(), src.name(), SourceDiagnostics.Stage.DETAIL, e);
                    throw e;
                }
            }
        }

        List<Chapter> chapters = parseChapters(src, tocPage, tocBaseUrl, tocJsCtx);

        String title = src.bookInfo().name().isBlank() ? "" : RuleEngine.eval(detailPage, src.bookInfo().name(), detailJsCtx);
        if (title.isBlank()) title = detailPage.root().title();
        String resolvedTitle = title.isBlank() ? src.name() : BookIdentity.cleanDisplayTitle(title);
        if (resolvedTitle.isBlank()) resolvedTitle = title.isBlank() ? src.name() : title.strip();

        String extractedAuthor = src.bookInfo().author().isBlank()
                ? "" : BookIdentity.cleanDisplayAuthor(RuleEngine.eval(detailPage, src.bookInfo().author(), detailJsCtx));
        String resolvedAuthor = !extractedAuthor.isBlank()
                ? extractedAuthor : BookIdentity.cleanDisplayAuthor(fallbackAuthor);

        String extractedIntro = extractBookInfoIntro(detailPage, src, detailJsCtx);

        String coverUrl = extractBookInfoCoverUrl(detailPage, src, resp.url(), fallbackCoverUrl, detailJsCtx);
        Path bookDir = existingBookDir != null ? existingBookDir : dirOf(src.sourceKey(), resp.url());
        BookStore.BookMeta existingMeta = BookStore.loadMeta(bookDir);
        if (coverUrl.isBlank()) {
            coverUrl = existingMeta.coverUrl();
        } else if (Files.isDirectory(bookDir)) {
            BookStore.updateCoverUrl(bookDir, coverUrl);
        }
        if (resolvedAuthor.isBlank()) {
            resolvedAuthor = existingMeta.author();
        }
        String resolvedIntro = !extractedIntro.isBlank() ? extractedIntro : existingMeta.intro();
        if (!extractedIntro.isBlank() && Files.isDirectory(bookDir)) {
            BookStore.updateIntro(bookDir, extractedIntro);
        }

        String canonicalDetailUrl = LegadoJsRuntime.findUrlOptionComma(url) > 0 ? url : resp.url();
        BookOrigin currentOrigin = new BookOrigin(src.sourceKey(), src.name(), canonicalDetailUrl, coverUrl);
        List<BookOrigin> mergedOrigins = BookOrigin.mergeDistinct(
                List.of(currentOrigin),
                BookOrigin.mergeDistinct(extraOrigins, existingMeta.origins()));

        if (chapters.isEmpty()) {
            SourceDiagnostics.recordFailure(src.sourceKey(), src.name(), SourceDiagnostics.Stage.DETAIL,
                    SourceDiagnostics.Category.EMPTY_RESULT, resp.status(),
                    "规则未匹配到目录（可能站点改版）", "URL: " + tocBaseUrl);
        } else {
            SourceDiagnostics.recordSuccess(src.sourceKey());
        }

        return new Opened(src, canonicalDetailUrl, resolvedTitle, chapters, coverUrl, resolvedAuthor, resolvedIntro, mergedOrigins, bookDir);
    }

    private static Opened openModDetail(LegadoSource src, String detailUrl,
                                        String fallbackCoverUrl, String fallbackAuthor,
                                        List<BookOrigin> extraOrigins, Path existingBookDir) throws IOException {
        ModBookSource mod = ModBookSourceRegistry.getByKey(src.sourceKey());
        if (mod == null) {
            throw new IOException("模组书源未注册或已卸载: " + src.name());
        }
        ModBookSource.BookDetail detail;
        try {
            detail = mod.fetchDetail(detailUrl);
        } catch (IOException e) {
            SourceDiagnostics.recordFailure(src.sourceKey(), src.name(), SourceDiagnostics.Stage.DETAIL, e);
            throw e;
        } catch (Throwable t) {
            IOException ioe = new IOException("模组书源拉取详情异常: " + t.getMessage(), t);
            SourceDiagnostics.recordFailure(src.sourceKey(), src.name(), SourceDiagnostics.Stage.DETAIL, ioe);
            throw ioe;
        }
        if (detail == null) {
            IOException empty = new IOException("模组书源返回空详情");
            SourceDiagnostics.recordFailure(src.sourceKey(), src.name(), SourceDiagnostics.Stage.DETAIL, empty);
            throw empty;
        }

        List<Chapter> chapters = new ArrayList<>();
        for (ModBookSource.ChapterEntry ce : detail.chapters()) {
            if (ce == null || ce.chapterUrl().isBlank()) continue;
            String cname = ce.title().isBlank() ? ("第 " + (chapters.size() + 1) + " 章") : ce.title();
            chapters.add(new Chapter(cname, ce.chapterUrl(), ce.volume()));
            if (chapters.size() >= 10_000) break;
        }

        String canonicalUrl = !detail.bookUrl().isBlank() ? detail.bookUrl() : (detailUrl == null ? "" : detailUrl.trim());
        Path bookDir = existingBookDir != null ? existingBookDir : dirOf(src.sourceKey(), canonicalUrl);
        BookStore.BookMeta existingMeta = BookStore.loadMeta(bookDir);

        String resolvedTitle = !detail.title().isBlank()
                ? BookIdentity.cleanDisplayTitle(detail.title())
                : (!existingMeta.title().isBlank() ? existingMeta.title() : src.name());
        String resolvedAuthor = !detail.author().isBlank()
                ? BookIdentity.cleanDisplayAuthor(detail.author())
                : (!fallbackAuthor.isBlank() ? BookIdentity.cleanDisplayAuthor(fallbackAuthor) : existingMeta.author());
        String coverUrl = !detail.coverUrl().isBlank()
                ? detail.coverUrl()
                : (!fallbackCoverUrl.isBlank() ? fallbackCoverUrl : existingMeta.coverUrl());
        String cleanedIntro = cleanIntroText(detail.intro());
        String resolvedIntro = !cleanedIntro.isBlank() ? cleanedIntro : existingMeta.intro();
        if (!cleanedIntro.isBlank() && Files.isDirectory(bookDir)) {
            BookStore.updateIntro(bookDir, cleanedIntro);
        }
        if (!coverUrl.isBlank() && Files.isDirectory(bookDir)) {
            BookStore.updateCoverUrl(bookDir, coverUrl);
        }

        BookOrigin currentOrigin = new BookOrigin(src.sourceKey(), src.name(), canonicalUrl, coverUrl);
        List<BookOrigin> mergedOrigins = BookOrigin.mergeDistinct(
                List.of(currentOrigin),
                BookOrigin.mergeDistinct(extraOrigins, existingMeta.origins()));

        if (chapters.isEmpty()) {
            SourceDiagnostics.recordFailure(src.sourceKey(), src.name(), SourceDiagnostics.Stage.DETAIL,
                    SourceDiagnostics.Category.EMPTY_RESULT, 0, "模组书源未返回目录", canonicalUrl);
        } else {
            SourceDiagnostics.recordSuccess(src.sourceKey());
        }
        return new Opened(src, canonicalUrl, resolvedTitle, chapters, coverUrl, resolvedAuthor, resolvedIntro, mergedOrigins, bookDir);
    }

    /**
     * 为已缓存但尚无简介的旧书按需在线拉取详情页简介并持久化至 {@code meta.json}（后台线程专用）。
     */
    public static String fetchIntro(BookStore.CachedBook cached) {
        if (cached == null) return "";
        if (!cached.intro().isBlank()) return cached.intro();
        LegadoSource src = cached.source();
        String url = cached.detailUrl();
        if (src == null || url == null || url.isBlank()) return "";
        if (src.isModSource()) {
            ModBookSource mod = ModBookSourceRegistry.getByKey(src.sourceKey());
            if (mod == null) return "";
            try {
                String intro = cleanIntroText(mod.fetchIntro(url));
                if (intro.isBlank()) {
                    ModBookSource.BookDetail detail = mod.fetchDetail(url);
                    if (detail != null) intro = cleanIntroText(detail.intro());
                }
                if (!intro.isBlank() && cached.dir() != null && Files.isDirectory(cached.dir())) {
                    BookStore.updateIntro(cached.dir(), intro);
                }
                return intro;
            } catch (Throwable ignored) {
                return "";
            }
        }
        try {
            String safeUrl = sanitizeRequestUrl(url);
            OnlineHttpClient.Response resp = fetchWithSource(src, safeUrl);
            if (resp.status() >= 400) return "";
            RuleEngine.Page detailPage = buildPage(resp.body(), resp.url());
            String detailBaseUrl = LegadoJsRuntime.findUrlOptionComma(safeUrl) > 0 ? safeUrl : resp.url();
            LegadoJsRuntime.EvalContext jsCtx = buildBookJsContext(src, detailBaseUrl);
            if (!src.bookInfoInit().isBlank()) {
                detailPage = applyBookInfoInit(detailPage, src.bookInfoInit(), jsCtx, resp.url());
            }
            String intro = extractBookInfoIntro(detailPage, src, jsCtx);
            if (!intro.isBlank() && cached.dir() != null && Files.isDirectory(cached.dir())) {
                BookStore.updateIntro(cached.dir(), intro);
            }
            return intro;
        } catch (Throwable ignored) {
            return "";
        }
    }

    static String extractBookInfoIntro(RuleEngine.Page detailPage, LegadoSource src,
                                       LegadoJsRuntime.EvalContext jsCtx) {
        if (detailPage == null || src == null) return "";
        String raw = "";
        if (!src.bookInfo().intro().isBlank()) {
            raw = RuleEngine.eval(detailPage, src.bookInfo().intro(), jsCtx);
        }
        if (raw == null || raw.isBlank()) {
            raw = RuleEngine.eval(detailPage, "[property=\"og:description\"]@content||[name=\"description\"]@content", jsCtx);
        }
        return cleanIntroText(raw);
    }

    public static String cleanIntroText(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String s = raw.replace("\r\n", "\n").replace('\r', '\n');
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)</p>\\s*<p[^>]*>", "\n");
        s = s.replaceAll("<[^>]+>", "");
        s = s.replace("&nbsp;", " ").replace("\u00A0", " ");
        StringBuilder out = new StringBuilder(s.length());
        for (String line : s.split("\n")) {
            String t = line.strip();
            if (t.isEmpty()) continue;
            if (out.length() > 0) out.append('\n');
            out.append(t);
        }
        return out.toString();
    }

    /** 解析目录页章节列表（兼容 HTML CSS/XPath、JSON API 与 JS 脚本规则），便于单测直接调用。 */
    public static List<Chapter> parseChapters(LegadoSource src, RuleEngine.Page tocPage,
                                              String tocBaseUrl, LegadoJsRuntime.EvalContext tocJsCtx) {
        LegadoSource.RuleSet r = src.toc();
        List<Chapter> chapters = new ArrayList<>();

        String listRule = r.chapterList();
        if (listRule.isBlank()) listRule = "class.listmain.0@tag.a||tag.dd.0@tag.a||id.con.0@tag.a";
        List<Object> items = RuleEngine.evalList(tocPage, listRule, tocJsCtx);
        String isVolRule = src.tocIsVolume();
        String currentVolume = "";

        for (Object item : items) {
            RuleEngine.Page scope;
            JsonObject itemJson = null;
            HtmlElement itemEl = null;
            if (item instanceof HtmlElement el) {
                itemEl = el;
                scope = new RuleEngine.Page(el, tocBaseUrl, el.outerHtml());
            } else if (item instanceof JsonElement je) {
                String raw = je.toString();
                scope = RuleEngine.Page.ofJson(raw, tocBaseUrl);
                if (je.isJsonObject()) itemJson = je.getAsJsonObject();
            } else if (item instanceof Map<?, ?> map) {
                String raw = GSON.toJson(map);
                scope = RuleEngine.Page.ofJson(raw, tocBaseUrl);
                try {
                    JsonElement je = JsonParser.parseString(raw);
                    if (je.isJsonObject()) itemJson = je.getAsJsonObject();
                } catch (RuntimeException ignored) {
                }
            } else {
                String s = LegadoJsRuntime.stringify(item);
                if (s.isBlank()) continue;
                scope = RuleEngine.Page.ofHtml(s, tocBaseUrl);
            }

            String name = evalTocField(scope, itemJson, r.chapterName(), tocJsCtx, "chapterName", "name", "title", "text");
            if (name.isBlank() && itemEl != null) name = itemEl.text();

            if (!isVolRule.isBlank()) {
                String volFlag = evalTocField(scope, itemJson, isVolRule, tocJsCtx);
                if (isTruthyVolumeFlag(volFlag)) {
                    if (name != null && !name.isBlank()) {
                        currentVolume = name.strip();
                    }
                    continue;
                }
            }

            String link = evalTocField(scope, itemJson, r.chapterUrl(), tocJsCtx, "chapterUrl", "url", "href", "link");
            if (link.isBlank() && itemEl != null) link = itemEl.attr("href");
            if (link == null || link.isBlank()) continue;

            String abs = OnlineSearch.normalizeSingleBookUrl(tocBaseUrl, link);
            if (!abs.startsWith("http")) continue;
            if (name == null || name.isBlank()) name = "第 " + (chapters.size() + 1) + " 章";
            String chapterVol = itemJson != null
                    ? firstJsonString(itemJson, "volume_name", "volumeName")
                    : "";
            if (chapterVol.isBlank()) chapterVol = currentVolume;
            chapters.add(new Chapter(name.strip(), abs, chapterVol));
            if (chapters.size() >= 5000) break;
        }
        return chapters;
    }

    private static boolean isTruthyVolumeFlag(String val) {
        if (val == null) return false;
        String s = val.trim().toLowerCase(Locale.ROOT);
        return !s.isEmpty() && !"false".equals(s) && !"0".equals(s)
                && !"null".equals(s) && !"undefined".equals(s) && !"no".equals(s);
    }

    private static String evalTocField(RuleEngine.Page scope, JsonObject itemJson, String rule,
                                       LegadoJsRuntime.EvalContext jsCtx, String... fallbackKeys) {
        if (rule != null && !rule.isBlank()) {
            String trimmed = rule.trim();
            if (itemJson != null && isSimpleKey(trimmed)) {
                String v = firstJsonString(itemJson, trimmed);
                if (!v.isBlank()) return v;
            }
            String v = RuleEngine.eval(scope, trimmed, jsCtx);
            if (v != null && !v.isBlank()) return v.trim();
        }
        if (itemJson != null && fallbackKeys != null) {
            return firstJsonString(itemJson, fallbackKeys);
        }
        return "";
    }

    private static String firstJsonString(JsonObject obj, String... keys) {
        for (String k : keys) {
            if (obj.has(k) && !obj.get(k).isJsonNull()) {
                JsonElement el = obj.get(k);
                String s = el.isJsonPrimitive() ? el.getAsString() : el.toString();
                if (s != null && !s.isBlank()) return s.trim();
            }
        }
        return "";
    }

    private static boolean isSimpleKey(String s) {
        if (s.isEmpty() || s.length() > 32) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '_')) return false;
        }
        return true;
    }

    private static RuleEngine.Page buildPage(String body, String url) {
        String s = body == null ? "" : body;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || c == '\uFEFF') continue;
            if (c == '{' || c == '[') return RuleEngine.Page.ofJson(s, url);
            break;
        }
        return RuleEngine.Page.ofHtml(s, url);
    }

    private static LegadoJsRuntime.EvalContext buildBookJsContext(LegadoSource src, String baseUrl) {
        if (!LegadoJsRuntime.isAvailable() || src == null) return null;
        return new LegadoJsRuntime.EvalContext(
                src.sourceKey(),
                src.url(),
                src.name(),
                baseUrl == null ? src.url() : baseUrl,
                src.header(),
                src.jsLib(),
                "",
                "",
                "",
                new LinkedHashMap<>(),
                SourceAuthStore.VARIABLE_STORE,
                null
        );
    }

    /** 应用 Legado {@code ruleBookInfo.init} 预处理（例如 {@code $.data.book} 定位详情子对象）。 */
    public static RuleEngine.Page applyBookInfoInit(RuleEngine.Page page, String initRule,
                                                    LegadoJsRuntime.EvalContext jsCtx, String baseUrl) {
        if (page == null || initRule == null || initRule.isBlank()) return page;
        List<Object> hits = RuleEngine.evalList(page, initRule, jsCtx);
        if (hits.isEmpty()) return page;
        Object first = hits.get(0);
        if (first instanceof HtmlElement el) {
            return new RuleEngine.Page(el, baseUrl, el.outerHtml());
        }
        if (first instanceof JsonElement je) {
            return RuleEngine.Page.ofJson(je.toString(), baseUrl);
        }
        if (first instanceof Map<?, ?> map) {
            return RuleEngine.Page.ofJson(GSON.toJson(map), baseUrl);
        }
        String s = LegadoJsRuntime.stringify(first);
        return s.isBlank() ? page : buildPage(s, baseUrl);
    }

    private static OnlineHttpClient.Response fetchWithSource(LegadoSource src, String urlSpec) throws IOException {
        if (src != null) {
            SourceRateLimiter.acquire(src.sourceKey(), src.concurrentRate(), 3_000L);
        }
        String headerRaw = resolveSourceHeader(src, urlSpec);
        return LegadoJsRuntime.fetchLegadoUrl(urlSpec, headerRaw);
    }

    private static String resolveSourceHeader(LegadoSource src, String baseUrl) {
        if (src == null) return "";
        Map<String, String> merged = new LinkedHashMap<>();
        if (!src.header().isBlank()) {
            String raw = src.header().trim();
            if ((raw.contains("@js:") || raw.contains("<js>")) && LegadoJsRuntime.isAvailable()) {
                LegadoJsRuntime.EvalContext ctx = buildBookJsContext(src, baseUrl);
                int atJs = raw.indexOf("@js:");
                if (atJs >= 0) {
                    raw = LegadoJsRuntime.evalToString(raw.substring(atJs + 4), raw.substring(0, atJs).trim(), ctx).trim();
                } else {
                    int s = raw.indexOf("<js>");
                    int e = raw.indexOf("</js>", s + 4);
                    if (s >= 0 && e > s) {
                        raw = LegadoJsRuntime.evalToString(raw.substring(s + 4, e), "", ctx).trim();
                    }
                }
            }
            merged.putAll(LegadoJsRuntime.parseHeaderMap(raw));
        }
        Map<String, String> loginHdrs = SourceAuthStore.getLoginHeaderMap(src.sourceKey());
        if (!loginHdrs.isEmpty()) {
            merged.putAll(loginHdrs);
        }
        return merged.isEmpty() ? "" : GSON.toJson(merged);
    }

    /** 兜底清洗历史上拼接了多条空格分隔 URL 的脏地址（保留合法 Legado UrlOption）。 */
    static String sanitizeRequestUrl(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String t = raw.trim();
        if (LegadoJsRuntime.findUrlOptionComma(t) > 0) return t;
        int secondHttp = t.indexOf(" http://", 8);
        int secondHttps = t.indexOf(" https://", 8);
        int cut = -1;
        if (secondHttp > 0) cut = secondHttp;
        if (secondHttps > 0 && (cut < 0 || secondHttps < cut)) cut = secondHttps;
        return cut > 0 ? t.substring(0, cut).trim() : t;
    }

    /**
     * 从聚合搜索结果打开一本书并落盘（自动去重并合并到书架上已有的同一本书）。
     *
     * @param hit          聚合后的搜索条目
     * @param chosenOrigin 用户选中的具体书源；为 null 时使用 {@code hit.primaryOrigin()}
     */
    public static Opened openAggregated(AggregatedHit hit, BookOrigin chosenOrigin) throws IOException {
        if (hit == null) throw new IOException("空的搜索结果");
        BookOrigin origin = chosenOrigin != null && chosenOrigin.isValid() ? chosenOrigin : hit.primaryOrigin();
        if (origin == null || !origin.isValid()) throw new IOException("没有可用的书源");

        LegadoSource source = OnlineSourceLibrary.byKey(origin.sourceKey());
        if (source == null) throw new IOException("书源不存在: " + origin.sourceName());

        BookStore.CachedBook existing = BookStore.findMatchingBook(hit.title(), hit.author());
        Path targetDir = existing != null ? existing.dir() : dirOf(source.sourceKey(), origin.detailUrl());
        String coverHint = !origin.coverUrl().isBlank() ? origin.coverUrl() : hit.coverUrl();
        List<BookOrigin> combinedOrigins = existing != null
                ? BookOrigin.mergeDistinct(existing.origins(), hit.origins())
                : hit.origins();

        Opened raw = openDetail(source, origin.detailUrl(), null, coverHint, hit.author(), combinedOrigins, targetDir);
        String finalTitle = existing != null && !existing.title().isBlank()
                ? existing.title()
                : (!hit.title().isBlank() ? hit.title() : raw.title);
        String finalAuthor = !raw.author.isBlank()
                ? raw.author
                : (existing != null ? existing.author() : hit.author());
        String finalCover = !raw.coverUrl.isBlank()
                ? raw.coverUrl
                : (existing != null && !existing.coverUrl().isBlank() ? existing.coverUrl() : hit.coverUrl());
        String finalIntro = pickBestIntro(raw.intro, hit.intro(), existing != null ? existing.intro() : "");
        List<BookOrigin> finalOrigins = BookOrigin.mergeDistinct(
                List.of(new BookOrigin(source.sourceKey(), source.name(), raw.detailUrl, finalCover)),
                raw.origins);

        BookStore.saveSource(targetDir, source);
        saveToc(targetDir, raw.chapters);
        BookStore.saveMeta(targetDir, raw.detailUrl, finalTitle, finalCover,
                finalAuthor, source.sourceKey(), finalOrigins, finalIntro);

        Opened finalOpened = new Opened(source, raw.detailUrl, finalTitle, raw.chapters,
                finalCover, finalAuthor, finalIntro, finalOrigins, targetDir);
        TocStore.remember(finalOpened);
        return finalOpened;
    }

    /**
     * 换源：在保持同一书籍目录与进度身份的前提下，切换到目标 {@link BookOrigin}，
     * 抓取新目录、原子落盘 {@code source.json} / {@code toc.txt} / {@code meta.json}，
     * 并智能对齐到最匹配的章节索引。
     */
    public static SwitchResult switchOrigin(Path bookDir, BookOrigin targetOrigin,
                                            List<BookOrigin> allOrigins,
                                            String currentChapterTitle,
                                            int currentChapterIndex) throws IOException {
        if (bookDir == null) throw new IOException("书籍目录为空");
        if (targetOrigin == null || !targetOrigin.isValid()) throw new IOException("目标书源无效");

        LegadoSource source = OnlineSourceLibrary.byKey(targetOrigin.sourceKey());
        if (source == null) {
            LegadoSource snap = BookStore.loadSource(bookDir);
            if (snap != null && targetOrigin.sourceKey().equals(snap.sourceKey())) {
                source = snap;
            }
        }
        if (source == null) {
            throw new IOException("未找到书源: " + (targetOrigin.sourceName().isBlank()
                    ? targetOrigin.sourceKey() : targetOrigin.sourceName()));
        }

        BookStore.BookMeta existing = BookStore.loadMeta(bookDir);
        String coverHint = !targetOrigin.coverUrl().isBlank() ? targetOrigin.coverUrl() : existing.coverUrl();
        List<BookOrigin> combined = BookOrigin.mergeDistinct(
                List.of(targetOrigin),
                BookOrigin.mergeDistinct(allOrigins, existing.origins()));

        Opened fetched = openDetail(source, targetOrigin.detailUrl(), null,
                coverHint, existing.author(), combined, bookDir);
        if (fetched.chapters.isEmpty()) {
            throw new IOException("目标书源未解析到目录: " + source.name());
        }

        String finalTitle = !existing.title().isBlank() ? existing.title() : fetched.title;
        String finalAuthor = !existing.author().isBlank() ? existing.author() : fetched.author;
        String finalCover = !fetched.coverUrl.isBlank() ? fetched.coverUrl : coverHint;
        String finalIntro = pickBestIntro(existing.intro(), fetched.intro, "");
        List<BookOrigin> finalOrigins = BookOrigin.mergeDistinct(
                List.of(new BookOrigin(source.sourceKey(), source.name(), fetched.detailUrl, finalCover)),
                fetched.origins);

        BookStore.saveSource(bookDir, source);
        saveToc(bookDir, fetched.chapters);
        BookStore.saveMeta(bookDir, fetched.detailUrl, finalTitle, finalCover,
                finalAuthor, source.sourceKey(), finalOrigins, finalIntro);

        Opened switched = new Opened(source, fetched.detailUrl, finalTitle, fetched.chapters,
                finalCover, finalAuthor, finalIntro, finalOrigins, bookDir);
        TocStore.remember(switched);

        int aligned = matchChapterIndex(switched.chapters, currentChapterTitle, currentChapterIndex);
        return new SwitchResult(switched, aligned);
    }

    private static String pickBestIntro(String... candidates) {
        String best = "";
        for (String c : candidates) {
            String cleaned = cleanIntroText(c);
            if (cleaned.length() > best.length()) best = cleaned;
        }
        return best;
    }

    /**
     * 换源智能章节对齐：
     * <ol>
     *   <li>精确规范化标题匹配（多命中取最接近 {@code currentIndex} 者）；</li>
     *   <li>章节序号匹配（支持阿拉伯数字与中文数字，如 {@code 第十二章} ↔ {@code 12. 标题}）；</li>
     *   <li>剥掉章号后的核心副标题模糊包含匹配；</li>
     *   <li>兜底裁剪 {@code currentIndex} 到合法范围。</li>
     * </ol>
     */
    public static int matchChapterIndex(List<Chapter> newChapters, String currentTitle, int currentIndex) {
        if (newChapters == null || newChapters.isEmpty()) return 0;
        int fallback = Math.max(0, Math.min(currentIndex, newChapters.size() - 1));
        if (currentTitle == null || currentTitle.isBlank()) return fallback;

        String targetNorm = normalizeChapterTitle(currentTitle);
        if (!targetNorm.isEmpty()) {
            int exactBest = -1;
            int exactDist = Integer.MAX_VALUE;
            for (int i = 0; i < newChapters.size(); i++) {
                String cand = normalizeChapterTitle(newChapters.get(i).title());
                if (targetNorm.equals(cand)) {
                    int dist = Math.abs(i - currentIndex);
                    if (dist < exactDist) {
                        exactDist = dist;
                        exactBest = i;
                    }
                }
            }
            if (exactBest >= 0) return exactBest;
        }

        int targetNum = parseChapterNumber(currentTitle);
        String targetCore = stripChapterNumberPrefix(currentTitle);
        if (targetNum >= 0) {
            int bestIdx = -1;
            int bestScore = Integer.MIN_VALUE;
            for (int i = 0; i < newChapters.size(); i++) {
                String candTitle = newChapters.get(i).title();
                if (parseChapterNumber(candTitle) != targetNum) continue;
                String candCore = stripChapterNumberPrefix(candTitle);
                int bonus = 0;
                if (!targetCore.isEmpty() && targetCore.equals(candCore)) bonus = 10_000;
                else if (targetCore.length() >= 2 && candCore.length() >= 2
                        && (candCore.contains(targetCore) || targetCore.contains(candCore))) bonus = 5_000;
                int score = bonus - Math.abs(i - currentIndex);
                if (score > bestScore) {
                    bestScore = score;
                    bestIdx = i;
                }
            }
            if (bestIdx >= 0) return bestIdx;
        }

        if (targetCore.length() >= 2) {
            int fuzzyBest = -1;
            int fuzzyScore = Integer.MIN_VALUE;
            for (int i = 0; i < newChapters.size(); i++) {
                String candCore = stripChapterNumberPrefix(newChapters.get(i).title());
                if (candCore.length() < 2) continue;
                int matchBonus = -1;
                if (candCore.equals(targetCore)) matchBonus = 10_000;
                else if (candCore.contains(targetCore) || targetCore.contains(candCore)) matchBonus = 5_000;
                if (matchBonus < 0) continue;
                int score = matchBonus - Math.abs(i - currentIndex);
                if (score > fuzzyScore) {
                    fuzzyScore = score;
                    fuzzyBest = i;
                }
            }
            if (fuzzyBest >= 0) return fuzzyBest;
        }

        return fallback;
    }

    /** 按 ruleBookInfo.coverUrl → fallbackCoverUrl → og:image 顺序提取并解析详情页封面 URL。 */
    public static String extractBookInfoCoverUrl(RuleEngine.Page page, LegadoSource src,
                                                 String baseUrl, String fallbackCoverUrl) {
        return extractBookInfoCoverUrl(page, src, baseUrl, fallbackCoverUrl, null);
    }

    public static String extractBookInfoCoverUrl(RuleEngine.Page page, LegadoSource src,
                                                 String baseUrl, String fallbackCoverUrl,
                                                 LegadoJsRuntime.EvalContext jsCtx) {
        String coverRule = src == null ? "" : src.bookInfo().coverUrl();
        String cover = extractCoverUrl(page, coverRule, baseUrl, jsCtx);
        if (!cover.isBlank()) return cover;

        if (fallbackCoverUrl != null && !fallbackCoverUrl.isBlank()) {
            String fallback = OnlineUrl.resolveCoverUrl(baseUrl, fallbackCoverUrl);
            if (!fallback.isBlank()) return fallback;
        }

        return extractCoverUrl(page, "[property=\"og:image\"]@content", baseUrl, null);
    }

    /** 按单条封面规则从页面或条目片段中提取并归一化绝对 http(s) URL，失败返回空串。 */
    public static String extractCoverUrl(RuleEngine.Page page, String rule, String baseUrl) {
        return extractCoverUrl(page, rule, baseUrl, null);
    }

    public static String extractCoverUrl(RuleEngine.Page page, String rule, String baseUrl,
                                         LegadoJsRuntime.EvalContext jsCtx) {
        if (page == null || rule == null || rule.isBlank()) return "";
        String raw = RuleEngine.eval(page, rule, jsCtx);
        return OnlineUrl.resolveCoverUrl(baseUrl, raw);
    }

    /**
     * 抓一章正文，返回净化后的纯文本（已按段落换行）。
     */
    public static String fetchChapter(LegadoSource src, Chapter chapter) throws IOException {
        if (src != null && src.isModSource()) {
            ModBookSource mod = ModBookSourceRegistry.getByKey(src.sourceKey());
            if (mod == null) {
                throw new IOException("模组书源未注册或已卸载: " + src.name());
            }
            try {
                String raw = mod.fetchChapter(chapter.url());
                if (raw == null || raw.isBlank()) throw new IOException("模组书源返回空正文");
                if (raw.length() > MAX_CHAPTER_BYTES) throw new IOException("单章内容超过上限");
                String normalized = normalizeParagraphs(raw);
                SourceDiagnostics.recordSuccess(src.sourceKey());
                return normalized;
            } catch (IOException e) {
                SourceDiagnostics.recordFailure(src.sourceKey(), src.name(), SourceDiagnostics.Stage.CHAPTER, e);
                throw e;
            } catch (Throwable t) {
                IOException ioe = new IOException("模组书源拉取正文异常: " + t.getMessage(), t);
                SourceDiagnostics.recordFailure(src.sourceKey(), src.name(), SourceDiagnostics.Stage.CHAPTER, ioe);
                throw ioe;
            }
        }
        StringBuilder text = new StringBuilder();
        String url = sanitizeRequestUrl(chapter.url());
        int pages = 0;
        try {
            while (url != null && !url.isBlank() && pages < MAX_NEXT_PAGES) {
                OnlineHttpClient.Response resp = fetchWithSource(src, url);
                if (resp.status() >= 400) {
                    throw new SourceDiagnostics.HttpStatusException(resp.status(), resp.url());
                }
                RuleEngine.Page page = buildPage(resp.body(), resp.url());
                String jsBaseUrl = LegadoJsRuntime.findUrlOptionComma(url) > 0 ? url : resp.url();
                LegadoJsRuntime.EvalContext jsCtx = buildBookJsContext(src, jsBaseUrl);

                String rule = src.content().content();
                if (rule.isBlank()) rule = "id.content@text||class.content@text||tag.article@text||body@text";
                String chunk = RuleEngine.eval(page, rule, jsCtx);
                if (chunk == null || chunk.isBlank()) throw new IOException("正文规则没有取到内容");
                if (chunk.length() > MAX_CHAPTER_BYTES) throw new IOException("单章内容超过上限");
                if (looksLikeHtmlRule(rule, chunk)) {
                    chunk = com.mcphone.addon.onlinereader.data.rule.html.HtmlParser.parse(chunk).text();
                }
                if (!src.content().replaceRegex().isBlank()) {
                    var subs = com.mcphone.addon.onlinereader.data.rule.RuleParts
                            .stripSubstitutions(src.content().replaceRegex()).subs();
                    if (!subs.isEmpty()) {
                        chunk = com.mcphone.addon.onlinereader.data.rule.RuleParts.applySubstitutions(chunk, subs);
                    }
                }

                if (text.length() > 0) text.append('\n');
                text.append(normalizeParagraphs(chunk));

                String nextRule = src.content().nextContentUrl();
                String nextRaw = nextRule.isBlank() ? null : firstNonBlank(RuleEngine.eval(page, nextRule, jsCtx));
                url = nextRaw == null ? null : OnlineSearch.normalizeSingleBookUrl(resp.url(), nextRaw);
                pages++;
            }
            SourceDiagnostics.recordSuccess(src.sourceKey());
            return text.toString();
        } catch (IOException e) {
            SourceDiagnostics.recordFailure(src.sourceKey(), src.name(), SourceDiagnostics.Stage.CHAPTER, e);
            throw e;
        }
    }

    /**
     * 尝试获取单章原生音频资源（支持 {@link ModBookSource#fetchChapterAudio(String)} 与 Legado 有声书源 {@code bookSourceType == 1}）。
     * <p>普通文字书源若不提供原生音频则返回 {@code null}，由播放器自动回退至 TTS 朗读。</p>
     */
    public static ChapterAudio fetchChapterAudio(LegadoSource src, Chapter chapter) throws IOException {
        if (src == null || chapter == null) return null;
        if (src.isModSource()) {
            ModBookSource mod = ModBookSourceRegistry.getByKey(src.sourceKey());
            if (mod == null) {
                if (src.isAudioSource()) {
                    throw new IOException("模组有声书源未注册或已卸载: " + src.name());
                }
                return null;
            }
            try {
                ModBookSource.AudioResource res = mod.fetchChapterAudio(chapter.url());
                if (res == null || !res.hasContent()) {
                    if (src.isAudioSource()) {
                        throw new IOException("有声书源未返回可播放音频");
                    }
                    return null;
                }
                SourceDiagnostics.recordSuccess(src.sourceKey());
                return new ChapterAudio(res.audioUrl(), res.audioBytes(), res.format(),
                        res.headers(), res.transcript(), res.sampleRate(), res.channels());
            } catch (IOException e) {
                if (src.isAudioSource()) {
                    SourceDiagnostics.recordFailure(src.sourceKey(), src.name(), SourceDiagnostics.Stage.CHAPTER, e);
                    throw e;
                }
                OnlineReaderAddon.warn("模组书源原生听书拉取失败（已回退 TTS）{} ({}): {}",
                        src.name(), chapter.url(), e.getMessage());
                return null;
            } catch (Throwable t) {
                if (src.isAudioSource()) {
                    IOException ioe = new IOException("拉取有声章节异常: " + t.getMessage(), t);
                    SourceDiagnostics.recordFailure(src.sourceKey(), src.name(), SourceDiagnostics.Stage.CHAPTER, ioe);
                    throw ioe;
                }
                OnlineReaderAddon.warn("模组书源原生听书异常（已回退 TTS）{} ({}): {}",
                        src.name(), chapter.url(), t.toString());
                return null;
            }
        }

        if (!src.isAudioSource()) {
            return null;
        }

        // Legado 有声书源（bookSourceType == 1）：解析 ruleContent.content 拿到音频直链 URL
        String url = sanitizeRequestUrl(chapter.url());
        Map<String, String> hdrs = LegadoJsRuntime.parseHeaderMap(resolveSourceHeader(src, url));
        String contentRule = src.content().content();
        if (contentRule == null || contentRule.isBlank()) {
            if (looksLikeDirectAudioUrl(url)) {
                SourceDiagnostics.recordSuccess(src.sourceKey());
                return new ChapterAudio(url, new byte[0], "", hdrs, "", 24000, 1);
            }
            throw new IOException("有声书源缺少 ruleContent.content 规则");
        }
        try {
            OnlineHttpClient.Response resp = fetchWithSource(src, url);
            if (resp.status() >= 400) {
                throw new SourceDiagnostics.HttpStatusException(resp.status(), resp.url());
            }
            RuleEngine.Page page = buildPage(resp.body(), resp.url());
            String jsBaseUrl = LegadoJsRuntime.findUrlOptionComma(url) > 0 ? url : resp.url();
            LegadoJsRuntime.EvalContext jsCtx = buildBookJsContext(src, jsBaseUrl);
            String rawAudio = RuleEngine.eval(page, contentRule, jsCtx);
            String resolved = extractFirstAudioUrl(resp.url(), rawAudio);
            if (resolved.isBlank()) {
                throw new IOException("有声书源未解析出有效音频直链");
            }
            SourceDiagnostics.recordSuccess(src.sourceKey());
            return new ChapterAudio(resolved, new byte[0], "", hdrs, "", 24000, 1);
        } catch (IOException e) {
            SourceDiagnostics.recordFailure(src.sourceKey(), src.name(), SourceDiagnostics.Stage.CHAPTER, e);
            throw e;
        }
    }

    private static boolean looksLikeDirectAudioUrl(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        if (q >= 0) lower = lower.substring(0, q);
        return lower.endsWith(".wav") || lower.endsWith(".ogg") || lower.endsWith(".mp3")
                || lower.endsWith(".m4a") || lower.endsWith(".aac") || lower.endsWith(".flac");
    }

    private static String extractFirstAudioUrl(String baseUrl, String raw) {
        if (raw == null || raw.isBlank()) return "";
        for (String line : raw.replace("\r\n", "\n").split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            // 若带 Legado UrlOption（如 url,{"headers":...}），剥离选项部分取纯 URL
            int optIdx = LegadoJsRuntime.findUrlOptionComma(t);
            if (optIdx > 0) t = t.substring(0, optIdx).trim();
            String resolved = OnlineSearch.normalizeSingleBookUrl(baseUrl, t);
            if (resolved.startsWith("http://") || resolved.startsWith("https://")) {
                return resolved;
            }
        }
        return "";
    }

    private static boolean looksLikeHtmlRule(String rule, String chunk) {
        if (chunk.indexOf('<') < 0 || chunk.indexOf('>') < 0) return false;
        String lower = rule.toLowerCase(Locale.ROOT);
        return lower.contains("@html") || lower.contains("@innerhtml") || lower.contains("@outerhtml")
                || chunk.contains("<p") || chunk.contains("<br") || chunk.contains("<div");
    }

    private static String firstNonBlank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    public static String normalizeParagraphs(String raw) {
        String[] lines = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        StringBuilder sb = new StringBuilder(raw.length());
        for (String line : lines) {
            String cleaned = line.replace("&nbsp;", " ")
                                 .replace("　", " ")
                                 .replaceAll("[\\u200B\\u200C\\u200D\\uFEFF]", "")
                                 .strip();
            if (cleaned.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(cleaned);
        }
        return sb.toString();
    }

    // ============================================================
    //  磁盘缓存（按书源隔离章节）
    // ============================================================

    /** 一本书的缓存目录：{@code config/mcphone-online-reader/books/<源key哈希>/<详情哈希>} */
    public static Path dirOf(String sourceKey, String detailUrl) {
        return AppPaths.books().resolve(hash8(sourceKey)).resolve(hash8(detailUrl));
    }

    public static List<Chapter> loadToc(Path dir) {
        Path f = dir.resolve("toc.txt");
        if (!Files.isRegularFile(f)) return List.of();
        try {
            List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8);
            List<Chapter> out = new ArrayList<>(lines.size() / 2);
            for (int i = 0; i + 1 < lines.size(); i += 2) {
                String titleLine = lines.get(i);
                int tab = titleLine.indexOf('\t');
                String title;
                String volume;
                if (tab >= 0) {
                    title = decodeLine(titleLine.substring(0, tab));
                    volume = decodeLine(titleLine.substring(tab + 1));
                } else {
                    title = decodeLine(titleLine);
                    volume = "";
                }
                out.add(new Chapter(title, decodeLine(lines.get(i + 1)), volume));
            }
            return out;
        } catch (IOException e) {
            OnlineReaderAddon.warn("读在线书目录缓存失败 {}: {}", f, e.toString());
            return List.of();
        }
    }

    public static void saveToc(Path dir, List<Chapter> chapters) {
        try {
            AtomicWrite.replace(dir.resolve("toc.txt"), w -> {
                for (Chapter c : chapters) {
                    w.write(encodeLine(c.title()));
                    if (c.hasVolume()) {
                        w.write('\t');
                        w.write(encodeLine(c.volume()));
                    }
                    w.write('\n');
                    w.write(encodeLine(c.url()));
                    w.write('\n');
                }
            });
        } catch (IOException e) {
            OnlineReaderAddon.warn("写在线书目录缓存失败: {}", e.toString());
        }
    }

    /** 计算指定书源的章节缓存文件路径：{@code chapters/<sourceHash>/00001.txt}（无源键时回退旧路径）。 */
    public static Path chapterFile(Path dir, String sourceKey, int index) {
        if (sourceKey != null && !sourceKey.isBlank()) {
            return dir.resolve("chapters").resolve(hash8(sourceKey))
                    .resolve(String.format("%05d.txt", index));
        }
        return dir.resolve(chapterFileName(index));
    }

    /** 按书源读取缓存章节；仅当 sourceKey 为空或与旧目录原始源匹配时才回退旧版 {@code chapters/00001.txt}。 */
    public static String loadChapter(Path dir, String sourceKey, int index) {
        if (dir == null) return null;
        String text = readChapterFile(chapterFile(dir, sourceKey, index));
        if (text != null) return text;
        if (sourceKey != null && !sourceKey.isBlank() && isLegacyOriginalSource(dir, sourceKey)) {
            return readChapterFile(dir.resolve(chapterFileName(index)));
        }
        return null;
    }

    /** 兼容旧 2 参调用：自动读取 {@code meta.json} 中的当前激活源，实现无感按源隔离。 */
    public static String loadChapter(Path dir, int index) {
        if (dir == null) return null;
        String activeKey = BookStore.loadMeta(dir).activeSourceKey();
        return loadChapter(dir, activeKey, index);
    }

    public static void saveChapter(Path dir, String sourceKey, int index, String text) {
        if (dir == null) return;
        try {
            Path target = chapterFile(dir, sourceKey, index);
            AtomicWrite.replace(target, w -> w.write(text));
        } catch (IOException e) {
            OnlineReaderAddon.warn("缓存章节失败: {}", e.toString());
        }
    }

    public static void saveChapter(Path dir, int index, String text) {
        if (dir == null) return;
        String activeKey = BookStore.loadMeta(dir).activeSourceKey();
        saveChapter(dir, activeKey, index, text);
    }

    public static void deleteChapter(Path dir, String sourceKey, int index) {
        if (dir == null) return;
        try {
            Files.deleteIfExists(chapterFile(dir, sourceKey, index));
            if (sourceKey == null || sourceKey.isBlank() || isLegacyOriginalSource(dir, sourceKey)) {
                Files.deleteIfExists(dir.resolve(chapterFileName(index)));
            }
        } catch (IOException ignored) {
        }
    }

    /** 删除单章本地缓存（阅读页「刷新本章」时调用）。 */
    public static void deleteChapter(Path dir, int index) {
        if (dir == null) return;
        String activeKey = BookStore.loadMeta(dir).activeSourceKey();
        deleteChapter(dir, activeKey, index);
    }

    private static String readChapterFile(Path f) {
        if (f == null || !Files.isRegularFile(f)) return null;
        try {
            long size = Files.size(f);
            if (size > MAX_CHAPTER_BYTES) return null;
            return Files.readString(f, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean isLegacyOriginalSource(Path dir, String sourceKey) {
        Path parent = dir.getParent();
        if (parent == null || parent.getFileName() == null) return false;
        return parent.getFileName().toString().equals(hash8(sourceKey));
    }

    /** 文件名补零到 5 位：排序即章序，也避开 ResourceLocation 的大小写麻烦 */
    public static String chapterFileName(int index) {
        return String.format("chapters/%05d.txt", index);
    }

    /** 短哈希做目录名。 */
    public static String hash8(String s) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(d, 0, 8);
        } catch (Exception never) {
            return Integer.toHexString(s.hashCode());
        }
    }

    // ============================================================
    //  章节标题规范化与章号解析
    // ============================================================

    static String normalizeChapterTitle(String title) {
        if (title == null) return "";
        String half = BookIdentity.toHalfWidth(title).trim();
        return CHAPTER_STRIP_NOISE.matcher(half).replaceAll("").toLowerCase(Locale.ROOT);
    }

    static int parseChapterNumber(String title) {
        if (title == null || title.isBlank()) return -1;
        String half = BookIdentity.toHalfWidth(title).trim();

        // 优先匹配章/节/回/话/幕与英文 Chapter，避免被前置「第一卷」误抢章号
        Matcher m = CHAPTER_NUM_PRIMARY.matcher(half);
        if (m.find()) {
            String g1 = m.group(1);
            String g2 = m.group(2);
            if (g1 != null) return parseArabicOrChineseInt(g1);
            if (g2 != null) return parseArabicOrChineseInt(g2);
        }

        String withoutVol = VOLUME_PREFIX.matcher(half).replaceFirst("").trim();
        Matcher lead = LEADING_NUMBER.matcher(withoutVol);
        if (lead.find()) {
            return parseArabicOrChineseInt(lead.group(1));
        }
        return -1;
    }

    static String stripChapterNumberPrefix(String title) {
        if (title == null || title.isBlank()) return "";
        String half = BookIdentity.toHalfWidth(title).trim();
        String stripped = VOLUME_PREFIX.matcher(half).replaceAll("").trim();
        stripped = CHAPTER_NUM_PRIMARY.matcher(stripped).replaceFirst("").trim();
        stripped = LEADING_NUMBER.matcher(stripped).replaceFirst("").trim();
        stripped = SPECIAL_PREFIX.matcher(stripped).replaceFirst("").trim();
        return CHAPTER_STRIP_NOISE.matcher(stripped).replaceAll("").toLowerCase(Locale.ROOT);
    }

    private static int parseArabicOrChineseInt(String token) {
        if (token == null || token.isEmpty()) return -1;
        try {
            if (Character.isDigit(token.charAt(0))) {
                return Integer.parseInt(token);
            }
        } catch (NumberFormatException ignored) {
            return -1;
        }
        // 解析中文数字（如 十二=12、一百零五=105、两千三百四十五=2345）
        int total = 0;
        int section = 0;
        int number = 0;
        boolean sawAny = false;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            int digit = chineseDigit(c);
            if (digit >= 0) {
                number = digit;
                sawAny = true;
            } else {
                int unit = chineseUnit(c);
                if (unit < 0) return -1;
                sawAny = true;
                if (unit == 10_000) {
                    section = (section + number) * unit;
                    total += section;
                    section = 0;
                    number = 0;
                } else {
                    if (number == 0 && unit == 10 && section == 0 && total == 0) {
                        number = 1; // "十二" -> 1*10 + 2
                    }
                    section += number * unit;
                    number = 0;
                }
            }
        }
        return sawAny ? total + section + number : -1;
    }

    private static int chineseDigit(char c) {
        return switch (c) {
            case '零', '〇' -> 0;
            case '一' -> 1;
            case '二', '两' -> 2;
            case '三' -> 3;
            case '四' -> 4;
            case '五' -> 5;
            case '六' -> 6;
            case '七' -> 7;
            case '八' -> 8;
            case '九' -> 9;
            default -> -1;
        };
    }

    private static int chineseUnit(char c) {
        return switch (c) {
            case '十' -> 10;
            case '百' -> 100;
            case '千' -> 1000;
            case '万' -> 10_000;
            default -> -1;
        };
    }

    private static String encodeLine(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' || c == '\n' || c == '\r' || c == '\t') sb.append('%').append(String.format("%02X", (int) c));
            else sb.append(c);
        }
        return sb.toString();
    }

    private static String decodeLine(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                try {
                    sb.append((char) Integer.parseInt(s.substring(i + 1, i + 3), 16));
                    i += 2;
                } catch (NumberFormatException bad) {
                    sb.append(c);
                }
            } else sb.append(c);
        }
        return sb.toString();
    }
}
