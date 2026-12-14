package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.compat.ReaderPlatform;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;

import java.util.List;
import java.util.function.Supplier;

/**
 * 统一空状态：像素微插画 + 标题 + 说明 + 行动按钮。平板上会占满整个工作区（取代 Master / Detail 双栏），
 * 因此不会再出现左右两栏各自显示一遍空提示的重复。
 */
final class EmptyState extends AbstractModernWidget {

    enum Art { BOOKS, SEARCH, SOURCES, RSS, LOADING }

    private static final int ART_H = 32;

    private final Art art;
    private final Supplier<String> title;
    private final Supplier<String> hint;
    private final Widgets.BtnRow actions = new Widgets.BtnRow().gap(4).stretch(false);
    private boolean hasActions;

    EmptyState(Art art, Supplier<String> title, Supplier<String> hint) {
        this.art = art;
        this.title = title;
        this.hint = hint;
    }

    EmptyState action(Widgets.Btn btn) {
        actions.add(btn);
        hasActions = true;
        return this;
    }

    private int innerW() {
        return Math.max(40, width - 14);
    }

    private int contentHeight() {
        int iw = innerW();
        List<String> tl = Ui.wrap(title.get(), iw, 2);
        List<String> hl = Ui.wrap(hint.get(), iw, 3);
        int h = ART_H + 7 + Math.max(1, tl.size()) * 10;
        if (!hl.isEmpty()) h += 3 + hl.size() * 10;
        if (hasActions) h += 8 + actions.preferredHeight(iw);
        return h;
    }

    @Override
    public int preferredHeight(int availableWidth) {
        return contentHeight();
    }

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        if (hasActions) {
            int top = topY();
            int ay = top + contentHeight() - actions.preferredHeight(innerW());
            actions.alignEnd(false);
            actions.layout(x + (width - innerW()) / 2, ay, innerW(), actions.preferredHeight(innerW()));
        }
    }

    private int topY() {
        int ch = contentHeight();
        return y + Math.max(2, (height - ch) / 2 - 4);
    }

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 20 || height <= 20) return;
        AeroPalette p = g.palette();
        int cx = x + width / 2;
        int top = topY();
        drawArt(g, cx, top, p);
        int cy = top + ART_H + 7;
        for (String line : Ui.wrap(title.get(), innerW(), 2)) {
            Ui.textCenter(g, line, cx, cy, p.textPrimary());
            cy += 10;
        }
        cy += 3;
        for (String line : Ui.wrap(hint.get(), innerW(), 3)) {
            Ui.textCenter(g, line, cx, cy, p.textSecondary());
            cy += 10;
        }
        if (hasActions) {
            layout(x, y, width, height);
            actions.render(g);
        }
    }

    private void drawArt(AeroGraphics g, int cx, int top, AeroPalette p) {
        if (art != Art.LOADING) {
            UiTextures.Tex tex = UiTextures.emptyArt(art);
            if (tex != null) {
                int aw = 48;
                int ah = ART_H;
                ReaderPlatform.get().blitTinted(g.raw(), tex.id(),
                        cx - aw / 2, top, 0f, 0f, aw, ah,
                        tex.width(), tex.height(), tex.width(), tex.height(), 0xFFFFFFFF);
                return;
            }
        }
        int base = top + ART_H - 4;
        switch (art) {
            case BOOKS -> {
                int[] hs = {20, 27, 23, 17};
                int[] colors = {0xFF3E6899, 0xFF4C7A65, 0xFF9A6A42, 0xFF8C546A};
                int bw = 7;
                int gap = 2;
                int total = hs.length * bw + (hs.length - 1) * gap;
                int bx = cx - total / 2;
                for (int i = 0; i < hs.length; i++) {
                    int x0 = bx + i * (bw + gap);
                    g.fillRounded(x0, base - hs[i], bw, hs[i], 2, colors[i]);
                    Ui.rect(g, x0 + 1, base - hs[i] + 4, bw - 2, 1, 0x40FFFFFF);
                    Ui.rect(g, x0 + 1, base - 5, bw - 2, 1, 0x30FFFFFF);
                }
                // 暖色书签丝带
                Ui.rect(g, bx + (bw + gap) + 3, base - hs[1] - 1, 2, 7, Ui.warm(p) | 0xFF000000);
                g.fillRounded(cx - total / 2 - 4, base + 1, total + 8, 2, 1, Ui.hair(p));
            }
            case SEARCH -> {
                int pw = 20;
                int ph = 26;
                int px = cx - pw / 2 - 3;
                int py = top + 1;
                g.fillRounded(px, py, pw, ph, 3, Ui.surfaceHi(p));
                for (int i = 0; i < 4; i++) {
                    Ui.rect(g, px + 4, py + 5 + i * 5, i == 3 ? 7 : pw - 8, 2,
                            AeroPalette.withAlpha(p.textSecondary(), 0x55));
                }
                int rx = px + pw - 9;
                int ry = py + ph - 13;
                g.drawRoundedOutline(rx, ry, 13, 13, 6, p.accentColor());
                g.drawRoundedOutline(rx + 1, ry + 1, 11, 11, 5, p.accentColor());
                Ui.rect(g, rx + 11, ry + 11, 3, 3, p.accentColor());
                Ui.rect(g, rx + 13, ry + 13, 3, 3, p.accentColor());
            }
            case SOURCES -> {
                int w = 34;
                for (int i = 0; i < 3; i++) {
                    int yy = top + 2 + i * 10;
                    int xx = cx - w / 2 + (i == 1 ? 3 : 0);
                    g.fillRounded(xx, yy, w, 8, 4, i == 0 ? Ui.tonalStrong(p) : Ui.surfaceHi(p));
                    g.fillCircle(xx + 3, yy + 2, 4, i == 0 ? p.accentColor() : AeroPalette.withAlpha(p.textSecondary(), 0x88));
                    Ui.rect(g, xx + 11, yy + 3, 14, 2, AeroPalette.withAlpha(p.textSecondary(), 0x55));
                }
            }
            case RSS -> {
                int bw = 26;
                int bh = 26;
                int bx = cx - bw / 2;
                int by = top + 2;
                g.fillRounded(bx, by, bw, bh, 6, Ui.tonal(p));
                g.fillCircle(bx + 6, by + bh - 10, 4, p.accentColor());
                Ui.rect(g, bx + 6, by + bh - 15, 8, 2, p.accentColor());
                Ui.rect(g, bx + 13, by + bh - 13, 2, 7, p.accentColor());
                Ui.rect(g, bx + 6, by + bh - 20, 12, 2, AeroPalette.withAlpha(p.accentColor(), 0xB8));
                Ui.rect(g, bx + 17, by + bh - 18, 2, 12, AeroPalette.withAlpha(p.accentColor(), 0xB8));
            }
            case LOADING -> Ui.loadingDots(g, cx, top + ART_H / 2 - 2, p.accentColor());
        }
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        return hasActions && visible && enabled && actions.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        return hasActions && actions.mouseReleased(mx, my, button);
    }

    @Override
    public void onInputCancelled() {
        actions.onInputCancelled();
    }
}
