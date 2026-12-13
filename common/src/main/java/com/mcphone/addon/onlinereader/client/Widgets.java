package com.mcphone.addon.onlinereader.client;

import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;
import com.mcphone.modernui.api.widget.ModernWidget;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * 阅读器专用轻量控件：按真实字体宽度自适应，保证标签永不被省略号截断。
 */
final class Widgets {

    static final int BTN_H = 15;

    private Widgets() {}

    // ================================================================
    //  文字按钮
    // ================================================================

    static final class Btn extends AbstractModernWidget {

        enum Style { FILLED, TONAL, TEXT, DANGER }

        private final Supplier<String> label;
        private final Runnable onClick;
        private Style style = Style.TONAL;
        private Glyph glyph;
        private int padX = 6;
        private boolean pressed;

        Btn(String label, Runnable onClick) {
            this(() -> label, onClick);
        }

        Btn(Supplier<String> label, Runnable onClick) {
            this.label = label;
            this.onClick = onClick;
        }

        Btn style(Style style) {
            this.style = style;
            return this;
        }

        Btn glyph(Glyph glyph) {
            this.glyph = glyph;
            return this;
        }

        Btn pad(int padX) {
            this.padX = Math.max(1, padX);
            return this;
        }

        int prefW() {
            String s = label.get();
            int w = padX * 2 + Ui.tw(s);
            if (glyph != null) w += Glyph.S + (s.isEmpty() ? 0 : 3);
            return w;
        }

        @Override
        public int preferredHeight(int availableWidth) {
            return BTN_H;
        }

        @Override
        public boolean focusable() {
            return enabled;
        }

        @Override
        public void render(AeroGraphics g) {
            if (!visible || width <= 4 || height <= 4) return;
            AeroPalette p = g.palette();
            boolean hov = g.hovered(x, y, width, height);
            float hv = updateHover(hov, g.deltaSeconds());

            int fg;
            int bg;
            switch (style) {
                case FILLED -> {
                    bg = p.accentColor();
                    fg = Ui.onAccent(p);
                    int tint = AeroPalette.isLightColor(bg) ? 0xFF000000 : 0xFFFFFFFF;
                    bg = AeroPalette.lerpArgb(bg, tint, pressed ? 0.16f : hv * 0.10f);
                }
                case TEXT -> {
                    fg = p.accentColor();
                    bg = pressed ? Ui.tonalStrong(p) : (hv > 0.02f ? AeroPalette.scaleAlpha(Ui.tonal(p), hv) : 0);
                }
                case DANGER -> {
                    fg = Ui.light(p) ? 0xFFC0392B : 0xFFFF8A80;
                    bg = AeroPalette.withAlpha(fg, pressed ? 0x44 : (0x24 + Math.round(hv * 0x14)));
                }
                default -> {
                    fg = p.accentColor();
                    bg = pressed ? Ui.tonalStrong(p) : AeroPalette.lerpArgb(Ui.tonal(p), Ui.tonalStrong(p), hv);
                }
            }
            if (!enabled) {
                fg = p.textDisabled();
            }
            if ((bg >>> 24) != 0) {
                g.fillRounded(x, y, width, height, height / 2, bg);
            }

            String s = label.get();
            int textW = Ui.tw(s);
            int gw = glyph != null ? Glyph.S + (s.isEmpty() ? 0 : 3) : 0;
            int total = gw + textW;
            int cx = x + (width - total) / 2;
            int ty = y + (height - Ui.LINE_H) / 2;
            if (glyph != null) {
                glyph.draw(g, cx, y + (height - Glyph.S) / 2, fg);
                cx += gw;
            }
            Ui.text(g, s, cx, ty, fg);
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (!visible || !enabled || button != ModernWidget.BUTTON_LEFT || !contains(mouseX, mouseY)) return false;
            pressed = true;
            return true;
        }

        @Override
        public boolean mouseReleased(double mouseX, double mouseY, int button) {
            if (!pressed || button != ModernWidget.BUTTON_LEFT) return false;
            pressed = false;
            if (enabled && contains(mouseX, mouseY) && onClick != null) onClick.run();
            return true;
        }

