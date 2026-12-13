package com.mcphone.addon.onlinereader.data;

import java.util.List;

/**
 * 聚合后的跨书源搜索命中：把不同书源搜到的同一本书合并为一条展示项，
 * 保留最佳书名、作者、简介、封面、分类、字数、最新章节以及全部去重后的 {@link BookOrigin} 列表。
 */
public record AggregatedHit(
        String identityKey,
        String title,
        String author,
        String intro,
        String coverUrl,
        List<BookOrigin> origins,
        String kind,
        String wordCount,
        String lastChapter
) {
    public AggregatedHit(String identityKey, String title, String author, String intro,
                         String coverUrl, List<BookOrigin> origins) {
        this(identityKey, title, author, intro, coverUrl, origins, "", "", "");
    }

    public AggregatedHit {
        identityKey = identityKey == null ? "" : identityKey;
        title = title == null ? "" : title.trim();
        author = author == null ? "" : author.trim();
        intro = intro == null ? "" : intro.trim();
        coverUrl = coverUrl == null ? "" : coverUrl.trim();
        origins = origins == null ? List.of() : List.copyOf(origins);
        kind = kind == null ? "" : kind.trim();
        wordCount = wordCount == null ? "" : wordCount.trim();
        lastChapter = lastChapter == null ? "" : lastChapter.trim();
    }

    /** 默认首选来源（已按封面/信息完整度优先排序）。 */
    public BookOrigin primaryOrigin() {
        return origins.isEmpty() ? null : origins.get(0);
    }

    /** 合并到的不同书源数量。 */
    public int originCount() {
        return origins.size();
    }

    public String sourceKey() {
        return origins.isEmpty() ? "" : origins.get(0).sourceKey();
    }

    public String sourceName() {
        return origins.isEmpty() ? "" : origins.get(0).sourceName();
    }

    public String detailUrl() {
        return origins.isEmpty() ? "" : origins.get(0).detailUrl();
    }
}
