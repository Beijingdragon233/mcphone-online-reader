package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.data.AggregatedHit;
import com.mcphone.addon.onlinereader.data.BookOrigin;
import com.mcphone.addon.onlinereader.data.BookStore;
import com.mcphone.addon.onlinereader.data.OfflineCacheManager;
import com.mcphone.addon.onlinereader.data.OnlineSourceLibrary;
import com.mcphone.addon.onlinereader.data.ProgressStore;
import com.mcphone.addon.onlinereader.data.SourceAuthStore;
import com.mcphone.addon.onlinereader.data.SourceDiagnostics;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.motion.SmoothValue;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 详情 / 预览 / 检视面板。平板作为右侧 Detail 面板（带表面底色），手机作为底部抽屉内容复用同一套绘制。
 * 所有按钮按真实字体宽度实测自适应，确保在 110px 手机与 180px/220px 平板均零省略、零溢出。
 */
final class DetailPanels {

    private static final int NARROW_BELOW = 84;

    private DetailPanels() {}

    private static String tr(String key, String fallback, Object... args) {
        return ModernI18n.tr(key, fallback, args);
    }

    // ================================================================
    //  书架：书籍详情（含「继续阅读 / 换源 / 删除」）
    // ================================================================

    static final class BookDetail extends AbstractModernWidget {

        private final boolean pane;
        private BookStore.CachedBook selected;
        private final Widgets.BtnRow actions = new Widgets.BtnRow().gap(2);
        private final Widgets.Btn continueFull;
        private final Widgets.Btn continueShort;
        private final Widgets.Btn switchFull;
        private final Widgets.Btn switchShort;
        private final Widgets.Btn switchIcon;
        private final Widgets.Btn deleteFull;
        private final Widgets.Btn deleteIcon;

        interface ExtraActions {
            void onFetchIntro(BookStore.CachedBook book);
            void onCacheNext50(BookStore.CachedBook book);
            void onCacheAll(BookStore.CachedBook book);
            void onCancelCache(BookStore.CachedBook book);
            void onCheckUpdate(BookStore.CachedBook book);
        }

        private final SmoothValue scroll = new SmoothValue(0f, 16f);
        private float maxScroll;
        private boolean draggingScroll;
        private int viewTop;
        private int viewBottom;
        private final ExtraActions extraActions;
        private boolean loadingIntro;
        private boolean checkingUpdate;
        private int fetchHitX, fetchHitY, fetchHitW, fetchHitH;
        private int cache50X, cache50Y, cache50W, cache50H;
        private int cacheAllX, cacheAllY, cacheAllW, cacheAllH;
        private int cancelCacheX, cancelCacheY, cancelCacheW, cancelCacheH;
        private int updateHitX, updateHitY, updateHitW, updateHitH;

        BookDetail(boolean pane,
                   Consumer<BookStore.CachedBook> onRead,
                   Consumer<BookStore.CachedBook> onSwitchSource,
                   Consumer<BookStore.CachedBook> onRemove) {
            this(pane, onRead, onSwitchSource, onRemove, null);
        }

        BookDetail(boolean pane,
                   Consumer<BookStore.CachedBook> onRead,
                   Consumer<BookStore.CachedBook> onSwitchSource,
                   Consumer<BookStore.CachedBook> onRemove,
                   ExtraActions extraActions) {
            this.pane = pane;
            this.extraActions = extraActions;
            continueFull = new Widgets.Btn(() -> tr("mcphoneonlinereader.page.continue_reading", "继续阅读"),
                    () -> { if (selected != null) onRead.accept(selected); })
                    .style(Widgets.Btn.Style.FILLED).glyph(Glyph.PLAY);
            continueShort = new Widgets.Btn(() -> tr("mcphoneonlinereader.page.continue_short", "继续"),
                    () -> { if (selected != null) onRead.accept(selected); })
                    .style(Widgets.Btn.Style.FILLED);
            switchFull = new Widgets.Btn(() -> tr("mcphoneonlinereader.source.switch", "换源"),
                    () -> { if (selected != null && onSwitchSource != null) onSwitchSource.accept(selected); })
                    .style(Widgets.Btn.Style.TONAL).glyph(Glyph.GLOBE);
            switchShort = new Widgets.Btn(() -> tr("mcphoneonlinereader.source.switch_short", "换源"),
                    () -> { if (selected != null && onSwitchSource != null) onSwitchSource.accept(selected); })
                    .style(Widgets.Btn.Style.TONAL);
            switchIcon = new Widgets.Btn("",
                    () -> { if (selected != null && onSwitchSource != null) onSwitchSource.accept(selected); })
                    .style(Widgets.Btn.Style.TONAL).glyph(Glyph.GLOBE);
            deleteFull = new Widgets.Btn(() -> tr("mcphoneonlinereader.page.delete", "删除"),
                    () -> { if (selected != null) onRemove.accept(selected); })
                    .style(Widgets.Btn.Style.DANGER).glyph(Glyph.TRASH);
            deleteIcon = new Widgets.Btn("",
                    () -> { if (selected != null) onRemove.accept(selected); })
                    .style(Widgets.Btn.Style.DANGER).glyph(Glyph.TRASH);
            actions.add(continueFull).add(continueShort)
                    .add(switchFull).add(switchShort).add(switchIcon)
                    .add(deleteFull).add(deleteIcon);
        }

        void setSelected(BookStore.CachedBook book) {
            boolean changed = this.selected == null || book == null
                    || !this.selected.cacheKey().equals(book.cacheKey());
            this.selected = book;
            if (changed) {
                scroll.snap(0f);
                maxScroll = 0f;
                draggingScroll = false;
                loadingIntro = false;
                checkingUpdate = false;
            }
        }

        void setLoadingIntro(boolean loading) {
            this.loadingIntro = loading;
        }

        void setCheckingUpdate(boolean checking) {
            this.checkingUpdate = checking;
        }

        BookStore.CachedBook selected() {
            return selected;
        }

        private int pad() {
            return pane ? 5 : 0;
        }

        private boolean narrow(int innerW) {
            return innerW < NARROW_BELOW;
        }

        private void rebuildActions(int innerW) {
            int gap = innerW < 76 ? 2 : 3;
            actions.gap(gap);
            continueFull.pad(3);
            continueShort.glyph(innerW >= 76 ? Glyph.PLAY : null).pad(3);
            switchFull.pad(3);
            switchShort.pad(3);
            switchIcon.pad(3);
            deleteFull.pad(3);
            deleteIcon.pad(3);

            if (!pane) {
                // 手机底部抽屉允许 1~2 行展示完整文字按钮，手感最友好
                boolean fullRead = continueFull.prefW() <= innerW;
                boolean fullSwitch = switchFull.prefW() <= innerW;
                boolean fullDel = deleteFull.prefW() <= innerW;
                continueFull.setVisible(fullRead);
                continueShort.setVisible(!fullRead);
                switchFull.setVisible(fullSwitch);
                switchShort.setVisible(!fullSwitch);
                switchIcon.setVisible(false);
                deleteFull.setVisible(fullDel);
                deleteIcon.setVisible(!fullDel);
                return;
            }

            // 平板右侧固定高度面板：尽量单行塞下三枚操作钮（继续 + 换源 + 删除）
            int g2 = gap * 2;
            if (continueFull.prefW() + switchFull.prefW() + deleteFull.prefW() + g2 <= innerW) {
                showOnly(true, false, true, false, false, true, false);
            } else if (continueShort.prefW() + switchFull.prefW() + deleteFull.prefW() + g2 <= innerW) {
                showOnly(false, true, true, false, false, true, false);
            } else if (continueShort.prefW() + switchShort.prefW() + deleteIcon.prefW() + g2 <= innerW) {
                showOnly(false, true, false, true, false, false, true);
            } else {
                continueShort.glyph(null).pad(3);
                if (continueShort.prefW() + switchShort.prefW() + deleteIcon.prefW() + g2 <= innerW) {
                    showOnly(false, true, false, true, false, false, true);
                } else {
                    showOnly(false, true, false, false, true, false, true);
                }
            }
        }

