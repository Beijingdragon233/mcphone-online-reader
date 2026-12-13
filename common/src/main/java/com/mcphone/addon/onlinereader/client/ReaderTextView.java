package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.data.OnlineTextLayout;
import com.mcphone.addon.onlinereader.data.ReaderPrefs;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.motion.SmoothValue;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;
import com.mcphone.modernui.api.widget.ModernWidget;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;
import java.util.Locale;
import java.util.function.IntFunction;

/**
 * 全出血沉浸阅读视图：
 * <ul>
 *   <li>5 套护眼纸张配色（跟随主题 / 羊皮纸 / 护眼绿 / 墨水屏 / 深夜暗）与完整排版偏好</li>
 *   <li>极简页眉（含返回箭标集成位）与极简页脚 + 底部 2px 进度细线</li>
 *   <li>三区触控：左 32% 上页 | 中 36% 呼出浮动 HUD | 右 32% 下页</li>
 *   <li>自适应浮动 HUD：手机 2×2 精致图标按钮 / 平板单行 1×4 工具栏，中英文零省略</li>
 * </ul>
 */
final class ReaderTextView extends AbstractModernWidget {

    private static final int HEADER_H = 14;
    private static final int FOOTER_H = 12;
    private static final int MAX_TEXT_W = 300;
    private static final int MENU_H_WIDE = 56;
    private static final int MENU_H_NARROW = 74;

    interface HostCallbacks {
        void prevPage();
        void nextPage();
        void prevChapter();
        void nextChapter();
        void jumpToChapter(int chapterIndex);
        void openToc();
        void openTypography();
        void toggleDayNight();
        void openSourceSwitcher();
        void refreshChapter();
        void retryChapter();
        void onPageClamped(int clampedPage);
    }

    private final HostCallbacks callbacks;
    private final IntFunction<String> chapterTitleLookup;
    private final Widgets.Btn retryButton;

    // 浮动阅读 HUD
    private final SmoothValue menuAnim = new SmoothValue(0f, 16f);
    private boolean menuOpen;
    private boolean showBackChevron = true;

    private final Widgets.IconBtn prevChapBtn;
    private final Widgets.IconBtn nextChapBtn;
    private final Widgets.Btn tocBtn;
    private final Widgets.Btn styleBtn;
    private final Widgets.Btn dayNightBtn;
    private final Widgets.Btn sourceBtn;
    private final Widgets.Btn refreshBtn;

    private boolean sliderDragging;
    private float sliderValue;
    private int previewChapter = -1;
    private int menuTopY;
    private int trackX;
    private int trackY;
    private int trackW;
    private int trackH = 15;

    // 排版与章节状态
    private String bookTitle = "";
    private int chapterIndex;
    private int totalChapters = 1;
    private String chapterText = "";
    private int chapterVersion = -1;
    private int currentPage;
    private boolean jumpToLastOnLayout;

    private String statusMessage = "";
    private boolean failed;

    private List<FormattedCharSequence> lines = List.of();
    private int laidOutVersion = -1;
    private int laidOutWidth = -1;
    private int laidOutSpacing = -1;
    private boolean laidOutIndent;
    private int lastLineHeight = 9;

