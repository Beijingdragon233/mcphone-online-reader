package com.mcphone.addon.onlinereader.data.rule.html;

import java.util.ArrayList;
import java.util.List;

/**
 * 自研 HTML DOM 的节点基类 —— 文本、注释、文档根用它，元素用 {@link HtmlElement}。
 *
 * <h2>为什么自己写，而不是嵌一个 HTML 解析库</h2>
 *
 * 在线书源要把抓回来的网页按 CSS 选择器取数，常规做法是内嵌 jsoup。但内嵌库要动
 * 四个平台的构建脚本、进第三方白名单表、随 jar-in-jar 发布 —— 原库的规矩是
 * "往 shared/ 加依赖的代价由矩阵里最老那个目标付"。HTML 解析这个需求在书源里
 * 只用得着很小的一片（宽松建树 + 常用选择器 + 取文本/属性），自研把它压进一个包，
 * 不碰构建、不碰白名单，四个目标都零成本。
 *
 * <h2>与 jsoup 的一处刻意差别：块级边界换行</h2>
 *
 * jsoup 的 text() 把整棵子树压成一行空格分隔。阅读排版按 \n 分段 —— 照抄的话一整章
 * 正文会挤成一行。所以 {@link HtmlElement} 在块级边界输出换行，网页的段落分隔保得住。
 *
 * <h2>@XPath 规则的桥在哪</h2>
 *
 * 这里没有实现 W3C 的 Node 接口：Xalan 要的不止接口，还有命名空间、节点序、属性视图
 * 一整套语义，手写对齐全错在暗处。桥放在 {@link HtmlXml} —— 求值时把树序列化成规范
 * XML、交 JDK 解析器重建树再跑 XPath，命中元素按文档序映射回这里的节点。
 */
public class HtmlNode {

    static final int TEXT = 1;
    static final int COMMENT = 2;
    static final int ELEMENT = 3;
    static final int DOCUMENT = 4;

    final int nodeType;
    String nodeValue;

    HtmlNode parentNode;
    final List<HtmlNode> children = new ArrayList<>();

    HtmlNode(int nodeType, String nodeValue) {
        this.nodeType = nodeType;
        this.nodeValue = nodeValue;
    }

    /** 文本节点。{@link HtmlParser} 建树时创建 */
    static HtmlNode text(String data) {
        return new HtmlNode(TEXT, data);
    }

    /** 注释节点。建树保留（规则不取注释，但 outerHtml 序列化要带回来） */
    static HtmlNode comment(String data) {
        return new HtmlNode(COMMENT, data);
    }

    List<HtmlNode> childNodes() {
        return children;
    }

    /** 追加子节点，同时回填父指针。{@link HtmlParser} 建树的唯一入口 */
    void appendChild(HtmlNode child) {
        child.parentNode = this;
        children.add(child);
    }

    /** 最近的元素祖先。CSS 的父链回溯用它；顶层元素（html 根）的父是文档，回 null */
    HtmlElement parent() {
        HtmlNode p = parentNode;
        if (p instanceof HtmlElement e) return e;
        return null;
    }

    /** 文档序的后代元素遍历（select 的底座）。含自己（当自己是元素时），纯迭代防栈溢出。 */
    void collectElements(List<HtmlElement> sink) {
        java.util.ArrayDeque<HtmlNode> work = new java.util.ArrayDeque<>();
        work.push(this);
        while (!work.isEmpty()) {
            HtmlNode cur = work.pop();
            if (cur instanceof HtmlElement e) sink.add(e);
            List<HtmlNode> ch = cur.children;
            for (int i = ch.size() - 1; i >= 0; i--) {
                work.push(ch.get(i));
            }
        }
    }

    /** 直接子元素列表（CSS 的 children 简写与 :first-child 用） */
    List<HtmlElement> childElements() {
        List<HtmlElement> out = new ArrayList<>();
        for (HtmlNode c : children) if (c instanceof HtmlElement e) out.add(e);
        return out;
    }

    // ============================================================
    //  取文本
    // ============================================================

    /**
     * 整棵子树的可见文本（块级边界换行、行内去首尾空白、连续空行并一行）。
     * 规则末尾没写取数后缀时默认用它。
     */
    public String text() {
        StringBuilder sb = new StringBuilder();
        appendVisibleText(sb, new boolean[]{false});
        return trimLines(sb);
    }

    /**
     * 把可见文本写进流。pendingSpace[0] 记"刚吐完一段纯空白"——下一个有内容的叶子
     * 前面要补分隔空格。{@link HtmlElement} 覆写本方法加块级边界。
     */
    void appendVisibleText(StringBuilder sb, boolean[] pendingSpace) {
        if (nodeType == TEXT) {
            appendTextLeaf(sb, pendingSpace);
            return;
        }
        for (HtmlNode c : children) c.appendVisibleText(sb, pendingSpace);
    }

    /** 文本叶子：压缩内部空白；前后空白转成单空格语义 */
    private void appendTextLeaf(StringBuilder sb, boolean[] pendingSpace) {
        String raw = nodeValue;
        String t = normalizeWhitespace(raw);
        boolean startsWs = !raw.isEmpty() && Character.isWhitespace(raw.charAt(0));
        boolean endsWs = !raw.isEmpty() && Character.isWhitespace(raw.charAt(raw.length() - 1));

        if (t.isEmpty()) {
            if (!raw.isBlank()) pendingSpace[0] = true;
            return;
        }
        boolean lastWs = sb.length() > 0
                && (sb.charAt(sb.length() - 1) == ' ' || sb.charAt(sb.length() - 1) == '\n');
        if (sb.length() > 0 && !lastWs && (startsWs || pendingSpace[0])) sb.append(' ');
        sb.append(t);
        pendingSpace[0] = endsWs;
    }

