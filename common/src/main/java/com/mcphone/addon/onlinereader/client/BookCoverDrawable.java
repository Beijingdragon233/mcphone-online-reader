package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.compat.ReaderPlatform;
import com.mcphone.addon.onlinereader.data.BookOrigin;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;

import java.util.List;

/**
 * 编辑风书封绘制：优先展示真实小说封面（带精装书脊折痕、圆角边框与阅读进度丝带）；
 * 封面下载中、缺失或加载失败时平滑回退为按书名稳定取色的低饱和莫奈拟物封面。
 */
final class BookCoverDrawable {

    /** 低饱和书封主色（亮 / 暗主题均清晰）。 */
    private static final int[] COVER_SEEDS = {
            0xFF3E6899, // 霁蓝
            0xFF4C7A65, // 竹青
            0xFF8C546A, // 藕荷
            0xFF9A6A42, // 琥珀
            0xFF5D5C96, // 靛紫
            0xFF3B7B85, // 沧浪
            0xFF8E5050, // 胭脂
            0xFF587547, // 苔绿
            0xFF6B5B87, // 紫藤
            0xFF47697E  // 黛蓝
    };

    private BookCoverDrawable() {}

    static int coverColorFor(String title) {
        if (title == null || title.isBlank()) return COVER_SEEDS[0];
        int hash = Math.abs(title.hashCode() == Integer.MIN_VALUE ? 0 : title.hashCode());
        return COVER_SEEDS[hash % COVER_SEEDS.length];
    }

    static int coverVariantFor(String title) {
        if (title == null || title.isBlank()) return 0;
        return Math.floorMod(title.hashCode(), UiTextures.DEFAULT_COVER_COUNT);
    }

    static String firstChar(String title, String fallback) {
        if (title == null || title.isBlank()) return fallback;
        String s = title.strip();
        int cp = s.codePointAt(0);
        return new String(Character.toChars(cp));
    }

    /** 3:4 封面高度。 */
    static int heightFor(int w) {
        return Math.round(w * 4f / 3f);
    }

    /** 无真实封面 URL 时的兼容重载。 */
    static void draw(AeroGraphics g, int x, int y, int w, int h, String title,
                     float progress, boolean finished, boolean fresh) {
        draw(g, x, y, w, h, title, null, null, progress, finished, fresh);
    }

    /**
     * 绘制圆角 3:4 书封（支持真实网络封面与莫奈封面无缝切换）。
     *
     * @param coverUrl 书源解析出的封面链接，可为 null/空
     * @param referer  反盗链 Referer（书籍详情页或书源地址），可为 null
     * @param progress 阅读进度 0..1，负数表示不画进度丝带
     * @param finished 是否已读完（左上暖色对勾徽标）
     * @param fresh    是否未读（左上暖色圆点）
     */
    static void draw(AeroGraphics g, int x, int y, int w, int h, String title,
                     String coverUrl, String referer,
                     float progress, boolean finished, boolean fresh) {
        draw(g, x, y, w, h, title, coverUrl, referer, null, progress, finished, fresh);
    }