    ReaderTextView(HostCallbacks callbacks, IntFunction<String> chapterTitleLookup) {
        this.callbacks = callbacks;
        this.chapterTitleLookup = chapterTitleLookup;

        this.retryButton = new Widgets.Btn(
                () -> ModernI18n.tr("mcphoneonlinereader.page.retry", "重试"),
                callbacks::retryChapter
        ).style(Widgets.Btn.Style.FILLED).glyph(Glyph.REFRESH);

        this.prevChapBtn = new Widgets.IconBtn(Glyph.CHEV_L, () -> {
            callbacks.prevChapter();
            syncSliderToChapter();
        });
        this.nextChapBtn = new Widgets.IconBtn(Glyph.CHEV_R, () -> {
            callbacks.nextChapter();
            syncSliderToChapter();
        });

        this.tocBtn = new Widgets.Btn(
                () -> ModernI18n.tr("mcphoneonlinereader.page.toc", "目录"),
                () -> {
                    setMenuOpen(false);
                    callbacks.openToc();
                }
        ).style(Widgets.Btn.Style.TONAL).glyph(Glyph.TOC).pad(3);

        this.styleBtn = new Widgets.Btn(
                () -> ModernI18n.tr("mcphoneonlinereader.reader.typography", "排版"),
                () -> {
                    setMenuOpen(false);
                    callbacks.openTypography();
                }
        ).style(Widgets.Btn.Style.TONAL).glyph(Glyph.TYPE).pad(3);

        this.dayNightBtn = new Widgets.Btn(
                () -> ReaderPrefs.paperTheme().dark
                        ? ModernI18n.tr("mcphoneonlinereader.reader.day_mode", "日间")
                        : ModernI18n.tr("mcphoneonlinereader.reader.night_mode", "夜间"),
                callbacks::toggleDayNight
        ).style(Widgets.Btn.Style.TONAL).glyph(Glyph.CONTRAST).pad(2);

        this.sourceBtn = new Widgets.Btn(
                () -> ModernI18n.tr("mcphoneonlinereader.source.switch_short", "换源"),
                () -> {
                    setMenuOpen(false);
                    callbacks.openSourceSwitcher();
                }
        ).style(Widgets.Btn.Style.TONAL).glyph(Glyph.GLOBE).pad(2);

        this.refreshBtn = new Widgets.Btn(
                () -> ModernI18n.tr("mcphoneonlinereader.reader.reload_short", "刷新"),
                () -> {
                    setMenuOpen(false);
                    callbacks.refreshChapter();
                }
        ).style(Widgets.Btn.Style.TONAL).glyph(Glyph.REFRESH).pad(2);
    }

    void setShowBackChevron(boolean show) {
        this.showBackChevron = show;
    }

    void setBookContext(String bookTitle, int chapterIndex, int totalChapters) {
        this.bookTitle = bookTitle == null ? "" : bookTitle;
        this.chapterIndex = Math.max(0, chapterIndex);
        this.totalChapters = Math.max(1, totalChapters);
        syncSliderToChapter();
    }

    void setChapterContent(int version, String text, int page, boolean jumpToLast) {
        this.chapterVersion = version;
        this.chapterText = text == null ? "" : text;
        this.currentPage = Math.max(0, page);
        this.jumpToLastOnLayout = jumpToLast;
        this.statusMessage = "";
        this.failed = false;
        this.laidOutVersion = -1;
        this.lines = List.of();
        syncSliderToChapter();
    }

    void setPage(int page) {
        this.currentPage = Math.max(0, page);
        this.jumpToLastOnLayout = false;
    }

    void setStatus(String message, boolean failed) {
        this.statusMessage = message == null ? "" : message;
        this.failed = failed;
    }

    void invalidateTypography() {
        this.laidOutVersion = -1;
        this.lines = List.of();
    }

    boolean isMenuOpen() {
        return menuOpen;
    }

    void setMenuOpen(boolean open) {
        this.menuOpen = open;
        this.menuAnim.setTarget(open ? 1f : 0f);
        if (open) {
            syncSliderToChapter();
        } else {
            sliderDragging = false;
            previewChapter = -1;
        }
    }

    void toggleMenu() {
        setMenuOpen(!menuOpen);
    }

    private void syncSliderToChapter() {
        if (sliderDragging) return;
        this.sliderValue = totalChapters <= 1 ? 0f : (float) chapterIndex / (totalChapters - 1);
        previewChapter = -1;
    }

    int pageCount(Font font) {
        ensureLayout(font);
        int perPage = linesPerPage(font);
        return Math.max(1, (lines.size() + perPage - 1) / perPage);
    }

    private int textWidth() {
        int padX = ReaderPrefs.horizontalMarginPixels() + 2;
        int inner = Math.max(24, width - padX * 2);
        return Math.min(inner, MAX_TEXT_W);
    }

    private int bodyTopY() {
        return y + HEADER_H + 3;
    }

    private int bodyBottomY() {
        return y + height - FOOTER_H - 3;
    }

    private int linesPerPage(Font font) {
        int lineH = (font != null ? font.lineHeight : lastLineHeight) + ReaderPrefs.lineSpacingPixels();
        int availH = Math.max(lineH, bodyBottomY() - bodyTopY());
        return Math.max(1, availH / Math.max(1, lineH));
    }

