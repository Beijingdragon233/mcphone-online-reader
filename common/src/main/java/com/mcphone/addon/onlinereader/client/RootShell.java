package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.data.audio.AudiobookPlayer;
import com.mcphone.modernui.api.motion.SmoothValue;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;
import com.mcphone.modernui.api.widget.ModernWidget;

import java.util.List;

/**
 * 自绘双形态根壳（铺满 MCphone 视口，取代宿主 18px 顶栏，释放珍贵纵向空间）：
 * <ul>
 *   <li><b>手机竖屏</b>：底部 22px 展开胶囊导航栏（激活项展示图标+标签，其余展示简洁图标，110px 下中英文零省略）</li>
 *   <li><b>平板横屏</b>：左侧 22px 纤细 Navigation Rail（平滑滑块胶囊 + 2px 强调竖条 + 悬停标签气泡）</li>
 * </ul>
 */
final class RootShell extends AbstractModernWidget {

    static final int NAV_H = 22;
    static final int MINI_H = 18;
    static final int RAIL_W = 22;
    private static final int RAIL_TOP = 10;
    private static final int RAIL_ITEM_H = 20;
    private static final int RAIL_STRIDE = 24;

    private final List<TabPage> pages;
    private final Glyph[] glyphs;
    private final Runnable onOpenAudiobook;
    private int selected;
    private boolean tablet;
    private boolean miniVisible;
    private final SmoothValue railPos = new SmoothValue(0f, 18f);

    // 手机底部槽位缓存，用于点击命中
    private int[] slotX = new int[0];
    private int[] slotW = new int[0];

    // 迷你听书控制条热区
    private int miniX, miniY, miniW, miniH;
    private int miniPlayX, miniStopX;

    RootShell(List<TabPage> pages, Glyph[] glyphs, Runnable onOpenAudiobook) {
        this.pages = pages;
        this.glyphs = glyphs;
        this.onOpenAudiobook = onOpenAudiobook;
    }

    int selectedIndex() {
        return selected;
    }

    TabPage activePage() {
        return pages.get(selected);
    }

    void select(int index) {
        int next = Ui.clamp(index, 0, pages.size() - 1);
        if (next == selected) return;
        activePage().onInputCancelled();
        activePage().onHidden();
        selected = next;
        railPos.setTarget(next);
        activePage().setTablet(tablet);
        activePage().onShown();
        relayoutActive();
    }

    void refreshAll() {
        for (TabPage p : pages) p.refresh();
    }

    @Override
    public int preferredHeight(int availableWidth) {
        return Math.max(80, height);
    }

    @Override
    public void layout(int bx, int by, int bw, int bh) {
        int fx = bx - Ui.HOST_PAD_X;
        int fy = by - Ui.HOST_HEADER;
        int fw = bw + Ui.HOST_PAD_X * 2;
        int fh = bh + Ui.HOST_HEADER;
        super.layout(fx, fy, fw, fh);
        boolean nextTablet = Ui.isTablet(fw, fh);
        if (nextTablet != tablet) {
            activePage().onInputCancelled();
            tablet = nextTablet;
        }
        relayoutActive();
    }

