package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.data.BookStore;
import com.mcphone.addon.onlinereader.data.ProgressStore;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;

import java.util.List;
import java.util.function.Consumer;

/**
 * 虚拟化书架：列表（每行 29px，书封 + 书名 + 章节 + 进度丝带 + ⋮）与封面网格（3:4 书封）。
 */
final class BookshelfView extends VList {

    private static final int LIST_ROW_H = 29;
    private static final int GRID_GAP = 5;
    private static final int TITLE_H = 11;

    private List<BookStore.CachedBook> books = List.of();
    private boolean gridMode;
    private boolean showMore = true;
    private String selectedKey;
    private final Consumer<BookStore.CachedBook> onOpen;
    private final Consumer<BookStore.CachedBook> onMenu;

    private int cols = 3;
    private int cellW = 28;
    private int coverH = 37;

    BookshelfView(Consumer<BookStore.CachedBook> onOpen, Consumer<BookStore.CachedBook> onMenu) {
        this.onOpen = onOpen;
        this.onMenu = onMenu;
    }

    void setBooks(List<BookStore.CachedBook> books, boolean gridMode) {
        this.books = books == null ? List.of() : books;
        this.gridMode = gridMode;
        computeGrid();
        clampAfterDataChange();
    }

    void setShowMore(boolean showMore) {
        this.showMore = showMore;
    }

    void setSelectedCacheKey(String key) {
        this.selectedKey = key;
    }

    int bookCount() {
        return books.size();
    }

