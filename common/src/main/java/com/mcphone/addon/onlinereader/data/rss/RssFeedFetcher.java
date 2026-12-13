package com.mcphone.addon.onlinereader.data.rss;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.data.OnlineBook;
import com.mcphone.addon.onlinereader.data.OnlineHttpClient;
import com.mcphone.addon.onlinereader.data.SourceDiagnostics;
import com.mcphone.addon.onlinereader.data.rule.LegadoJsRuntime;
import com.mcphone.addon.onlinereader.data.rule.OnlineUrl;
import com.mcphone.addon.onlinereader.data.rule.RuleEngine;
import com.mcphone.addon.onlinereader.data.rule.html.HtmlElement;
import com.mcphone.addon.onlinereader.data.rule.html.HtmlParser;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 订阅源文章列表与正文抓取器：
 * <ul>
 *   <li>支持标准 RSS 2.0 ({@code <rss>/<channel>/<item>}) 与 Atom ({@code <feed>/<entry>})；</li>
 *   <li>支持 Legado 规则抓取（CSS / XPath / JSONPath + {@code <js>}/{@code @js:} 沙箱脚本 + {@code jsLib}）。</li>
 * </ul>
 */
public final class RssFeedFetcher {

    private static final Gson GSON = new Gson();
    private static final int MAX_ARTICLES = 200;

    public record ArticleBody(String text, String rawHtml, List<LegadoImportLink.Parsed> importLinks) {
        public ArticleBody {
            text = text == null ? "" : text;
            rawHtml = rawHtml == null ? "" : rawHtml;
            importLinks = importLinks == null ? List.of() : List.copyOf(importLinks);
        }
    }

    private RssFeedFetcher() {}

    /** 构建与订阅源绑定的 JS 执行上下文（启用源变量持久化与可选 Toast 回调）。 */
    public static LegadoJsRuntime.EvalContext contextFor(RssSource source, String baseUrl, Consumer<String> toastSink) {
        return contextFor(source, baseUrl, "", "", toastSink);
    }

    public static LegadoJsRuntime.EvalContext contextFor(RssSource source, String baseUrl,
                                                         String articleTitle, String articleSort,
                                                         Consumer<String> toastSink) {
        if (source == null) return LegadoJsRuntime.EvalContext.simple(baseUrl);
        return new LegadoJsRuntime.EvalContext(
                source.sourceKey(),
                source.url(),
                source.name(),
                (baseUrl == null || baseUrl.isBlank()) ? source.url() : baseUrl,
                source.header(),
                source.jsLib(),
                source.sortUrl(),
                articleTitle,
                articleSort,
                new LinkedHashMap<>(),
                RssSourceLibrary.VARIABLE_STORE,
                toastSink
        );
    }

    /** 拉取订阅源文章列表（必须在后台线程调用）。 */
    public static List<RssArticle> fetchArticles(RssSource source, String sortUrl, Consumer<String> toastSink)
            throws IOException {
        if (source == null) return List.of();
        String targetUrl = (sortUrl == null || sortUrl.isBlank()) ? source.url() : sortUrl.trim();
        LegadoJsRuntime.EvalContext ctx = contextFor(source, targetUrl, toastSink);

        // 若目标 URL 含 {{...}} 模板，先展开
        if (source.enableJs() && targetUrl.contains("{{")) {
            targetUrl = LegadoJsRuntime.evalTemplate(targetUrl, "", ctx);
        }

        // 支持 data: URI（如 lyc.json 的 "data:;base64,qq,{\"type\":\"sy\"}"）
        String body = "";
        String finalUrl = targetUrl;
        if (targetUrl.toLowerCase(Locale.ROOT).startsWith("data:")) {
            body = decodeDataUri(targetUrl);
        } else {
            try {
                OnlineHttpClient.Response resp = LegadoJsRuntime.fetchLegadoUrl(targetUrl, source.header());
                if (resp.url() != null && !resp.url().isBlank()) finalUrl = resp.url();
                if (resp.status() >= 400 && (!source.enableJs() || !source.usesJs())) {
                    throw new SourceDiagnostics.HttpStatusException(resp.status(), finalUrl);
                }
                body = resp.body() == null ? "" : resp.body();
            } catch (IOException e) {
                if (!source.enableJs() || !source.usesJs()) {
                    SourceDiagnostics.recordFailure(source.sourceKey(), source.name(),
                            SourceDiagnostics.Stage.RSS_FEED, e);
                    throw e;
                }
                OnlineReaderAddon.warn("订阅源主链接请求失败，将尝试由 JS 规则继续执行 {}: {}", targetUrl, e.toString());
            }
        }

        List<RssArticle> parsed = parseArticles(source, body, finalUrl, toastSink);
        if (!parsed.isEmpty()) {
            SourceDiagnostics.recordSuccess(source.sourceKey());
        }
        return parsed;
    }