        @Override
        public void onInputCancelled() {
            pressed = false;
        }
    }

    // ================================================================
    //  按钮行（自动换行，绝不截断）
    // ================================================================

    static final class BtnRow extends AbstractModernWidget {

        private final List<Btn> items = new ArrayList<>();
        private int gap = 3;
        private boolean stretch = true;
        private boolean alignEnd;

        BtnRow add(Btn b) {
            items.add(b);
            return this;
        }

        BtnRow gap(int gap) {
            this.gap = gap;
            return this;
        }

        BtnRow stretch(boolean stretch) {
            this.stretch = stretch;
            return this;
        }

        BtnRow alignEnd(boolean alignEnd) {
            this.alignEnd = alignEnd;
            return this;
        }

        private record Plan(int pad, List<int[]> lines) {}

        private Plan plan(int availW) {
            int[] tiers = {6, 4, 3};
            for (int pad : tiers) {
                int total = 0;
                int n = 0;
                for (Btn b : items) {
                    if (!b.visible()) continue;
                    b.pad(pad);
                    total += b.prefW();
                    n++;
                }
                total += Math.max(0, n - 1) * gap;
                if (total <= availW) {
                    List<int[]> one = new ArrayList<>();
                    one.add(new int[]{0, items.size()});
                    return new Plan(pad, one);
                }
            }
            // 单行放不下：以 pad=3 流式换行
            int pad = 3;
            for (Btn b : items) b.pad(pad);
            List<int[]> lines = new ArrayList<>();
            int start = 0;
            int cur = 0;
            for (int i = 0; i < items.size(); i++) {
                Btn b = items.get(i);
                if (!b.visible()) continue;
                int bw = Math.min(availW, b.prefW());
                int need = (cur == 0 ? 0 : gap) + bw;
                if (cur > 0 && cur + need > availW) {
                    lines.add(new int[]{start, i});
                    start = i;
                    cur = bw;
                } else {
                    cur += need;
                }
            }
            lines.add(new int[]{start, items.size()});
            return new Plan(pad, lines);
        }

        @Override
        public int preferredHeight(int availableWidth) {
            Plan pl = plan(Math.max(20, availableWidth));
            int lines = pl.lines().size();
            return lines * BTN_H + Math.max(0, lines - 1) * gap;
        }

        @Override
        public void layout(int x, int y, int width, int height) {
            super.layout(x, y, width, height);
            Plan pl = plan(Math.max(20, width));
            int ly = y;
            for (int[] line : pl.lines()) {
                List<Btn> row = new ArrayList<>();
                for (int i = line[0]; i < line[1]; i++) {
                    if (items.get(i).visible()) row.add(items.get(i));
                }
                if (row.isEmpty()) continue;
                int total = 0;
                for (Btn b : row) total += Math.min(width, b.prefW());
                total += (row.size() - 1) * gap;
                int extra = Math.max(0, width - total);
                int cx = x + (!stretch ? (alignEnd ? extra : extra / 2) : 0);
                for (int i = 0; i < row.size(); i++) {
                    Btn b = row.get(i);
                    int bw = Math.min(width, b.prefW());
                    if (stretch) {
                        int add = extra / row.size();
                        if (i == row.size() - 1) add = extra - (extra / row.size()) * (row.size() - 1);
                        bw += add;
                    }
                    b.layout(cx, ly, Math.min(x + width - cx, bw), BTN_H);
                    cx += bw + gap;
                }
                ly += BTN_H + gap;
            }
        }

        @Override
        public void render(AeroGraphics g) {
            if (!visible) return;
            for (Btn b : items) if (b.visible()) b.render(g);
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (!visible) return false;
            for (Btn b : items) {
                if (b.visible() && b.contains(mouseX, mouseY) && b.mouseClicked(mouseX, mouseY, button)) return true;
            }
            return false;
        }

        @Override
        public boolean mouseReleased(double mouseX, double mouseY, int button) {
            boolean any = false;
            for (Btn b : items) any |= b.mouseReleased(mouseX, mouseY, button);
            return any;
        }

