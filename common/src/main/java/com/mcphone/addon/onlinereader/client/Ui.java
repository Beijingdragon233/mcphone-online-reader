package com.mcphone.addon.onlinereader.client;

import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;

import java.util.ArrayList;
import java.util.List;

/**
 * 阅读器视觉令牌与绘制小工具：统一色调分层（tonal surface）、发丝线、进度丝带、开关等。
 *
 * <p>设计原则：不再使用「描边圆角盒套盒」，而是以底幕 → 表面 → 强调容器三级色调分层，
 * 仅在必要处使用 1px 发丝线；所有 UI 文案按真实字体宽度测量，绝不省略。</p>
 */
final class Ui {

    /** MCphone 宿主页面在 body 四周保留的边距：左右各 4px，顶部标题栏 18px + 2px 间隙。 */
    static final int HOST_PAD_X = 4;
    static final int HOST_HEADER = 20;

    static final int LINE_H = 9;

    private Ui() {}

    // ------------------------------------------------------------------
    // 度量
    // ------------------------------------------------------------------

    static Font font() {
        return Minecraft.getInstance().font;
    }

    static int tw(String s) {
        if (s == null || s.isEmpty()) return 0;
        Font f = font();
        return f == null ? s.length() * 9 : f.width(s);
    }

    static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    // ------------------------------------------------------------------
    // 色调
    // ------------------------------------------------------------------

    static boolean light(AeroPalette p) {
        return p.isLightTheme();
    }

    static int accent(AeroPalette p) {
        return p.accentColor();
    }

    static int onAccent(AeroPalette p) {
        return AeroPalette.contrastText(p.accentColor());
    }

    /** 强调容器（Material secondaryContainer 风格的半透明染色）。 */
    static int tonal(AeroPalette p) {
        return AeroPalette.withAlpha(p.accentColor(), light(p) ? 0x2A : 0x30);
    }

    static int tonalStrong(AeroPalette p) {
        return AeroPalette.withAlpha(p.accentColor(), light(p) ? 0x42 : 0x4A);
    }

    /** 容器表面（卡片 / 面板）。 */
    static int surface(AeroPalette p) {
        return AeroPalette.withAlpha(p.glassTint(), Math.max(0xC8, p.glassTint() >>> 24));
    }

    /** 比表面更亮一档的表面（选中、悬停）。 */
    static int surfaceHi(AeroPalette p) {
        return AeroPalette.lerpArgb(surface(p), AeroPalette.withAlpha(p.accentColor(), 0xFF), 0.10f);
    }

    static int hair(AeroPalette p) {
        return AeroPalette.withAlpha(p.borderOuter(), light(p) ? 0x60 : 0x70);
    }

    static int hover(AeroPalette p) {
        return light(p) ? 0x12000000 : 0x14FFFFFF;
    }

    /** 底部导航 / 轨道条 / 侧边目录栏背景（不透明，彻底隔绝宿主顶栏透底）。 */
    static int barBg(AeroPalette p) {
        return 0xFF000000 | AeroPalette.mixRgb(p.glassTint(), p.backdropBottom(), 0.45f);
    }

    /** 暖色点缀（进度丝带、新书圆点、书签）。 */
    static int warm(AeroPalette p) {
        return light(p) ? 0xFFC27A1E : 0xFFEDBA6A;
    }

    /** 异常 / 失败提示前景色与柔和底色。 */
    static int danger(AeroPalette p) {
        return light(p) ? 0xFFC43A3A : 0xFFF27979;
    }

    static int dangerBg(AeroPalette p) {
        return AeroPalette.withAlpha(danger(p), light(p) ? 0x20 : 0x2E);
    }

    static int sheetBg(AeroPalette p) {
        int base = light(p) ? 0xF6F7FB : 0x1A1E28;
        return 0xFF000000 | AeroPalette.mixRgb(base, p.accentColor(), 0.05f);
    }

    static int track(AeroPalette p) {
        return AeroPalette.withAlpha(p.textPrimary(), light(p) ? 0x1C : 0x22);
    }

