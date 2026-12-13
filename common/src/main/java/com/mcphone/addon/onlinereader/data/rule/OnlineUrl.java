package com.mcphone.addon.onlinereader.data.rule;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 书源 URL 的模板展开与相对链接 —— legado UrlOption 里真正影响"抓不抓得到"的那几条。
 *
 * <h2>支持的变量</h2>
 *
 * <ul>
 *   <li>{@code {{key}}} —— 搜索关键词（URL 编码）；</li>
 *   <li>{@code {{bookUrl}}} / {@code {{chapterUrl}}} / {@code {{pageIndex}}} ——
 *       详情、目录、正文各跳的上下文；</li>
 *   <li>{@code {page}} —— legado 旧式分页占位，按整数替换。</li>
 * </ul>
 *
 * <h2>不支持的，以及症状</h2>
 *
 * {@code @js:} 拼 URL、{@code <-...>} 取值语法、POST 头里的复杂表达式——遇到时原样保留
 * 花括号段并发出请求：多数书源的 URL 不含这些也能跑通，真含有的那一本表现为"搜不出结果"，
 * 与整条链路崩掉是两个量级。
 */
public final class OnlineUrl {

    private OnlineUrl() {}

    /** 一次求值的上下文；null 字段表示这一跳用不到该变量 */
    public record Ctx(String key, String bookUrl, String chapterUrl, Integer pageIndex) {
        public static final Ctx SEARCH = new Ctx(null, null, null, null);
    }

    /** 展开模板。未知变量原样留着（见类注释），坏串绝不抛异常 */
    public static String expand(String template, Ctx ctx) {
        if (template == null || template.isEmpty()) return "";
        String out = template;
        if (ctx != null) {
            out = replaceVar(out, "key", ctx.key(), true);
            out = replaceVar(out, "bookUrl", ctx.bookUrl(), false);
            out = replaceVar(out, "chapterUrl", ctx.chapterUrl(), false);
            String pageStr = ctx.pageIndex() == null ? null : String.valueOf(ctx.pageIndex());
            out = replaceVar(out, "pageIndex", pageStr, false);
            if (out.contains("{{page}}") || out.contains("<%page%>")) {
                out = replaceVar(out, "page", pageStr == null ? "1" : pageStr, false);
            }
        }
        // legado 旧式 {page}（不带双括号）
        if (ctx != null && ctx.pageIndex() != null) {
            out = out.replace("{page}", String.valueOf(ctx.pageIndex()));
        } else if (out.contains("{page}")) {
            out = out.replace("{page}", "1");
        }
        return out;
    }

    private static String replaceVar(String s, String name, String value, boolean urlEncode) {
        for (String form : new String[]{"{{" + name + "}}", "<%" + name + "%>"}) {
            int i = s.indexOf(form);
            while (i >= 0) {
                String v = value == null ? "" : (urlEncode ? encode(value) : value);
                s = s.substring(0, i) + v + s.substring(i + form.length());
                i = s.indexOf(form, i + v.length());
            }
        }
        return s;
    }

