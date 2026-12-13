package com.mcphone.addon.onlinereader.client;

import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.render.ModernUiIcon;

/**
 * 现代圆角矢量小图标：直接复用了 {@code mcphone-modern-ui >= 0.2.0} 内置的 64×64 高清 SDF 功能图标库
 * （{@link ModernUiIcon}），任意尺寸平滑抗锯齿缩放并随主题实时着色。
 */
enum Glyph {
    SHELF(ModernUiIcon.SHELF),
    SEARCH(ModernUiIcon.SEARCH),
    GLOBE(ModernUiIcon.GLOBE),
    RSS(ModernUiIcon.RSS),
    LINK(ModernUiIcon.LINK),
    GRID(ModernUiIcon.GRID),
    LIST(ModernUiIcon.LIST),
    MORE(ModernUiIcon.MORE),
    BACK(ModernUiIcon.BACK),
    CHECK(ModernUiIcon.CHECK),
    REFRESH(ModernUiIcon.REFRESH),
    IMPORT(ModernUiIcon.IMPORT),
    TOC(ModernUiIcon.TOC),
    TYPE(ModernUiIcon.TYPE),
    CONTRAST(ModernUiIcon.CONTRAST),
    CLOSE(ModernUiIcon.CLOSE),
    PLAY(ModernUiIcon.PLAY),
    CHEV_L(ModernUiIcon.CHEVRON_LEFT),
    CHEV_R(ModernUiIcon.CHEVRON_RIGHT),
    TRASH(ModernUiIcon.TRASH),
    STOP(ModernUiIcon.STOP),
    SHIELD(ModernUiIcon.SHIELD),
    PAUSE(ModernUiIcon.PAUSE),
    SETTINGS(ModernUiIcon.SETTINGS),
    PLUS(ModernUiIcon.PLUS),
    MINUS(ModernUiIcon.MINUS);

    static final int S = ModernUiIcon.DEFAULT_SIZE;

    private final ModernUiIcon icon;

    Glyph(ModernUiIcon icon) {
        this.icon = icon;
    }

    ModernUiIcon modernIcon() {
        return icon;
    }

    /** 在 (x, y) 起的 9×9 盒内绘制。 */
    void draw(AeroGraphics g, int x, int y, int c) {
        draw(g, x, y, S, c);
    }

    /** 在 (x, y) 起的 size×size 盒内绘制。 */
    void draw(AeroGraphics g, int x, int y, int size, int c) {
        if (g == null || size <= 0) return;
        icon.draw(g, x, y, size, c);
    }

    void drawCentered(AeroGraphics g, int cx, int cy, int c) {
        icon.drawCentered(g, cx, cy, S, c);
    }
}
