package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.data.OnlineBook;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.IntConsumer;

/**
 * 虚拟化可搜索目录（原生支持分卷分组与折叠展开）：
 * <ul>
 *   <li>无分卷时保持轻量化平铺列表；</li>
 *   <li>含分卷时自动按连续分卷插入可点击折叠/展开的卷标题行，支持一键全折/全展，
 *       且搜索同时匹配章节名、卷名与章节序号；</li>
 *   <li>数千章仍仅绘制可见行；已读章节弱化、当前章与当前卷强调、未读章正常。</li>
 * </ul>
 */
final class TocListWidget extends VList {

    private static final int ROW_H = 15;

    private record Entry(int originalIndex, String title, String volume, int groupId) {}

    private record VolumeGroup(int groupId, String name, int firstOriginalIndex, int lastOriginalIndex, int chapterCount) {
        boolean containsChapter(int chapterIndex) {
            return chapterIndex >= firstOriginalIndex && chapterIndex <= lastOriginalIndex;
        }
    }

    private record DisplayRow(boolean isVolumeHeader, int groupId, String title,
                              int originalIndex, int chapterCount,
                              int firstOriginalIndex, int lastOriginalIndex) {}

    private final List<Entry> allEntries = new ArrayList<>();
    private final List<VolumeGroup> groups = new ArrayList<>();
    private final Set<Integer> collapsedGroups = new HashSet<>();
    private List<DisplayRow> visibleRows = List.of();
    private boolean hasVolumes;
    private String activeQuery = "";
    private int currentChapter;
    private final IntConsumer onSelect;

