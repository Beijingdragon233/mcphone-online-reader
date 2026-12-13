package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.data.OnlineBook;
import com.mcphone.addon.onlinereader.data.ReaderPrefs;
import com.mcphone.modernui.api.component.AeroTextField;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;
import com.mcphone.modernui.api.widget.ModernWidget;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * 阅读辅助面板集合：
 * <ul>
 *   <li>{@link TypographyContent}：5 色纸张直观色块 + 行距 / 页边距分段选择 + 段首缩进开关</li>
 *   <li>{@link TocSheetContent}：手机端全高可搜索目录抽屉内容</li>
 *   <li>{@link SidebarTocPane}：平板端左侧可折叠常驻目录栏（顶部集成返回箭标）</li>
 * </ul>
 */
final class ReaderSheets {

    private ReaderSheets() {}

    private static String tr(String key, String fallback, Object... args) {
        return ModernI18n.tr(key, fallback, args);
    }

    // ================================================================
    //  排版与纸张配色抽屉内容
    // ================================================================

    static final class TypographyContent extends AbstractModernWidget {

        private static final int SWATCH_H = 16;
        private static final int SWATCH_GAP = 3;

        private final Runnable onTypographyChanged;
        private final Consumer<String> onThemeToast;

        private final Widgets.SegPicker spacingFull;
        private final Widgets.SegPicker spacingShort;
        private Widgets.SegPicker activeSpacing;

        private final Widgets.SegPicker marginFull;
        private final Widgets.SegPicker marginShort;
        private Widgets.SegPicker activeMargin;

        private int swatchY;
        private int indentRowY;

        TypographyContent(Runnable onTypographyChanged, Consumer<String> onThemeToast) {
            this.onTypographyChanged = onTypographyChanged;
            this.onThemeToast = onThemeToast;

            this.spacingFull = new Widgets.SegPicker(ReaderPrefs::lineSpacingTier, this::setSpacing)
                    .add(() -> tr("mcphoneonlinereader.reader.tier_compact", "紧凑"))
                    .add(() -> tr("mcphoneonlinereader.reader.tier_normal", "适中"))
                    .add(() -> tr("mcphoneonlinereader.reader.tier_relaxed", "舒展"));
            this.spacingShort = new Widgets.SegPicker(ReaderPrefs::lineSpacingTier, this::setSpacing)
                    .add(() -> tr("mcphoneonlinereader.reader.tier_compact_short", "紧凑"))
                    .add(() -> tr("mcphoneonlinereader.reader.tier_normal_short", "适中"))
                    .add(() -> tr("mcphoneonlinereader.reader.tier_relaxed_short", "舒展"));
            this.activeSpacing = spacingFull;

            this.marginFull = new Widgets.SegPicker(ReaderPrefs::marginTier, this::setMargin)
                    .add(() -> tr("mcphoneonlinereader.reader.margin_narrow", "窄"))
                    .add(() -> tr("mcphoneonlinereader.reader.margin_medium", "常规"))
                    .add(() -> tr("mcphoneonlinereader.reader.margin_wide", "宽"));
            this.marginShort = new Widgets.SegPicker(ReaderPrefs::marginTier, this::setMargin)
                    .add(() -> tr("mcphoneonlinereader.reader.margin_narrow_short", "窄"))
                    .add(() -> tr("mcphoneonlinereader.reader.margin_medium_short", "常规"))
                    .add(() -> tr("mcphoneonlinereader.reader.margin_wide", "宽"));
            this.activeMargin = marginFull;
        }

        private void setSpacing(int tier) {
            ReaderPrefs.setLineSpacingTier(tier);
            if (onTypographyChanged != null) onTypographyChanged.run();
        }

        private void setMargin(int tier) {
            ReaderPrefs.setMarginTier(tier);
            if (onTypographyChanged != null) onTypographyChanged.run();
        }

        @Override
        public int preferredHeight(int availableWidth) {
            return 11 + 10 + SWATCH_H + 4 + 10 + Widgets.SegPicker.H + 4 + 10 + Widgets.SegPicker.H + 4 + 14;
        }