        private void showOnly(boolean cFull, boolean cShort,
                              boolean sFull, boolean sShort, boolean sIcon,
                              boolean dFull, boolean dIcon) {
            continueFull.setVisible(cFull);
            continueShort.setVisible(cShort);
            switchFull.setVisible(sFull);
            switchShort.setVisible(sShort);
            switchIcon.setVisible(sIcon);
            deleteFull.setVisible(dFull);
            deleteIcon.setVisible(dIcon);
        }

        private record MeasuredBook(
                boolean narrow,
                int cw,
                int ch,
                int readIdx,
                int total,
                boolean fresh,
                boolean finished,
                float frac,
                int pct,
                int heroHeight,
                List<String> titleLines,
                List<String> authorLines,
                List<String> sourceLines,
                List<String> countLines,
                List<String> chapterLines,
                List<String> introLines,
                int contentHeight
        ) {}

        private List<String> introLinesFor(int innerW) {
            if (selected == null) return List.of();
            String intro = selected.intro();
            if (intro != null && !intro.isBlank()) {
                return Ui.wrap(intro, innerW, 120);
            }
            String placeholder = loadingIntro
                    ? tr("mcphoneonlinereader.shelf.intro_loading", "正在获取简介…")
                    : tr("mcphoneonlinereader.shelf.intro_empty", "暂无简介");
            return Ui.wrap(placeholder, innerW, 2);
        }

        private MeasuredBook measureContent(int innerW) {
            if (selected == null || innerW <= 12) {
                return new MeasuredBook(false, 24, 32, 0, 1, true, false, 0f, 0, 32,
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), 32);
            }
            ProgressStore.Spot spot = ProgressStore.get(selected.cacheKey());
            int total = Math.max(1, selected.chapters().size());
            int readIdx = Math.max(0, Math.min(spot.chapter(), total - 1));
            boolean fresh = readIdx == 0 && spot.page() == 0;
            boolean finished = total > 1 && readIdx >= total - 1;
            float frac = fresh ? 0f : (readIdx + 1f) / total;
            int pct = Math.round(frac * 100f);
            String chapTitle = selected.chapters().isEmpty() ? "" : selected.chapters().get(readIdx).title();
            if (chapTitle == null || chapTitle.isBlank()) {
                chapTitle = tr("mcphoneonlinereader.page.chapter", "第 %s 章", readIdx + 1);
            }

            boolean nw = narrow(innerW);
            String author = selected.author() == null ? "" : selected.author().strip();
            String meta = sourceSummary();
            String chCount = tr("mcphoneonlinereader.page.chapter_count", "目录共 %s 章", total);
            List<String> introLines = introLinesFor(innerW);

            int cacheBlockH = measureCacheBlockHeight(innerW);

            if (nw) {
                int cw = 24;
                int ch = BookCoverDrawable.heightFor(cw);
                List<String> titleLines = Ui.wrap(selected.title(), innerW, 4);
                List<String> authorLines = author.isBlank() ? List.of() : Ui.wrap(author, innerW, 2);
                List<String> chapterLines = Ui.wrap(chapTitle, innerW, 10);
                List<String> sourceLines = meta.isBlank() ? List.of() : Ui.wrap(meta, innerW, 4);
                List<String> countLines = Ui.wrap(chCount, innerW, 2);

                int h = ch + 5;
                h += titleLines.size() * 10;
                if (!authorLines.isEmpty()) h += 2 + authorLines.size() * 10;
                h += 5 + 4 + 5; // 进度条
                h += chapterLines.size() * 10 + 3;
                if (!sourceLines.isEmpty()) h += sourceLines.size() * 10 + 2;
                if (!countLines.isEmpty()) h += countLines.size() * 10;
                // 离线缓存与追更区块
                h += cacheBlockH;
                // 简介区块（分隔线 + 标题 + 正文）
                h += 6 + 12 + introLines.size() * 10 + 2;
                return new MeasuredBook(true, cw, ch, readIdx, total, fresh, finished, frac, pct, ch,
                        titleLines, authorLines, sourceLines, countLines, chapterLines, introLines, h);
            }

            int cw = 30;
            int ch = BookCoverDrawable.heightFor(cw);
            int tw = Math.max(20, innerW - cw - 7);
            List<String> titleLines = Ui.wrap(selected.title(), Math.max(12, tw - 1), 4);
            List<String> authorLines = author.isBlank() ? List.of() : Ui.wrap(author, tw, 2);
            List<String> sourceLines = meta.isBlank() ? List.of() : Ui.wrap(meta, tw, 3);
            List<String> countLines = Ui.wrap(chCount, tw, 2);

            int rightH = 1 + titleLines.size() * 11;
            if (!authorLines.isEmpty()) rightH += 1 + authorLines.size() * 10;
            if (!sourceLines.isEmpty()) rightH += 1 + sourceLines.size() * 10;
            if (!countLines.isEmpty()) rightH += 1 + countLines.size() * 10;
            int heroH = Math.max(ch, rightH);

            List<String> chapterLines = Ui.wrap(chapTitle, innerW, 10);
            int h = heroH + 7 + 12 + 4 + 6 + chapterLines.size() * 11 + cacheBlockH + 6 + 12 + introLines.size() * 10 + 2;
            return new MeasuredBook(false, cw, ch, readIdx, total, fresh, finished, frac, pct, heroH,
                    titleLines, authorLines, sourceLines, countLines, chapterLines, introLines, h);
        }

        private int measureCacheBlockHeight(int innerW) {
            if (selected == null || extraActions == null) return 0;
            OfflineCacheManager.TaskStatus task = OfflineCacheManager.statusOf(selected.cacheKey());
            int h = 6 + 11; // 分隔线 + 已缓存计数行
            if (task.running()) {
                h += 6 + 15; // 进度条 + 取消按钮行
                return h;
            }
            String l1 = tr("mcphoneonlinereader.cache.next50", "缓存50章");
            String l2 = tr("mcphoneonlinereader.cache.all", "全本缓存");
            String l3 = checkingUpdate
                    ? tr("mcphoneonlinereader.cache.checking", "检查中…")
                    : tr("mcphoneonlinereader.cache.check_update", "检查更新");
            int w1 = Ui.tw(l1) + 8;
            int w2 = Ui.tw(l2) + 8;
            int w3 = Ui.tw(l3) + 8;
            int rows = 1;
            int cur = w1;
            if (cur + 3 + w2 > innerW) { rows++; cur = w2; } else { cur += 3 + w2; }
            if (cur + 3 + w3 > innerW) { rows++; }
            return h + rows * 15 + 2;
        }

        @Override
        public int preferredHeight(int availableWidth) {
            int innerW = Math.max(20, availableWidth - pad() * 2);
            rebuildActions(innerW);
            MeasuredBook m = measureContent(innerW);
            return pad() + m.contentHeight() + 6 + actions.preferredHeight(innerW) + pad();
        }

