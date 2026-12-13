package com.mcphone.addon.onlinereader.data.rss;

import java.util.Locale;

/** 订阅源单篇文章条目（来自标准 RSS/Atom 或 Legado RssSource 规则抓取）。 */
public record RssArticle(
        String sourceKey,
        String sourceName,
        String title,
        String link,
        String pubDate,
        String description,
        String image,
        String content
) {
    public RssArticle {
        sourceKey = sourceKey == null ? "" : sourceKey;
        sourceName = sourceName == null ? "" : sourceName;
        title = title == null ? "" : title.trim();
        link = link == null ? "" : link.trim();
        pubDate = pubDate == null ? "" : pubDate.trim();
        description = description == null ? "" : description.trim();
        image = image == null ? "" : image.trim();
        content = content == null ? "" : content;
    }

    /** 链接本身是否为 legado:// 一键导入协议。 */
    public boolean isLegadoImport() {
        return link.toLowerCase(Locale.ROOT).startsWith("legado://");
    }

    /** 链接本身是否直接指向可导入的 JSON 源文件。 */
    public boolean isDirectJsonLink() {
        String lower = link.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false;
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        return path.endsWith(".json");
    }

    public boolean hasWebUrl() {
        String lower = link.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }
}