        @Override
        public void layout(int x, int y, int width, int height) {
            super.layout(x, y, width, height);
            int cellW = Math.max(12, (width - 4) / 3);
            int maxSpacingFull = Math.max(
                    Ui.tw(tr("mcphoneonlinereader.reader.tier_compact", "紧凑")),
                    Math.max(Ui.tw(tr("mcphoneonlinereader.reader.tier_normal", "适中")),
                            Ui.tw(tr("mcphoneonlinereader.reader.tier_relaxed", "舒展"))));
            int maxMarginFull = Math.max(
                    Ui.tw(tr("mcphoneonlinereader.reader.margin_narrow", "窄")),
                    Math.max(Ui.tw(tr("mcphoneonlinereader.reader.margin_medium", "常规")),
                            Ui.tw(tr("mcphoneonlinereader.reader.margin_wide", "宽"))));
            activeSpacing = (maxSpacingFull + 4 <= cellW) ? spacingFull : spacingShort;
            activeMargin = (maxMarginFull + 4 <= cellW) ? marginFull : marginShort;

            int cy = y + 11;
            swatchY = cy + 10;
            cy = swatchY + SWATCH_H + 4;
            activeSpacing.layout(x, cy + 10, width, Widgets.SegPicker.H);
            cy += 10 + Widgets.SegPicker.H + 4;
            activeMargin.layout(x, cy + 10, width, Widgets.SegPicker.H);
            cy += 10 + Widgets.SegPicker.H + 4;
            indentRowY = cy;
        }

