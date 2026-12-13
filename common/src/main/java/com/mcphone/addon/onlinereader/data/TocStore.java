package com.mcphone.addon.onlinereader.data;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 在线书的"已打开"上下文暂存 —— 书架上点一本收藏的在线书，要靠它找回源与详情地址。
 *
 * <h2>为什么只记最近几本</h2>
 *
 * {@link OnlineBook.Opened} 攥着整本书的目录（几百条 title+url），留在静态表上是内存泄漏的
 * 形状。容量限到个位数：玩家同时在读的不会超过两三本，超了挤掉最老的——那本下次点开
 * 重新拉一次目录就是，缓存文件还在，正文一章都不用重下。
 *
 * <h2>重启之后呢</h2>
 *
 * 不在了。收藏条目里存着 sourceKey 与 detailUrl（{@code OnlineBookSource} 负责编码进
 * BookRef 的 id），点开时从磁盘缓存重建 Opened：toc.txt 在就秒开，不在就重抓详情页。
 * 这张表只是省一次磁盘读的热缓存。
 */
public final class TocStore {

    private TocStore() {}

    private static final int MAX = 8;

    /** cacheKey（在线目录名）→ Opened */
    private static final LinkedHashMap<String, OnlineBook.Opened> HOT =
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, OnlineBook.Opened> eldest) {
                    return size() > MAX;
                }
            };

    public static synchronized void remember(OnlineBook.Opened opened) {
        if (opened == null) return;
        HOT.put(opened.cacheKey(), opened);
    }

    public static synchronized OnlineBook.Opened find(String cacheKey) {
        return HOT.get(cacheKey);
    }

    public static synchronized void forget(String cacheKey) {
        HOT.remove(cacheKey);
    }
}