    private static String decodeDataUri(String uri) {
        String s = uri == null ? "" : uri.trim();
        // 剥离尾部 Legado UrlOption ",{\"type\":\"...\"}"
        int opt = s.indexOf(",{");
        if (opt > 0 && s.endsWith("}")) s = s.substring(0, opt);
        int comma = s.indexOf(',');
        if (comma < 0) return "";
        String meta = s.substring(0, comma).toLowerCase(Locale.ROOT);
        String payload = s.substring(comma + 1).trim();
        if (meta.contains(";base64")) {
            try {
                byte[] decoded = java.util.Base64.getDecoder().decode(payload);
                return new String(decoded, java.nio.charset.StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ignored) {
                return payload;
            }
        }
        return payload;
    }

    /** 纯离线解析文章列表（便于无头单测，不发网络请求）。 */
    public static List<RssArticle> parseArticles(RssSource source, String body, String baseUrl,
                                                 Consumer<String> toastSink) {
        if (source == null) return List.of();
        String srcBody = body == null ? "" : body;
        String url = (baseUrl == null || baseUrl.isBlank()) ? source.url() : baseUrl;

        // 1. 标准 RSS / Atom XML 优先（当未配置自定义 ruleArticles 或响应明确是 RSS/Atom XML）
        if (source.ruleArticles().isBlank() && looksLikeStandardFeed(srcBody)) {
            List<RssArticle> xmlList = parseStandardFeedXml(source, srcBody, url);
            if (!xmlList.isEmpty()) return xmlList;
        }

        // 2. Legado 规则解析（CSS / XPath / JSONPath / <js> / @js:）
        if (!source.ruleArticles().isBlank()) {
            LegadoJsRuntime.EvalContext jsCtx = source.enableJs() ? contextFor(source, url, toastSink) : null;
            RuleEngine.Page page = looksLikeJson(srcBody) || startsWithJs(source.ruleArticles())
                    ? RuleEngine.Page.ofJson(srcBody, url)
                    : RuleEngine.Page.ofHtml(srcBody, url);
            List<Object> items = RuleEngine.evalList(page, source.ruleArticles(), jsCtx);
            List<RssArticle> out = new ArrayList<>();
            for (Object item : items) {
                if (out.size() >= MAX_ARTICLES) break;
                RssArticle art = extractArticle(source, item, url, jsCtx);
                if (art != null) out.add(art);
            }
            if (!out.isEmpty()) return out;
        }

        // 3. 兜底：若响应本身是标准 RSS/Atom
        if (looksLikeStandardFeed(srcBody)) {
            return parseStandardFeedXml(source, srcBody, url);
        }
        return List.of();
    }

    /** 拉取单篇文章正文并提取文中可一键导入的 legado:// 或 .json 链接。 */
    public static ArticleBody fetchContent(RssSource source, RssArticle article, Consumer<String> toastSink)
            throws IOException {
        return fetchContent(source, article, "", toastSink);
    }

    /** 拉取单篇文章正文（支持传入当前分类名以注入 {@code rssArticle.sort}）。 */
    public static ArticleBody fetchContent(RssSource source, RssArticle article, String articleSort,
                                           Consumer<String> toastSink) throws IOException {
        if (article == null) return new ArticleBody("", "", List.of());
        // 情形 1：条目自带正文或描述，且源没有 ruleContent 规则
        String inlineHtml = !article.content().isBlank() ? article.content() : article.description();
        boolean isDataLink = article.link().toLowerCase(Locale.ROOT).startsWith("data:");
        boolean fetchable = article.hasWebUrl() || isDataLink;
        if (source == null || source.ruleContent().isBlank() || !fetchable) {
            if (!inlineHtml.isBlank()) {
                return buildBody(inlineHtml, article.link());
            }
            if (!article.hasWebUrl()) {
                return new ArticleBody(article.title(), "", LegadoImportLink.extractFromText(article.link()));
            }
        }

        // 情形 2：请求文章链接并用 ruleContent 提取正文
        String url = article.link();
        String html = "";
        String finalUrl = url;
        if (isDataLink) {
            html = decodeDataUri(url);
        } else if (article.hasWebUrl()) {
            try {
                OnlineHttpClient.Response resp = LegadoJsRuntime.fetchLegadoUrl(url, source != null ? source.header() : "");
                finalUrl = (resp.url() == null || resp.url().isBlank()) ? url : resp.url();
                if (resp.status() >= 400) {
                    throw new SourceDiagnostics.HttpStatusException(resp.status(), finalUrl);
                }
                html = resp.body() == null ? "" : resp.body();
            } catch (IOException e) {
                if (source != null) {
                    SourceDiagnostics.recordFailure(source.sourceKey(), source.name(),
                            SourceDiagnostics.Stage.RSS_ARTICLE, e);
                }
                throw e;
            }
        }
        ArticleBody result = parseContent(source, html, finalUrl, article.title(),
                articleSort == null ? "" : articleSort, inlineHtml, toastSink);
        if (source != null) {
            SourceDiagnostics.recordSuccess(source.sourceKey());
        }
        return result;
    }

    /** 纯离线解析文章正文。 */
    public static ArticleBody parseContent(RssSource source, String html, String baseUrl,
                                           String fallbackDescription, Consumer<String> toastSink) {
        return parseContent(source, html, baseUrl, "", "", fallbackDescription, toastSink);
    }

    public static ArticleBody parseContent(RssSource source, String html, String baseUrl,
                                           String articleTitle, String articleSort,
                                           String fallbackDescription, Consumer<String> toastSink) {
        String raw = html == null ? "" : html;
        String extracted = "";
        if (source != null && !source.ruleContent().isBlank()) {
            LegadoJsRuntime.EvalContext jsCtx = source.enableJs()
                    ? contextFor(source, baseUrl, articleTitle, articleSort, toastSink) : null;
            RuleEngine.Page page = looksLikeJson(raw) || startsWithJs(source.ruleContent())
                    ? RuleEngine.Page.ofJson(raw, baseUrl)
                    : RuleEngine.Page.ofHtml(raw, baseUrl);
            extracted = RuleEngine.eval(page, source.ruleContent(), jsCtx);
        } else if (!raw.isBlank()) {
            RuleEngine.Page page = RuleEngine.Page.ofHtml(raw, baseUrl);
            extracted = RuleEngine.eval(page, "tag.article@html||id.content@html||class.content@html||tag.main@html||body@html");
        }
        if (extracted == null || extracted.isBlank()) {
            extracted = fallbackDescription == null ? "" : fallbackDescription;
        }
        return buildBody(extracted, raw);
    }

    private static ArticleBody buildBody(String extractedHtmlOrText, String extraScanSource) {
        String rawHtml = extractedHtmlOrText == null ? "" : extractedHtmlOrText;
        String cleanText;
        if (rawHtml.indexOf('<') >= 0 && rawHtml.indexOf('>') >= 0) {
            cleanText = HtmlParser.parse(rawHtml).text();
        } else {
            cleanText = rawHtml;
        }
        cleanText = OnlineBook.normalizeParagraphs(cleanText);

        List<LegadoImportLink.Parsed> links = new ArrayList<>(LegadoImportLink.extractFromText(rawHtml));
        if (extraScanSource != null && !extraScanSource.isBlank() && !extraScanSource.equals(rawHtml)) {
            for (LegadoImportLink.Parsed p : LegadoImportLink.extractFromText(extraScanSource)) {
                boolean dup = false;
                for (LegadoImportLink.Parsed e : links) {
                    if (e.targetUrl().equals(p.targetUrl())) { dup = true; break; }
                }
                if (!dup) links.add(p);
            }
        }
        return new ArticleBody(cleanText, rawHtml, links);
    }

    private static RssArticle extractArticle(RssSource source, Object item, String baseUrl,
                                             LegadoJsRuntime.EvalContext jsCtx) {
        RuleEngine.Page itemPage = null;
        JsonObject itemJson = null;
        if (item instanceof HtmlElement el) {
            itemPage = new RuleEngine.Page(el, baseUrl, el.outerHtml());
        } else if (item instanceof JsonElement je) {
            if (je.isJsonObject()) itemJson = je.getAsJsonObject();
            itemPage = RuleEngine.Page.ofJson(je.toString(), baseUrl);
        } else if (item instanceof Map<?, ?> map) {
            JsonElement je = GSON.toJsonTree(map);
            if (je != null && je.isJsonObject()) itemJson = je.getAsJsonObject();
            if (needsPageForFields(source)) {
                itemPage = RuleEngine.Page.ofJson(je != null ? je.toString() : "{}", baseUrl);
            }
        } else {
            String s = LegadoJsRuntime.stringify(item);
            if (s.isBlank()) return null;
            itemPage = RuleEngine.Page.ofHtml(s, baseUrl);
        }

        String title = evalField(itemPage, itemJson, source.ruleTitle(), jsCtx, "title", "name");
        String link = evalField(itemPage, itemJson, source.ruleLink(), jsCtx, "link", "url", "href");
        String pubDate = evalField(itemPage, itemJson, source.rulePubDate(), jsCtx, "pubDate", "date", "time", "updated");
        String desc = evalField(itemPage, itemJson, source.ruleDescription(), jsCtx, "description", "summary", "intro", "content");
        String image = evalField(itemPage, itemJson, source.ruleImage(), jsCtx, "image", "cover", "img");

        // HTML 元素条目的通用兜底
        if (title.isBlank() && item instanceof HtmlElement el) {
            title = RuleEngine.eval(itemPage, "tag.a@text||text");
        }
        if (link.isBlank() && item instanceof HtmlElement el) {
            link = RuleEngine.eval(itemPage, "tag.a@href||href");
        }

        // 如果链接本身是 @js: 表达式（如 lyc.json 下载条目），展开之
        if (link.startsWith("@js:") && jsCtx != null) {
            link = LegadoJsRuntime.evalToString(link.substring(4), "", jsCtx).trim();
        }
        if (!link.isBlank() && !link.toLowerCase(Locale.ROOT).startsWith("legado://")
                && !link.toLowerCase(Locale.ROOT).startsWith("data:")) {
            link = OnlineUrl.abs(baseUrl, link);
        }
        if (!image.isBlank()) {
            image = OnlineUrl.abs(baseUrl, image);
        }
        if (title.isBlank()) return null;

        return new RssArticle(source.sourceKey(), source.name(), title, link, pubDate, desc, image, "");
    }

    private static String evalField(RuleEngine.Page itemPage, JsonObject itemJson, String rule,
                                    LegadoJsRuntime.EvalContext jsCtx, String... fallbackJsonKeys) {
        if (rule != null && !rule.isBlank()) {
            String trimmed = rule.trim();
            // Legado 订阅源对 JS 返回的对象数组常直接写裸字段名（如 ruleTitle="n" / ruleLink="u"）
            if (itemJson != null && isSimpleJsonKey(trimmed)) {
                if (itemJson.has(trimmed)) {
                    JsonElement el = itemJson.get(trimmed);
                    if (el != null && !el.isJsonNull()) {
                        return (el.isJsonPrimitive() ? el.getAsString() : el.toString()).trim();
                    }
                }
                return "";
            }
            if (itemPage != null) {
                String v = RuleEngine.eval(itemPage, trimmed, jsCtx);
                if (!v.isBlank()) return v.trim();
            }
        }
        if (itemJson != null && fallbackJsonKeys != null) {
            for (String k : fallbackJsonKeys) {
                if (itemJson.has(k) && !itemJson.get(k).isJsonNull()) {
                    JsonElement el = itemJson.get(k);
                    String v = el.isJsonPrimitive() ? el.getAsString() : el.toString();
                    if (!v.isBlank()) return v.trim();
                }
            }
        }
        return "";
    }

    private static boolean needsPageForFields(RssSource s) {
        return !isEmptyOrSimpleKey(s.ruleTitle())
                || !isEmptyOrSimpleKey(s.ruleLink())
                || !isEmptyOrSimpleKey(s.rulePubDate())
                || !isEmptyOrSimpleKey(s.ruleDescription())
                || !isEmptyOrSimpleKey(s.ruleImage());
    }

    private static boolean isEmptyOrSimpleKey(String rule) {
        return rule == null || rule.isBlank() || isSimpleJsonKey(rule.trim());
    }

    private static boolean looksLikeJson(String text) {
        if (text == null || text.isEmpty()) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || c == '\uFEFF') continue;
            return c == '{' || c == '[';
        }
        return false;
    }

    private static boolean startsWithJs(String rule) {
        if (rule == null || rule.isBlank()) return false;
        String t = rule.trim().toLowerCase(Locale.ROOT);
        return t.startsWith("@js:") || t.startsWith("<js>");
    }

    private static boolean isSimpleJsonKey(String s) {
        if (s.isEmpty() || s.length() > 32) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '_')) return false;
        }
        return true;
    }

    // =========================================================================
    //  标准 RSS 2.0 / Atom XML 解析（禁用 XXE）
    // =========================================================================

    public static boolean looksLikeStandardFeed(String text) {
        if (text == null || text.isBlank()) return false;
        String head = text.substring(0, Math.min(text.length(), 1024)).toLowerCase(Locale.ROOT);
        return head.contains("<rss") || head.contains("<feed") || head.contains("<rdf:rdf");
    }

    public static String extractFeedTitle(String xml) {
        Document doc = parseXmlSafe(xml);
        if (doc == null) return "";
        Element root = doc.getDocumentElement();
        if (root == null) return "";
        String rootName = localName(root);
        if ("rss".equals(rootName)) {
            Element channel = firstChild(root, "channel");
            if (channel != null) return childText(channel, "title");
        }
        return childText(root, "title");
    }

    public static List<RssArticle> parseStandardFeedXml(RssSource source, String xml, String baseUrl) {
        Document doc = parseXmlSafe(xml);
        if (doc == null) return List.of();
        Element root = doc.getDocumentElement();
        if (root == null) return List.of();

        List<RssArticle> out = new ArrayList<>();
        String rootName = localName(root);
        if ("feed".equals(rootName)) {
            // Atom 1.0
            NodeList entries = root.getElementsByTagName("*");
            for (int i = 0; i < entries.getLength() && out.size() < MAX_ARTICLES; i++) {
                if (!(entries.item(i) instanceof Element el) || !"entry".equals(localName(el))) continue;
                String title = childText(el, "title");
                String link = atomLink(el);
                if (!link.isBlank()) link = OnlineUrl.abs(baseUrl, link);
                String pub = firstNonBlank(childText(el, "updated"), childText(el, "published"));
                String content = firstNonBlank(childText(el, "content"), childText(el, "summary"));
                String summary = childText(el, "summary");
                if (title.isBlank() && link.isBlank()) continue;
                out.add(new RssArticle(source.sourceKey(), source.name(),
                        title.isBlank() ? link : title, link, cleanDate(pub), summary, "", content));
            }
        } else {
            // RSS 2.0 / RDF
            NodeList items = root.getElementsByTagName("*");
            for (int i = 0; i < items.getLength() && out.size() < MAX_ARTICLES; i++) {
                if (!(items.item(i) instanceof Element el) || !"item".equals(localName(el))) continue;
                String title = childText(el, "title");
                String link = firstNonBlank(childText(el, "link"), childText(el, "guid"));
                if (!link.isBlank() && !link.startsWith("legado://")) link = OnlineUrl.abs(baseUrl, link);
                String pub = firstNonBlank(childText(el, "pubDate"), childText(el, "date"));
                String desc = childText(el, "description");
                String encoded = childText(el, "encoded");
                String content = encoded.isBlank() ? desc : encoded;
                String image = rssImage(el, baseUrl);
                if (title.isBlank() && link.isBlank()) continue;
                out.add(new RssArticle(source.sourceKey(), source.name(),
                        title.isBlank() ? link : title, link, cleanDate(pub), desc, image, content));
            }
        }
        return out;
    }

    private static Document parseXmlSafe(String xml) {
        if (xml == null || xml.isBlank()) return null;
        String clean = xml.trim();
        if (!clean.isEmpty() && clean.charAt(0) == '\uFEFF') clean = clean.substring(1).trim();
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); } catch (Exception ignored) {}
            try { f.setFeature("http://xml.org/sax/features/external-general-entities", false); } catch (Exception ignored) {}
            try { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false); } catch (Exception ignored) {}
            f.setExpandEntityReferences(false);
            DocumentBuilder builder = f.newDocumentBuilder();
            builder.setErrorHandler(null);
            return builder.parse(new InputSource(new StringReader(clean)));
        } catch (Exception e) {
            OnlineReaderAddon.warn("标准 RSS/Atom XML 解析失败: {}", e.toString());
            return null;
        }
    }

    private static String localName(Element el) {
        String ln = el.getLocalName();
        if (ln != null && !ln.isEmpty()) return ln.toLowerCase(Locale.ROOT);
        String tn = el.getTagName();
        int colon = tn.indexOf(':');
        return (colon >= 0 ? tn.substring(colon + 1) : tn).toLowerCase(Locale.ROOT);
    }

    private static Element firstChild(Element parent, String targetLocalName) {
        String want = targetLocalName.toLowerCase(Locale.ROOT);
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && want.equals(localName(e))) return e;
        }
        return null;
    }

    private static String childText(Element parent, String targetLocalName) {
        Element c = firstChild(parent, targetLocalName);
        return c == null ? "" : c.getTextContent().trim();
    }

    private static String atomLink(Element entry) {
        String fallback = "";
        for (Node n = entry.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && "link".equals(localName(e))) {
                String href = e.getAttribute("href").trim();
                if (href.isEmpty()) href = e.getTextContent().trim();
                if (href.isEmpty()) continue;
                String rel = e.getAttribute("rel").trim();
                if (rel.isEmpty() || "alternate".equalsIgnoreCase(rel)) return href;
                if (fallback.isEmpty()) fallback = href;
            }
        }
        return fallback;
    }

    private static String rssImage(Element item, String baseUrl) {
        for (Node n = item.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element e)) continue;
            String ln = localName(e);
            if ("enclosure".equals(ln) || "thumbnail".equals(ln) || "content".equals(ln)) {
                String type = e.getAttribute("type").toLowerCase(Locale.ROOT);
                String url = e.getAttribute("url").trim();
                if (!url.isEmpty() && (type.isEmpty() || type.startsWith("image/"))) {
                    return OnlineUrl.abs(baseUrl, url);
                }
            }
        }
        return "";
    }

    private static String cleanDate(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String s = raw.trim();
        // ISO-8601 "2026-12-01T10:20:30Z" -> "2026-12-01 10:20"
        if (s.length() >= 16 && s.charAt(4) == '-' && (s.charAt(10) == 'T' || s.charAt(10) == ' ')) {
            return s.substring(0, 10) + " " + s.substring(11, 16);
        }
        return s.length() > 24 ? s.substring(0, 24) : s;
    }

    private static String firstNonBlank(String a, String b) {
        return (a != null && !a.isBlank()) ? a : (b == null ? "" : b);
    }
}