    private void relayoutActive() {
        if (width <= 0 || height <= 0) return;
        TabPage active = activePage();
        active.setTablet(tablet);
        miniVisible = AudiobookPlayer.get().isActive();
        int miniReserve = miniVisible ? MINI_H : 0;
        if (tablet) {
            active.layout(x + RAIL_W, y, Math.max(20, width - RAIL_W), Math.max(20, height - miniReserve));
        } else {
            active.layout(x, y, width, Math.max(20, height - NAV_H - miniReserve));
        }
    }

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 8 || height <= 8) return;
        AeroPalette p = g.palette();
        // 全不透明底幕渐变：彻底遮蔽宿主 ModernPhonePage 预绘的 18px 顶栏底条与分割线，杜绝半透明透底重影
        int top = 0xFF000000 | (p.backdropTop() & 0x00FFFFFF);
        int bot = 0xFF000000 | (p.backdropBottom() & 0x00FFFFFF);
        g.raw().fillGradient(x, y, x + width, y + height, top, bot);
        if (g.theme().isMaterialExpressive() && g.theme().glassReflectionStripes()) {
            int washH = Math.min(72, (height * 40) / 100);
            if (washH > 6) {
                int washTop = AeroPalette.withAlpha(p.accentColor(), p.isLightTheme() ? 0x1E : 0x28);
                int washZero = AeroPalette.withAlpha(p.accentColor(), 0x00);
                g.raw().fillGradient(x, y, x + width, y + washH, washTop, washZero);
            }
        }

        boolean nowMini = AudiobookPlayer.get().isActive();
        if (nowMini != miniVisible) {
            relayoutActive();
        }

        if (tablet) {
            activePage().render(g);
            if (miniVisible) renderMiniPlayer(g);
            renderRail(g);
        } else {
            activePage().render(g);
            if (miniVisible) renderMiniPlayer(g);
            renderBottomBar(g);
        }
    }

    private void renderMiniPlayer(AeroGraphics g) {
        AudiobookPlayer.Snapshot snap = AudiobookPlayer.get().snapshot();
        if (!snap.isActive()) return;
        AeroPalette p = g.palette();
        miniX = tablet ? (x + RAIL_W) : x;
        miniW = tablet ? Math.max(20, width - RAIL_W) : width;
        miniY = tablet ? (y + height - MINI_H) : (y + height - NAV_H - MINI_H);
        miniH = MINI_H;

        Ui.rect(g, miniX, miniY, miniW, miniH, Ui.surface(p));
        Ui.hline(g, miniX, miniY, miniW, AeroPalette.withAlpha(p.accentColor(), 0x55));

        int btnS = 14;
        miniStopX = miniX + miniW - btnS - 2;
        miniPlayX = miniStopX - btnS - 2;
        int btnY = miniY + (miniH - btnS) / 2;

        boolean playHov = g.hovered(miniPlayX, btnY, btnS, btnS);
        g.fillRounded(miniPlayX, btnY, btnS, btnS, 4, playHov ? Ui.tonalStrong(p) : Ui.tonal(p));
        (snap.isPlaying() ? Glyph.PAUSE : Glyph.PLAY).draw(g, miniPlayX + 3, btnY + 3, 8, p.accentColor());

        boolean stopHov = g.hovered(miniStopX, btnY, btnS, btnS);
        if (stopHov) g.fillRounded(miniStopX, btnY, btnS, btnS, 4, Ui.hover(p));
        Glyph.CLOSE.draw(g, miniStopX + 3, btnY + 3, 8, stopHov ? p.textPrimary() : p.textSecondary());

        int dotX = miniX + 5;
        g.fillCircle(dotX, miniY + (miniH - 4) / 2, 4, snap.isPlaying() ? p.accentColor() : p.textSecondary());
        int textX = dotX + 7;
        int textW = Math.max(12, miniPlayX - textX - 4);
        String label = snap.bookTitle();
        if (!snap.chapterTitle().isBlank()) {
            label = label + " · " + snap.chapterTitle();
        }
        Ui.text(g, Ui.fit(g, label, textW), textX, miniY + (miniH - Ui.LINE_H) / 2, p.textPrimary());
    }

    private void renderRail(AeroGraphics g) {
        AeroPalette p = g.palette();
        float pos = railPos.update(g.deltaSeconds());
        Ui.rect(g, x, y, RAIL_W, height, Ui.barBg(p));
        Ui.rect(g, x + RAIL_W - 1, y, 1, height, Ui.hair(p));

        int indY = y + RAIL_TOP + Math.round(pos * RAIL_STRIDE);
        g.fillRounded(x + 3, indY + 1, RAIL_W - 7, RAIL_ITEM_H - 2, 6, Ui.tonal(p));
        g.fillRounded(x + 1, indY + 5, 2, RAIL_ITEM_H - 10, 1, p.accentColor());

        int hoveredIdx = -1;
        for (int i = 0; i < pages.size(); i++) {
            int iy = y + RAIL_TOP + i * RAIL_STRIDE;
            boolean active = i == selected;
            boolean hov = g.hovered(x, iy, RAIL_W, RAIL_ITEM_H);
            if (hov) {
                hoveredIdx = i;
                if (!active) g.fillRounded(x + 3, iy + 1, RAIL_W - 7, RAIL_ITEM_H - 2, 6, Ui.hover(p));
            }
            int fg = active ? p.accentColor() : (hov ? p.textPrimary() : p.textSecondary());
            glyphs[i].draw(g, x + (RAIL_W - 1 - Glyph.S) / 2, iy + (RAIL_ITEM_H - Glyph.S) / 2, fg);
        }

        // 悬停非当前项时在轨道右侧浮现精致提示胶囊，不占固定宽度
        if (hoveredIdx >= 0) {
            String tip = pages.get(hoveredIdx).title();
            int tw = Ui.tw(tip) + 10;
            int ty = y + RAIL_TOP + hoveredIdx * RAIL_STRIDE + (RAIL_ITEM_H - 13) / 2;
            int tx = x + RAIL_W + 3;
            g.fillRounded(tx, ty + 1, tw, 13, 6, 0x3A000000);
            g.fillRounded(tx, ty, tw, 13, 6, Ui.sheetBg(p));
            Ui.text(g, tip, tx + 5, ty + 2, hoveredIdx == selected ? p.accentColor() : p.textPrimary());
        }
    }

    private void renderBottomBar(AeroGraphics g) {
        AeroPalette p = g.palette();
        int n = pages.size();
        int by = y + height - NAV_H;
        Ui.rect(g, x, by, width, NAV_H, Ui.barBg(p));
        Ui.hline(g, x, by, width, Ui.hair(p));

        if (slotX.length != n) {
            slotX = new int[n];
            slotW = new int[n];
        }
        int pad = n >= 4 ? 3 : 4;
        int innerW = Math.max(20, width - pad * 2);
        String activeLabel = pages.get(selected).title();
        int minInactive = n >= 4 ? 15 : 18;
        int maxActiveW = Math.max(24, innerW - (n - 1) * minInactive);
        int textW = Ui.tw(activeLabel);
        int pillPad = (Glyph.S + 3 + textW + 12 <= maxActiveW) ? 12 : 8;
        int activeNeed = Math.min(maxActiveW, Glyph.S + 3 + textW + pillPad);
        int rest = Math.max(0, innerW - activeNeed);
        int inactiveW = n > 1 ? rest / (n - 1) : 0;

        int cx = x + pad;
        for (int i = 0; i < n; i++) {
            int sw = (i == selected) ? activeNeed : inactiveW;
            if (i == n - 1) sw = (x + width - pad) - cx;
            slotX[i] = cx;
            slotW[i] = sw;

            boolean active = i == selected;
            boolean hov = g.hovered(cx, by + 2, sw, NAV_H - 4);
            int pillY = by + 3;
            int pillH = NAV_H - 6;
            if (active) {
                g.fillRounded(cx + 1, pillY, sw - 2, pillH, pillH / 2, Ui.tonal(p));
                int maxLabelW = Math.max(8, sw - Glyph.S - 9);
                String shown = textW <= maxLabelW ? activeLabel : Ui.fit(g, activeLabel, maxLabelW);
                int contentW = Glyph.S + 3 + Ui.tw(shown);
                int gx = cx + (sw - contentW) / 2;
                glyphs[i].draw(g, gx, pillY + (pillH - Glyph.S) / 2, p.accentColor());
                Ui.text(g, shown, gx + Glyph.S + 3, pillY + (pillH - Ui.LINE_H) / 2, p.accentColor());
            } else {
                if (hov) {
                    int hw = Math.min(sw - 2, 22);
                    g.fillRounded(cx + (sw - hw) / 2, pillY, hw, pillH, pillH / 2, Ui.hover(p));
                }
                int fg = hov ? p.textPrimary() : p.textSecondary();
                glyphs[i].draw(g, cx + (sw - Glyph.S) / 2, pillY + (pillH - Glyph.S) / 2, fg);
            }
            cx += sw;
        }
    }

    @Override
    public void tick() {
        activePage().tick();
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (!visible || !enabled) return false;
        if (miniVisible && mx >= miniX && mx < miniX + miniW && my >= miniY && my < miniY + miniH) {
            if (button == ModernWidget.BUTTON_LEFT) {
                if (mx >= miniStopX && mx < miniStopX + 14) {
                    AudiobookPlayer.get().stop();
                    relayoutActive();
                    return true;
                }
                if (mx >= miniPlayX && mx < miniPlayX + 14) {
                    AudiobookPlayer.get().togglePause();
                    return true;
                }
                if (onOpenAudiobook != null) {
                    onOpenAudiobook.run();
                }
            }
            return true;
        }
        if (tablet) {
            if (mx >= x && mx < x + RAIL_W && my >= y && my < y + height) {
                if (button == ModernWidget.BUTTON_LEFT && my >= y + RAIL_TOP) {
                    int idx = (int) ((my - (y + RAIL_TOP)) / RAIL_STRIDE);
                    if (idx >= 0 && idx < pages.size()) select(idx);
                }
                return true;
            }
            return activePage().mouseClicked(mx, my, button);
        }
        int by = y + height - NAV_H;
        if (my >= by && my < y + height && mx >= x && mx < x + width) {
            if (button == ModernWidget.BUTTON_LEFT) {
                for (int i = 0; i < slotX.length; i++) {
                    if (mx >= slotX[i] && mx < slotX[i] + slotW[i]) {
                        select(i);
                        return true;
                    }
                }
            }
            return true;
        }
        return activePage().mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        return activePage().mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        return activePage().mouseReleased(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        return activePage().mouseScrolled(mx, my, sx, sy);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return activePage().keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(int codePoint, int modifiers) {
        return activePage().charTyped(codePoint, modifiers);
    }

    @Override
    public boolean focusable() {
        return enabled && activePage().focusable();
    }

    @Override
    public boolean capturesKeyboard() {
        return activePage().capturesKeyboard();
    }

    @Override
    public void onFocusChanged(boolean focused) {
        super.onFocusChanged(focused);
        if (!focused) activePage().onFocusChanged(false);
    }

    @Override
    public void onInputCancelled() {
        for (TabPage p : pages) p.onInputCancelled();
    }
}
