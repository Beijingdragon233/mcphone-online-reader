package com.mcphone.addon.onlinereader.client;

import com.mcphone.modernui.api.motion.SmoothValue;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;
import com.mcphone.modernui.api.widget.ModernWidget;

/**
 * 虚拟化定高列表基类：只绘制可见行（O(visible)），支持滚轮、拖拽滚动（点按与拖动自动区分）、
 * 可拖拽细滚动条，841+ 书源与上千章目录均保持流畅。
 */
abstract class VList extends AbstractModernWidget {

    protected static final int BAR_ZONE = 6;

    protected final SmoothValue scroll = new SmoothValue(0f, 18f);
    protected int padTop;
    protected int padBottom;

    private boolean pressing;
    private boolean moved;
    private boolean thumbDrag;
    private double pressX;
    private double pressY;
    private float barAlpha;

    protected abstract int rowCount();

    protected abstract int rowHeight();

    /** 绘制一行；(rx, ry, rw) 为该行可用矩形（已排除滚动条区），行高 = rowHeight()。 */
    protected abstract void drawRow(AeroGraphics g, int index, int rx, int ry, int rw, boolean hovered);

    /** 点击行：button 0 = 左键，1 = 右键。 */
    protected abstract void rowClicked(int index, double mx, double my, int rx, int ry, int rw, int button);

    protected void drawEmpty(AeroGraphics g) {}

    protected int contentHeight() {
        return padTop + padBottom + rowCount() * rowHeight();
    }

    protected float maxScroll() {
        return Math.max(0f, contentHeight() - height);
    }

    protected float clampScroll(float v) {
        return Math.max(0f, Math.min(maxScroll(), v));
    }

    protected int listWidth() {
        return maxScroll() > 0f ? Math.max(8, width - BAR_ZONE + 2) : width;
    }

    @Override
    public int preferredHeight(int availableWidth) {
        return Math.max(40, height);
    }

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        scroll.setTarget(clampScroll(scroll.target()));
        if (scroll.value() > maxScroll()) scroll.snap(maxScroll());
    }

    /** 重新钳制滚动位置（数据变化后调用）。 */
    protected void clampAfterDataChange() {
        scroll.setTarget(clampScroll(scroll.target()));
        if (scroll.value() > maxScroll()) scroll.snap(maxScroll());
    }

    void scrollToTop() {
        scroll.snap(0f);
    }

    /** 让第 index 行尽量显示在视口上方三分之一处。 */
    void scrollToRow(int index, boolean immediate) {
        int rh = rowHeight();
        float target = clampScroll(padTop + index * (float) rh - Math.max(0, height / 3));
        if (immediate) scroll.snap(target);
        else scroll.setTarget(target);
    }

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 4 || height <= 4) return;
        int count = rowCount();
        if (count <= 0) {
            drawEmpty(g);
            return;
        }
        float off = Math.max(0f, Math.min(maxScroll(), scroll.update(g.deltaSeconds())));
        int rh = rowHeight();
        int first = Math.max(0, (int) Math.floor((off - padTop) / rh));
        int last = Math.min(count, (int) Math.ceil((off + height - padTop) / (double) rh) + 1);
        int lw = listWidth();
        final int offPx = Math.round(off);

        g.clipped(x, y, width, height, () -> {
            for (int i = first; i < last; i++) {
                int ry = y + padTop + i * rh - offPx;
                if (ry + rh <= y || ry >= y + height) continue;
                int vy = Math.max(y, ry);
                int vh = Math.min(y + height, ry + rh) - vy;
                boolean hov = !thumbDrag && !(pressing && moved) && g.hovered(x, vy, lw, vh);
                drawRow(g, i, x, ry, lw, hov);
            }
        });

        float max = maxScroll();
        boolean wantBar = max > 0f && height > 16;
        barAlpha += ((wantBar && (g.hovered(x, y, width, height) || thumbDrag || pressing) ? 1f : (wantBar ? 0.55f : 0f)) - barAlpha)
                * Math.min(1f, g.deltaSeconds() * 10f);
        if (wantBar) {
            AeroPalette p = g.palette();
            int trackX = x + width - 3;
            int trackY = y + 2;
            int trackH = height - 4;
            float total = Math.max(1f, contentHeight());
            int thumbH = Math.max(12, Math.round(trackH * (height / total)));
            int travel = Math.max(1, trackH - thumbH);
            int thumbY = trackY + Math.round((off / max) * travel);
            int a = Math.round(0xB0 * barAlpha);
            g.fillRounded(trackX, thumbY, 2, thumbH, 1, AeroPalette.withAlpha(thumbDrag ? p.accentColor() : p.textSecondary(), a));
        }
    }

    protected final int rowAt(double my) {
        int rh = rowHeight();
        int idx = (int) Math.floor((my - y - padTop + scroll.value()) / rh);
        return idx;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!visible || !enabled || !contains(mouseX, mouseY)) return false;
        if (rowCount() <= 0) return false;
        if (button == 1) {
            int idx = rowAt(mouseY);
            if (idx >= 0 && idx < rowCount()) {
                int ry = y + padTop + idx * rowHeight() - Math.round(scroll.value());
                rowClicked(idx, mouseX, mouseY, x, ry, listWidth(), 1);
            }
            return true;
        }
        if (button != ModernWidget.BUTTON_LEFT) return false;
        if (maxScroll() > 0f && mouseX >= x + width - BAR_ZONE) {
            thumbDrag = true;
            dragThumbTo(mouseY);
            return true;
        }
        pressing = true;
        moved = false;
        pressX = mouseX;
        pressY = mouseY;
        return true;
    }

    private void dragThumbTo(double mouseY) {
        float max = maxScroll();
        if (max <= 0f) return;
        int trackH = height - 4;
        float total = Math.max(1f, contentHeight());
        int thumbH = Math.max(12, Math.round(trackH * (height / total)));
        float travel = Math.max(1, trackH - thumbH);
        float frac = (float) ((mouseY - (y + 2) - thumbH / 2.0) / travel);
        scroll.snap(clampScroll(Ui.clamp01(frac) * max));
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dx, double dy) {
        if (thumbDrag) {
            dragThumbTo(mouseY);
            return true;
        }
        if (!pressing) return false;
        if (!moved && Math.abs(mouseY - pressY) > 3) moved = true;
        if (moved && maxScroll() > 0f) {
            scroll.snap(clampScroll(scroll.value() - (float) dy));
        }
        return true;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (thumbDrag) {
            thumbDrag = false;
            return true;
        }
        if (!pressing) return false;
        pressing = false;
        if (!moved && contains(mouseX, mouseY)) {
            int idx = rowAt(mouseY);
            if (idx >= 0 && idx < rowCount()) {
                int ry = y + padTop + idx * rowHeight() - Math.round(scroll.value());
                rowClicked(idx, mouseX, mouseY, x, ry, listWidth(), 0);
            }
        }
        moved = false;
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (!visible || !enabled || !contains(mouseX, mouseY)) return false;
        if (maxScroll() <= 0f) return false;
        scroll.setTarget(clampScroll(scroll.target() - (float) (scrollY * rowHeight() * 2.2f)));
        return true;
    }

    @Override
    public void onInputCancelled() {
        pressing = false;
        thumbDrag = false;
        moved = false;
    }
}
