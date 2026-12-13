package com.mcphone.addon.onlinereader.data.rss;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 订阅源多级内存 TTL 缓存（纯 Java，无客户端依赖）：
 * <ul>
 *   <li>分类列表缓存（5 分钟）：切源 / 重进订阅页免重复拉取动态 {@code sortUrl}；</li>
 *   <li>文章列表缓存（3 分钟）：切分类胶囊秒开，配合后台预取邻近分类实现零等待切换；</li>
 *   <li>文章正文缓存（5 分钟）：返回列表再重进文章秒开，刷新按钮可主动失效重拉。</li>
 * </ul>
 */
public final class RssFeedCache {

    private static final long SORTS_TTL_MS = 5 * 60_000L;
    private static final long ARTICLES_TTL_MS = 3 * 60_000L;
    private static final long BODY_TTL_MS = 5 * 60_000L;

    private static final int MAX_SORTS = 64;
    private static final int MAX_ARTICLES = 128;
    private static final int MAX_BODIES = 64;

    private record Entry<T>(T value, long expiresAt) {
        boolean alive(long now) {
            return now < expiresAt;
        }
    }

    private static final Map<String, Entry<List<RssSource.SortEntry>>> SORTS = lru(MAX_SORTS);
    private static final Map<String, Entry<List<RssArticle>>> ARTICLES = lru(MAX_ARTICLES);
    private static final Map<String, Entry<RssFeedFetcher.ArticleBody>> BODIES = lru(MAX_BODIES);
    private static final Set<String> IN_FLIGHT_PREFETCH = ConcurrentHashMap.newKeySet();

    private RssFeedCache() {}

    private static <V> Map<String, Entry<V>> lru(int cap) {
        return new LinkedHashMap<>(32, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Entry<V>> eldest) {
                return size() > cap;
            }
        };
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim();
    }

    private static String feedKey(String sourceKey, String sortUrl) {
        return norm(sourceKey) + "\u0000" + norm(sortUrl);
    }

    private static String bodyKey(String sourceKey, String articleLink, String sortName) {
        return norm(sourceKey) + "\u0000" + norm(articleLink) + "\u0000" + norm(sortName);
    }

    // ------------------------------------------------------------------
    //  分类列表缓存
    // ------------------------------------------------------------------

    public static synchronized List<RssSource.SortEntry> getSorts(String sourceKey) {
        String k = norm(sourceKey);
        if (k.isEmpty()) return null;
        Entry<List<RssSource.SortEntry>> e = SORTS.get(k);
        if (e == null) return null;
        if (!e.alive(System.currentTimeMillis())) {
            SORTS.remove(k);
            return null;
        }
        return e.value();
    }

    public static synchronized void putSorts(String sourceKey, List<RssSource.SortEntry> sorts) {
        String k = norm(sourceKey);
        if (k.isEmpty() || sorts == null) return;
        SORTS.put(k, new Entry<>(List.copyOf(sorts), System.currentTimeMillis() + SORTS_TTL_MS));
    }

    // ------------------------------------------------------------------
    //  文章列表缓存
    // ------------------------------------------------------------------

    public static synchronized List<RssArticle> getArticles(String sourceKey, String sortUrl) {
        String k = feedKey(sourceKey, sortUrl);
        Entry<List<RssArticle>> e = ARTICLES.get(k);
        if (e == null) return null;
        if (!e.alive(System.currentTimeMillis())) {
            ARTICLES.remove(k);
            return null;
        }
        return e.value();
    }

    public static synchronized void putArticles(String sourceKey, String sortUrl, List<RssArticle> articles) {
        if (articles == null) return;
        String k = feedKey(sourceKey, sortUrl);
        ARTICLES.put(k, new Entry<>(List.copyOf(articles), System.currentTimeMillis() + ARTICLES_TTL_MS));
    }

    /** 预取去重标记：返回 true 表示当前调用方获得该分类的后台预取权。 */
    public static boolean tryBeginPrefetch(String sourceKey, String sortUrl) {
        if (getArticles(sourceKey, sortUrl) != null) return false;
        return IN_FLIGHT_PREFETCH.add(feedKey(sourceKey, sortUrl));
    }

    public static void endPrefetch(String sourceKey, String sortUrl) {
        IN_FLIGHT_PREFETCH.remove(feedKey(sourceKey, sortUrl));
    }

    // ------------------------------------------------------------------
    //  文章正文缓存
    // ------------------------------------------------------------------

    public static synchronized RssFeedFetcher.ArticleBody getBody(String sourceKey, String articleLink, String sortName) {
        String k = bodyKey(sourceKey, articleLink, sortName);
        Entry<RssFeedFetcher.ArticleBody> e = BODIES.get(k);
        if (e == null) return null;
        if (!e.alive(System.currentTimeMillis())) {
            BODIES.remove(k);
            return null;
        }
        return e.value();
    }

    public static synchronized void putBody(String sourceKey, String articleLink, String sortName,
                                            RssFeedFetcher.ArticleBody body) {
        if (body == null) return;
        String k = bodyKey(sourceKey, articleLink, sortName);
        BODIES.put(k, new Entry<>(body, System.currentTimeMillis() + BODY_TTL_MS));
    }

    // ------------------------------------------------------------------
    //  主动失效（刷新按钮调用）
    // ------------------------------------------------------------------

    public static synchronized void invalidateSource(String sourceKey) {
        String prefix = norm(sourceKey) + "\u0000";
        SORTS.remove(norm(sourceKey));
        removeByPrefix(ARTICLES, prefix);
        removeByPrefix(BODIES, prefix);
    }

    public static synchronized void invalidateArticles(String sourceKey, String sortUrl) {
        ARTICLES.remove(feedKey(sourceKey, sortUrl));
    }

    public static synchronized void invalidateBody(String sourceKey, String articleLink, String sortName) {
        BODIES.remove(bodyKey(sourceKey, articleLink, sortName));
    }

    public static synchronized void clearAll() {
        SORTS.clear();
        ARTICLES.clear();
        BODIES.clear();
        IN_FLIGHT_PREFETCH.clear();
    }

    private static <V> void removeByPrefix(Map<String, Entry<V>> map, String prefix) {
        Iterator<String> it = map.keySet().iterator();
        while (it.hasNext()) {
            if (it.next().startsWith(prefix)) it.remove();
        }
    }
}