        @Override
        public void render(AeroGraphics g) {
            if (!visible || width <= 20) return;
            AeroPalette p = g.palette();
            ReaderPrefs.PaperTheme cur = ReaderPrefs.paperTheme();

            // 标题（按实际字宽自动选用完整或精简标题，绝不溢出）
            String fullTitle = tr("mcphoneonlinereader.reader.typography_title", "阅读外观与排版");
            String titleText = Ui.boldWidth(fullTitle) <= width
                    ? fullTitle
                    : tr("mcphoneonlinereader.reader.typography_title_short", "阅读排版");
            Ui.bold(g, titleText, x, y, p.textPrimary());

            // 纸张色块区标题 + 当前选中主题名（实测防碰撞）
            String fullPaper = tr("mcphoneonlinereader.reader.paper_theme", "护眼纸张配色");
            String activeName = tr(cur.i18nKey, cur.fallbackName);
            String paperLabel = (Ui.tw(fullPaper) + Ui.tw(activeName) + 6 <= width)
                    ? fullPaper
                    : tr("mcphoneonlinereader.reader.paper_theme_short", "纸张");
            Ui.text(g, paperLabel, x, y + 11, p.textSecondary());
            Ui.textRight(g, activeName, x + width, y + 11, p.accentColor());

            // 5 个纸张预览色块
            ReaderPrefs.PaperTheme[] themes = ReaderPrefs.PaperTheme.values();
            int n = themes.length;
            int sw = Math.max(12, (width - SWATCH_GAP * (n - 1)) / n);
            for (int i = 0; i < n; i++) {
                ReaderPrefs.PaperTheme t = themes[i];
                int sx = x + i * (sw + SWATCH_GAP);
                int w = (i == n - 1) ? (x + width - sx) : sw;
                boolean selected = t == cur;
                int bg = t == ReaderPrefs.PaperTheme.FOLLOW_THEME
                        ? (Ui.light(p) ? 0xFFEFF2FA : 0xFF202636)
                        : (0xFF000000 | (t.backgroundArgb & 0x00FFFFFF));
                int fg = t == ReaderPrefs.PaperTheme.FOLLOW_THEME ? p.textPrimary() : t.textArgb;

                g.fillRounded(sx, swatchY, w, SWATCH_H, 5, bg);
                if (t == ReaderPrefs.PaperTheme.FOLLOW_THEME) {
                    // 跟随主题右上小强调色角标，与其它纯纸色块区分
                    g.fillCircle(sx + w - 5, swatchY + 2, 3, p.accentColor());
                }
                String sample = t == ReaderPrefs.PaperTheme.FOLLOW_THEME ? "A" : "文";
                Ui.textCenter(g, sample, sx + w / 2, swatchY + (SWATCH_H - Ui.LINE_H) / 2, fg);
                if (selected) {
                    g.drawRoundedOutline(sx, swatchY, w, SWATCH_H, 5, p.accentColor());
                    g.drawRoundedOutline(sx + 1, swatchY + 1, w - 2, SWATCH_H - 2, 4, p.accentColor());
                } else {
                    g.drawRoundedOutline(sx, swatchY, w, SWATCH_H, 5,
                            AeroPalette.withAlpha(p.borderOuter(), g.hovered(sx, swatchY, w, SWATCH_H) ? 0xCC : 0x55));
                }
            }

            // 行距
            Ui.text(g, tr("mcphoneonlinereader.reader.line_spacing", "行距"), x, activeSpacing.y() - 10, p.textSecondary());
            activeSpacing.render(g);

            // 页边距
            Ui.text(g, tr("mcphoneonlinereader.reader.margin", "页边距"), x, activeMargin.y() - 10, p.textSecondary());
            activeMargin.render(g);

            // 段首缩进开关行（实测完整标签 + 24px 开关区是否放得下）
            boolean indHov = g.hovered(x, indentRowY, width, 14);
            if (indHov) g.fillRounded(x - 2, indentRowY, width + 4, 14, 5, Ui.hover(p));
            String fullIndent = tr("mcphoneonlinereader.reader.first_line_indent", "段首两格缩进");
            String indentLabel = (Ui.tw(fullIndent) + 24 <= width)
                    ? fullIndent
                    : tr("mcphoneonlinereader.reader.indent_short", "段首缩进");
            Ui.text(g, indentLabel, x, indentRowY + 2, p.textPrimary());
            Ui.miniSwitch(g, x + width - 20, indentRowY + 2, ReaderPrefs.isFirstLineIndent(), p);
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (!visible || !enabled || button != ModernWidget.BUTTON_LEFT || !contains(mx, my)) return false;
            if (my >= swatchY && my < swatchY + SWATCH_H) {
                ReaderPrefs.PaperTheme[] themes = ReaderPrefs.PaperTheme.values();
                int n = themes.length;
                int idx = Ui.clamp((int) ((mx - x) * n / Math.max(1, width)), 0, n - 1);
                ReaderPrefs.PaperTheme chosen = themes[idx];
                ReaderPrefs.setPaperTheme(chosen);
                if (onThemeToast != null) onThemeToast.accept(tr(chosen.i18nKey, chosen.fallbackName));
                return true;
            }
            if (activeSpacing.contains(mx, my) && activeSpacing.mouseClicked(mx, my, button)) return true;
            if (activeMargin.contains(mx, my) && activeMargin.mouseClicked(mx, my, button)) return true;
            if (my >= indentRowY && my < indentRowY + 16) {
                ReaderPrefs.setFirstLineIndent(!ReaderPrefs.isFirstLineIndent());
                if (onTypographyChanged != null) onTypographyChanged.run();
                return true;
            }
            return true;
        }
    }

    // ================================================================
    //  手机端：底部抽屉可搜索目录
    // ================================================================

    static final class TocSheetContent extends AbstractModernWidget {

        private final int totalChapters;
        private final AeroTextField searchBox;
        private final Widgets.BtnRow jumpRow = new Widgets.BtnRow().gap(3);
        final TocListWidget tocList;

        TocSheetContent(List<OnlineBook.Chapter> chapters, int currentChapter, IntConsumer onSelect) {
            this.totalChapters = chapters == null ? 0 : chapters.size();
            this.tocList = new TocListWidget(chapters, currentChapter, onSelect);
            this.searchBox = new AeroTextField(tr("mcphoneonlinereader.toc.search_hint", "搜索章节名或序号…"))
                    .maxLength(36)
                    .clearable(true)
                    .onChanged(tocList::setFilter);
            jumpRow.add(new Widgets.Btn(() -> tr("mcphoneonlinereader.page.toc_first_short", "首章"),
                    () -> tocList.scrollToRow(0, false)).style(Widgets.Btn.Style.TONAL));
            jumpRow.add(new Widgets.Btn(() -> tr("mcphoneonlinereader.page.toc_current_short", "当前"),
                    () -> tocList.scrollToOriginalChapter(currentChapter, false)).style(Widgets.Btn.Style.FILLED));
            jumpRow.add(new Widgets.Btn(() -> tr("mcphoneonlinereader.page.toc_last_short", "末章"),
                    () -> tocList.scrollToRow(Math.max(0, tocList.filteredCount() - 1), false)).style(Widgets.Btn.Style.TONAL));
        }