    private void computeGrid() {
        int usable = Math.max(30, width - 4);
        cols = usable < 86 ? 2 : (usable < 150 ? 3 : (usable < 220 ? 4 : 5));
        cellW = Math.max(18, (usable - GRID_GAP * (cols - 1)) / cols);
        coverH = BookCoverDrawable.heightFor(cellW);
    }

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        computeGrid();
        clampAfterDataChange();
    }

    @Override
    protected int rowHeight() {
        return gridMode ? coverH + TITLE_H + GRID_GAP : LIST_ROW_H;
    }

    @Override
    protected int rowCount() {
        if (books.isEmpty()) return 0;
        return gridMode ? (books.size() + cols - 1) / cols : books.size();
    }

    private static String refererOf(BookStore.CachedBook cached) {
        if (cached.detailUrl() != null && !cached.detailUrl().isBlank()) return cached.detailUrl();
        return cached.source() != null ? cached.source().url() : null;
    }

    @Override
    protected void drawRow(AeroGraphics g, int index, int rx, int ry, int rw, boolean hovered) {
        if (gridMode) {
            drawGridRow(g, index, rx, ry, rw);
        } else {
            drawListRow(g, books.get(index), rx, ry, rw, hovered);
        }
    }

    private void drawListRow(AeroGraphics g, BookStore.CachedBook cached, int rx, int ry, int rw, boolean hov) {
        AeroPalette p = g.palette();
        boolean selected = selectedKey != null && selectedKey.equals(cached.cacheKey());
        if (selected) {
            g.fillRounded(rx, ry + 1, rw, LIST_ROW_H - 2, 5, Ui.tonal(p));
            Ui.rect(g, rx, ry + 8, 2, LIST_ROW_H - 16, p.accentColor());
        } else if (hov) {
            g.fillRounded(rx, ry + 1, rw, LIST_ROW_H - 2, 5, Ui.hover(p));
        }

        ProgressStore.Spot spot = ProgressStore.get(cached.cacheKey());
        int total = Math.max(1, cached.chapters().size());
        int readIdx = Math.max(0, Math.min(spot.chapter(), total - 1));
        boolean fresh = readIdx == 0 && spot.page() == 0;
        boolean finished = total > 1 && readIdx >= total - 1;
        float frac = fresh ? 0f : (readIdx + 1f) / total;

        int coverW = 16;
        int coverHh = BookCoverDrawable.heightFor(coverW);
        int cx = rx + 4;
        int cy = ry + (LIST_ROW_H - coverHh) / 2;
        BookCoverDrawable.draw(g, cx, cy, coverW, coverHh, cached.title(),
                cached.coverUrl(), refererOf(cached), cached.origins(), -1f, finished, fresh);

        int textX = cx + coverW + 5;
        int moreW = showMore ? 12 : 0;
        int textW = Math.max(12, rx + rw - textX - 4);

        g.drawText(g.ellipsize(cached.title(), Math.max(8, textW - moreW)), textX, ry + 3, p.textPrimary());

        String chapTitle = cached.chapters().isEmpty() ? "" : cached.chapters().get(readIdx).title();
        if (chapTitle == null || chapTitle.isBlank()) {
            chapTitle = ModernI18n.tr("mcphoneonlinereader.page.chapter", "第 %s 章", readIdx + 1);
        }
        String pct = fresh
                ? ModernI18n.tr("mcphoneonlinereader.shelf.unread_tag", "未读")
                : (finished ? ModernI18n.tr("mcphoneonlinereader.shelf.finished", "已读完")
                : Math.round(frac * 100f) + "%");
        int pctW = Ui.tw(pct);
        int pctColor = fresh ? Ui.warm(p) : (finished ? Ui.warm(p) : p.accentColor());
        Ui.textRight(g, pct, textX + textW, ry + 13, pctColor);
        int chapMaxW = textW - pctW - 4;
        if (chapMaxW >= 10) {
            Ui.text(g, g.ellipsize(chapTitle, chapMaxW), textX, ry + 13, p.textSecondary());
        }

        Ui.progress(g, textX, ry + 24, textW, 2, frac, finished ? Ui.warm(p) : p.accentColor(), Ui.track(p));

        if (showMore) {
            int mx = rx + rw - 13;
            boolean moreHov = g.hovered(mx, ry + 1, 13, 13);
            if (moreHov) g.fillRounded(mx + 1, ry + 2, 11, 11, 5, Ui.tonal(p));
            Glyph.MORE.draw(g, mx + 2, ry + 3, moreHov ? p.accentColor() : p.textSecondary());
        }

        if (!selected && !hov) {
            Ui.hline(g, textX, ry + LIST_ROW_H - 1, Math.max(0, rx + rw - textX), AeroPalette.scaleAlpha(Ui.hair(p), 0.55f));
        }
    }

    private void drawGridRow(AeroGraphics g, int row, int rx, int ry, int rw) {
        AeroPalette p = g.palette();
        for (int c = 0; c < cols; c++) {
            int idx = row * cols + c;
            if (idx >= books.size()) break;
            BookStore.CachedBook cached = books.get(idx);
            int cx = rx + c * (cellW + GRID_GAP);
            boolean selected = selectedKey != null && selectedKey.equals(cached.cacheKey());
            boolean hov = g.hovered(cx, ry, cellW, coverH + TITLE_H);

            if (selected) {
                g.fillRounded(cx - 2, ry - 2, cellW + 4, coverH + TITLE_H + 3, 6, Ui.tonalStrong(p));
            } else if (hov) {
                g.fillRounded(cx - 2, ry - 2, cellW + 4, coverH + TITLE_H + 3, 6, Ui.hover(p));
            }

            ProgressStore.Spot spot = ProgressStore.get(cached.cacheKey());
            int total = Math.max(1, cached.chapters().size());
            int readIdx = Math.max(0, Math.min(spot.chapter(), total - 1));
            boolean fresh = readIdx == 0 && spot.page() == 0;
            boolean finished = total > 1 && readIdx >= total - 1;
            float frac = fresh ? -1f : (readIdx + 1f) / total;

            BookCoverDrawable.draw(g, cx, ry, cellW, coverH, cached.title(),
                    cached.coverUrl(), refererOf(cached), cached.origins(), frac, finished, fresh);

            if (showMore && cellW >= 22) {
                boolean moreHov = g.hovered(cx + cellW - 11, ry + 1, 10, 10);
                g.fillRounded(cx + cellW - 11, ry + 1, 10, 10, 5, moreHov ? 0xCC000000 : 0x88000000);
                Glyph.MORE.draw(g, cx + cellW - 11 + 1, ry + 1, 0xFFFFFFFF);
            }

            g.drawText(g.ellipsize(cached.title(), cellW), cx, ry + coverH + 2,
                    selected || hov ? p.textPrimary() : p.textSecondary());
        }
    }

    @Override
    protected void rowClicked(int index, double mx, double my, int rx, int ry, int rw, int button) {
        if (gridMode) {
            int col = (int) ((mx - rx) / (cellW + GRID_GAP));
            int inCell = (int) ((mx - rx) - col * (cellW + GRID_GAP));
            if (col < 0 || col >= cols || inCell >= cellW) return;
            int idx = index * cols + col;
            if (idx < 0 || idx >= books.size()) return;
            BookStore.CachedBook b = books.get(idx);
            boolean moreHit = showMore && cellW >= 22 && inCell >= cellW - 11 && my - ry <= 11;
            if (button == 1 || moreHit) {
                if (onMenu != null) onMenu.accept(b);
            } else if (onOpen != null) {
                onOpen.accept(b);
            }
            return;
        }
        BookStore.CachedBook b = books.get(index);
        boolean moreHit = showMore && mx >= rx + rw - 14 && my - ry <= 15;
        if (button == 1 || moreHit) {
            if (onMenu != null) onMenu.accept(b);
        } else if (onOpen != null) {
            onOpen.accept(b);
        }
    }
}
