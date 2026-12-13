package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.data.OnlineBook;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;

/**
 * 虚拟化可搜索目录：数千章仍只绘制可见行；已读章节弱化、当前章强调、未读章正常。
 */
final class TocListWidget extends VList {

    private static final int ROW_H = 15;

    private record Entry(int originalIndex, String title) {}

    private final List<Entry> allEntries = new ArrayList<>();
    private List<Entry> filteredEntries = List.of();
    private int currentChapter;
    private final IntConsumer onSelect;

    TocListWidget(List<OnlineBook.Chapter> chapters, int currentChapter, IntConsumer onSelect) {
        this.currentChapter = currentChapter;
        this.onSelect = onSelect;
        if (chapters != null) {
            for (int i = 0; i < chapters.size(); i++) {
                String raw = chapters.get(i).title();
                String name = (raw == null || raw.isBlank())
                        ? ModernI18n.tr("mcphoneonlinereader.page.chapter", "第 %s 章", i + 1)
                        : raw;
                allEntries.add(new Entry(i, name));
            }
        }
        this.filteredEntries = allEntries;
        padTop = 1;
        padBottom = 1;
    }

    private boolean pendingInitialScroll = true;

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        if (pendingInitialScroll && height > 0) {
            pendingInitialScroll = false;
            scrollToOriginalChapter(currentChapter, true);
        }
    }

    void setCurrentChapter(int chapterIndex) {
        this.currentChapter = Math.max(0, chapterIndex);
    }

    void setChapters(List<OnlineBook.Chapter> chapters, int currentChapter) {
        allEntries.clear();
        if (chapters != null) {
            for (int i = 0; i < chapters.size(); i++) {
                String raw = chapters.get(i).title();
                String name = (raw == null || raw.isBlank())
                        ? ModernI18n.tr("mcphoneonlinereader.page.chapter", "第 %s 章", i + 1)
                        : raw;
                allEntries.add(new Entry(i, name));
            }
        }
        this.currentChapter = Math.max(0, currentChapter);
        this.filteredEntries = allEntries;
        clampAfterDataChange();
        scrollToOriginalChapter(this.currentChapter, true);
    }

    void setFilter(String query) {
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            filteredEntries = allEntries;
            clampAfterDataChange();
            scrollToOriginalChapter(currentChapter, true);
            return;
        }
        List<Entry> matched = new ArrayList<>();
        for (Entry e : allEntries) {
            if (e.title().toLowerCase(Locale.ROOT).contains(q)
                    || String.valueOf(e.originalIndex() + 1).contains(q)) {
                matched.add(e);
            }
        }
        filteredEntries = matched;
        scroll.snap(0f);
        clampAfterDataChange();
    }

    void scrollToOriginalChapter(int originalIndex, boolean immediate) {
        int pos = 0;
        for (int i = 0; i < filteredEntries.size(); i++) {
            if (filteredEntries.get(i).originalIndex() == originalIndex) {
                pos = i;
                break;
            }
        }
        scrollToRow(pos, immediate);
    }

    int filteredCount() {
        return filteredEntries.size();
    }

    @Override
    protected int rowHeight() {
        return ROW_H;
    }

    @Override
    protected int rowCount() {
        return filteredEntries.size();
    }

    @Override
    protected void drawEmpty(AeroGraphics g) {
        AeroPalette p = g.palette();
        Ui.textCenter(g, ModernI18n.tr("mcphoneonlinereader.toc.no_match", "没有匹配的章节"),
                x + width / 2, y + Math.min(height / 2, 24) - 4, p.textSecondary());
    }

    @Override
    protected void drawRow(AeroGraphics g, int index, int rx, int ry, int rw, boolean hov) {
        AeroPalette p = g.palette();
        Entry entry = filteredEntries.get(index);
        boolean active = entry.originalIndex() == currentChapter;
        boolean read = entry.originalIndex() < currentChapter;
        if (active) {
            g.fillRounded(rx + 1, ry + 1, rw - 2, ROW_H - 2, 5, Ui.tonal(p));
            Ui.rect(g, rx + 1, ry + 4, 2, ROW_H - 8, p.accentColor());
        } else if (hov) {
            g.fillRounded(rx + 1, ry + 1, rw - 2, ROW_H - 2, 5, Ui.hover(p));
        }
        int textY = ry + (ROW_H - Ui.LINE_H) / 2;
        int right = rx + rw - 4;
        if (rw >= 92) {
            String badge = String.valueOf(entry.originalIndex() + 1);
            int bw = Ui.tw(badge);
            Ui.text(g, badge, right - bw, textY,
                    active ? p.accentColor() : AeroPalette.scaleAlpha(p.textSecondary(), 0.7f));
            right -= bw + 5;
        }
        int color = active ? p.accentColor() : (read ? AeroPalette.scaleAlpha(p.textSecondary(), 0.85f) : p.textPrimary());
        g.drawText(g.ellipsize(entry.title(), Math.max(8, right - (rx + 6))), rx + 6, textY, color);
    }

    @Override
    protected void rowClicked(int index, double mx, double my, int rx, int ry, int rw, int button) {
        if (button == 0 && onSelect != null) onSelect.accept(filteredEntries.get(index).originalIndex());
    }
}
