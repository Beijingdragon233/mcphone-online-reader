package com.mcphone.addon.onlinereader.data.rule.html;

/**
 * 自研 HTML DOM 的文档根 —— 整棵树挂在它下面，CSS/XPath 求值的树顶。
 *
 * {@link HtmlParser} 产出的最外层就是它。解析网页片段（legado 的正文规则经常只喂回
 * 一段 div）时没有 {@code <html>} 标签，文档节点直接收养那些元素，选择器照常工作。
 */
public final class HtmlDocument extends HtmlNode {

    HtmlDocument() {
        super(DOCUMENT, null);
    }

    /** 文档的根元素：第一个 {@code <html>}，没有就是第一个元素子节点 */
    public HtmlElement documentElement() {
        for (HtmlNode c : children) {
            if (c instanceof HtmlElement e && e.tagName().equals("html")) return e;
        }
        for (HtmlNode c : children) {
            if (c instanceof HtmlElement e) return e;
        }
        return null;
    }

    @Override
    public HtmlDocument ownerDocument() {
        return this;
    }
}
