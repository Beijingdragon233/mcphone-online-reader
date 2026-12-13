package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.data.AggregatedHit;
import com.mcphone.addon.onlinereader.data.BookOrigin;
import com.mcphone.addon.onlinereader.data.BookStore;
import com.mcphone.addon.onlinereader.data.OnlineSourceLibrary;
import com.mcphone.addon.onlinereader.data.ProgressStore;
import com.mcphone.addon.onlinereader.data.SourceDiagnostics;
import com.mcphone.modernui.api.i18n.ModernI18n;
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

        BookDetail(boolean pane,
                   Consumer<BookStore.CachedBook> onRead,
                   Consumer<BookStore.CachedBook> onSwitchSource,
                   Consumer<BookStore.CachedBook> onRemove) {
            this.pane = pane;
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
            this.selected = book;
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

        @Override
        public int preferredHeight(int availableWidth) {
            int innerW = availableWidth - pad() * 2;
            boolean nw = narrow(innerW);
            rebuildActions(innerW);
            int btnH = actions.preferredHeight(innerW);
            if (nw) return pad() + 32 + 4 + 20 + 4 + 4 + 3 + 9 + 6 + btnH + pad();
            return pad() + 40 + 8 + 9 + 3 + 4 + 5 + 22 + 8 + btnH + pad();
        }

        @Override
        public void layout(int x, int y, int width, int height) {
            super.layout(x, y, width, height);
            int innerW = width - pad() * 2;
            rebuildActions(innerW);
            int btnH = actions.preferredHeight(innerW);
            int by = pane ? y + height - pad() - btnH : y + preferredHeight(width) - pad() - btnH;
            actions.layout(x + pad(), by, innerW, btnH);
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
            boolean nw = narrow(innerW);

            ProgressStore.Spot spot = ProgressStore.get(selected.cacheKey());
            int total = Math.max(1, selected.chapters().size());
            int readIdx = Math.max(0, Math.min(spot.chapter(), total - 1));
            boolean fresh = readIdx == 0 && spot.page() == 0;
            boolean finished = total > 1 && readIdx >= total - 1;
            float frac = fresh ? 0f : (readIdx + 1f) / total;
            int pct = Math.round(frac * 100f);
            int fill = finished ? Ui.warm(p) : p.accentColor();
            String chapTitle = selected.chapters().isEmpty() ? "" : selected.chapters().get(readIdx).title();
            if (chapTitle == null || chapTitle.isBlank()) {
                chapTitle = tr("mcphoneonlinereader.page.chapter", "第 %s 章", readIdx + 1);
            }

            int cy = y + pad;
            String ref = (selected.detailUrl() != null && !selected.detailUrl().isBlank())
                    ? selected.detailUrl()
                    : (selected.source() != null ? selected.source().url() : null);
            if (nw) {
                int cw = 24;
                int ch = BookCoverDrawable.heightFor(cw);
                BookCoverDrawable.draw(g, ix, cy, cw, ch, selected.title(),
                        selected.coverUrl(), ref, selected.origins(), -1f, finished, fresh);
                int tx = ix + cw + 6;
                String pctText = fresh ? tr("mcphoneonlinereader.shelf.unread_tag", "未读") : pct + "%";
                Ui.bold(g, pctText, tx, cy + 3, fresh || finished ? Ui.warm(p) : p.accentColor());
                String ratio = (readIdx + 1) + "/" + total;
                if (tx + Ui.tw(ratio) <= ix + innerW) {
                    Ui.text(g, ratio, tx, cy + 14, p.textSecondary());
                }
                if (selected.originCount() > 1) {
                    String oc = tr("mcphoneonlinereader.source.count_tiny", "%s源", selected.originCount());
                    if (tx + Ui.tw(oc) <= ix + innerW) {
                        Ui.text(g, oc, tx, cy + 23, p.accentColor());
                    }
                }
                cy += ch + 4;
                List<String> tl = Ui.wrap(selected.title(), innerW, 2);
                for (String line : tl) {
                    Ui.text(g, line, ix, cy, p.textPrimary());
                    cy += 10;
                }
                cy += Math.max(0, 2 - tl.size()) * 10 + 4;
                Ui.progress(g, ix, cy, innerW, 4, frac, fill, Ui.track(p));
                cy += 4 + 3;
                int actionsY = actions.y();
                if (cy + 9 <= actionsY - 2) {
                    Ui.text(g, g.ellipsize(chapTitle, innerW), ix, cy, p.textSecondary());
                    cy += 11;
                }
                int extraLines = Math.min(2, Math.max(0, (actionsY - 4 - cy) / 10));
                for (String line : Ui.wrap(sourceSummary(), innerW, extraLines)) {
                    Ui.text(g, line, ix, cy, AeroPalette.scaleAlpha(p.textSecondary(), 0.8f));
                    cy += 10;
                }
            } else {
                int cw = 30;
                int ch = BookCoverDrawable.heightFor(cw);
                BookCoverDrawable.draw(g, ix, cy, cw, ch, selected.title(),
                        selected.coverUrl(), ref, selected.origins(), -1f, finished, fresh);
                int tx = ix + cw + 7;
                int tw = Math.max(20, ix + innerW - tx);
                int ty = cy + 1;
                for (String line : Ui.wrap(selected.title(), tw - 1, 2)) {
                    Ui.bold(g, line, tx, ty, p.textPrimary());
                    ty += 11;
                }
                String meta = sourceSummary();
                if (!meta.isBlank()) {
                    Ui.text(g, g.ellipsize(meta, tw), tx, ty + 1, p.textSecondary());
                    ty += 11;
                }
                String chCount = tr("mcphoneonlinereader.page.chapter_count", "目录共 %s 章", total);
                Ui.text(g, g.ellipsize(chCount, tw), tx,
                        Math.min(cy + ch - 9, ty + 1), p.accentColor());
                cy += ch + 8;

                String left = tr("mcphoneonlinereader.page.chapter_progress", "第 %s/%s 章", readIdx + 1, total);
                String pctStr = pct + "%";
                Ui.textRight(g, pctStr, ix + innerW, cy, fill);
                Ui.text(g, g.ellipsize(left, Math.max(12, innerW - Ui.tw(pctStr) - 4)), ix, cy, p.textSecondary());
                cy += 12;
                Ui.progress(g, ix, cy, innerW, 4, frac, fill, Ui.track(p));
                cy += 9;
                int actionsY = actions.y();
                int lines = Math.max(1, Math.min(2, (actionsY - 6 - cy) / 11));
                for (String line : Ui.wrap(chapTitle, innerW, lines)) {
                    Ui.text(g, line, ix, cy, p.textPrimary());
                    cy += 11;
                }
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
            this.selected = hit;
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

        @Override
        public int preferredHeight(int availableWidth) {
            int innerW = availableWidth - pad() * 2;
            syncButtons(innerW);
            boolean nw = innerW < NARROW_BELOW;
            int heroH = nw ? 32 : 40;
            int introLines = Math.min(6, Ui.wrap(intro(), innerW, 6).size());
            return pad() + heroH + 8 + introLines * 10 + 8 + actions.preferredHeight(innerW) + pad();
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
            syncButtons(innerW);
            int bh = actions.preferredHeight(innerW);
            int by = pane ? y + height - pad - bh : y + preferredHeight(width) - pad - bh;
            actions.layout(x + pad, by, innerW, bh);

            int ix = x + pad;
            int cy = y + pad;
            boolean nw = innerW < NARROW_BELOW;
            int cw = nw ? 24 : 30;
            int ch = BookCoverDrawable.heightFor(cw);
            BookCoverDrawable.drawPlain(g, ix, cy, cw, ch, selected.title(),
                    selected.coverUrl(), selected.detailUrl(), selected.origins());

            int tx = ix + cw + 6;
            int tw = Math.max(16, ix + innerW - tx);
            int ty = cy + 1;
            for (String line : Ui.wrap(selected.title(), tw - 1, 2)) {
                Ui.bold(g, line, tx, ty, p.textPrimary());
                ty += nw ? 10 : 11;
            }
            if (!selected.author().isBlank() && ty + 9 <= cy + ch + 1) {
                Ui.text(g, g.ellipsize(selected.author(), tw), tx, ty + 1, p.accentColor());
                ty += 10;
            }
            if (ty + 9 <= cy + ch + 1) {
                String srcLine = selected.originCount() > 1
                        ? (selected.sourceName() + " · " + tr("mcphoneonlinereader.source.count_short", "%s源", selected.originCount()))
                        : selected.sourceName();
                Ui.text(g, g.ellipsize(srcLine, tw), tx, ty + 1, p.textSecondary());
            }

            int introY = cy + ch + 7;
            int maxY = actions.y() - 5;

            // 可选分类 / 字数胶囊 + 最新章节（与 Legado 详情对齐）
            String metaLine = buildKindWordLine(selected);
            if (!metaLine.isBlank() && introY + 10 <= maxY) {
                Ui.text(g, g.ellipsize(metaLine, innerW), ix, introY, p.accentColor());
                introY += 11;
            }
            if (!selected.lastChapter().isBlank() && introY + 10 <= maxY) {
                String latest = tr("mcphoneonlinereader.search.latest_prefix", "最新：%s", selected.lastChapter());
                Ui.text(g, g.ellipsize(latest, innerW), ix, introY, p.textSecondary());
                introY += 11;
            }

            int lines = Math.max(0, (maxY - introY) / 10);
            int ly = introY;
            for (String line : Ui.wrap(intro(), innerW, Math.min(lines, 12))) {
                Ui.text(g, line, ix, ly, p.textPrimary());
                ly += 10;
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
            visitFull = new Widgets.Btn(() -> tr("mcphoneonlinereader.source.visit_site", "原站"),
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
            toggleFull.pad(3);
            toggleShort.pad(3);
            visitFull.pad(3);
            visitIcon.pad(3);
            deleteFull.pad(3);
            deleteIcon.pad(3);
            int g2 = 6;
            if (!pane) {
                boolean fullToggle = toggleFull.prefW() <= innerW;
                boolean fullVisit = visitFull.prefW() <= innerW;
                boolean fullDel = deleteFull.prefW() <= innerW;
                toggleFull.setVisible(fullToggle);
                toggleShort.setVisible(!fullToggle);
                visitFull.setVisible(fullVisit);
                visitIcon.setVisible(!fullVisit);
                deleteFull.setVisible(fullDel);
                deleteIcon.setVisible(!fullDel);
                return;
            }
            if (toggleFull.prefW() + visitFull.prefW() + deleteFull.prefW() + g2 <= innerW) {
                showOnly(true, false, true, false, true, false);
            } else if (toggleShort.prefW() + visitFull.prefW() + deleteFull.prefW() + g2 <= innerW) {
                showOnly(false, true, true, false, true, false);
            } else if (toggleShort.prefW() + visitFull.prefW() + deleteIcon.prefW() + g2 <= innerW) {
                showOnly(false, true, true, false, false, true);
            } else {
                showOnly(false, true, false, true, false, true);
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

            SourceDiagnostics.Failure fail = SourceDiagnostics.latestOf(selected.source.sourceKey());
            if (fail != null) {
                String failTag = tr("mcphoneonlinereader.diag.recent_failed", "最近失败");
                int fw = Ui.tw(failTag) + 10;
                int fx = ix + pillW + 4;
                if (fx + fw <= ix + innerW) {
                    g.fillRounded(fx, pillY, fw, 12, 6, Ui.dangerBg(p));
                    Ui.textCenter(g, failTag, fx + fw / 2, pillY + 2, Ui.danger(p));
                }
            }

            int urlY = pillY + 12 + 6;
            int maxY = actions.y() - 5;
            int maxUrlLines = fail != null ? 2 : 5;
            int lines = Math.max(0, (maxY - urlY) / 10);
            for (String line : Ui.wrap(selected.source.url(), innerW, Math.min(lines, maxUrlLines))) {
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