        @Override
        public int preferredHeight(int availableWidth) {
            return Math.max(100, height);
        }

        @Override
        public void layout(int x, int y, int width, int height) {
            super.layout(x, y, width, height);
            int cy = y + 13;
            searchBox.layout(x, cy, width, 16);
            cy += 19;
            int jh = jumpRow.preferredHeight(width);
            jumpRow.layout(x, cy, width, jh);
            cy += jh + 4;
            tocList.layout(x, cy, width, Math.max(24, y + height - cy));
        }

        @Override
        public void render(AeroGraphics g) {
            if (!visible || width <= 16) return;
            AeroPalette p = g.palette();
            String t = tr("mcphoneonlinereader.page.toc", "目录");
            Ui.bold(g, t, x, y, p.textPrimary());
            String cnt = String.valueOf(totalChapters);
            int cx = x + Ui.boldWidth(t) + 5;
            int cw = Ui.tw(cnt) + 8;
            g.fillRounded(cx, y - 1, cw, 11, 5, Ui.tonal(p));
            Ui.text(g, cnt, cx + 4, y, p.accentColor());

            searchBox.render(g);
            jumpRow.render(g);
            tocList.render(g);
        }

        @Override public void tick() { searchBox.tick(); }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (!visible || !enabled || !contains(mx, my)) return false;
            if (TabPage.clickField(searchBox, mx, my, button)) return true;
            if (jumpRow.contains(mx, my) && jumpRow.mouseClicked(mx, my, button)) return true;
            return tocList.contains(mx, my) && tocList.mouseClicked(mx, my, button);
        }

