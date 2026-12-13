package com.mcphone.addon.onlinereader.data;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 流式搜索结果聚合器：随着多书源并发返回 {@link OnlineSearch.Hit}，
 * 按 {@link BookIdentity} 增量合并为统一的 {@link AggregatedHit} 列表，
 * 并支持 Legado 风格相关性 + 命中源数量动态排序与精确搜索过滤。
 */
public final class BookAggregator {

    private static final class ScoredOrigin {
        BookOrigin origin;
        int score;
        final int order;

        ScoredOrigin(BookOrigin origin, int score, int order) {
            this.origin = origin;
            this.score = score;
            this.order = order;
        }
    }

    private static final class Bucket {
        final int arrivalOrder;
        String title;
        String author;
        String intro;
        String coverUrl;
        String kind;
        String wordCount;
        String lastChapter;
        final Map<String, ScoredOrigin> origins = new LinkedHashMap<>();
        int nextOrder = 0;

        Bucket(OnlineSearch.Hit first, int arrivalOrder) {
            this.arrivalOrder = arrivalOrder;
            this.title = BookIdentity.cleanDisplayTitle(first.title());
            if (this.title.isEmpty()) this.title = first.title() == null ? "" : first.title().trim();
            this.author = BookIdentity.cleanDisplayAuthor(first.author());
            this.intro = first.intro() == null ? "" : first.intro().trim();
            this.coverUrl = first.coverUrl() == null ? "" : first.coverUrl().trim();
            this.kind = first.kind() == null ? "" : first.kind().trim();
            this.wordCount = first.wordCount() == null ? "" : first.wordCount().trim();
            this.lastChapter = first.lastChapter() == null ? "" : first.lastChapter().trim();
            addOrigin(first);
        }

        boolean merge(OnlineSearch.Hit hit) {
            boolean changed = false;

            String incomingTitle = BookIdentity.cleanDisplayTitle(hit.title());
            if (!incomingTitle.isEmpty()) {
                if (title.isEmpty() || (hasBrackets(title) && !hasBrackets(incomingTitle))) {
                    title = incomingTitle;
                    changed = true;
                }
            }

            String incomingAuthor = BookIdentity.cleanDisplayAuthor(hit.author());
            if (!incomingAuthor.isEmpty() && BookIdentity.normalizeAuthor(author).isEmpty()) {
                author = incomingAuthor;
                changed = true;
            }

            String incomingIntro = hit.intro() == null ? "" : hit.intro().trim();
            if (incomingIntro.length() > intro.length()) {
                intro = incomingIntro;
                changed = true;
            }

            String incomingCover = hit.coverUrl() == null ? "" : hit.coverUrl().trim();
            if (!incomingCover.isEmpty() && coverUrl.isEmpty()) {
                coverUrl = incomingCover;
                changed = true;
            }

            String incomingKind = hit.kind() == null ? "" : hit.kind().trim();
            if (!incomingKind.isEmpty() && kind.isEmpty()) {
                kind = incomingKind;
                changed = true;
            }

            String incomingWordCount = hit.wordCount() == null ? "" : hit.wordCount().trim();
            if (!incomingWordCount.isEmpty() && wordCount.isEmpty()) {
                wordCount = incomingWordCount;
                changed = true;
            }

            String incomingLast = hit.lastChapter() == null ? "" : hit.lastChapter().trim();
            if (!incomingLast.isEmpty() && incomingLast.length() > lastChapter.length()) {
                lastChapter = incomingLast;
                changed = true;
            }

            if (addOrigin(hit)) {
                changed = true;
            }
            return changed;
        }

        private boolean addOrigin(OnlineSearch.Hit hit) {
            BookOrigin origin = BookOrigin.fromHit(hit);
            if (!origin.isValid()) return false;
            int score = scoreOf(hit, origin);
            String id = origin.originId();
            ScoredOrigin existing = origins.get(id);
            if (existing == null) {
                origins.put(id, new ScoredOrigin(origin, score, nextOrder++));
                return true;
            }
            String mergedName = !existing.origin.sourceName().isEmpty()
                    ? existing.origin.sourceName() : origin.sourceName();
            String mergedCover = !existing.origin.coverUrl().isEmpty()
                    ? existing.origin.coverUrl() : origin.coverUrl();
            boolean changed = !mergedName.equals(existing.origin.sourceName())
                    || !mergedCover.equals(existing.origin.coverUrl())
                    || score > existing.score;
            if (changed) {
                existing.origin = new BookOrigin(existing.origin.sourceKey(), mergedName,
                        existing.origin.detailUrl(), mergedCover);
                existing.score = Math.max(existing.score, score);
            }
            return changed;
        }

        AggregatedHit toHit() {
            List<ScoredOrigin> sorted = new ArrayList<>(origins.values());
            sorted.sort(Comparator.comparingInt((ScoredOrigin o) -> -o.score)
                    .thenComparingInt(o -> o.order));
            List<BookOrigin> outOrigins = new ArrayList<>(sorted.size());
            for (ScoredOrigin so : sorted) {
                outOrigins.add(so.origin);
            }
            String key = BookIdentity.canonicalKey(title, author);
            return new AggregatedHit(key, title, author, intro, coverUrl, outOrigins,
                    kind, wordCount, lastChapter);
        }