    static String normalizeWhitespace(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        boolean lastWs = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            // 空白判定按 jsoup 同源：Character.isWhitespace 覆盖 \t\n\r\f 与全角空格 U+3000
            // （小说站的段首缩进就是两个 U+3000），再加 Java 不认的 NBSP——&nbsp; 解码后的
            // 形态。不当空白的后果是正文里留下一堆看不出的"空格"，净化规则的正则全对不上
            boolean ws = Character.isWhitespace(c) || c == '\u00A0';
            if (ws) {
                if (!lastWs && sb.length() > 0) sb.append(' ');
                lastWs = true;
            } else {
                sb.append(c);
                lastWs = false;
            }
        }
        return sb.toString();
    }

    /** 收掉行首行尾空白与连续空行，保证 text() 的输出是"一段一行"（尾部不留换行） */
    static String trimLines(StringBuilder sb) {
        String[] lines = sb.toString().split("\n", -1);
        StringBuilder out = new StringBuilder();
        for (String line : lines) {
            String t = line.strip();
            if (t.isEmpty()) continue;
            if (out.length() > 0) out.append('\n');
            out.append(t);
        }
        return out.toString();
    }

    // ============================================================
    //  序列化（@html / @outerHtml，以及 {@link HtmlXml} 的 XML 化）
    // ============================================================

    /** 本节点内容（不含自身标签）的 HTML */
    public String html() {
        StringBuilder sb = new StringBuilder();
        for (HtmlNode c : children) c.appendOuterHtml(sb);
        return sb.toString();
    }

    public String outerHtml() {
        StringBuilder sb = new StringBuilder();
        appendOuterHtml(sb);
        return sb.toString();
    }

    void appendOuterHtml(StringBuilder sb) {
        if (nodeType == TEXT) sb.append(HtmlElement.escapeText(nodeValue));
        else if (nodeType == COMMENT) sb.append("<!--").append(nodeValue).append("-->");
        else for (HtmlNode c : children) c.appendOuterHtml(sb);
    }

    // ============================================================
    //  XML 序列化（{@link HtmlXml} 的 XPath 桥用）
    // ============================================================

    /** 吐成规范 XML：文本转义并滤掉 XML 1.0 非法控制字符，注释跳过，其余递归 */
    void appendXml(StringBuilder sb) {
        if (nodeType == TEXT) {
            sb.append(escapeXml(nodeValue));
            return;
        }
        if (nodeType == COMMENT) return;   // XPath 规则不取注释，跳过最省事
        for (HtmlNode c : children) c.appendXml(sb);
    }

    static boolean isXmlChar(char c) {
        return c >= 0x20 || c == '\t' || c == '\n' || c == '\r';
    }

    static String escapeXml(String v) {
        StringBuilder o = new StringBuilder(v.length());
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            switch (c) {
                case '&': o.append("&amp;"); break;
                case '<': o.append("&lt;"); break;
                case '>': o.append("&gt;"); break;
                default: if (isXmlChar(c)) o.append(c);
            }
        }
        return o.toString();
    }

    static String escapeXmlAttr(String v) {
        StringBuilder o = new StringBuilder(v.length());
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            switch (c) {
                case '&': o.append("&amp;"); break;
                case '<': o.append("&lt;"); break;
                case '"': o.append("&quot;"); break;
                default: if (isXmlChar(c)) o.append(c);
            }
        }
        return o.toString();
    }

    /** 把 HTML 里可能的任意标签名/属性名洗成合法 XML 名字（解析侧已经全小写） */
    static String xmlName(String s) {
        if (s == null || s.isEmpty()) return "e";
        StringBuilder o = new StringBuilder(s.length() + 1);
        char f = s.charAt(0);
        if (!Character.isLetter(f) && f != '_') o.append('e');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '.';
            o.append(ok ? c : '_');
        }
        return o.toString();
    }

    // ============================================================
    //  选择器（文档级与元素级共用这套入口）
    // ============================================================

    /** CSS 选择器取后代里所有匹配的元素，文档序。语法与限制见 {@link HtmlCss} */
    public List<HtmlElement> select(String css) {
        return HtmlCss.select(this, css);
    }

    public HtmlElement selectFirst(String css) {
        List<HtmlElement> found = select(css);
        return found.isEmpty() ? null : found.get(0);
    }

    /**
     * 在【本节点子树】里找匹配元素，含本节点自己 —— 目录/搜索条目取值用的就是这条：
     * 兜底规则 {@code tag.a@text} 作用在一个 {@code <a>} 上时，"a 命中 a"是正解。
     * {@link #select} 排除 root 自己（jsoup 语义），这里不排除。
     */
    public List<HtmlElement> selectWithin(String css) {
        return HtmlCss.selectWithin(this, css);
    }

    public HtmlElement selectWithinFirst(String css) {
        List<HtmlElement> found = selectWithin(css);
        return found.isEmpty() ? null : found.get(0);
    }

    /** 文档标题：子树里第一个 {@code <title>} 的文本。没有回空串 */
    public String title() {
        List<HtmlElement> found = select("title");
        return found.isEmpty() ? "" : found.get(0).text().strip();
    }

    /** 所属文档；不在任何文档下（脱离的片段）回 null */
    public HtmlDocument ownerDocument() {
        HtmlNode cur = this;
        while (cur != null) {
            if (cur instanceof HtmlDocument d) return d;
            cur = cur.parentNode;
        }
        return null;
    }
}