        @Override
        public void layout(int x, int y, int width, int height) {
            super.layout(x, y, width, height);
            int innerW = Math.max(20, width - pad() * 2);
            rebuildActions(innerW);
            int btnH = actions.preferredHeight(innerW);
            int by = y + Math.max(0, height - pad() - btnH);
            actions.layout(x + pad(), by, innerW, btnH);
        }

        @Override
        public void render(AeroGraphics g) {
            if (!visible || width <= 8 || height <= 8) return;
            AeroPalette p = g.palette();
            if (pane) g.fillRounded(x, y, width, height, 8, Ui.surface(p));
            if (selected == null) return;

            int pad = pad();
            int innerW = Math.max(20, width - pad * 2);
            rebuildActions(innerW);
            int btnH = actions.preferredHeight(innerW);
            int by = y + Math.max(0, height - pad - btnH);
            actions.layout(x + pad, by, innerW, btnH);

            int ix = x + pad;
            viewTop = y + pad;
            viewBottom = Math.max(viewTop, actions.y() - 5);
            int viewH = Math.max(0, viewBottom - viewTop);

            MeasuredBook m = measureContent(innerW);
            boolean scrollable = m.contentHeight() > viewH && viewH > 8;
            int contentW = scrollable ? Math.max(18, innerW - 5) : innerW;
            if (scrollable) {
                m = measureContent(contentW);
                scrollable = m.contentHeight() > viewH;
            }
            maxScroll = scrollable ? Math.max(0f, m.contentHeight() - viewH) : 0f;
            if (scroll.target() > maxScroll) scroll.setTarget(maxScroll);
            if (scroll.value() > maxScroll) scroll.snap(maxScroll);
            float scrollOff = scroll.update(g.deltaSeconds());

            final MeasuredBook layout = m;
            final int drawW = contentW;
            final int fill = layout.finished() ? Ui.warm(p) : p.accentColor();
            final String ref = (selected.detailUrl() != null && !selected.detailUrl().isBlank())
                    ? selected.detailUrl()
                    : (selected.source() != null ? selected.source().url() : null);
            fetchHitW = 0;
            cache50W = 0;
            cacheAllW = 0;
            cancelCacheW = 0;
            updateHitW = 0;

            g.clipped(ix, viewTop, innerW, viewH, () -> {
                int cy = viewTop - Math.round(scrollOff);
                if (layout.narrow()) {
                    BookCoverDrawable.draw(g, ix, cy, layout.cw(), layout.ch(), selected.title(),
                            selected.coverUrl(), ref, selected.origins(), -1f, layout.finished(), layout.fresh());
                    int tx = ix + layout.cw() + 6;
                    String pctText = layout.fresh() ? tr("mcphoneonlinereader.shelf.unread_tag", "未读") : layout.pct() + "%";
                    Ui.bold(g, pctText, tx, cy + 3, layout.fresh() || layout.finished() ? Ui.warm(p) : p.accentColor());
                    String ratio = (layout.readIdx() + 1) + "/" + layout.total();
                    if (tx + Ui.tw(ratio) <= ix + drawW) {
                        Ui.text(g, ratio, tx, cy + 14, p.textSecondary());
                    }
                    if (selected.originCount() > 1) {
                        String oc = tr("mcphoneonlinereader.source.count_tiny", "%s源", selected.originCount());
                        if (tx + Ui.tw(oc) <= ix + drawW) {
                            Ui.text(g, oc, tx, cy + 23, p.accentColor());
                        }
                    }
                    cy += layout.ch() + 5;
                    for (String line : layout.titleLines()) {
                        Ui.bold(g, line, ix, cy, p.textPrimary());
                        cy += 10;
                    }
                    if (!layout.authorLines().isEmpty()) {
                        cy += 2;
                        for (String line : layout.authorLines()) {
                            Ui.text(g, line, ix, cy, p.accentColor());
                            cy += 10;
                        }
                    }
                    cy += 5;
                    Ui.progress(g, ix, cy, drawW, 4, layout.frac(), fill, Ui.track(p));
                    cy += 9;
                    for (String line : layout.chapterLines()) {
                        Ui.text(g, line, ix, cy, p.textPrimary());
                        cy += 10;
                    }
                    cy += 3;
                    if (!layout.sourceLines().isEmpty()) {
                        for (String line : layout.sourceLines()) {
                            Ui.text(g, line, ix, cy, p.textSecondary());
                            cy += 10;
                        }
                        cy += 2;
                    }
                    for (String line : layout.countLines()) {
                        Ui.text(g, line, ix, cy, AeroPalette.scaleAlpha(p.accentColor(), 0.9f));
                        cy += 10;
                    }
                } else {
                    BookCoverDrawable.draw(g, ix, cy, layout.cw(), layout.ch(), selected.title(),
                            selected.coverUrl(), ref, selected.origins(), -1f, layout.finished(), layout.fresh());
                    int tx = ix + layout.cw() + 7;
                    int ty = cy + 1;
                    for (String line : layout.titleLines()) {
                        Ui.bold(g, line, tx, ty, p.textPrimary());
                        ty += 11;
                    }
                    if (!layout.authorLines().isEmpty()) {
                        ty += 1;
                        for (String line : layout.authorLines()) {
                            Ui.text(g, line, tx, ty, p.accentColor());
                            ty += 10;
                        }
                    }
                    if (!layout.sourceLines().isEmpty()) {
                        ty += 1;
                        for (String line : layout.sourceLines()) {
                            Ui.text(g, line, tx, ty, p.textSecondary());
                            ty += 10;
                        }
                    }
                    if (!layout.countLines().isEmpty()) {
                        ty += 1;
                        for (String line : layout.countLines()) {
                            Ui.text(g, line, tx, ty, p.accentColor());
                            ty += 10;
                        }
                    }
                    cy += layout.heroHeight() + 7;

                    String left = tr("mcphoneonlinereader.page.chapter_progress", "第 %s/%s 章",
                            layout.readIdx() + 1, layout.total());
                    String pctStr = layout.pct() + "%";
                    Ui.textRight(g, pctStr, ix + drawW, cy, fill);
                    Ui.text(g, g.ellipsize(left, Math.max(12, drawW - Ui.tw(pctStr) - 4)), ix, cy, p.textSecondary());
                    cy += 12;
                    Ui.progress(g, ix, cy, drawW, 4, layout.frac(), fill, Ui.track(p));
                    cy += 10;
                    for (String line : layout.chapterLines()) {
                        Ui.text(g, line, ix, cy, p.textPrimary());
                        cy += 11;
                    }
                }

                // 离线缓存与追更区块
                if (extraActions != null) {
                    Ui.hline(g, ix, cy + 2, drawW, AeroPalette.withAlpha(p.textSecondary(), 0x26));
                    cy += 6;
                    OfflineCacheManager.TaskStatus task = OfflineCacheManager.statusOf(selected.cacheKey());
                    int cachedCount = OfflineCacheManager.cachedChapterCountFast(selected);
                    String cacheInfo = task.running()
                            ? tr("mcphoneonlinereader.cache.progress", "正在缓存 %s/%s 章…", task.done(), task.total())
                            : tr("mcphoneonlinereader.cache.count", "离线缓存 %s/%s 章", cachedCount, layout.total());
                    Ui.text(g, Ui.fit(g, cacheInfo, drawW), ix, cy,
                            task.running() ? p.accentColor() : p.textSecondary());
                    cy += 11;
                    if (task.running()) {
                        Ui.progress(g, ix, cy, drawW, 3, task.progress(), p.accentColor(), Ui.track(p));
                        cy += 6;
                        String cancelLabel = tr("mcphoneonlinereader.cache.cancel", "取消缓存");
                        int cw2 = Math.min(drawW, Ui.tw(cancelLabel) + 10);
                        boolean hov = g.hovered(ix, cy, cw2, 13);
                        g.fillRounded(ix, cy, cw2, 13, 6, hov ? Ui.dangerBg(p) : Ui.surfaceHi(p));
                        Ui.textCenter(g, cancelLabel, ix + cw2 / 2, cy + (13 - Ui.LINE_H) / 2, Ui.danger(p));
                        if (cy + 13 >= viewTop && cy <= viewBottom) {
                            cancelCacheX = ix; cancelCacheY = cy; cancelCacheW = cw2; cancelCacheH = 13;
                        }
                        cy += 15;
                    } else {
                        String l1 = tr("mcphoneonlinereader.cache.next50", "缓存50章");
                        String l2 = tr("mcphoneonlinereader.cache.all", "全本缓存");
                        String l3 = checkingUpdate
                                ? tr("mcphoneonlinereader.cache.checking", "检查中…")
                                : tr("mcphoneonlinereader.cache.check_update", "检查更新");
                        int px = ix;
                        int py = cy;
                        int w1 = Math.min(drawW, Ui.tw(l1) + 8);
                        boolean h1 = g.hovered(px, py, w1, 13);
                        g.fillRounded(px, py, w1, 13, 6, h1 ? Ui.tonalStrong(p) : Ui.tonal(p));
                        Ui.textCenter(g, Ui.fit(g, l1, w1 - 4), px + w1 / 2, py + (13 - Ui.LINE_H) / 2, p.accentColor());
                        if (py + 13 >= viewTop && py <= viewBottom) {
                            cache50X = px; cache50Y = py; cache50W = w1; cache50H = 13;
                        }
                        px += w1 + 3;

                        int w2 = Math.min(drawW, Ui.tw(l2) + 8);
                        if (px + w2 > ix + drawW && px > ix) { px = ix; py += 15; }
                        boolean h2 = g.hovered(px, py, w2, 13);
                        g.fillRounded(px, py, w2, 13, 6, h2 ? Ui.tonalStrong(p) : Ui.surfaceHi(p));
                        Ui.textCenter(g, Ui.fit(g, l2, w2 - 4), px + w2 / 2, py + (13 - Ui.LINE_H) / 2, p.textPrimary());
                        if (py + 13 >= viewTop && py <= viewBottom) {
                            cacheAllX = px; cacheAllY = py; cacheAllW = w2; cacheAllH = 13;
                        }
                        px += w2 + 3;

                        int w3 = Math.min(drawW, Ui.tw(l3) + 8);
                        if (px + w3 > ix + drawW && px > ix) { px = ix; py += 15; }
                        boolean h3 = !checkingUpdate && g.hovered(px, py, w3, 13);
                        g.fillRounded(px, py, w3, 13, 6, h3 ? Ui.hover(p) : Ui.surfaceHi(p));
                        Ui.textCenter(g, Ui.fit(g, l3, w3 - 4), px + w3 / 2, py + (13 - Ui.LINE_H) / 2,
                                checkingUpdate ? p.textSecondary() : p.textPrimary());
                        if (!checkingUpdate && py + 13 >= viewTop && py <= viewBottom) {
                            updateHitX = px; updateHitY = py; updateHitW = w3; updateHitH = 13;
                        }
                        cy = py + 15 + 2;
                    }
                }

                // 简介区块（分隔线 + 标题 + 手动获取/刷新 + 完整折行正文）
                Ui.hline(g, ix, cy + 2, drawW, AeroPalette.withAlpha(p.textSecondary(), 0x26));
                cy += 6;
                String introHeading = tr("mcphoneonlinereader.shelf.intro_heading", "简介");
                Ui.bold(g, introHeading, ix, cy, p.textSecondary());
                if (extraActions != null && !loadingIntro && !selected.detailUrl().isBlank()) {
                    String actionLabel = selected.intro().isBlank()
                            ? tr("mcphoneonlinereader.shelf.intro_fetch", "获取简介")
                            : tr("mcphoneonlinereader.page.refresh", "刷新");
                    int aw = Ui.tw(actionLabel);
                    int ax = ix + drawW - aw;
                    if (ax > ix + Ui.boldWidth(introHeading) + 6) {
                        boolean hov = g.hovered(ax - 2, cy - 1, aw + 4, 11);
                        Ui.text(g, actionLabel, ax, cy, hov ? p.accentColor() : AeroPalette.scaleAlpha(p.accentColor(), 0.85f));
                        if (cy + 10 >= viewTop && cy <= viewBottom) {
                            fetchHitX = ax - 2;
                            fetchHitY = cy - 1;
                            fetchHitW = aw + 4;
                            fetchHitH = 11;
                        }
                    }
                }
                cy += 12;
                int introColor = selected.intro().isBlank()
                        ? AeroPalette.scaleAlpha(p.textSecondary(), 0.78f)
                        : p.textPrimary();
                for (String line : layout.introLines()) {
                    if (cy + 10 >= viewTop && cy <= viewBottom) {
                        Ui.text(g, line, ix, cy, introColor);
                    }
                    cy += 10;
                }
            });

            if (maxScroll > 0.5f && viewH > 12) {
                int trackX = ix + innerW - 2;
                int thumbH = Math.max(14, Math.round(viewH * (viewH / (float) layout.contentHeight())));
                int travel = Math.max(1, viewH - thumbH);
                int thumbY = viewTop + Math.round((scrollOff / maxScroll) * travel);
                g.fillRounded(trackX, viewTop, 2, viewH, 1, AeroPalette.withAlpha(p.textSecondary(), 0x22));
                g.fillRounded(trackX, thumbY, 2, thumbH, 1, AeroPalette.withAlpha(p.accentColor(), 0xB8));
                Ui.hline(g, ix, viewBottom + 2, innerW, AeroPalette.withAlpha(p.textSecondary(), 0x28));
            }
            actions.render(g);
        }

