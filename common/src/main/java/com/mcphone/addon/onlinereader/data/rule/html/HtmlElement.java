package com.mcphone.addon.onlinereader.data.rule.html;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 自研 HTML DOM 的元素节点 —— 在线书源 CSS 规则取数的载体。
 *
 * API 面刻意对齐 legado 用到的那一小片 jsoup：{@code text/ownText/html/outerHtml/attr/
 * className/id/tagName/title/children/select/selectFirst}。规则引擎只认这里有的东西，
 * 谁要是哪天需要 jsoup 的高级特性（伪类 :has、dataset 视图），先看这份是否真的缺。
 */
public final class HtmlElement extends HtmlNode {

    /** 空元素（{@code <br>} 这类）。{@link HtmlParser} 建树时不再往里塞子节点 */
    static final Set<String> VOID_TAGS = Set.of(
            "area", "base", "br", "col", "embed", "hr", "img", "input",
            "link", "meta", "param", "source", "track", "wbr", "keygen");

    /**
     * 块级元素。{@link #appendVisibleText} 在它们的边界输出换行而不是空格 —— 与 jsoup 的
     * 刻意差别：阅读排版按 \n 分段，网页的 {@code <p>} 分隔因此保住；用空格会把整页
     * 正文挤成一行。
     */
    static final Set<String> BLOCK_TAGS = Set.of(
            "p", "div", "br", "li", "ul", "ol", "dl", "dt", "dd", "h1", "h2", "h3", "h4", "h5", "h6",
            "tr", "table", "thead", "tbody", "tfoot", "th", "td", "blockquote", "pre", "section",
            "article", "header", "footer", "aside", "nav", "figure", "figcaption", "hr", "body", "html");

    /** 这些元素的文本不算可见文本 —— JS 混进正文是 legado 净化规则最常见的救火现场 */
    static final Set<String> NO_TEXT_TAGS = Set.of("script", "style", "noscript");

    private final String tag;
    private final Map<String, String> attributes = new LinkedHashMap<>();

    HtmlElement(String tag) {
        super(ELEMENT, null);
        this.tag = tag;
    }

    // ============================================================
    //  属性
    // ============================================================

    void setAttribute(String name, String value) {
        attributes.put(name, value);
    }

    /** 取属性；没有时回空串（legado 的规则把空串当"没取到"，与 jsoup 语义一致） */
    public String attr(String key) {
        String v = attributes.get(key);
        return v == null ? "" : v;
    }

    public boolean hasAttr(String key) {
        return attributes.containsKey(key);
    }

    public String tagName() {
        return tag;
    }

    public String id() {
        return attr("id");
    }

    public String className() {
        return attr("class");
    }

    /** class 属性按空白拆成集合（CSS 的 {@code .foo} 匹配用） */
    Set<String> classSet() {
        String c = attr("class");
        if (c.isBlank()) return Set.of();
        Set<String> out = new java.util.LinkedHashSet<>();
        for (String part : c.split("\\s+")) if (!part.isEmpty()) out.add(part);
        return out;
    }

    /** 属性的迭代视图（{@link HtmlXml} 序列化 XML 时用） */
    Map<String, String> attributes() {
        return attributes;
    }

    // ============================================================
    //  取文本
    // ============================================================

    @Override
    void appendVisibleText(StringBuilder sb, boolean[] pendingSpace) {
        if (NO_TEXT_TAGS.contains(tag)) return;

        if (tag.equals("br")) {
            if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
            pendingSpace[0] = false;
            return;
        }

        boolean block = BLOCK_TAGS.contains(tag);
        if (block && sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
        pendingSpace[0] = false;
        for (HtmlNode c : children) c.appendVisibleText(sb, pendingSpace);
        if (block && sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
    }

    /** 只算本节点直接子文本，不进子元素（legado 的 @ownText 要这个） */
    public String ownText() {
        StringBuilder sb = new StringBuilder();
        for (HtmlNode c : children) {
            if (c.nodeType == TEXT) {
                String t = normalizeWhitespace(c.nodeValue);
                if (t.isEmpty()) continue;
                if (sb.length() > 0) sb.append(' ');
                sb.append(t);
            }
        }
        return sb.toString();
    }

    /** 本节点的直接子元素（legado 的 children 规则 = 取所有子标签） */
    public List<HtmlElement> children() {
        return childElements();
    }

    // ============================================================
    //  序列化
    // ============================================================

    @Override
    void appendOuterHtml(StringBuilder sb) {
        sb.append('<').append(tag);
        for (Map.Entry<String, String> e : attributes.entrySet()) {
            sb.append(' ').append(e.getKey()).append("=\"")
              .append(escapeAttr(e.getValue())).append('"');
        }
        sb.append('>');
        if (!VOID_TAGS.contains(tag)) {
            for (HtmlNode c : children) c.appendOuterHtml(sb);
            sb.append("</").append(tag).append('>');
        }
    }

    static String escapeAttr(String v) {
        return v.replace("&", "&amp;").replace("\"", "&quot;");
    }

    @Override
    void appendXml(StringBuilder sb) {
        String name = xmlName(tag);
        sb.append('<').append(name);
        for (Map.Entry<String, String> e : attributes.entrySet()) {
            if (e.getKey().isEmpty()) continue;
            sb.append(' ').append(xmlName(e.getKey())).append("=\"")
              .append(escapeXmlAttr(e.getValue())).append('"');
        }
        if (children.isEmpty() && VOID_TAGS.contains(tag)) {
            sb.append("/>");
            return;
        }
        sb.append('>');
        for (HtmlNode c : children) c.appendXml(sb);
        sb.append("</").append(name).append('>');
    }

    /** 文本节点的 HTML 转义（outerHtml 保真原则：源里是转义过的，这里也吐转义过的） */
    static String escapeText(String v) {
        return v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ============================================================
    //  调试
    // ============================================================

    @Override
    public String toString() {
        return "<" + tag + ">";
    }
}