    /** 关键词编码：空格转 %20（legado 的行为），不是表单式的 + */
    static String encode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20");
        } catch (UnsupportedEncodingException never) {
            return value;
        }
    }

    /** {@link #abs(String, String)} 的语义别名，供封面/链接解析调用。 */
    public static String resolve(String baseUrl, String href) {
        return abs(baseUrl, href);
    }

    /**
     * 从规则求值结果里提取第一条合法的 http(s) 封面地址并转为绝对 URL。
     * 多行结果取首条合法项；忽略空串、data:/javascript: 与明显坏串。
     */
    public static String resolveCoverUrl(String baseUrl, String raw) {
        if (raw == null || raw.isBlank()) return "";
        String[] lines = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (String line : lines) {
            String candidate = line.trim();
            if (candidate.isEmpty()) continue;
            // 剥掉 Legado URL 附加 JSON 选项（如 https://x.test/a.jpg,{"headers":...}）
            int optIdx = candidate.indexOf(",{");
            if (optIdx > 0) candidate = candidate.substring(0, optIdx).trim();
            if (candidate.isEmpty()) continue;
            String lower = candidate.toLowerCase(java.util.Locale.ROOT);
            if (lower.startsWith("data:") || lower.startsWith("javascript:") || lower.startsWith("about:")) continue;
            if (candidate.indexOf('<') >= 0 || candidate.indexOf('>') >= 0) continue;
            String resolved = resolve(baseUrl, candidate);
            String rLower = resolved.toLowerCase(java.util.Locale.ROOT);
            if ((rLower.startsWith("http://") || rLower.startsWith("https://"))
                    && resolved.indexOf(' ') < 0 && resolved.indexOf('\t') < 0) {
                return resolved;
            }
        }
        return "";
    }

    /** 把页面里取到的相对链接补成绝对（{@link OnlineHttpClient#resolve} 的语义包装，规则层不依赖网络类） */
    public static String abs(String baseUrl, String href) {
        if (href == null || href.isEmpty()) return "";
        String h = href.trim();
        if (h.isEmpty()) return "";

        // 去掉 fragment：与 URL 规范一致，拼接之前先剥
        String frag = "";
        int hash = h.indexOf('#');
        if (hash >= 0) { frag = h.substring(hash); h = h.substring(0, hash); }

        if (h.startsWith("data:") || h.startsWith("javascript:")) return h + frag;

        if (h.startsWith("//")) {
            // 协议相对：沿用 base 的 scheme（http 站配 //cdn 不能升成 https）
            return (baseUrl == null || baseUrl.isEmpty() ? "https:" : scheme(baseUrl)) + h + frag;
        }
        if (h.startsWith("http://") || h.startsWith("https://")) return h + frag;

        if (baseUrl == null || baseUrl.isEmpty()) return h + frag;
        if (h.isEmpty()) return stripFragment(baseUrl) + frag;   // 纯 #锚点 → 本页

        String sh = schemeHost(baseUrl);   // https://host（无尾斜杠）；解析不出就空
        if (sh.isEmpty()) return h + frag;

        if (h.startsWith("/")) return sh + h + frag;             // 根相对

        // 相对路径：base 的目录 + 逐级折叠 ./ 与 ../（RFC 3986 算法，不是字符串 replace）
        String path = baseUrl.substring(sh.length());
        int cut = path.lastIndexOf('/');
        String baseDir = cut < 0 ? "/" : path.substring(0, cut + 1);
        return sh + resolvePath(baseDir, h) + frag;
    }

    /** baseDir（以 / 开头以 / 结尾）与 rel（不带 /）按 RFC 3986 合并 */
    private static String resolvePath(String baseDir, String rel) {
        List<String> segs = new ArrayList<>();
        for (String s : baseDir.split("/")) if (!s.isEmpty()) segs.add(s);
        boolean trailingSlash = false;
        for (int i = 0; i < rel.length(); i++) {
            int end = rel.indexOf('/', i);
            String seg = end < 0 ? rel.substring(i) : rel.substring(i, end);
            trailingSlash = end >= 0;
            if (seg.equals(".") || seg.isEmpty()) { /* 原地 */ }
            else if (seg.equals("..")) { if (!segs.isEmpty()) segs.remove(segs.size() - 1); }
            else segs.add(seg);
            if (end < 0) break;
            i = end;
        }
        StringBuilder sb = new StringBuilder();
        for (String s : segs) sb.append('/').append(s);
        if (sb.length() == 0) return "/";
        if (trailingSlash) sb.append('/');
        return sb.toString();
    }

    private static String scheme(String url) {
        int i = url.indexOf("://");
        return i < 0 ? "https:" : url.substring(0, i + 1);   // 到冒号为止，不含 //
    }

    private static String schemeHost(String url) {
        String clean = stripFragment(url);
        int q = clean.indexOf('?');
        if (q >= 0) clean = clean.substring(0, q);
        int p = clean.indexOf("://");
        if (p < 0) return "";
        int slash = clean.indexOf('/', p + 3);
        return slash < 0 ? clean : clean.substring(0, slash);
    }

    private static String stripFragment(String url) {
        int h = url.indexOf('#');
        return h < 0 ? url : url.substring(0, h);
    }
}