        private static int scoreOf(OnlineSearch.Hit hit, BookOrigin origin) {
            int score = 0;
            if (!origin.coverUrl().isEmpty()) score += 4;
            if (!BookIdentity.normalizeAuthor(hit.author()).isEmpty()) score += 2;
            if (hit.intro() != null && !hit.intro().isBlank()) score += 1;
            if (hit.lastChapter() != null && !hit.lastChapter().isBlank()) score += 1;
            return score;
        }

        private static boolean hasBrackets(String s) {
            return s.indexOf('《') >= 0 || s.indexOf('【') >= 0 || s.indexOf('[') >= 0;
        }
    }

    private final List<Bucket> ordered = new ArrayList<>();
    private final Map<String, List<Bucket>> byTitleKey = new LinkedHashMap<>();

    public synchronized boolean add(OnlineSearch.Hit hit) {
        if (hit == null) return false;
        String tKey = BookIdentity.titleKey(hit.title());
        if (tKey.isEmpty()) return false;

        List<Bucket> candidates = byTitleKey.get(tKey);
        if (candidates != null) {
            for (Bucket b : candidates) {
                if (BookIdentity.sameBook(b.title, b.author, hit.title(), hit.author())) {
                    return b.merge(hit);
                }
            }
        }

        Bucket fresh = new Bucket(hit, ordered.size());
        ordered.add(fresh);
        byTitleKey.computeIfAbsent(tKey, k -> new ArrayList<>()).add(fresh);
        return true;
    }

    public synchronized boolean addAll(List<OnlineSearch.Hit> hits) {
        if (hits == null || hits.isEmpty()) return false;
        boolean any = false;
        for (OnlineSearch.Hit hit : hits) {
            if (add(hit)) any = true;
        }
        return any;
    }

    /** 保留原始到达顺序的快照（向后兼容既有行为）。 */
    public synchronized List<AggregatedHit> snapshot() {
        List<AggregatedHit> out = new ArrayList<>(ordered.size());
        for (Bucket b : ordered) {
            out.add(b.toHit());
        }
        return List.copyOf(out);
    }

    /**
     * 按 Legado 相关性规则动态重排并可选启用精确搜索过滤：
     * <ol>
     *   <li>Tier 0：书名或作者与关键词完全匹配；</li>
     *   <li>Tier 1：书名或作者以关键词开头；</li>
     *   <li>Tier 2：书名或作者包含关键词；</li>
     *   <li>Tier 3：其余弱相关结果（开启 {@code precisionOnly} 时自动过滤）；</li>
     * </ol>
     * 同档内按命中书源数量降序 → 书名长度接近度 → 到达顺序排列。
     */
    public synchronized List<AggregatedHit> snapshot(String keyword, boolean precisionOnly) {
        String key = normalizeQuery(keyword);
        if (key.isEmpty()) {
            return snapshot();
        }
        record Ranked(Bucket bucket, int tier, int lenDiff) {}
        List<Ranked> ranked = new ArrayList<>(ordered.size());
        for (Bucket b : ordered) {
            int tier = relevanceTier(b.title, b.author, key);
            if (precisionOnly && tier >= 3) continue;
            String nt = normalizeQuery(b.title);
            int lenDiff = Math.abs(nt.length() - key.length());
            ranked.add(new Ranked(b, tier, lenDiff));
        }
        ranked.sort((a, b) -> {
            int cmp = Integer.compare(a.tier, b.tier);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(b.bucket.origins.size(), a.bucket.origins.size());
            if (cmp != 0) return cmp;
            cmp = Integer.compare(a.lenDiff, b.lenDiff);
            if (cmp != 0) return cmp;
            return Integer.compare(a.bucket.arrivalOrder, b.bucket.arrivalOrder);
        });
        List<AggregatedHit> out = new ArrayList<>(ranked.size());
        for (Ranked r : ranked) {
            out.add(r.bucket.toHit());
        }
        return List.copyOf(out);
    }

    /** 计算单条书目相对于归一化关键词的相关度档位（0 最高，3 最低）。 */
    public static int relevanceTier(String title, String author, String normalizedKey) {
        if (normalizedKey == null || normalizedKey.isEmpty()) return 3;
        String nt = normalizeQuery(title);
        String na = normalizeQuery(author);
        if (nt.equals(normalizedKey) || (!na.isEmpty() && na.equals(normalizedKey))) return 0;
        if (nt.startsWith(normalizedKey) || (!na.isEmpty() && na.startsWith(normalizedKey))) return 1;
        if (nt.contains(normalizedKey) || (!na.isEmpty() && na.contains(normalizedKey))) return 2;
        return 3;
    }

    private static String normalizeQuery(String s) {
        if (s == null || s.isBlank()) return "";
        String cleaned = BookIdentity.cleanDisplayTitle(s);
        if (cleaned.isEmpty()) cleaned = s.trim();
        return cleaned.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
    }

    public synchronized int size() {
        return ordered.size();
    }

    public synchronized void clear() {
        ordered.clear();
        byTitleKey.clear();
    }

    /** 一次性将命中列表聚合为统一的 {@link AggregatedHit} 列表。 */
    public static List<AggregatedHit> aggregate(List<OnlineSearch.Hit> hits) {
        BookAggregator aggregator = new BookAggregator();
        aggregator.addAll(hits);
        return aggregator.snapshot();
    }
}