        @Override
        public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
            return tocList.mouseDragged(mx, my, button, dx, dy);
        }

        @Override
        public boolean mouseReleased(double mx, double my, int button) {
            return jumpRow.mouseReleased(mx, my, button) | tocList.mouseReleased(mx, my, button);
        }

        @Override
        public boolean mouseScrolled(double mx, double my, double sx, double sy) {
            return tocList.contains(mx, my) && tocList.mouseScrolled(mx, my, sx, sy);
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            return searchBox.capturesKeyboard() && searchBox.keyPressed(keyCode, scanCode, modifiers);
        }

        @Override
        public boolean charTyped(int codePoint, int modifiers) {
            return searchBox.capturesKeyboard() && searchBox.charTyped(codePoint, modifiers);
        }

        @Override public boolean focusable() { return enabled && searchBox.focusable(); }
        @Override public boolean capturesKeyboard() { return searchBox.capturesKeyboard(); }

        @Override
        public void onFocusChanged(boolean focused) {
            super.onFocusChanged(focused);
            if (!focused) searchBox.onFocusChanged(false);
        }

        @Override
        public void onInputCancelled() {
            searchBox.onInputCancelled();
            jumpRow.onInputCancelled();
            tocList.onInputCancelled();
        }
    }

    // ================================================================
    //  平板端：左侧可折叠常驻目录栏
    // ================================================================

    static final class SidebarTocPane extends AbstractModernWidget {

        private final AeroTextField searchBox;
        private final Widgets.IconBtn closeBtn;
        private final Widgets.TextTabs quickJumps;
        final TocListWidget tocList;
        private int currentChapter;

        SidebarTocPane(List<OnlineBook.Chapter> chapters, int initialChapter,
                       IntConsumer onSelect, Runnable onClose) {
            this.currentChapter = initialChapter;
            this.tocList = new TocListWidget(chapters, initialChapter, onSelect);
            this.searchBox = new AeroTextField(tr("mcphoneonlinereader.toc.search_hint_short", "搜索章节…"))
                    .maxLength(36)
                    .clearable(true)
                    .onChanged(tocList::setFilter);
            this.closeBtn = new Widgets.IconBtn(Glyph.CLOSE, onClose);
            this.quickJumps = new Widgets.TextTabs(() -> 1, i -> {
                if (i == 0) tocList.scrollToRow(0, false);
                else if (i == 1) tocList.scrollToOriginalChapter(currentChapter, false);
                else tocList.scrollToRow(Math.max(0, tocList.filteredCount() - 1), false);
            })
                    .add(() -> tr("mcphoneonlinereader.page.toc_first_short", "首章"))
                    .add(() -> tr("mcphoneonlinereader.page.toc_current_short", "当前"))
                    .add(() -> tr("mcphoneonlinereader.page.toc_last_short", "末章"))
                    .maxGap(8);
        }

        void setCurrentChapter(int chapter) {
            this.currentChapter = chapter;
            tocList.setCurrentChapter(chapter);
        }

        void setChapters(List<OnlineBook.Chapter> chapters, int chapter) {
            this.currentChapter = chapter;
            searchBox.setText("");
            tocList.setChapters(chapters, chapter);
        }

        @Override
        public int preferredHeight(int availableWidth) {
            return Math.max(80, height);
        }

        @Override
        public void layout(int x, int y, int width, int height) {
            super.layout(x, y, width, height);
            int pad = 3;
            int innerW = Math.max(20, width - pad * 2);
            closeBtn.layout(x + width - 16, y + 1, 14, 14);
            searchBox.layout(x + pad, y + 17, innerW, 16);
            quickJumps.layout(x + pad, y + 35, innerW, Widgets.TextTabs.H);
            int listY = y + 51;
            tocList.layout(x + 2, listY, Math.max(20, width - 5), Math.max(20, y + height - listY - 2));
        }

        @Override
        public void render(AeroGraphics g) {
            if (!visible || width <= 8 || height <= 8) return;
            AeroPalette p = g.palette();
            Ui.rect(g, x, y, width, height, Ui.barBg(p));
            Ui.rect(g, x + width - 1, y, 1, height, Ui.hair(p));

            // 顶部集成返回箭标（对齐 ModernPhonePage 原生左上角返回命中区）+ 标题 + 收起按钮
            boolean backHov = g.hovered(x, y, 18, 16);
            Glyph.BACK.draw(g, x + 5, y + 3, backHov ? p.textPrimary() : p.textSecondary());
            Ui.bold(g, tr("mcphoneonlinereader.page.toc", "目录"), x + 17, y + 3, p.textPrimary());
            closeBtn.render(g);

            searchBox.render(g);
            quickJumps.render(g);
            tocList.render(g);
        }

        @Override public void tick() { searchBox.tick(); }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (!visible || !enabled || !contains(mx, my)) return false;
            if (closeBtn.contains(mx, my) && closeBtn.mouseClicked(mx, my, button)) return true;
            if (TabPage.clickField(searchBox, mx, my, button)) return true;
            if (quickJumps.contains(mx, my) && quickJumps.mouseClicked(mx, my, button)) return true;
            return tocList.contains(mx, my) && tocList.mouseClicked(mx, my, button);
        }

        @Override
        public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
            return tocList.mouseDragged(mx, my, button, dx, dy);
        }

        @Override
        public boolean mouseReleased(double mx, double my, int button) {
            return closeBtn.mouseReleased(mx, my, button) | tocList.mouseReleased(mx, my, button);
        }

        @Override
        public boolean mouseScrolled(double mx, double my, double sx, double sy) {
            return tocList.contains(mx, my) && tocList.mouseScrolled(mx, my, sx, sy);
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            return searchBox.capturesKeyboard() && searchBox.keyPressed(keyCode, scanCode, modifiers);
        }

        @Override
        public boolean charTyped(int codePoint, int modifiers) {
            return searchBox.capturesKeyboard() && searchBox.charTyped(codePoint, modifiers);
        }

        @Override public boolean focusable() { return enabled && searchBox.focusable(); }
        @Override public boolean capturesKeyboard() { return searchBox.capturesKeyboard(); }

        @Override
        public void onFocusChanged(boolean focused) {
            super.onFocusChanged(focused);
            if (!focused) searchBox.onFocusChanged(false);
        }

        @Override
        public void onInputCancelled() {
            searchBox.onInputCancelled();
            closeBtn.onInputCancelled();
            tocList.onInputCancelled();
        }
    }
}
