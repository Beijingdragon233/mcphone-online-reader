package com.mcphone.addon.onlinereader.data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 同一本书在某个具体书源上的来源记录。
 */
public record BookOrigin(String sourceKey, String sourceName, String detailUrl, String coverUrl) {

    public BookOrigin {
        sourceKey = sourceKey == null ? "" : sourceKey.trim();
        sourceName = sourceName == null ? "" : sourceName.trim();
        detailUrl = detailUrl == null ? "" : detailUrl.trim();
        coverUrl = coverUrl == null ? "" : coverUrl.trim();
    }

    public static BookOrigin fromHit(OnlineSearch.Hit hit) {
        if (hit == null) return new BookOrigin("", "", "", "");
        return new BookOrigin(hit.sourceKey(), hit.sourceName(), hit.detailUrl(), hit.coverUrl());
    }

    /** 稳定去重键：按 sourceKey + detailUrl 唯一标识一个来源。 */
    public String originId() {
        return sourceKey + "\0" + detailUrl;
    }

    public boolean isValid() {
        return !sourceKey.isEmpty() && !detailUrl.isEmpty();
    }

    public boolean matches(String otherSourceKey, String otherDetailUrl) {
        return sourceKey.equals(otherSourceKey == null ? "" : otherSourceKey.trim())
                && detailUrl.equals(otherDetailUrl == null ? "" : otherDetailUrl.trim());
    }

    /**
     * 合并多组来源并按 {@code sourceKey + detailUrl} 去重，保留首次顺序；
     * 若重复条目补全了原先缺失的 {@code sourceName} 或 {@code coverUrl}，则升级保留更完整版本。
     */
    public static List<BookOrigin> mergeDistinct(List<BookOrigin> first, List<BookOrigin> second) {
        Map<String, BookOrigin> map = new LinkedHashMap<>();
        putAll(map, first);
        putAll(map, second);
        return List.copyOf(map.values());
    }

    private static void putAll(Map<String, BookOrigin> map, List<BookOrigin> list) {
        if (list == null) return;
        for (BookOrigin o : list) {
            if (o == null || !o.isValid()) continue;
            String id = o.originId();
            BookOrigin prev = map.get(id);
            if (prev == null) {
                map.put(id, o);
            } else {
                String name = !prev.sourceName().isEmpty() ? prev.sourceName() : o.sourceName();
                String cover = !prev.coverUrl().isEmpty() ? prev.coverUrl() : o.coverUrl();
                if (!name.equals(prev.sourceName()) || !cover.equals(prev.coverUrl())) {
                    map.put(id, new BookOrigin(prev.sourceKey(), name, prev.detailUrl(), cover));
                }
            }
        }
    }

    /** 将有封面的来源稳定排在前面（其余保持原顺序）。 */
    public static List<BookOrigin> preferWithCover(List<BookOrigin> origins) {
        if (origins == null || origins.size() <= 1) return origins == null ? List.of() : List.copyOf(origins);
        List<BookOrigin> withCover = new ArrayList<>(origins.size());
        List<BookOrigin> withoutCover = new ArrayList<>();
        for (BookOrigin o : origins) {
            if (o == null || !o.isValid()) continue;
            if (!o.coverUrl().isEmpty()) withCover.add(o);
            else withoutCover.add(o);
        }
        withCover.addAll(withoutCover);
        return List.copyOf(withCover);
    }
}