    private void ensureLayout(Font font) {
        if (font == null) return;
        lastLineHeight = font.lineHeight;
        int tw = textWidth();
        int spacing = ReaderPrefs.lineSpacingPixels();
        boolean indent = ReaderPrefs.isFirstLineIndent();
        if (laidOutVersion == chapterVersion && laidOutWidth == tw
                && laidOutSpacing == spacing && laidOutIndent == indent) {
            return;
        }
        laidOutVersion = chapterVersion;
        laidOutWidth = tw;
        laidOutSpacing = spacing;
        laidOutIndent = indent;

        String prepared = indent ? applyFirstLineIndent(chapterText) : chapterText;
        lines = OnlineTextLayout.layout(prepared, font, tw);
        int perPage = linesPerPage(font);
        int pages = Math.max(1, (lines.size() + perPage - 1) / perPage);
        int nextPage = jumpToLastOnLayout
                ? Math.max(0, pages - 1)
                : Math.max(0, Math.min(currentPage, pages - 1));
        jumpToLastOnLayout = false;
        if (nextPage != currentPage) {
            currentPage = nextPage;
            callbacks.onPageClamped(currentPage);
        }
    }

    private static String applyFirstLineIndent(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String[] parts = raw.split("\n", -1);
        StringBuilder sb = new StringBuilder(raw.length() + parts.length * 2);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append('\n');
            String line = parts[i];
            if (!line.isBlank() && !line.startsWith("　") && !line.startsWith("  ")) {
                sb.append("　　");
            }
            sb.append(line);
        }
        return sb.toString();
    }

    @Override
    public int preferredHeight(int availableWidth) {
        return Math.max(100, height);
    }

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        int bw = Math.min(width - 16, Math.max(48, retryButton.prefW() + 8));
        retryButton.layout(x + (width - bw) / 2, y + height / 2 + 8, bw, Widgets.BTN_H);
        layoutMenuAt(currentMenuTopY());
    }

    private boolean isNarrowMenu() {
        return width < 148;
    }

    private int activeMenuHeight() {
        return isNarrowMenu() ? MENU_H_NARROW : MENU_H_WIDE;
    }

    private int currentMenuTopY() {
        float p = Ui.clamp01(menuAnim.value());
        int targetY = y + height - activeMenuHeight();
        int hiddenY = y + height + 6;
        return Math.round(hiddenY + (targetY - hiddenY) * p);
    }

    private void layoutMenuAt(int topY) {
        this.menuTopY = topY;
        int mx = x + 6;
        int mw = Math.max(40, width - 12);

        int seekY = topY + 18;
        int navW = Widgets.IconBtn.SIZE;
        prevChapBtn.layout(mx, seekY, navW, navW);
        nextChapBtn.layout(mx + mw - navW, seekY, navW, navW);
        this.trackX = mx + navW + 4;
        this.trackY = seekY;
        this.trackW = Math.max(16, mw - (navW + 4) * 2);
        this.trackH = navW;

        int toolsY = topY + 37;
        int gap = 3;
        if (isNarrowMenu()) {
            // 窄屏手机：首行 2 枚（目录/排版，带图标），次行 3 枚（日夜/换源/刷新，纯文本紧凑零省略）
            int halfW = Math.max(20, (mw - gap) / 2);
            int rightW = Math.max(20, mw - halfW - gap);
            tocBtn.glyph(halfW >= 44 ? Glyph.TOC : null).pad(2);
            styleBtn.glyph(rightW >= 44 ? Glyph.TYPE : null).pad(2);
            tocBtn.layout(mx, toolsY, halfW, Widgets.BTN_H);
            styleBtn.layout(mx + halfW + gap, toolsY, rightW, Widgets.BTN_H);

            int row2Y = toolsY + Widgets.BTN_H + gap;
            int thirdW = Math.max(20, (mw - gap * 2) / 3);
            int thirdLast = Math.max(20, mw - (thirdW + gap) * 2);
            boolean showRow2Glyph = thirdW >= 46;
            dayNightBtn.glyph(showRow2Glyph ? Glyph.CONTRAST : null).pad(2);
            sourceBtn.glyph(showRow2Glyph ? Glyph.GLOBE : null).pad(2);
            refreshBtn.glyph(showRow2Glyph ? Glyph.REFRESH : null).pad(2);
            dayNightBtn.layout(mx, row2Y, thirdW, Widgets.BTN_H);
            sourceBtn.layout(mx + thirdW + gap, row2Y, thirdW, Widgets.BTN_H);
            refreshBtn.layout(mx + (thirdW + gap) * 2, row2Y, thirdLast, Widgets.BTN_H);
        } else {
            // 平板单行 5 枚（180px 下每格 31px 纯文本零省略；250px+ 自动附加图标）
            int cellW = Math.max(22, (mw - gap * 4) / 5);
            int lastW = Math.max(22, mw - (cellW + gap) * 4);
            boolean showGlyph = cellW >= 48;
            tocBtn.glyph(showGlyph ? Glyph.TOC : null).pad(2);
            styleBtn.glyph(showGlyph ? Glyph.TYPE : null).pad(2);
            dayNightBtn.glyph(showGlyph ? Glyph.CONTRAST : null).pad(2);
            sourceBtn.glyph(showGlyph ? Glyph.GLOBE : null).pad(2);
            refreshBtn.glyph(showGlyph ? Glyph.REFRESH : null).pad(2);
            tocBtn.layout(mx, toolsY, cellW, Widgets.BTN_H);
            styleBtn.layout(mx + (cellW + gap), toolsY, cellW, Widgets.BTN_H);
            dayNightBtn.layout(mx + (cellW + gap) * 2, toolsY, cellW, Widgets.BTN_H);
            sourceBtn.layout(mx + (cellW + gap) * 3, toolsY, cellW, Widgets.BTN_H);
            refreshBtn.layout(mx + (cellW + gap) * 4, toolsY, lastW, Widgets.BTN_H);
        }
    }

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 4 || height <= 4) return;
        AeroPalette p = g.palette();
        Font font = g.font();
        ReaderPrefs.PaperTheme paper = ReaderPrefs.paperTheme();

        int paperBg;
        int textColor;
        int subtleColor;
        if (paper == ReaderPrefs.PaperTheme.FOLLOW_THEME) {
            paperBg = p.isLightTheme() ? 0xFFF6F7FB : 0xFF131720;
            textColor = p.textPrimary();
            subtleColor = p.textSecondary();
        } else {
            paperBg = 0xFF000000 | (paper.backgroundArgb & 0x00FFFFFF);
            textColor = paper.textArgb;
            subtleColor = paper.subtleArgb;
        }

        // 全出血纸张底幕
        Ui.rect(g, x, y, width, height, paperBg);

        int tw = textWidth();
        int tx = x + (width - tw) / 2;
        int topY = bodyTopY();
        int botY = bodyBottomY();

        // 1. 极简页眉
        String chapName = chapterTitleLookup.apply(chapterIndex);
        int totalPages = statusMessage.isEmpty() ? Math.max(1, pageCount(font)) : 1;
        float bookFrac = (chapterIndex + Math.min(1f, (currentPage + 1f) / totalPages)) / Math.max(1, totalChapters);
        String pctLabel = String.format(Locale.ROOT, "%.0f%%", Math.max(0f, Math.min(100f, bookFrac * 100f)));
        int pctW = font.width(pctLabel);
        int hdrY = y + 3;

        int chapStartX = tx;
        if (showBackChevron) {
            boolean backHov = !menuOpen && g.hovered(x, y, 18, HEADER_H + 2);
            Glyph.BACK.draw(g, x + 5, y + 3, backHov ? textColor : subtleColor);
            chapStartX = Math.max(tx, x + 17);
        }
        Ui.text(g, pctLabel, tx + tw - pctW, hdrY, subtleColor);
        Ui.text(g, g.ellipsize(chapName, Math.max(12, tx + tw - pctW - 5 - chapStartX)), chapStartX, hdrY, subtleColor);
        Ui.hline(g, tx, y + HEADER_H, tw, AeroPalette.withAlpha(textColor, 0x18));

        // 2. 正文 / 加载 / 错误态
        if (!statusMessage.isEmpty()) {
            g.clipped(x + 2, topY, Math.max(0, width - 4), Math.max(1, botY - topY), () -> {
                if (!failed) {
                    Ui.loadingDots(g, x + width / 2, y + height / 2 - 12, p.accentColor());
                }
                List<FormattedCharSequence> wrapped = font.split(Component.literal(statusMessage), Math.max(24, tw));
                int blockH = wrapped.size() * (font.lineHeight + 2);
                int sy = failed
                        ? Math.max(topY + 4, y + height / 2 - blockH - 4)
                        : y + height / 2;
                int msgColor = failed ? p.accentColor() : subtleColor;
                for (FormattedCharSequence seq : wrapped) {
                    int lw = font.width(seq);
                    g.raw().text(font, seq, x + (width - lw) / 2, sy, msgColor, false);
                    sy += font.lineHeight + 2;
                }
                if (failed) retryButton.render(g);
            });
        } else {
            ensureLayout(font);
            int lineH = font.lineHeight + ReaderPrefs.lineSpacingPixels();
            int perPage = linesPerPage(font);
            int pages = Math.max(1, (lines.size() + perPage - 1) / perPage);
            if (currentPage >= pages) currentPage = pages - 1;

            int from = currentPage * perPage;
            int to = Math.min(lines.size(), from + perPage);
            g.clipped(tx - 1, topY - 1, tw + 2, Math.max(1, botY - topY + 2), () -> {
                int dy = topY;
                for (int i = from; i < to; i++) {
                    g.raw().text(font, lines.get(i), tx, dy, textColor, false);
                    dy += lineH;
                }
            });
        }

        // 3. 极简页脚 + 底部细进度丝带
        String pageLabel = (currentPage + 1) + "/" + totalPages;
        int pageW = font.width(pageLabel);
        int ftrY = y + height - FOOTER_H;
        Ui.text(g, pageLabel, tx + tw - pageW, ftrY, subtleColor);
        Ui.text(g, g.ellipsize(bookTitle, Math.max(12, tw - pageW - 5)), tx, ftrY, subtleColor);
        Ui.progress(g, tx, y + height - 2, tw, 1, bookFrac,
                AeroPalette.withAlpha(p.accentColor(), 0xB8),
                AeroPalette.withAlpha(textColor, 0x18));

        // 4. 呼出式浮动阅读 HUD
        float anim = menuAnim.update(g.deltaSeconds());
        if (anim > 0.02f) {
            int top = currentMenuTopY();
            layoutMenuAt(top);
            g.clipped(x, y, width, height, () -> {
                int scrimAlpha = Math.round(anim * 0x2E);
                g.raw().fill(x, y, x + width, top, scrimAlpha << 24);

                int menuBg = Ui.sheetBg(p);
                g.fillRounded(x + 2, top, width - 4, activeMenuHeight() + 12, 10, menuBg);
                Ui.rect(g, x + 12, top + 1, Math.max(0, width - 24), 1,
                        AeroPalette.withAlpha(0xFFFFFF, Ui.light(p) ? 0x60 : 0x10));

                int shownChap = previewChapter >= 0 ? previewChapter : chapterIndex;
                String previewTitle = chapterTitleLookup.apply(shownChap);
                String counter = (shownChap + 1) + "/" + totalChapters;
                int cw = font.width(counter);
                Ui.text(g, counter, x + width - cw - 8, top + 5, p.accentColor());
                Ui.text(g, g.ellipsize(previewTitle, Math.max(14, width - cw - 20)), x + 8, top + 5, p.textPrimary());

                prevChapBtn.render(g);
                renderSeekTrack(g, p);
                nextChapBtn.render(g);
                tocBtn.render(g);
                styleBtn.render(g);
                dayNightBtn.render(g);
                sourceBtn.render(g);
                refreshBtn.render(g);
            });
        }
    }

    private void renderSeekTrack(AeroGraphics g, AeroPalette p) {
        int barH = 3;
        int barY = trackY + (trackH - barH) / 2;
        int knob = sliderDragging ? 9 : 7;
        int knobX = trackX + Math.round((trackW - knob) * sliderValue);
        int knobY = trackY + (trackH - knob) / 2;

        g.fillRounded(trackX, barY, trackW, barH, 1, Ui.track(p));
        int fillW = knobX + knob / 2 - trackX;
        if (fillW > 0) {
            g.fillRounded(trackX, barY, Math.min(trackW, fillW), barH, 1, p.accentColor());
        }
        g.fillCircle(knobX, knobY, knob, p.accentColor());
        if (knob >= 7) {
            g.fillCircle(knobX + 2, knobY + 2, knob - 4, Ui.onAccent(p));
        }
    }

    private void updateSliderFromMouse(double mouseX) {
        if (trackW <= 2) return;
        float next = Ui.clamp01((float) ((mouseX - trackX) / trackW));
        sliderValue = next;
        int maxIdx = Math.max(0, totalChapters - 1);
        previewChapter = Math.max(0, Math.min(maxIdx, Math.round(next * maxIdx)));
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!visible || !enabled || button != ModernWidget.BUTTON_LEFT || !contains(mouseX, mouseY)) {
            return false;
        }
        if (menuOpen) {
            if (mouseY >= menuTopY) {
                if (prevChapBtn.contains(mouseX, mouseY) && prevChapBtn.mouseClicked(mouseX, mouseY, button)) return true;
                if (nextChapBtn.contains(mouseX, mouseY) && nextChapBtn.mouseClicked(mouseX, mouseY, button)) return true;
                if (mouseX >= trackX - 3 && mouseX <= trackX + trackW + 3
                        && mouseY >= trackY - 2 && mouseY <= trackY + trackH + 2) {
                    sliderDragging = true;
                    updateSliderFromMouse(mouseX);
                    return true;
                }
                if (tocBtn.contains(mouseX, mouseY) && tocBtn.mouseClicked(mouseX, mouseY, button)) return true;
                if (styleBtn.contains(mouseX, mouseY) && styleBtn.mouseClicked(mouseX, mouseY, button)) return true;
                if (dayNightBtn.contains(mouseX, mouseY) && dayNightBtn.mouseClicked(mouseX, mouseY, button)) return true;
                if (sourceBtn.contains(mouseX, mouseY) && sourceBtn.mouseClicked(mouseX, mouseY, button)) return true;
                if (refreshBtn.contains(mouseX, mouseY) && refreshBtn.mouseClicked(mouseX, mouseY, button)) return true;
                return true;
            }
            setMenuOpen(false);
            return true;
        }

        if (failed && retryButton.contains(mouseX, mouseY)) {
            return retryButton.mouseClicked(mouseX, mouseY, button);
        }

        double relX = (mouseX - x) / Math.max(1.0, width);
        if (relX >= 0.32 && relX <= 0.68) {
            toggleMenu();
            return true;
        }
        if (!statusMessage.isEmpty()) {
            return true;
        }
        if (relX < 0.32) {
            callbacks.prevPage();
        } else {
            callbacks.nextPage();
        }
        return true;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dx, double dy) {
        if (sliderDragging && button == ModernWidget.BUTTON_LEFT) {
            updateSliderFromMouse(mouseX);
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (sliderDragging) {
            sliderDragging = false;
            if (previewChapter >= 0 && previewChapter != chapterIndex) {
                int target = previewChapter;
                previewChapter = -1;
                callbacks.jumpToChapter(target);
            } else {
                previewChapter = -1;
                syncSliderToChapter();
            }
            return true;
        }
        boolean r = false;
        r |= prevChapBtn.mouseReleased(mouseX, mouseY, button);
        r |= nextChapBtn.mouseReleased(mouseX, mouseY, button);
        r |= tocBtn.mouseReleased(mouseX, mouseY, button);
        r |= styleBtn.mouseReleased(mouseX, mouseY, button);
        r |= dayNightBtn.mouseReleased(mouseX, mouseY, button);
        r |= sourceBtn.mouseReleased(mouseX, mouseY, button);
        r |= refreshBtn.mouseReleased(mouseX, mouseY, button);
        r |= retryButton.mouseReleased(mouseX, mouseY, button);
        return r;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (!visible || !enabled || !contains(mouseX, mouseY)) return false;
        if (menuOpen || !statusMessage.isEmpty()) return true;
        if (scrollY > 0) callbacks.prevPage();
        else if (scrollY < 0) callbacks.nextPage();
        return true;
    }

    @Override
    public void onInputCancelled() {
        sliderDragging = false;
        previewChapter = -1;
        retryButton.onInputCancelled();
        prevChapBtn.onInputCancelled();
        nextChapBtn.onInputCancelled();
        tocBtn.onInputCancelled();
        styleBtn.onInputCancelled();
        dayNightBtn.onInputCancelled();
        sourceBtn.onInputCancelled();
        refreshBtn.onInputCancelled();
    }
}