    // ------------------------------------------------------------------
    // 文本绘制
    // ------------------------------------------------------------------

    static void text(AeroGraphics g, String s, int x, int y, int color) {
        if (s == null || s.isEmpty()) return;
        g.drawText(s, x, y, color);
    }

    static void textCenter(AeroGraphics g, String s, int cx, int y, int color) {
        if (s == null || s.isEmpty()) return;
        g.drawText(s, cx - g.font().width(s) / 2, y, color);
    }

    static void textRight(AeroGraphics g, String s, int rightX, int y, int color) {
        if (s == null || s.isEmpty()) return;
        g.drawText(s, rightX - g.font().width(s), y, color);
    }

    /**
     * 标题文字绘制：严格单次绘制（绝不做 x / x+1 双重叠绘，避免 Modern UI 等平滑字体出现水平重影）。
     */
    static void bold(AeroGraphics g, String s, int x, int y, int color) {
        if (s == null || s.isEmpty()) return;
        g.drawText(s, x, y, color);
    }

    static int boldWidth(String s) {
        return tw(s);
    }

    /** 动态内容（书名、网址等）的省略；UI 固定文案不得使用。 */
    static String fit(AeroGraphics g, String s, int maxW) {
        return g.ellipsize(s, Math.max(0, maxW));
    }

    /**
     * 单行无缝循环跑马灯文字绘制：未超宽时静态绘制；超宽时先在起点停顿，随后匀速向左无缝循环滚动。
     */
    static void marqueeText(AeroGraphics g, String text, int x, int y, int maxW, int color,
                            float speedPxPerSec, float pauseSec, int gapPx) {
        if (text == null || text.isEmpty() || maxW <= 0) return;
        Font font = g.font();
        int textW = font != null ? font.width(text) : tw(text);
        if (textW <= maxW) {
            g.drawText(text, x, y, color);
            return;
        }
        int gap = Math.max(12, gapPx);
        int span = textW + gap;
        float speed = Math.max(8f, speedPxPerSec);
        float pause = Math.max(0f, pauseSec);
        double cycleSec = pause + (span / (double) speed);
        double nowSec = System.nanoTime() / 1_000_000_000.0;
        double phase = nowSec % cycleSec;
        int offset = phase <= pause
                ? 0
                : Math.min(span, (int) Math.floor((phase - pause) * speed));

        g.clipped(x, y - 1, maxW, LINE_H + 2, () -> {
            int drawX = x - offset;
            g.drawText(text, drawX, y, color);
            if (drawX + span < x + maxW) {
                g.drawText(text, drawX + span, y, color);
            }
        });
    }