        private String sourceSummary() {
            if (selected == null) return "";
            String src = selected.source() != null ? selected.source().name() : "";
            int n = selected.originCount();
            if (n > 1) {
                String tag = tr("mcphoneonlinereader.source.count_short", "%s源", n);
                return src.isBlank() ? tag : (src + " · " + tag);
            }
            return selected.source() != null ? selected.source().ownerLine() : "";
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (selected == null || !visible || !enabled) return false;
            if (actions.mouseClicked(mx, my, button)) return true;
            if (button == BUTTON_LEFT && extraActions != null && my >= viewTop && my < viewBottom) {
                if (cancelCacheW > 0 && mx >= cancelCacheX && mx < cancelCacheX + cancelCacheW
                        && my >= cancelCacheY && my < cancelCacheY + cancelCacheH) {
                    extraActions.onCancelCache(selected);
                    return true;
                }
                if (cache50W > 0 && mx >= cache50X && mx < cache50X + cache50W
                        && my >= cache50Y && my < cache50Y + cache50H) {
                    extraActions.onCacheNext50(selected);
                    return true;
                }
                if (cacheAllW > 0 && mx >= cacheAllX && mx < cacheAllX + cacheAllW
                        && my >= cacheAllY && my < cacheAllY + cacheAllH) {
                    extraActions.onCacheAll(selected);
                    return true;
                }
                if (!checkingUpdate && updateHitW > 0 && mx >= updateHitX && mx < updateHitX + updateHitW
                        && my >= updateHitY && my < updateHitY + updateHitH) {
                    extraActions.onCheckUpdate(selected);
                    return true;
                }
                if (!loadingIntro && fetchHitW > 0
                        && mx >= fetchHitX && mx < fetchHitX + fetchHitW
                        && my >= fetchHitY && my < fetchHitY + fetchHitH) {
                    extraActions.onFetchIntro(selected);
                    return true;
                }
            }
            if (button == BUTTON_LEFT && maxScroll > 0f && mx >= x && mx < x + width && my >= viewTop && my < viewBottom) {
                draggingScroll = true;
                return true;
            }
            return false;
        }