        @Override
        public void onInputCancelled() {
            for (Btn b : items) b.onInputCancelled();
        }
    }

    // ================================================================
    //  图标按钮
    // ================================================================

    static final class IconBtn extends AbstractModernWidget {

        static final int SIZE = 15;

        private final Supplier<Glyph> glyph;
        private final Runnable onClick;
        private boolean active;
        private boolean filled;
        private boolean pressed;

        IconBtn(Glyph glyph, Runnable onClick) {
            this(() -> glyph, onClick);
        }

        IconBtn(Supplier<Glyph> glyph, Runnable onClick) {
            this.glyph = glyph;
            this.onClick = onClick;
        }

        IconBtn active(boolean active) {
            this.active = active;
            return this;
        }

        IconBtn filled(boolean filled) {
            this.filled = filled;
            return this;
        }

        @Override
        public int preferredHeight(int availableWidth) {
            return SIZE;
        }

        @Override
        public boolean focusable() {
            return enabled;
        }

        @Override
        public void render(AeroGraphics g) {
            if (!visible || width <= 4 || height <= 4) return;
            AeroPalette p = g.palette();
            boolean hov = g.hovered(x, y, width, height);
            float hv = updateHover(hov, g.deltaSeconds());
            int d = Math.min(width, height);
            int bx = x + (width - d) / 2;
            int by = y + (height - d) / 2;
            int fg;
            if (filled) {
                int bg = AeroPalette.lerpArgb(p.accentColor(), Ui.light(p) ? 0xFF000000 : 0xFFFFFFFF, pressed ? 0.16f : hv * 0.10f);
                g.fillRounded(bx, by, d, d, d / 2, bg);
                fg = Ui.onAccent(p);
            } else if (active) {
                g.fillRounded(bx, by, d, d, d / 2, pressed ? Ui.tonalStrong(p) : Ui.tonal(p));
                fg = p.accentColor();
            } else {
                if (pressed) {
                    g.fillRounded(bx, by, d, d, d / 2, Ui.tonalStrong(p));
                } else if (hv > 0.02f) {
                    g.fillRounded(bx, by, d, d, d / 2, AeroPalette.scaleAlpha(Ui.hover(p), Math.min(1f, hv * 1.4f)));
                }
                fg = hov ? p.textPrimary() : p.textSecondary();
            }
            Glyph gl = glyph.get();
            if (gl != null) {
                gl.draw(g, x + (width - Glyph.S) / 2, y + (height - Glyph.S) / 2, fg);
            }
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (!visible || !enabled || button != ModernWidget.BUTTON_LEFT || !contains(mouseX, mouseY)) return false;
            pressed = true;
            return true;
        }

        @Override
        public boolean mouseReleased(double mouseX, double mouseY, int button) {
            if (!pressed || button != ModernWidget.BUTTON_LEFT) return false;
            pressed = false;
            if (enabled && contains(mouseX, mouseY) && onClick != null) onClick.run();
            return true;
        }

        @Override
        public void onInputCancelled() {
            pressed = false;
        }
    }

    // ================================================================
    //  下划线文字标签（筛选）
    // ================================================================

    static final class TextTabs extends AbstractModernWidget {

        static final int H = 14;

        private final List<Supplier<String>> labels = new ArrayList<>();
        private final IntSupplier selected;
        private final IntConsumer onSelect;
        private int maxGap = 10;
        private int[] px = new int[0];
        private int[] pw = new int[0];

        TextTabs(IntSupplier selected, IntConsumer onSelect) {
            this.selected = selected;
            this.onSelect = onSelect;
        }

        TextTabs add(Supplier<String> label) {
            labels.add(label);
            return this;
        }

        TextTabs maxGap(int maxGap) {
            this.maxGap = maxGap;
            return this;
        }

        /** 以最小间距 2px 排布所需的最小宽度。 */
        int minWidth() {
            int sum = 0;
            for (Supplier<String> l : labels) sum += Ui.tw(l.get());
            return sum + Math.max(0, labels.size() - 1) * 2;
        }