    /**
     * 按像素宽度折行（CJK 逐字、英文优先在空格处断行）。超出 maxLines 时末行以「…」收尾。
     */
    static List<String> wrap(String text, int maxW, int maxLines) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isBlank() || maxW < 8 || maxLines <= 0) return out;
        Font f = font();
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        boolean truncated = false;
        outer:
        for (String para : normalized.split("\n")) {
            String s = para.strip();
            if (s.isEmpty()) continue;
            StringBuilder line = new StringBuilder();
            int lw = 0;
            int lastSpaceIdx = -1;
            for (int i = 0; i < s.length(); ) {
                int cp = s.codePointAt(i);
                int n = Character.charCount(cp);
                String ch = s.substring(i, i + n);
                int cw = f.width(ch);
                if (lw + cw > maxW && line.length() > 0) {
                    String done;
                    String carry = "";
                    if (cp != ' ' && lastSpaceIdx > 0 && cp < 0x2E80) {
                        done = line.substring(0, lastSpaceIdx);
                        carry = line.substring(lastSpaceIdx + 1);
                    } else {
                        done = line.toString();
                    }
                    out.add(done);
                    if (out.size() >= maxLines) {
                        truncated = true;
                        break outer;
                    }
                    line.setLength(0);
                    line.append(carry);
                    lw = f.width(carry);
                    lastSpaceIdx = -1;
                }
                if (cp == ' ') lastSpaceIdx = line.length();
                line.append(ch);
                lw += cw;
                i += n;
            }
            if (line.length() > 0) {
                out.add(line.toString());
                if (out.size() >= maxLines) {
                    // 当前段落刚好填满；若后续还有内容则标记截断
                    int idx = normalized.indexOf(para) + para.length();
                    truncated = normalized.substring(Math.min(idx, normalized.length())).strip().length() > 0;
                    break;
                }
            }
        }
        if (truncated && !out.isEmpty()) {
            int last = out.size() - 1;
            String l = out.get(last);
            int ew = f.width("…");
            while (!l.isEmpty() && f.width(l) + ew > maxW) {
                l = l.substring(0, l.length() - 1);
            }
            out.set(last, l + "…");
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 图形原语
    // ------------------------------------------------------------------

    static void rect(AeroGraphics g, int x, int y, int w, int h, int color) {
        if (w <= 0 || h <= 0) return;
        g.raw().fill(x, y, x + w, y + h, color);
    }

    static void hline(AeroGraphics g, int x, int y, int w, int color) {
        rect(g, x, y, w, 1, color);
    }

    /** 进度丝带：轨道 + 填充 + 末端书签刻度。 */
    static void progress(AeroGraphics g, int x, int y, int w, int h, float frac, int fill, int trackColor) {
        if (w <= 1 || h <= 0) return;
        int r = Math.max(1, h / 2);
        g.fillRounded(x, y, w, h, r, trackColor);
        int fw = Math.round(w * clamp01(frac));
        if (fw > 0) {
            g.fillRounded(x, y, Math.max(Math.min(w, h), fw), h, r, fill);
        }
    }

    /** 迷你 M3 开关（20×10）。 */
    static void miniSwitch(AeroGraphics g, int x, int y, boolean on, AeroPalette p) {
        int w = 20;
        int h = 10;
        if (on) {
            g.fillRounded(x, y, w, h, 5, p.accentColor());
            g.fillCircle(x + w - 8, y + 2, 6, onAccent(p));
        } else {
            g.fillRounded(x, y, w, h, 5, track(p));
            g.drawRoundedOutline(x, y, w, h, 5, AeroPalette.withAlpha(p.textSecondary(), 0x70));
            g.fillCircle(x + 3, y + 3, 4, AeroPalette.withAlpha(p.textSecondary(), 0xC8));
        }
    }

    /** 不确定进度细线（搜索中）。 */
    static void indeterminate(AeroGraphics g, int x, int y, int w, int h, AeroPalette p) {
        if (w <= 8) return;
        g.fillRounded(x, y, w, h, Math.max(1, h / 2), track(p));
        float t = (System.nanoTime() / 1_000_000_00L % 14L) / 14f; // 1.4s 周期
        int seg = Math.max(12, w / 3);
        int sx = x - seg + Math.round(t * (w + seg));
        int cx0 = Math.max(x, sx);
        int cx1 = Math.min(x + w, sx + seg);
        if (cx1 > cx0) {
            g.fillRounded(cx0, y, cx1 - cx0, h, Math.max(1, h / 2), p.accentColor());
        }
    }

    /** 三点加载动画。 */
    static void loadingDots(AeroGraphics g, int cx, int y, int color) {
        long phase = (System.nanoTime() / 220_000_000L) % 4;
        for (int i = 0; i < 3; i++) {
            int a = (i == phase || (phase == 3 && i == 1)) ? 0xFF : 0x66;
            g.fillCircle(cx - 8 + i * 6, y, 4, AeroPalette.withAlpha(color, a));
        }
    }

    static String hostOf(String url) {
        if (url == null) return "";
        String s = url.strip();
        int scheme = s.indexOf("://");
        if (scheme >= 0) s = s.substring(scheme + 3);
        if (s.startsWith("www.")) s = s.substring(4);
        int slash = s.indexOf('/');
        if (slash > 0) s = s.substring(0, slash);
        return s;
    }

    static boolean isTablet(int fullW, int fullH) {
        return com.mcphone.modernui.api.widget.AeroResponsiveLayout.isTablet(fullW, fullH);
    }
}