    TocListWidget(List<OnlineBook.Chapter> chapters, int currentChapter, IntConsumer onSelect) {
        this.currentChapter = Math.max(0, currentChapter);
        this.onSelect = onSelect;
        loadChaptersInternal(chapters);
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

    boolean hasVolumes() {
        return hasVolumes;
    }

    int volumeCount() {
        int named = 0;
        for (VolumeGroup g : groups) {
            if (!g.name().isEmpty()) named++;
        }
        return named;
    }

    boolean allCollapsed() {
        if (!hasVolumes) return false;
        int named = 0;
        for (VolumeGroup g : groups) {
            if (g.name().isEmpty()) continue;
            named++;
            if (!collapsedGroups.contains(g.groupId())) return false;
        }
        return named > 0;
    }

    void toggleCollapseAll() {
        if (!hasVolumes) return;
        if (allCollapsed()) {
            collapsedGroups.clear();
            rebuildVisibleRows();
            clampAfterDataChange();
            scrollToOriginalChapter(currentChapter, false);
        } else {
            collapsedGroups.clear();
            for (VolumeGroup g : groups) {
                if (!g.name().isEmpty()) {
                    collapsedGroups.add(g.groupId());
                }
            }
            rebuildVisibleRows();
            clampAfterDataChange();
            scrollToVolumeOfChapter(currentChapter, false);
        }
    }

    void setCurrentChapter(int chapterIndex) {
        this.currentChapter = Math.max(0, chapterIndex);
    }

    void setChapters(List<OnlineBook.Chapter> chapters, int currentChapter) {
        this.currentChapter = Math.max(0, currentChapter);
        this.activeQuery = "";
        this.collapsedGroups.clear();
        loadChaptersInternal(chapters);
        clampAfterDataChange();
        scrollToOriginalChapter(this.currentChapter, true);
    }

    void setFilter(String query) {
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        this.activeQuery = q;
        rebuildVisibleRows();
        if (q.isEmpty()) {
            clampAfterDataChange();
            scrollToOriginalChapter(currentChapter, true);
        } else {
            scroll.snap(0f);
            clampAfterDataChange();
        }
    }

    void scrollToOriginalChapter(int originalIndex, boolean immediate) {
        // 若目标章节所在卷处于折叠态，自动展开该卷再定位
        if (hasVolumes && activeQuery.isEmpty()) {
            int targetGroup = groupIdOfChapter(originalIndex);
            if (targetGroup >= 0 && collapsedGroups.remove(targetGroup)) {
                rebuildVisibleRows();
                clampAfterDataChange();
            }
        }
        int pos = 0;
        for (int i = 0; i < visibleRows.size(); i++) {
            DisplayRow row = visibleRows.get(i);
            if (!row.isVolumeHeader() && row.originalIndex() == originalIndex) {
                pos = i;
                break;
            }
        }
        scrollToRow(pos, immediate);
    }

    private void scrollToVolumeOfChapter(int originalIndex, boolean immediate) {
        int targetGroup = groupIdOfChapter(originalIndex);
        int pos = 0;
        for (int i = 0; i < visibleRows.size(); i++) {
            DisplayRow row = visibleRows.get(i);
            if (row.isVolumeHeader() && row.groupId() == targetGroup) {
                pos = i;
                break;
            }
        }
        scrollToRow(pos, immediate);
    }

    int filteredCount() {
        return visibleRows.size();
    }

    private void loadChaptersInternal(List<OnlineBook.Chapter> chapters) {
        allEntries.clear();
        groups.clear();
        hasVolumes = false;

        if (chapters != null && !chapters.isEmpty()) {
            boolean anyVol = false;
            for (OnlineBook.Chapter c : chapters) {
                if (c != null && c.hasVolume()) {
                    anyVol = true;
                    break;
                }
            }
            hasVolumes = anyVol;

            if (!hasVolumes) {
                for (int i = 0; i < chapters.size(); i++) {
                    OnlineBook.Chapter ch = chapters.get(i);
                    String raw = ch == null ? "" : ch.title();
                    String name = (raw == null || raw.isBlank())
                            ? ModernI18n.tr("mcphoneonlinereader.page.chapter", "第 %s 章", i + 1)
                            : raw;
                    allEntries.add(new Entry(i, name, "", -1));
                }
            } else {
                String curVol = null;
                int curGroupId = -1;
                int groupFirst = 0;
                int groupCount = 0;
                for (int i = 0; i < chapters.size(); i++) {
                    OnlineBook.Chapter ch = chapters.get(i);
                    String raw = ch == null ? "" : ch.title();
                    String name = (raw == null || raw.isBlank())
                            ? ModernI18n.tr("mcphoneonlinereader.page.chapter", "第 %s 章", i + 1)
                            : raw;
                    String vol = (ch == null || !ch.hasVolume()) ? "" : ch.volume();
                    if (curGroupId < 0 || !vol.equals(curVol)) {
                        if (curGroupId >= 0) {
                            groups.add(new VolumeGroup(curGroupId, curVol, groupFirst, i - 1, groupCount));
                        }
                        curGroupId++;
                        curVol = vol;
                        groupFirst = i;
                        groupCount = 0;
                    }
                    allEntries.add(new Entry(i, name, vol, curGroupId));
                    groupCount++;
                }
                if (curGroupId >= 0) {
                    groups.add(new VolumeGroup(curGroupId, curVol, groupFirst, chapters.size() - 1, groupCount));
                }
            }
        }
        rebuildVisibleRows();
    }

    private void rebuildVisibleRows() {
        if (allEntries.isEmpty()) {
            visibleRows = List.of();
            return;
        }
        List<DisplayRow> out = new ArrayList<>(allEntries.size() + groups.size());
        if (!hasVolumes) {
            for (Entry e : allEntries) {
                if (activeQuery.isEmpty() || matchesEntry(e, activeQuery)) {
                    out.add(new DisplayRow(false, -1, e.title(), e.originalIndex(), 0, -1, -1));
                }
            }
            visibleRows = out;
            return;
        }

        if (activeQuery.isEmpty()) {
            for (VolumeGroup g : groups) {
                boolean hasHeader = !g.name().isEmpty();
                if (hasHeader) {
                    out.add(new DisplayRow(true, g.groupId(), g.name(), -1,
                            g.chapterCount(), g.firstOriginalIndex(), g.lastOriginalIndex()));
                }
                if (hasHeader && collapsedGroups.contains(g.groupId())) {
                    continue;
                }
                for (int i = g.firstOriginalIndex(); i <= g.lastOriginalIndex(); i++) {
                    Entry e = allEntries.get(i);
                    out.add(new DisplayRow(false, g.groupId(), e.title(), e.originalIndex(), 0, -1, -1));
                }
            }
        } else {
            for (VolumeGroup g : groups) {
                boolean volMatches = !g.name().isEmpty() && g.name().toLowerCase(Locale.ROOT).contains(activeQuery);
                List<Entry> matched = null;
                if (!volMatches) {
                    for (int i = g.firstOriginalIndex(); i <= g.lastOriginalIndex(); i++) {
                        Entry e = allEntries.get(i);
                        if (matchesEntry(e, activeQuery)) {
                            if (matched == null) matched = new ArrayList<>();
                            matched.add(e);
                        }
                    }
                    if (matched == null) continue;
                }
                boolean hasHeader = !g.name().isEmpty();
                int shownCount = volMatches ? g.chapterCount() : matched.size();
                if (hasHeader) {
                    out.add(new DisplayRow(true, g.groupId(), g.name(), -1,
                            shownCount, g.firstOriginalIndex(), g.lastOriginalIndex()));
                }
                if (hasHeader && collapsedGroups.contains(g.groupId())) {
                    continue;
                }
                if (volMatches) {
                    for (int i = g.firstOriginalIndex(); i <= g.lastOriginalIndex(); i++) {
                        Entry e = allEntries.get(i);
                        out.add(new DisplayRow(false, g.groupId(), e.title(), e.originalIndex(), 0, -1, -1));
                    }
                } else {
                    for (Entry e : matched) {
                        out.add(new DisplayRow(false, g.groupId(), e.title(), e.originalIndex(), 0, -1, -1));
                    }
                }
            }
        }
        visibleRows = out;
    }

    private static boolean matchesEntry(Entry e, String q) {
        return e.title().toLowerCase(Locale.ROOT).contains(q)
                || String.valueOf(e.originalIndex() + 1).contains(q);
    }

    private int groupIdOfChapter(int originalIndex) {
        if (originalIndex < 0 || originalIndex >= allEntries.size()) return -1;
        return allEntries.get(originalIndex).groupId();
    }

    @Override
    protected int rowHeight() {
        return ROW_H;
    }

    @Override
    protected int rowCount() {
        return visibleRows.size();
    }

    @Override
    protected void drawEmpty(AeroGraphics g) {
        AeroPalette p = g.palette();
        Ui.textCenter(g, ModernI18n.tr("mcphoneonlinereader.toc.no_match", "没有匹配的章节"),
                x + width / 2, y + Math.min(height / 2, 24) - 4, p.textSecondary());
    }

    @Override
    protected void drawRow(AeroGraphics g, int index, int rx, int ry, int rw, boolean hov) {
        DisplayRow row = visibleRows.get(index);
        if (row.isVolumeHeader()) {
            drawVolumeRow(g, row, rx, ry, rw, hov);
        } else {
            drawChapterRow(g, row, rx, ry, rw, hov);
        }
    }

    private void drawVolumeRow(AeroGraphics g, DisplayRow row, int rx, int ry, int rw, boolean hov) {
        AeroPalette p = g.palette();
        boolean collapsed = collapsedGroups.contains(row.groupId());
        boolean containsCurrent = currentChapter >= row.firstOriginalIndex()
                && currentChapter <= row.lastOriginalIndex();
        boolean finishedVol = currentChapter > row.lastOriginalIndex();

        int bg = hov
                ? Ui.hover(p)
                : (containsCurrent
                ? AeroPalette.scaleAlpha(Ui.tonal(p), 0.72f)
                : AeroPalette.scaleAlpha(Ui.hair(p), 0.48f));
        g.fillRounded(rx + 1, ry + 1, rw - 2, ROW_H - 2, 4, bg);
        if (containsCurrent) {
            Ui.rect(g, rx + 1, ry + 3, 2, ROW_H - 6, p.accentColor());
        }

        int arrowColor = containsCurrent ? p.accentColor() : p.textSecondary();
        drawFoldArrow(g, rx + 5, ry + ROW_H / 2, collapsed, arrowColor);

        int textY = ry + (ROW_H - Ui.LINE_H) / 2;
        int right = rx + rw - 4;
        if (rw >= 86) {
            String badge = (collapsed && containsCurrent && activeQuery.isEmpty())
                    ? ((currentChapter - row.firstOriginalIndex() + 1) + "/" + row.chapterCount())
                    : ModernI18n.tr("mcphoneonlinereader.toc.volume_count", "%s章", row.chapterCount());
            int bw = Ui.tw(badge);
            int badgeColor = containsCurrent
                    ? p.accentColor()
                    : AeroPalette.scaleAlpha(p.textSecondary(), 0.78f);
            Ui.text(g, badge, right - bw, textY, badgeColor);
            right -= bw + 5;
        }

        int titleColor = containsCurrent
                ? p.accentColor()
                : (finishedVol ? AeroPalette.scaleAlpha(p.textSecondary(), 0.92f) : p.textPrimary());
        int textX = rx + 12;
        int availW = Math.max(8, right - textX);
        Ui.marqueeText(g, row.title(), textX, textY, availW, titleColor, 20f, 1.4f, 22);
    }

    private void drawChapterRow(AeroGraphics g, DisplayRow row, int rx, int ry, int rw, boolean hov) {
        AeroPalette p = g.palette();
        boolean active = row.originalIndex() == currentChapter;
        boolean read = row.originalIndex() < currentChapter;
        int indent = (hasVolumes && row.groupId() >= 0 && !groups.get(row.groupId()).name().isEmpty()) ? 5 : 0;

        if (active) {
            g.fillRounded(rx + 1 + indent, ry + 1, Math.max(4, rw - 2 - indent), ROW_H - 2, 5, Ui.tonal(p));
            Ui.rect(g, rx + 1 + indent, ry + 4, 2, ROW_H - 8, p.accentColor());
        } else if (hov) {
            g.fillRounded(rx + 1 + indent, ry + 1, Math.max(4, rw - 2 - indent), ROW_H - 2, 5, Ui.hover(p));
        }

        if (indent > 0) {
            Ui.rect(g, rx + 4, ry, 1, ROW_H, AeroPalette.scaleAlpha(Ui.hair(p), 0.55f));
        }

        int textY = ry + (ROW_H - Ui.LINE_H) / 2;
        int right = rx + rw - 4;
        if (rw >= 92) {
            String badge = String.valueOf(row.originalIndex() + 1);
            int bw = Ui.tw(badge);
            Ui.text(g, badge, right - bw, textY,
                    active ? p.accentColor() : AeroPalette.scaleAlpha(p.textSecondary(), 0.7f));
            right -= bw + 5;
        }
        int textX = rx + 6 + indent;
        int availW = Math.max(8, right - textX);
        int color = active ? p.accentColor() : (read ? AeroPalette.scaleAlpha(p.textSecondary(), 0.85f) : p.textPrimary());
        if (active || hov) {
            Ui.marqueeText(g, row.title(), textX, textY, availW, color, 22f, 1.2f, 20);
        } else {
            g.drawText(g.ellipsize(row.title(), availW), textX, textY, color);
        }
    }

    /** 绘制精致的 5px 折叠指示箭头（折叠朝右 ▸，展开朝下 ▾）。 */
    private static void drawFoldArrow(AeroGraphics g, int x, int cy, boolean collapsed, int color) {
        if (collapsed) {
            Ui.rect(g, x + 1, cy - 2, 1, 5, color);
            Ui.rect(g, x + 2, cy - 1, 1, 3, color);
            Ui.rect(g, x + 3, cy, 1, 1, color);
        } else {
            Ui.rect(g, x, cy - 1, 5, 1, color);
            Ui.rect(g, x + 1, cy, 3, 1, color);
            Ui.rect(g, x + 2, cy + 1, 1, 1, color);
        }
    }

    @Override
    protected void rowClicked(int index, double mx, double my, int rx, int ry, int rw, int button) {
        if (button != 0) return;
        DisplayRow row = visibleRows.get(index);
        if (row.isVolumeHeader()) {
            if (!collapsedGroups.add(row.groupId())) {
                collapsedGroups.remove(row.groupId());
            }
            rebuildVisibleRows();
            clampAfterDataChange();
            return;
        }
        if (onSelect != null) {
            onSelect.accept(row.originalIndex());
        }
    }
}
