package com.mcphone.addon.onlinereader.data.rule.html;

import org.w3c.dom.Document;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code @XPath:} 规则的桥 —— 把自研 DOM 喂给 JDK 自带的 XPath 1.0 引擎。
 *
 * <h2>为什么绕这一道序列化</h2>
 *
 * Xalan 只认 W3C 的 DOM：要让 {@link HtmlNode} 直接实现 {@code org.w3c.dom.Node}，
 * 得对齐命名空间、节点序、live list 一整套语义，接错哪条都错在看不见的地方。
 * 反过来，把树吐成规范 XML、交 {@code DocumentBuilder} 重建，两侧全是 JDK 自己的
 * 代码 —— 我们的部分只剩"逐节点转字符"与"按文档序映射回来"两步，都能单测。
 * 成本是一次建树的内存与毫秒级时间；一本书的目录页几百 KB，花得起。
 *
 * <h2>作用域语义与 legado 的差异（刻意的）</h2>
 *
 * legado 对 {@code @XPath:} 的求值范围是"当前节点的 ownerDocument"。这里把作用域
 * 元素【连同其子树】单独序列化 —— {@code //div} 之类绝对路径因此只在作用域内命中。
 * 目录条目（scope＝一条 {@code <a>} 的子树）里写 {@code //@href} 的现成书源行为一致；
 * 真有整页视角的 XPath，把它写在详情页级规则里，那本来就是正确的挂载层。
 *
 * <h2>坏输入的两种表现，都不许崩</h2>
 *
 * 表达式不合法（Xalan 抛 {@code XPathExpressionException}）→ 回 null，调用方出空值；
 * 序列化或重解析失败（理论上不发生，标签名/字符全部清洗过）→ 同样回 null 并记日志。
 * 一条坏 XPath 的症状永远是"这一类书搜不出来"，不是界面异常。
 */
public final class HtmlXml {

    private HtmlXml() {}

    /**
     * 一次求值的产物：命中的原始值，按文档序。
     *
     * 元素命中是 {@link HtmlElement}（映射回自研树的那一个），文本/属性/数字/布尔命中是
     * {@link String}。一份表而不是两份，是因为 XPath 规则混着写（{@code //a/@href || //div}）
     * 时两条路径的命中要按原顺序拼；拆两份会在合并处丢掉顺序。
     */
    public record Result(List<Object> hits) {
        static final Result EMPTY = new Result(List.of());
        boolean isEmpty() { return hits.isEmpty(); }
    }

    /**
     * 在 root 的子树上求值一条 XPath。失败回 {@link Result#EMPTY}。
     *
     * @param expr   XPath 1.0 表达式（不含 {@code @XPath:} 前缀，调用方剥过）
     * @param root   求值范围的根（文档或某个元素节点）
     */
    public static Result evaluate(String expr, HtmlNode root) {
        if (expr == null || expr.isBlank() || root == null) return Result.EMPTY;
        try {
            List<HtmlElement> docOrder = new ArrayList<>();
            collectElementsWithRoot(root, docOrder);
            if (docOrder.isEmpty()) return Result.EMPTY;

            StringBuilder xml = new StringBuilder(Math.max(1024, docOrder.size() * 64));
            xml.append("<__mcphone__>");
            if (root instanceof HtmlElement re) re.appendXml(xml);
            else for (HtmlNode c : root.childNodes()) c.appendXml(xml);
            xml.append("</__mcphone__>");

            Document parsed = parseXml(xml.toString());
            XPath xpath = XPathFactory.newInstance().newXPath();

            Map<Node, HtmlElement> back = new HashMap<>();
            List<Node> xmlOrder = new ArrayList<>();
            collectXmlElements(parsed.getDocumentElement(), xmlOrder);
            int shared = Math.min(xmlOrder.size(), docOrder.size());
            for (int i = 0; i < shared; i++) back.put(xmlOrder.get(i), docOrder.get(i));

            // 先按节点集求。count()/string() 这类标量表达式在 Xalan 有两种表现：回空表、
            // 或按 NODESET 判型直接抛——两条路都退到字符串求值。真·空命中（//不存在的标签）
            // 退一遍字符串求值回 ""，结果仍是空，语义不变。
            NodeList hits;
            try {
                hits = (NodeList) xpath.evaluate(expr, parsed, XPathConstants.NODESET);
            } catch (Exception notNodeset) {
                hits = null;
            }
            if (hits == null || hits.getLength() == 0) {
                String single = xpath.evaluate(expr, parsed);
                if (single == null || single.isEmpty()) return Result.EMPTY;
                return new Result(List.of(single));
            }

            List<Object> out = new ArrayList<>(hits.getLength());
            for (int i = 0; i < hits.getLength(); i++) {
                Node n = hits.item(i);
                if (n.getNodeType() == Node.ELEMENT_NODE) {
                    HtmlElement mapped = back.get(n);
                    // 命中元素必须映射回自研节点——目录条目要继续在它身上取 text/href。
                    // 映射不到 = 两棵树的文档序没对上（桥接 bug），宁可少这一条，不抛
                    if (mapped != null) out.add(mapped);
                } else {
                    out.add(nodeStringValue(n));
                }
            }
            return new Result(out);
        } catch (Throwable t) {
            // XPathFactory 配置异常、表达式栈溢出（嵌套过深的 || 链）都关在这里
            com.mcphone.addon.onlinereader.OnlineReaderAddon.warn("XPath 桥接失败: {} ({})", expr, t.toString());
            return Result.EMPTY;
        }
    }

    private static String nodeStringValue(Node n) {
        switch (n.getNodeType()) {
            case Node.TEXT_NODE:
            case Node.CDATA_SECTION_NODE:
                return n.getNodeValue() == null ? "" : n.getNodeValue();
            case Node.ATTRIBUTE_NODE:
                return n.getNodeValue() == null ? "" : n.getNodeValue();
            default:
                return n.getTextContent() == null ? "" : n.getTextContent();
        }
    }

    // ============================================================
    //  文档序
    // ============================================================

    /** root 是元素时含自己（与 {@link HtmlNode#collectElements} 同一条约定） */
    private static void collectElementsWithRoot(HtmlNode root, List<HtmlElement> sink) {
        root.collectElements(sink);
    }

    /**
     * XML 树的文档序。<b>不收录包装根</b> {@code <__mcphone__>} —— 序列化时根是自己垫的、
     * 自研树里没有对应节点；把它计进来的话整张映射表错位一格，{@code //a} 的命中全部
     * 映不回活节点（表现为"XPath 能求值但目录条目一个不剩"）。
     */
    private static void collectXmlElements(Node wrapper, List<Node> sink) {
        NodeList kids = wrapper.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node c = kids.item(i);
            if (c.getNodeType() == Node.ELEMENT_NODE) {
                sink.add(c);
                collectXmlElements(c, sink);
            }
        }
    }

    // ============================================================
    //  XML 解析（安全配置）
    // ============================================================

    private static Document parseXml(String xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        // 输入虽是自己序列化的，安全配置一律按不可信输入拉满：
        // 关 DTD 与外部实体，防的是"序列化 bug 把源站内容原样带进来"那一线可能
        set(f, XMLConstants.FEATURE_SECURE_PROCESSING, true);
        set(f, "http://apache.org/xml/features/disallow-doctype-decl", true);
        set(f, "http://xml.org/sax/features/external-general-entities", false);
        set(f, "http://xml.org/sax/features/external-parameter-entities", false);
        f.setExpandEntityReferences(false);
        DocumentBuilder builder = f.newDocumentBuilder();
        return builder.parse(new InputSource(new StringReader(xml)));
    }

    private static void set(DocumentBuilderFactory f, String feature, boolean value) {
        try {
            f.setFeature(feature, value);
        } catch (Exception unsupported) {
            // JDK 自带实现都支持上面几条；真不支持也只影响加固程度，不影响功能
        }
    }
}