        int naturalWidth(int gap) {
            int sum = 0;
            for (Supplier<String> l : labels) sum += Ui.tw(l.get());
            return sum + Math.max(0, labels.size() - 1) * gap;
        }

        @Override
        public int preferredHeight(int availableWidth) {
            return H;
        }

        @Override
        public void layout(int x, int y, int width, int height) {
            super.layout(x, y, width, height);
            int n = labels.size();
            px = new int[n];
            pw = new int[n];
            int total = 0;
            for (int i = 0; i < n; i++) {
                pw[i] = Ui.tw(labels.get(i).get());
                total += pw[i];
            }
            int gap = n > 1 ? Ui.clamp((width - total) / (n - 1), 1, maxGap) : 0;
            int cx = x;
            for (int i = 0; i < n; i++) {
                px[i] = cx;
                cx += pw[i] + gap;
            }
        }

        @Override
        public void render(AeroGraphics g) {
            if (!visible || labels.isEmpty() || px.length != labels.size()) return;
            AeroPalette p = g.palette();
            int sel = selected.getAsInt();
            for (int i = 0; i < labels.size(); i++) {
                boolean active = i == sel;
                boolean hov = g.hovered(px[i] - 2, y, pw[i] + 4, height);
                int color = active ? p.accentColor() : (hov ? p.textPrimary() : p.textSecondary());
                Ui.text(g, labels.get(i).get(), px[i], y + 1, color);
                if (active) {
                    g.fillRounded(px[i], y + height - 2, pw[i], 2, 1, p.accentColor());
                }
            }
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (!visible || !enabled || button != ModernWidget.BUTTON_LEFT || !contains(mouseX, mouseY)) return false;
            int n = labels.size();
            for (int i = 0; i < n && i < px.length; i++) {
                int left = i == 0 ? x : (px[i - 1] + pw[i - 1] + px[i]) / 2;
                int right = i == n - 1 ? x + width : (px[i] + pw[i] + px[i + 1]) / 2;
                if (mouseX >= left && mouseX < right) {
                    if (onSelect != null) onSelect.accept(i);
                    return true;
                }
            }
            return true;
        }
    }

    // ================================================================
    //  分段选择器
    // ================================================================

    static final class SegPicker extends AbstractModernWidget {

        static final int H = 14;

        private final List<Supplier<String>> labels = new ArrayList<>();
        private final IntSupplier selected;
        private final IntConsumer onSelect;

        SegPicker(IntSupplier selected, IntConsumer onSelect) {
            this.selected = selected;
            this.onSelect = onSelect;
        }

        SegPicker add(Supplier<String> label) {
            labels.add(label);
            return this;
        }

        @Override
        public int preferredHeight(int availableWidth) {
            return H;
        }

        @Override
        public void render(AeroGraphics g) {
            if (!visible || labels.isEmpty() || width <= 8) return;
            AeroPalette p = g.palette();
            g.fillRounded(x, y, width, height, height / 2, Ui.track(p));
            int n = labels.size();
            int inner = width - 4;
            int sel = selected.getAsInt();
            for (int i = 0; i < n; i++) {
                int sx = x + 2 + inner * i / n;
                int ex = x + 2 + inner * (i + 1) / n;
                int sw = ex - sx;
                boolean active = i == sel;
                if (active) {
                    g.fillRounded(sx, y + 2, sw, height - 4, (height - 4) / 2, p.accentColor());
                }
                String s = labels.get(i).get();
                int color = active ? Ui.onAccent(p)
                        : (g.hovered(sx, y, sw, height) ? p.textPrimary() : p.textSecondary());
                Ui.text(g, s, sx + (sw - Ui.tw(s)) / 2, y + (height - Ui.LINE_H) / 2, color);
            }
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (!visible || !enabled || button != ModernWidget.BUTTON_LEFT || !contains(mouseX, mouseY)) return false;
            int n = labels.size();
            int inner = width - 4;
            int idx = Ui.clamp((int) ((mouseX - x - 2) * n / Math.max(1, inner)), 0, n - 1);
            if (onSelect != null) onSelect.accept(idx);
            return true;
        }
    }
}