        @Override
        public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
            if (!draggingScroll || maxScroll <= 0f) return false;
            float next = Math.max(0f, Math.min(maxScroll, scroll.value() - (float) dy));
            scroll.snap(next);
            return true;
        }

        @Override
        public boolean mouseReleased(double mx, double my, int button) {
            boolean wasDrag = draggingScroll;
            draggingScroll = false;
            return actions.mouseReleased(mx, my, button) || wasDrag;
        }

        @Override
        public boolean mouseScrolled(double mx, double my, double sx, double sy) {
            if (selected == null || !visible || !enabled || maxScroll <= 0f) return false;
            if (!contains(mx, my)) return false;
            float next = Math.max(0f, Math.min(maxScroll, scroll.target() - (float) (sy * 16)));
            scroll.setTarget(next);
            return true;
        }

        @Override
        public void onInputCancelled() {
            draggingScroll = false;
            actions.onInputCancelled();
        }
    }

    // ================================================================
    //  搜索：聚合结果预览（支持默认最佳源直读 + 多源切换选源）
    // ================================================================

    static final class HitDetail extends AbstractModernWidget {

        private final boolean pane;
        private AggregatedHit selected;
        private final Widgets.BtnRow actions = new Widgets.BtnRow().gap(3);
        private final Widgets.Btn openFull;
        private final Widgets.Btn openShort;
        private final Widgets.Btn pickFull;
        private final Widgets.Btn pickShort;
        private final Widgets.Btn pickIcon;

        private final SmoothValue scroll = new SmoothValue(0f, 16f);
        private float maxScroll;
        private boolean draggingScroll;
        private int viewTop;
        private int viewBottom;

        HitDetail(boolean pane,
                  BiConsumer<AggregatedHit, BookOrigin> onOpen,
                  Consumer<AggregatedHit> onPickOrigin) {
            this.pane = pane;
            openFull = new Widgets.Btn(() -> tr("mcphoneonlinereader.search.start_reading", "开始阅读"),
                    () -> { if (selected != null) onOpen.accept(selected, selected.primaryOrigin()); })
                    .style(Widgets.Btn.Style.FILLED).glyph(Glyph.PLAY);
            openShort = new Widgets.Btn(() -> tr("mcphoneonlinereader.search.read_short", "阅读"),
                    () -> { if (selected != null) onOpen.accept(selected, selected.primaryOrigin()); })
                    .style(Widgets.Btn.Style.FILLED).glyph(Glyph.PLAY);
            pickFull = new Widgets.Btn(() -> tr("mcphoneonlinereader.source.switch", "换源"),
                    () -> { if (selected != null && onPickOrigin != null) onPickOrigin.accept(selected); })
                    .style(Widgets.Btn.Style.TONAL).glyph(Glyph.GLOBE);
            pickShort = new Widgets.Btn(() -> tr("mcphoneonlinereader.source.switch_short", "换源"),
                    () -> { if (selected != null && onPickOrigin != null) onPickOrigin.accept(selected); })
                    .style(Widgets.Btn.Style.TONAL);
            pickIcon = new Widgets.Btn("",
                    () -> { if (selected != null && onPickOrigin != null) onPickOrigin.accept(selected); })
                    .style(Widgets.Btn.Style.TONAL).glyph(Glyph.GLOBE);
            actions.add(openFull).add(openShort).add(pickFull).add(pickShort).add(pickIcon);
        }

        void setSelected(AggregatedHit hit) {
            boolean changed = this.selected != hit;
            this.selected = hit;
            if (changed) {
                scroll.snap(0f);
                maxScroll = 0f;
                draggingScroll = false;
            }
        }

        private int pad() {
            return pane ? 5 : 0;
        }

        private void syncButtons(int innerW) {
            boolean multi = selected != null && selected.originCount() > 1;
            int gap = innerW < 76 ? 2 : 3;
            actions.gap(gap);
            openFull.pad(3);
            openShort.glyph(Glyph.PLAY).pad(3);
            pickFull.pad(3);
            pickShort.pad(3);
            pickIcon.pad(3);

            if (!multi) {
                boolean full = openFull.prefW() <= innerW;
                openFull.setVisible(full);
                openShort.setVisible(!full);
                pickFull.setVisible(false);
                pickShort.setVisible(false);
                pickIcon.setVisible(false);
                return;
            }
            if (!pane) {
                boolean fullRead = openFull.prefW() <= innerW;
                boolean fullPick = pickFull.prefW() <= innerW;
                openFull.setVisible(fullRead);
                openShort.setVisible(!fullRead);
                pickFull.setVisible(fullPick);
                pickShort.setVisible(!fullPick);
                pickIcon.setVisible(false);
                return;
            }
            if (openFull.prefW() + pickFull.prefW() + gap <= innerW) {
                openFull.setVisible(true);
                openShort.setVisible(false);
                pickFull.setVisible(true);
                pickShort.setVisible(false);
                pickIcon.setVisible(false);
            } else if (openShort.prefW() + pickShort.prefW() + gap <= innerW) {
                openFull.setVisible(false);
                openShort.setVisible(true);
                pickFull.setVisible(false);
                pickShort.setVisible(true);
                pickIcon.setVisible(false);
            } else {
                if (openShort.prefW() + pickIcon.prefW() + gap > innerW) openShort.glyph(null).pad(3);
                openFull.setVisible(false);
                openShort.setVisible(true);
                pickFull.setVisible(false);
                pickShort.setVisible(false);
                pickIcon.setVisible(true);
            }
        }

        private String intro() {
            if (selected == null) return "";
            return selected.intro() == null || selected.intro().isBlank()
                    ? selected.detailUrl()
                    : selected.intro().strip();
        }

        private String sourceLine() {
            if (selected == null) return "";
            return selected.originCount() > 1
                    ? (selected.sourceName() + " · " + tr("mcphoneonlinereader.source.count_short", "%s源", selected.originCount()))
                    : selected.sourceName();
        }

        private record MeasuredLayout(
                int cw,
                int ch,
                int titleLineH,
                List<String> titleLines,
                List<String> authorLines,
                List<String> sourceLines,
                int heroHeight,
                List<String> metaLines,
                List<String> latestLines,
                List<String> introLines,
                int contentHeight
        ) {}

        private MeasuredLayout measureContent(int innerW) {
            if (selected == null || innerW <= 12) {
                return new MeasuredLayout(24, 32, 10, List.of(), List.of(), List.of(), 32,
                        List.of(), List.of(), List.of(), 32);
            }
            boolean nw = innerW < NARROW_BELOW;
            int cw = nw ? 24 : 30;
            int ch = BookCoverDrawable.heightFor(cw);
            int titleLineH = nw ? 10 : 11;
            int tw = Math.max(16, innerW - cw - 6);

            List<String> titleLines = Ui.wrap(selected.title(), Math.max(12, tw - 1), 4);
            List<String> authorLines = selected.author().isBlank() ? List.of() : Ui.wrap(selected.author(), tw, 2);
            String src = sourceLine();
            List<String> sourceLines = src.isBlank() ? List.of() : Ui.wrap(src, tw, 2);

            int rightH = 1 + titleLines.size() * titleLineH;
            if (!authorLines.isEmpty()) rightH += 1 + authorLines.size() * 10;
            if (!sourceLines.isEmpty()) rightH += 1 + sourceLines.size() * 10;
            int heroH = Math.max(ch, rightH);

            String meta = buildKindWordLine(selected);
            List<String> metaLines = meta.isBlank() ? List.of() : Ui.wrap(meta, innerW, 4);

            List<String> latestLines = selected.lastChapter().isBlank()
                    ? List.of()
                    : Ui.wrap(tr("mcphoneonlinereader.search.latest_prefix", "最新：%s", selected.lastChapter()), innerW, 4);

            List<String> introLines = Ui.wrap(intro(), innerW, 120);

            int h = heroH + 6;
            if (!metaLines.isEmpty()) h += metaLines.size() * 10 + 3;
            if (!latestLines.isEmpty()) h += latestLines.size() * 10 + 4;
            if (!introLines.isEmpty()) h += introLines.size() * 10 + 2;
            return new MeasuredLayout(cw, ch, titleLineH, titleLines, authorLines, sourceLines,
                    heroH, metaLines, latestLines, introLines, h);
        }

        @Override
        public int preferredHeight(int availableWidth) {
            int innerW = Math.max(20, availableWidth - pad() * 2);
            syncButtons(innerW);
            MeasuredLayout m = measureContent(innerW);
            return pad() + m.contentHeight() + 6 + actions.preferredHeight(innerW) + pad();
        }

        @Override
        public void layout(int x, int y, int width, int height) {
            super.layout(x, y, width, height);
            int innerW = Math.max(20, width - pad() * 2);
            syncButtons(innerW);
            int bh = actions.preferredHeight(innerW);
            int by = y + Math.max(0, height - pad() - bh);
            actions.layout(x + pad(), by, innerW, bh);
        }

        @Override
        public void render(AeroGraphics g) {
            if (!visible || width <= 8 || height <= 8) return;
            AeroPalette p = g.palette();
            if (pane) g.fillRounded(x, y, width, height, 8, Ui.surface(p));
            if (selected == null) return;

            int pad = pad();
            int innerW = Math.max(20, width - pad * 2);
            syncButtons(innerW);
            int bh = actions.preferredHeight(innerW);
            int by = y + Math.max(0, height - pad - bh);
            actions.layout(x + pad, by, innerW, bh);

            int ix = x + pad;
            viewTop = y + pad;
            viewBottom = Math.max(viewTop, actions.y() - 5);
            int viewH = Math.max(0, viewBottom - viewTop);

            // 预测量：若超出可视高度则预留 5px 给细滚动条并重排文本宽度，防止文字贴住滚动条
            MeasuredLayout m = measureContent(innerW);
            boolean scrollable = m.contentHeight() > viewH && viewH > 8;
            int contentW = scrollable ? Math.max(18, innerW - 5) : innerW;
            if (scrollable) {
                m = measureContent(contentW);
                scrollable = m.contentHeight() > viewH;
            }
            maxScroll = scrollable ? Math.max(0f, m.contentHeight() - viewH) : 0f;
            if (scroll.target() > maxScroll) scroll.setTarget(maxScroll);
            if (scroll.value() > maxScroll) scroll.snap(maxScroll);
            float scrollOff = scroll.update(g.deltaSeconds());

            final MeasuredLayout layout = m;
            g.clipped(ix, viewTop, innerW, viewH, () -> {
                int cy = viewTop - Math.round(scrollOff);
                BookCoverDrawable.drawPlain(g, ix, cy, layout.cw(), layout.ch(), selected.title(),
                        selected.coverUrl(), selected.detailUrl(), selected.origins());

                int tx = ix + layout.cw() + 6;
                int ty = cy + 1;
                for (String line : layout.titleLines()) {
                    Ui.bold(g, line, tx, ty, p.textPrimary());
                    ty += layout.titleLineH();
                }
                if (!layout.authorLines().isEmpty()) {
                    ty += 1;
                    for (String line : layout.authorLines()) {
                        Ui.text(g, line, tx, ty, p.accentColor());
                        ty += 10;
                    }
                }
                if (!layout.sourceLines().isEmpty()) {
                    ty += 1;
                    for (String line : layout.sourceLines()) {
                        Ui.text(g, line, tx, ty, p.textSecondary());
                        ty += 10;
                    }
                }

                int curY = cy + layout.heroHeight() + 6;
                if (!layout.metaLines().isEmpty()) {
                    for (String line : layout.metaLines()) {
                        if (curY + 10 >= viewTop && curY <= viewBottom) {
                            Ui.text(g, line, ix, curY, p.accentColor());
                        }
                        curY += 10;
                    }
                    curY += 3;
                }
                if (!layout.latestLines().isEmpty()) {
                    for (String line : layout.latestLines()) {
                        if (curY + 10 >= viewTop && curY <= viewBottom) {
                            Ui.text(g, line, ix, curY, p.textSecondary());
                        }
                        curY += 10;
                    }
                    curY += 4;
                }
                for (String line : layout.introLines()) {
                    if (curY + 10 >= viewTop && curY <= viewBottom) {
                        Ui.text(g, line, ix, curY, p.textPrimary());
                    }
                    curY += 10;
                }
            });

            // 可滚动时绘制轻盈右侧细滚动条 + 底部按钮分隔线
            if (maxScroll > 0.5f && viewH > 12) {
                int trackX = ix + innerW - 2;
                int thumbH = Math.max(14, Math.round(viewH * (viewH / (float) layout.contentHeight())));
                int travel = Math.max(1, viewH - thumbH);
                int thumbY = viewTop + Math.round((scrollOff / maxScroll) * travel);
                g.fillRounded(trackX, viewTop, 2, viewH, 1, AeroPalette.withAlpha(p.textSecondary(), 0x22));
                g.fillRounded(trackX, thumbY, 2, thumbH, 1, AeroPalette.withAlpha(p.accentColor(), 0xB8));
                Ui.hline(g, ix, viewBottom + 2, innerW, AeroPalette.withAlpha(p.textSecondary(), 0x28));
            }
            actions.render(g);
        }

        private static String buildKindWordLine(AggregatedHit hit) {
            if (hit == null) return "";
            String k = hit.kind();
            String w = hit.wordCount();
            if (!k.isBlank() && !w.isBlank()) return k + " · " + w;
            return !k.isBlank() ? k : w;
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (selected == null || !visible || !enabled) return false;
            if (actions.mouseClicked(mx, my, button)) return true;
            if (button == BUTTON_LEFT && maxScroll > 0f && mx >= x && mx < x + width && my >= viewTop && my < viewBottom) {
                draggingScroll = true;
                return true;
            }
            return false;
        }

        @Override
        public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
            if (!draggingScroll || maxScroll <= 0f) return false;
            float next = Math.max(0f, Math.min(maxScroll, scroll.value() - (float) dy));
            scroll.snap(next);
            return true;
        }

        @Override
        public boolean mouseReleased(double mx, double my, int button) {
            boolean wasDrag = draggingScroll;
            draggingScroll = false;
            return actions.mouseReleased(mx, my, button) || wasDrag;
        }

        @Override
        public boolean mouseScrolled(double mx, double my, double sx, double sy) {
            if (selected == null || !visible || !enabled || maxScroll <= 0f) return false;
            if (!contains(mx, my)) return false;
            float next = Math.max(0f, Math.min(maxScroll, scroll.target() - (float) (sy * 16)));
            scroll.setTarget(next);
            return true;
        }

        @Override
        public void onInputCancelled() {
            draggingScroll = false;
            actions.onInputCancelled();
        }
    }

    // ================================================================
    //  书源：检视
    // ================================================================

    static final class SourceDetail extends AbstractModernWidget {

        private final boolean pane;
        private OnlineSourceLibrary.Entry selected;
        private final Widgets.BtnRow actions = new Widgets.BtnRow().gap(3);
        private final Widgets.Btn toggleFull;
        private final Widgets.Btn toggleShort;
        private final Widgets.Btn visitFull;
        private final Widgets.Btn visitIcon;
        private final Widgets.Btn deleteFull;
        private final Widgets.Btn deleteIcon;

        SourceDetail(boolean pane, Consumer<OnlineSourceLibrary.Entry> onToggle,
                     Consumer<OnlineSourceLibrary.Entry> onVisit,
                     Consumer<OnlineSourceLibrary.Entry> onDelete) {
            this.pane = pane;
            toggleFull = new Widgets.Btn(() -> selected != null && selected.enabled
                    ? tr("mcphoneonlinereader.page.disable", "停用书源")
                    : tr("mcphoneonlinereader.page.enable", "启用书源"),
                    () -> { if (selected != null) onToggle.accept(selected); })
                    .style(Widgets.Btn.Style.TONAL);
            toggleShort = new Widgets.Btn(() -> selected != null && selected.enabled
                    ? tr("mcphoneonlinereader.page.source_disabled", "停用")
                    : tr("mcphoneonlinereader.page.source_enabled", "启用"),
                    () -> { if (selected != null) onToggle.accept(selected); })
                    .style(Widgets.Btn.Style.TONAL);
            visitFull = new Widgets.Btn(() -> selected != null && selected.source.hasLoginSupport()
                    ? tr("mcphoneonlinereader.login.btn", "登录")
                    : tr("mcphoneonlinereader.source.visit_site", "原站"),
                    () -> { if (selected != null && onVisit != null) onVisit.accept(selected); })
                    .style(Widgets.Btn.Style.TONAL).glyph(Glyph.GLOBE);
            visitIcon = new Widgets.Btn("",
                    () -> { if (selected != null && onVisit != null) onVisit.accept(selected); })
                    .style(Widgets.Btn.Style.TONAL).glyph(Glyph.GLOBE);
            deleteFull = new Widgets.Btn(() -> tr("mcphoneonlinereader.page.delete", "删除"),
                    () -> { if (selected != null) onDelete.accept(selected); })
                    .style(Widgets.Btn.Style.DANGER).glyph(Glyph.TRASH);
            deleteIcon = new Widgets.Btn("",
                    () -> { if (selected != null) onDelete.accept(selected); })
                    .style(Widgets.Btn.Style.DANGER).glyph(Glyph.TRASH);
            actions.add(toggleFull).add(toggleShort)
                    .add(visitFull).add(visitIcon)
                    .add(deleteFull).add(deleteIcon);
        }

        void setSelected(OnlineSourceLibrary.Entry entry) {
            this.selected = entry;
        }

        private int pad() {
            return pane ? 5 : 0;
        }

        private void syncButtons(int innerW) {
            boolean isMod = selected != null && selected.source.isModSource();
            boolean hasLogin = selected != null && selected.source.hasLoginSupport();
            boolean hasVisit = hasLogin || (selected != null
                    && (selected.source.url().startsWith("http://") || selected.source.url().startsWith("https://")));
            boolean canDelete = !isMod;

            visitFull.style(hasLogin ? Widgets.Btn.Style.FILLED : Widgets.Btn.Style.TONAL);
            visitIcon.style(hasLogin ? Widgets.Btn.Style.FILLED : Widgets.Btn.Style.TONAL);
            toggleFull.pad(3);
            toggleShort.pad(3);
            visitFull.pad(3);
            visitIcon.pad(3);
            deleteFull.pad(3);
            deleteIcon.pad(3);

            if (!canDelete) {
                if (!hasVisit) {
                    boolean fullToggle = toggleFull.prefW() <= innerW;
                    showOnly(fullToggle, !fullToggle, false, false, false, false);
                    return;
                }
                int g1 = 3;
                if (toggleFull.prefW() + visitFull.prefW() + g1 <= innerW) {
                    showOnly(true, false, true, false, false, false);
                } else if (toggleShort.prefW() + visitFull.prefW() + g1 <= innerW) {
                    showOnly(false, true, true, false, false, false);
                } else {
                    showOnly(false, true, false, true, false, false);
                }
                return;
            }

            int g2 = 6;
            if (!pane) {
                boolean fullToggle = toggleFull.prefW() <= innerW;
                boolean fullVisit = hasVisit && visitFull.prefW() <= innerW;
                boolean fullDel = deleteFull.prefW() <= innerW;
                toggleFull.setVisible(fullToggle);
                toggleShort.setVisible(!fullToggle);
                visitFull.setVisible(fullVisit);
                visitIcon.setVisible(hasVisit && !fullVisit);
                deleteFull.setVisible(fullDel);
                deleteIcon.setVisible(!fullDel);
                return;
            }
            if (toggleFull.prefW() + visitFull.prefW() + deleteFull.prefW() + g2 <= innerW) {
                showOnly(true, false, hasVisit, false, true, false);
            } else if (toggleShort.prefW() + visitFull.prefW() + deleteFull.prefW() + g2 <= innerW) {
                showOnly(false, true, hasVisit, false, true, false);
            } else if (toggleShort.prefW() + visitFull.prefW() + deleteIcon.prefW() + g2 <= innerW) {
                showOnly(false, true, hasVisit, false, false, true);
            } else {
                showOnly(false, true, false, hasVisit, false, true);
            }
        }

        private void showOnly(boolean tFull, boolean tShort, boolean vFull, boolean vIcon, boolean dFull, boolean dIcon) {
            toggleFull.setVisible(tFull);
            toggleShort.setVisible(tShort);
            visitFull.setVisible(vFull);
            visitIcon.setVisible(vIcon);
            deleteFull.setVisible(dFull);
            deleteIcon.setVisible(dIcon);
        }

        @Override
        public int preferredHeight(int availableWidth) {
            int innerW = availableWidth - pad() * 2;
            syncButtons(innerW);
            int urlLines = selected == null ? 1 : Math.min(3, Ui.wrap(selected.source.url(), innerW, 3).size());
            int failH = 0;
            SourceDiagnostics.Failure fail = selected == null ? null
                    : SourceDiagnostics.latestOf(selected.source.sourceKey());
            if (fail != null) {
                int boxW = Math.max(20, innerW - 8);
                int sumLines = Math.max(1, Math.min(2, Ui.wrap(fail.summary(), boxW, 2).size()));
                int detLines = fail.detail().isBlank() ? 0 : Math.min(2, Ui.wrap(fail.detail(), boxW, 2).size());
                failH = 5 + 6 + 10 + sumLines * 10 + detLines * 9 + 4;
            }
            return pad() + 22 + 5 + 12 + 6 + urlLines * 10 + failH + 8 + actions.preferredHeight(innerW) + pad();
        }

        @Override
        public void layout(int x, int y, int width, int height) {
            super.layout(x, y, width, height);
            int innerW = width - pad() * 2;
            syncButtons(innerW);
            int bh = actions.preferredHeight(innerW);
            int by = pane ? y + height - pad() - bh : y + preferredHeight(width) - pad() - bh;
            actions.layout(x + pad(), by, innerW, bh);
        }

        @Override
        public void render(AeroGraphics g) {
            if (!visible || width <= 8 || height <= 8) return;
            AeroPalette p = g.palette();
            if (pane) g.fillRounded(x, y, width, height, 8, Ui.surface(p));
            if (selected == null) return;

            int pad = pad();
            int innerW = width - pad * 2;
            int ix = x + pad;
            int cy = y + pad;

            int badge = 22;
            int badgeBg = selected.enabled ? BookCoverDrawable.coverColorFor(selected.source.name()) : 0xFF6A7280;
            g.fillCircle(ix, cy, badge, badgeBg);
            String initial = BookCoverDrawable.firstChar(selected.source.name(), "源");
            Ui.bold(g, initial, ix + (badge - Ui.boldWidth(initial)) / 2, cy + (badge - Ui.LINE_H) / 2, 0xFFFFFFFF);

            int tx = ix + badge + 6;
            int tw = Math.max(16, ix + innerW - tx);
            List<String> nameLines = Ui.wrap(selected.source.name(), tw - 1, 2);
            int ny = cy + (nameLines.size() > 1 ? 0 : 1);
            for (String line : nameLines) {
                Ui.bold(g, line, tx, ny, selected.enabled ? p.textPrimary() : p.textSecondary());
                ny += 10;
            }
            String status = tr(selected.enabled ? "mcphoneonlinereader.page.source_enabled"
                    : "mcphoneonlinereader.page.source_disabled", selected.enabled ? "启用" : "停用");
            int pillW = Ui.tw(status) + 16;
            int pillY = cy + badge + 5;
            g.fillRounded(ix, pillY, pillW, 12, 6, selected.enabled ? Ui.tonal(p) : Ui.track(p));
            g.fillCircle(ix + 4, pillY + 4, 4, selected.enabled ? p.accentColor() : p.textSecondary());
            Ui.text(g, status, ix + 11, pillY + 2, selected.enabled ? p.accentColor() : p.textSecondary());

            int nextPillX = ix + pillW + 4;
            if (selected.source.isModSource()) {
                String modTag = tr("mcphoneonlinereader.sources.mod_badge", "模组");
                int mw = Ui.tw(modTag) + 10;
                if (nextPillX + mw <= ix + innerW) {
                    g.fillRounded(nextPillX, pillY, mw, 12, 6, Ui.tonal(p));
                    Ui.textCenter(g, modTag, nextPillX + mw / 2, pillY + 2, p.accentColor());
                    nextPillX += mw + 4;
                }
            }
            if (selected.source.isAudioSource()) {
                String audioTag = tr("mcphoneonlinereader.sources.audio_badge", "有声");
                int auw = Ui.tw(audioTag) + 10;
                if (nextPillX + auw <= ix + innerW) {
                    g.fillRounded(nextPillX, pillY, auw, 12, 6, Ui.tonal(p));
                    Ui.textCenter(g, audioTag, nextPillX + auw / 2, pillY + 2, p.accentColor());
                    nextPillX += auw + 4;
                }
            }
            if (SourceAuthStore.hasSession(selected.source.sourceKey(), selected.source.url())) {
                String authTag = tr("mcphoneonlinereader.login.status_on", "已登录");
                int aw = Ui.tw(authTag) + 10;
                if (nextPillX + aw <= ix + innerW) {
                    g.fillRounded(nextPillX, pillY, aw, 12, 6, Ui.tonalStrong(p));
                    Ui.textCenter(g, authTag, nextPillX + aw / 2, pillY + 2, p.accentColor());
                    nextPillX += aw + 4;
                }
            }

            SourceDiagnostics.Failure fail = SourceDiagnostics.latestOf(selected.source.sourceKey());
            if (fail != null) {
                String failTag = tr("mcphoneonlinereader.diag.recent_failed", "最近失败");
                int fw = Ui.tw(failTag) + 10;
                if (nextPillX + fw <= ix + innerW) {
                    g.fillRounded(nextPillX, pillY, fw, 12, 6, Ui.dangerBg(p));
                    Ui.textCenter(g, failTag, nextPillX + fw / 2, pillY + 2, Ui.danger(p));
                }
            }

            int urlY = pillY + 12 + 6;
            int maxY = actions.y() - 5;
            String infoLine = (selected.source.isModSource() && !selected.source.description().isBlank())
                    ? selected.source.description()
                    : selected.source.url();
            int maxUrlLines = fail != null ? 2 : 5;
            int lines = Math.max(0, (maxY - urlY) / 10);
            for (String line : Ui.wrap(infoLine, innerW, Math.min(lines, maxUrlLines))) {
                Ui.text(g, line, ix, urlY, p.textSecondary());
                urlY += 10;
            }

            // 失败原因卡片（阶段 + 时间 + 可读原因 + 原始技术详情）
            if (fail != null && urlY + 24 <= maxY) {
                int boxY = urlY + 3;
                int boxH = Math.max(20, maxY - boxY);
                g.fillRounded(ix, boxY, innerW, boxH, 5, Ui.dangerBg(p));
                int bx = ix + 4;
                int bw = Math.max(12, innerW - 8);
                int by = boxY + 3;
                String head = tr("mcphoneonlinereader.diag.stage_failed_age", "%s失败 · %s",
                        FailedSourcesSheet.stageLabel(fail.stage()),
                        FailedSourcesSheet.relativeAge(fail.timestampMs()));
                Ui.text(g, Ui.fit(g, head, bw), bx, by, AeroPalette.scaleAlpha(Ui.danger(p), 0.9f));
                by += 10;
                int remSummaryLines = Math.max(0, Math.min(2, (boxY + boxH - 3 - by) / 10));
                for (String line : Ui.wrap(fail.summary(), bw, remSummaryLines)) {
                    Ui.bold(g, line, bx, by, Ui.danger(p));
                    by += 10;
                }
                if (!fail.detail().isBlank() && by + 9 <= boxY + boxH - 2) {
                    int remDetLines = Math.max(0, Math.min(2, (boxY + boxH - 2 - by) / 9));
                    for (String line : Ui.wrap(fail.detail(), bw, remDetLines)) {
                        Ui.text(g, line, bx, by, AeroPalette.scaleAlpha(p.textSecondary(), 0.85f));
                        by += 9;
                    }
                }
            }
            actions.render(g);
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            return selected != null && visible && enabled && actions.mouseClicked(mx, my, button);
        }

        @Override
        public boolean mouseReleased(double mx, double my, int button) {
            return actions.mouseReleased(mx, my, button);
        }

        @Override
        public void onInputCancelled() {
            actions.onInputCancelled();
        }
    }
}
