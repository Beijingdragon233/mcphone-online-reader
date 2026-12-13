package com.mcphone.addon.onlinereader.data.rss;

import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.data.OnlineHttpClient;
import com.mcphone.addon.onlinereader.data.OnlineSourceLibrary;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解析并执行 {@code legado://import/...} 协议链接与远程 JSON / RSS URL 导入。
 */
public final class LegadoImportLink {

    public enum Kind { BOOK_SOURCE, RSS_SOURCE, AUTO }

    public record Parsed(Kind kind, String targetUrl, String label) {
        public boolean ok() {
            return targetUrl != null && (targetUrl.startsWith("http://") || targetUrl.startsWith("https://"));
        }
    }

    public record ImportResult(int bookSources, int rssSources, String error) {
        public boolean ok() {
            return (error == null || error.isEmpty()) && (bookSources > 0 || rssSources > 0);
        }

        public int total() {
            return bookSources + rssSources;
        }
    }

    private static final Pattern LEGADO_URI_RE = Pattern.compile(
            "legado://import/[a-zA-Z0-9_-]+\\?[^\\s\"'<>)]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern JSON_URL_RE = Pattern.compile(
            "https?://[^\\s\"'<>)]+\\.json(?:\\?[^\\s\"'<>)]*)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern GITEE_COMMIT_JSON_RE = Pattern.compile(
            "https?://gitee\\.com/([^/\\s\"']+)/([^/\\s\"']+)/commits/([^/\\s\"']+)/([^\\s\"'<>]+\\.json)",
            Pattern.CASE_INSENSITIVE);

    private LegadoImportLink() {}

    /** 解析单个用户输入或点击的链接（支持 {@code legado://import/...} 或直接 {@code http(s)://...}）。 */
    public static Parsed parse(String raw) {
        if (raw == null) return new Parsed(Kind.AUTO, "", "");
        String s = raw.trim();
        if (s.isEmpty()) return new Parsed(Kind.AUTO, "", "");

        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("legado://import/")) {
            int q = s.indexOf('?');
            String path = (q >= 0 ? s.substring("legado://import/".length(), q)
                    : s.substring("legado://import/".length())).toLowerCase(Locale.ROOT);
            Kind kind = switch (path) {
                case "booksource" -> Kind.BOOK_SOURCE;
                case "rsssource" -> Kind.RSS_SOURCE;
                default -> Kind.AUTO;
            };
            String src = q >= 0 ? extractQueryParam(s.substring(q + 1), "src") : "";
            return new Parsed(kind, src, labelOf(kind, src));
        }

        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return new Parsed(Kind.AUTO, s, labelOf(Kind.AUTO, s));
        }
        return new Parsed(Kind.AUTO, "", "");
    }

    /** 从 HTML 或文章正文中扫描全部 {@code legado://import/...} 与 `.json` 源链接（去重）。 */
    public static List<Parsed> extractFromText(String htmlOrText) {
        if (htmlOrText == null || htmlOrText.isBlank()) return List.of();
        Map<String, Parsed> dedup = new LinkedHashMap<>();

        Matcher m1 = LEGADO_URI_RE.matcher(htmlOrText);
        while (m1.find()) {
            String uri = cleanTrailingPunct(m1.group().replace("&amp;", "&"));
            Parsed p = parse(uri);
            if (p.ok()) dedup.putIfAbsent(p.targetUrl(), p);
        }

        Matcher m2 = JSON_URL_RE.matcher(htmlOrText);
        while (m2.find()) {
            String u = cleanTrailingPunct(m2.group().replace("&amp;", "&"));
            Matcher gm = GITEE_COMMIT_JSON_RE.matcher(u);
            if (gm.matches()) {
                u = "https://gitee.com/" + gm.group(1) + "/" + gm.group(2)
                        + "/raw/" + gm.group(3) + "/" + gm.group(4);
            }
            Parsed p = parse(u);
            if (p.ok()) dedup.putIfAbsent(p.targetUrl(), p);
        }

        return new ArrayList<>(dedup.values());
    }

    /**
     * 后台执行远程导入：支持书源 JSON、订阅源 JSON、混合数组，以及标准 RSS / Atom XML 网址。
     * <b>会发网络请求，必须在后台线程调用。</b>
     */
    public static ImportResult importFromUrl(String rawInput, Kind preferredKind) {
        Parsed parsed = parse(rawInput);
        if (!parsed.ok()) {
            return new ImportResult(0, 0, "请输入有效的 http(s):// 或 legado:// 链接");
        }
        Kind kind = parsed.kind() != Kind.AUTO ? parsed.kind()
                : (preferredKind != null ? preferredKind : Kind.AUTO);

        String body;
        String finalUrl = parsed.targetUrl();
        try {
            OnlineHttpClient.Response resp = OnlineHttpClient.fetch(finalUrl, OnlineHttpClient.HttpOptions.NONE);
            if (resp.status() >= 400) {
                return new ImportResult(0, 0, "HTTP " + resp.status());
            }
            if (resp.url() != null && !resp.url().isBlank()) finalUrl = resp.url();
            body = resp.body() == null ? "" : resp.body().trim();
        } catch (IOException e) {
            OnlineReaderAddon.warn("网络导入拉取失败 {}: {}", finalUrl, e.toString());
            return new ImportResult(0, 0, "网络拉取失败：" + e.getMessage());
        }

        if (body.isEmpty()) {
            return new ImportResult(0, 0, "目标地址返回内容为空");
        }

        return importContent(body, finalUrl, kind);
    }

    /** 纯离线内容智能识别导入（供网络导入复用，也方便无头单测）。 */
    public static ImportResult importContent(String body, String sourceUrl, Kind kind) {
        if (body == null || body.isBlank()) {
            return new ImportResult(0, 0, "内容为空");
        }
        String trimmed = body.trim();
        // 去 BOM
        if (!trimmed.isEmpty() && trimmed.charAt(0) == '\uFEFF') {
            trimmed = trimmed.substring(1).trim();
        }

        // 1. 尝试按 JSON 解析书源 / 订阅源
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            int books = 0;
            int rss = 0;
            if (kind == Kind.BOOK_SOURCE || kind == Kind.AUTO) {
                books = OnlineSourceLibrary.importJson(trimmed);
            }
            if (kind == Kind.RSS_SOURCE || kind == Kind.AUTO) {
                rss = RssSourceLibrary.importJson(trimmed);
            }
            if (books > 0 || rss > 0) {
                return new ImportResult(books, rss, "");
            }
            // 用户点错入口时自动兜底识别另一类
            if (kind == Kind.BOOK_SOURCE) {
                rss = RssSourceLibrary.importJson(trimmed);
                if (rss > 0) return new ImportResult(0, rss, "");
            } else if (kind == Kind.RSS_SOURCE) {
                books = OnlineSourceLibrary.importJson(trimmed);
                if (books > 0) return new ImportResult(books, 0, "");
            }
            return new ImportResult(0, 0, "JSON 中未识别到有效的 Legado 书源或订阅源");
        }

        // 2. 尝试识别为标准 RSS 2.0 / Atom XML 订阅源
        if (RssFeedFetcher.looksLikeStandardFeed(trimmed) && sourceUrl != null && !sourceUrl.isBlank()) {
            String feedTitle = RssFeedFetcher.extractFeedTitle(trimmed);
            RssSource wrapped = RssSource.fromFeedUrl(sourceUrl, feedTitle, "RSS");
            int added = RssSourceLibrary.importSource(wrapped);
            if (added > 0) {
                return new ImportResult(0, added, "");
            }
        }

        return new ImportResult(0, 0, "未识别的内容格式（需 Legado JSON 或 RSS/Atom XML）");
    }

    private static String extractQueryParam(String query, String key) {
        if (query == null || query.isEmpty()) return "";
        // 注意 src= 后面可能跟未编码的嵌套 URL 参数，优先整段截取
        String prefix = key + "=";
        int idx = query.indexOf(prefix);
        if (idx < 0) return "";
        String val = query.substring(idx + prefix.length());
        // 如果不是嵌套 http 链接，才按 & 截断
        int amp = val.indexOf('&');
        if (amp >= 0 && !val.startsWith("http://") && !val.startsWith("https://")) {
            val = val.substring(0, amp);
        }
        try {
            return URLDecoder.decode(val, StandardCharsets.UTF_8).trim();
        } catch (IllegalArgumentException bad) {
            return val.trim();
        }
    }

    private static String cleanTrailingPunct(String s) {
        int end = s.length();
        while (end > 0) {
            char c = s.charAt(end - 1);
            if (c == '.' || c == ',' || c == ';' || c == ')' || c == ']' || c == '}' || c == '\'' || c == '"') {
                end--;
            } else {
                break;
            }
        }
        return s.substring(0, end);
    }

    private static String labelOf(Kind kind, String url) {
        String tail = url;
        int slash = url.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < url.length()) {
            tail = url.substring(slash + 1);
            int q = tail.indexOf('?');
            if (q > 0) tail = tail.substring(0, q);
            try { tail = URLDecoder.decode(tail, StandardCharsets.UTF_8); } catch (Exception ignored) {}
        }
        String prefix = switch (kind) {
            case BOOK_SOURCE -> "书源: ";
            case RSS_SOURCE -> "订阅: ";
            case AUTO -> "导入: ";
        };
        return prefix + (tail.isBlank() ? url : tail);
    }
}
