package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.data.AggregatedHit;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 虚拟化聚合搜索结果列表（对齐 Legado MD3 三行书卡 + 底部翻页加载更多）：
 * <ul>
 *   <li>第一行：书名 + 多书源数量胶囊；</li>
 *   <li>第二行：作者 · 分类/字数（或主书源）；</li>
 *   <li>第三行：最新章节（无最新章节时展示主书源或简介摘要）。</li>
 * </ul>
 */
final class HitList extends VList {

    private static final int ROW_H = 34;

    private final List<AggregatedHit> hits = new ArrayList<>();
    private String selectedKey;
    private final Consumer<AggregatedHit> onTap;
    private Runnable onLoadMore;
    private boolean loadMoreVisible;
    private boolean loadingMore;
    private int nextPageNumber = 2;

    HitList(Consumer<AggregatedHit> onTap) {
        this.onTap = onTap;
    }

    void setOnLoadMore(Runnable onLoadMore) {
        this.onLoadMore = onLoadMore;
    }

    void setLoadMoreState(boolean visible, boolean loading, int nextPageNum) {
        this.loadMoreVisible = visible;
        this.loadingMore = loading;
        this.nextPageNumber = Math.max(2, nextPageNum);
        clampAfterDataChange();
    }

    static String keyOf(AggregatedHit hit) {
        return hit.identityKey();
    }

    /** 更新数据并保持滚动位置（流式聚合追加时不跳动）。 */
    void setHits(List<AggregatedHit> source, String selectedKey) {
        hits.clear();
        hits.addAll(source);
        this.selectedKey = selectedKey;
        clampAfterDataChange();
    }

    void setSelectedKey(String key) {
        this.selectedKey = key;
    }

    int count() {
        return hits.size();
    }

    @Override
    protected int rowHeight() {
        return ROW_H;
    }

    @Override
    protected int rowCount() {
        return hits.size() + (loadMoreVisible && !hits.isEmpty() ? 1 : 0);
    }

    @Override
    protected void drawRow(AeroGraphics g, int index, int rx, int ry, int rw, boolean hov) {
        AeroPalette p = g.palette();
        if (index >= hits.size()) {
            // 底部“加载下一页”行
            int ph = 18;
            int py = ry + (ROW_H - ph) / 2;
            int bg = hov && !loadingMore ? Ui.tonalStrong(p) : Ui.tonal(p);
            g.fillRounded(rx + 6, py, Math.max(24, rw - 12), ph, ph / 2, bg);
            String label = loadingMore
                    ? ModernI18n.tr("mcphoneonlinereader.search.loading_more", "正在加载更多…")
                    : ModernI18n.tr("mcphoneonlinereader.search.load_more", "加载第 %s 页", nextPageNumber);
            Ui.textCenter(g, Ui.fit(g, label, Math.max(20, rw - 24)),
                    rx + rw / 2, py + (ph - Ui.LINE_H) / 2, p.accentColor());
            return;
        }

        AggregatedHit hit = hits.get(index);
        boolean selected = selectedKey != null && selectedKey.equals(keyOf(hit));
        if (selected) {
            g.fillRounded(rx, ry + 1, rw, ROW_H - 2, 5, Ui.tonal(p));
            Ui.rect(g, rx, ry + 8, 2, ROW_H - 16, p.accentColor());
        } else if (hov) {
            g.fillRounded(rx, ry + 1, rw, ROW_H - 2, 5, Ui.hover(p));
        }

        int coverW = 18;
        int coverH = Math.min(ROW_H - 6, BookCoverDrawable.heightFor(coverW));
        int cx = rx + 4;
        BookCoverDrawable.drawPlain(g, cx, ry + (ROW_H - coverH) / 2, coverW, coverH,
                hit.title(), hit.coverUrl(), hit.detailUrl(), hit.origins());

        int textX = cx + coverW + 5;
        int textW = Math.max(12, rx + rw - textX - 4);

        // 第一行：书名 + 多源数徽标
        int titleMaxW = textW;
        int originCount = hit.originCount();
        if (originCount > 1) {
            String badge = textW >= 62
                    ? ModernI18n.tr("mcphoneonlinereader.source.count_short", "%s源", originCount)
                    : ModernI18n.tr("mcphoneonlinereader.source.count_tiny", "%s源", originCount);
            int pillW = Ui.tw(badge) + 6;
            if (textW - pillW - 3 >= 16) {
                int px = textX + textW - pillW;
                g.fillRounded(px, ry + 2, pillW, 10, 5, Ui.tonal(p));
                Ui.text(g, badge, px + 3, ry + 3, p.accentColor());
                titleMaxW = px - textX - 3;
            }
        }
        g.drawText(g.ellipsize(hit.title(), Math.max(8, titleMaxW)), textX, ry + 3, p.textPrimary());

        // 第二行：作者 · 分类/字数（缺省回退主书源）
        String line2 = buildSecondLine(hit);
        g.drawText(g.ellipsize(line2, textW), textX, ry + 13, p.textSecondary());

        // 第三行：最新章节（无最新章节则显示主书源或简介摘要）
        String line3 = buildThirdLine(hit);
        g.drawText(g.ellipsize(line3, textW), textX, ry + 23,
                AeroPalette.scaleAlpha(p.textSecondary(), 0.78f));

        if (!selected && !hov) {
            Ui.hline(g, textX, ry + ROW_H - 1, Math.max(0, rx + rw - textX), AeroPalette.scaleAlpha(Ui.hair(p), 0.5f));
        }
    }

    private static String buildSecondLine(AggregatedHit hit) {
        StringBuilder sb = new StringBuilder();
        if (!hit.author().isBlank()) sb.append(hit.author());
        if (!hit.kind().isBlank()) {
            if (!sb.isEmpty()) sb.append(" · ");
            sb.append(hit.kind());
        }
        if (!hit.wordCount().isBlank()) {
            if (!sb.isEmpty()) sb.append(" · ");
            sb.append(hit.wordCount());
        }
        if (sb.isEmpty()) return hit.sourceName();
        return sb.toString();
    }

    private static String buildThirdLine(AggregatedHit hit) {
        if (!hit.lastChapter().isBlank()) {
            return ModernI18n.tr("mcphoneonlinereader.search.latest_prefix", "最新：%s", hit.lastChapter());
        }
        if (!hit.intro().isBlank()) {
            return hit.intro().replaceAll("\\s+", " ");
        }
        return hit.sourceName();
    }

    @Override
    protected void rowClicked(int index, double mx, double my, int rx, int ry, int rw, int button) {
        if (index >= hits.size()) {
            if (!loadingMore && onLoadMore != null) onLoadMore.run();
            return;
        }
        if (onTap != null && index >= 0) onTap.accept(hits.get(index));
    }
}