    /** 支持多书源备用封面顺序兜底的 3:4 书封绘制。 */
    static void draw(AeroGraphics g, int x, int y, int w, int h, String title,
                     String coverUrl, String referer, List<BookOrigin> origins,
                     float progress, boolean finished, boolean fresh) {
        if (w <= 4 || h <= 4) return;
        AeroPalette p = g.palette();
        int r = Ui.clamp(w / 8, 2, 4);
        int base = coverColorFor(title);
        int spineW = Math.max(2, w / 9);
        int gy0 = y + r;
        int gy1 = y + h - r;

        // 柔和底影
        g.fillRounded(x, y + 1, w, h, r, 0x32000000);

        CoverTextureCache.Entry tex = ((coverUrl != null && !coverUrl.isBlank()) || (origins != null && !origins.isEmpty()))
                ? CoverTextureCache.getOrRequest(coverUrl, referer, origins)
                : null;

        if (tex != null) {
            g.fillRounded(x, y, w, h, r, base);
            // 较大封面留 1px 圆角装帧边，迷你缩略图铺满像素保证清晰
            int inset = w >= 20 ? 1 : 0;
            int ix = x + inset;
            int iy = y + inset;
            int iw = Math.max(1, w - inset * 2);
            int ih = Math.max(1, h - inset * 2);
            ReaderPlatform.get().blitTinted(g.raw(), tex.id(),
                    ix, iy, 0f, 0f, iw, ih,
                    tex.width(), tex.height(), tex.width(), tex.height(), 0xFFFFFFFF);

            // 精装书脊折痕与极细外框光边，使真实封面融入纸书质感
            if (ih > 4) {
                int sp = Math.max(1, Math.min(3, w / 10));
                Ui.rect(g, ix, iy, sp, ih, 0x26000000);
                Ui.rect(g, ix + sp, iy, 1, ih, 0x2EFFFFFF);
            }
            g.drawRoundedOutline(x, y, w, h, r, 0x30FFFFFF);

            // 若需叠加底部进度丝带，先铺一层柔和底暗幕确保浅色封面清晰可读
            if (progress >= 0f && h >= 20 && w >= 12) {
                int scrimH = Math.min(8, h / 3);
                g.raw().fillGradient(ix, iy + ih - scrimH, ix + iw, iy + ih, 0x00000000, 0x6E000000);
            }
        } else {
            UiTextures.Tex defTex = UiTextures.defaultCover(coverVariantFor(title));
            if (defTex != null) {
                // 高分编辑风默认精装书封（自带抗锯齿圆角、纸纹、烫金细框与书脊压痕）
                ReaderPlatform.get().blitTinted(g.raw(), defTex.id(),
                        x, y, 0f, 0f, w, h,
                        defTex.width(), defTex.height(), defTex.width(), defTex.height(), 0xFFFFFFFF);
            } else {
                g.fillRounded(x, y, w, h, r, base);
                // 上亮下暗的柔和明度渐变（避开圆角区，防止方角外溢）
                if (gy1 - gy0 > 6) {
                    int mid = gy0 + (gy1 - gy0) / 2;
                    g.raw().fillGradient(x + 1, gy0, x + w - 1, mid, 0x26FFFFFF, 0x00FFFFFF);
                    g.raw().fillGradient(x + 1, mid, x + w - 1, gy1, 0x00000000, 0x50000000);
                }

                // 书脊：左侧深色窄带 + 1px 高光
                if (gy1 > gy0) {
                    Ui.rect(g, x, gy0, spineW, gy1 - gy0, 0x30000000);
                    Ui.rect(g, x + spineW, gy0, 1, gy1 - gy0, 0x2CFFFFFF);
                }

                // 版心细线（仅较大封面）
                if (h >= 28 && w >= 20) {
                    int ruleY = y + Math.max(5, h / 5);
                    Ui.rect(g, x + spineW + 3, ruleY, w - spineW - 6, 1, 0x40FFFFFF);
                }
            }

            // 首字印章
            String ch = firstChar(title, "书");
            int cw = g.font().width(ch);
            int cx = x + spineW + (w - spineW - cw) / 2;
            int cy = y + (h - Ui.LINE_H) / 2 - (progress >= 0f && h >= 22 ? 1 : 0);
            Ui.text(g, ch, cx, cy, 0xF8FFFFFF);
        }

        // 进度丝带
        if (progress >= 0f && h >= 20 && w >= 12) {
            int bx = x + spineW + 3;
            int bw = w - spineW - 6;
            int by = y + h - 4;
            g.fillRounded(bx, by, bw, 2, 1, 0x55000000);
            int fw = Math.round(bw * Ui.clamp01(progress));
            if (fw > 0) g.fillRounded(bx, by, Math.max(2, fw), 2, 1, Ui.warm(p) | 0xFF000000);
        }

        // 状态徽标置于左上书脊右侧，避免与网格封面右上角 ⋮ 菜单钮重叠
        if (finished && w >= 20) {
            int bx = x + spineW + 2;
            if (tex != null) g.fillCircle(bx - 1, y + 1, 10, 0x66000000);
            g.fillCircle(bx, y + 2, 8, Ui.warm(p) | 0xFF000000);
            Glyph.CHECK.draw(g, bx + 1, y + 3, 6, 0xFF2A1D08);
        } else if (fresh && w >= 16) {
            int bx = x + spineW + 2;
            if (tex != null) g.fillCircle(bx - 1, y + 2, 6, 0x66000000);
            g.fillCircle(bx, y + 3, 4, Ui.warm(p) | 0xFF000000);
        }
    }

    /** 无进度、无徽标的简易封面（支持真实封面）。 */
    static void drawPlain(AeroGraphics g, int x, int y, int w, int h, String title,
                          String coverUrl, String referer) {
        draw(g, x, y, w, h, title, coverUrl, referer, null, -1f, false, false);
    }

    /** 无进度、无徽标的简易封面（支持多书源备用封面兜底）。 */
    static void drawPlain(AeroGraphics g, int x, int y, int w, int h, String title,
                          String coverUrl, String referer, List<BookOrigin> origins) {
        draw(g, x, y, w, h, title, coverUrl, referer, origins, -1f, false, false);
    }

    /** 无真实封面 URL 时的兼容重载。 */
    static void drawPlain(AeroGraphics g, int x, int y, int w, int h, String title) {
        draw(g, x, y, w, h, title, null, null, -1f, false, false);
    }
}
