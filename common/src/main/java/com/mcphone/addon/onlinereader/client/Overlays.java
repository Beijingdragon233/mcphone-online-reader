package com.mcphone.addon.onlinereader.client;

import com.mcphone.modernui.api.input.ModernKeyCodes;
import com.mcphone.modernui.api.motion.SmoothValue;
import com.mcphone.modernui.api.overlay.ModernOverlay;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.ModernWidget;

import java.util.ArrayList;
import java.util.List;

/**
 * 自绘模态覆层：底部抽屉、锚点菜单、确认对话框。统一使用色调表面，无描边盒套盒。
 */
final class Overlays {

    private Overlays() {}

    // ================================================================
    //  底部抽屉
    // ================================================================

    static final class Sheet implements ModernOverlay {

        private static final int HANDLE_H = 11;

        private final ModernWidget content;
        private boolean fill;
        private boolean pinHeight;
        private final SmoothValue open = new SmoothValue(0f, 15f);
        private final SmoothValue contentScroll = new SmoothValue(0f, 16f);
        private boolean dismissing;
        private boolean finished;
        private boolean draggingHandle;
        private float dragOffset;

        private int sx, sy, sw, sh;
        private int sheetX, sheetY, sheetW, sheetH;
        private int contentPref;

        Sheet(ModernWidget content) {
            this.content = content;
            this.open.setTarget(1f);
        }

        /** 内容为铺满型列表（目录）时占满最大高度。 */
        Sheet fill(boolean fill) {
            this.fill = fill;
            return this;
        }

        /** 抽屉按内容自适应高度，但超出上限时把可视高度交给内容自身滚动（便于固定底部按钮）。 */
        Sheet pinHeight(boolean pinHeight) {
            this.pinHeight = pinHeight;
            return this;
        }

        @Override
        public void layout(int screenX, int screenY, int screenWidth, int screenHeight) {
            this.sx = screenX;
            this.sy = screenY;
            this.sw = screenWidth;
            this.sh = screenHeight;
            boolean tablet = Ui.isTablet(screenWidth, screenHeight);
            this.sheetW = tablet ? Math.min(screenWidth - 12, 164) : Math.max(60, screenWidth - 6);
            this.sheetX = screenX + (screenWidth - sheetW) / 2;
            int innerW = sheetW - 12;
            int maxH = Math.max(60, Math.round(screenHeight * (tablet ? 0.92f : 0.86f)));
            this.contentPref = content.preferredHeight(innerW);
            this.sheetH = fill ? maxH : Math.min(maxH, HANDLE_H + contentPref + 8);
            this.sheetY = screenY + screenHeight - sheetH;
        }

        private int topY() {
            float p = Ui.clamp01(open.value());
            return sheetY + Math.round((1f - p) * (sheetH + 8)) + Math.round(Math.max(0f, dragOffset));
        }

        private int availContentH() {
            return sheetH - HANDLE_H - 6;
        }

        private float maxContentScroll() {
            return (fill || pinHeight) ? 0f : Math.max(0f, contentPref - availContentH());
        }

        private void layoutContent(int top) {
            int innerW = sheetW - 12;
            if (!fill) {
                boolean tablet = Ui.isTablet(sw, sh);
                int maxH = Math.max(60, Math.round(sh * (tablet ? 0.92f : 0.86f)));
                int latestPref = content.preferredHeight(innerW);
                if (latestPref != contentPref) {
                    contentPref = latestPref;
                    sheetH = Math.min(maxH, HANDLE_H + contentPref + 8);
                    sheetY = sy + sh - sheetH;
                }
            }
            int avail = availContentH();
            int ch = fill ? avail : (pinHeight ? Math.min(contentPref, avail) : contentPref);
            int cy = top + HANDLE_H - Math.round(contentScroll.value());
            content.layout(sheetX + 6, cy, innerW, ch);
        }

        @Override
        public void render(AeroGraphics g) {
            float p = open.update(g.deltaSeconds());
            if (!draggingHandle && dragOffset > 0.1f) {
                dragOffset *= Math.max(0f, 1f - g.deltaSeconds() * 14f);
                if (dragOffset < 0.5f) dragOffset = 0f;
            }
            contentScroll.update(g.deltaSeconds());
            if (dismissing && p <= 0.02f) {
                finished = true;
                return;
            }
            AeroPalette pal = g.palette();
            int scrim = Math.round(Ui.clamp01(p) * 0x70);
            g.raw().fill(sx, sy, sx + sw, sy + sh, scrim << 24);

            int top = topY();
            g.clipped(sx, sy, sw, sh, () -> {
                g.fillRounded(sheetX, top, sheetW, sheetH + 12, 10, Ui.sheetBg(pal));
                Ui.rect(g, sheetX + 10, top + 1, sheetW - 20, 1, AeroPalette.withAlpha(0xFFFFFF, Ui.light(pal) ? 0x70 : 0x10));
                int pw = 16;
                g.fillRounded(sheetX + (sheetW - pw) / 2, top + 4, pw, 2, 1,
                        AeroPalette.withAlpha(pal.textSecondary(), draggingHandle ? 0xE0 : 0x80));
                layoutContent(top);
                g.clipped(sheetX, top + HANDLE_H, sheetW, availContentH() + 2, () -> content.render(g));
            });
        }

        @Override
        public void dismiss() {
            if (dismissing) return;
            dismissing = true;
            draggingHandle = false;
            open.setTarget(0f);
            content.onInputCancelled();
        }

        @Override public boolean isFinished() { return finished; }
        @Override public boolean isDismissing() { return dismissing; }

        @Override
        public void tick() {
            content.tick();
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (dismissing) return true;
            int top = topY();
            boolean inside = mx >= sheetX && mx < sheetX + sheetW && my >= top && my < sy + sh;
            if (!inside) {
                if (button == ModernWidget.BUTTON_LEFT) dismiss();
                return true;
            }
            if (button == ModernWidget.BUTTON_LEFT && my < top + HANDLE_H + 2) {
                draggingHandle = true;
                return true;
            }
            content.mouseClicked(mx, my, button);
            return true;
        }

        @Override
        public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
            if (draggingHandle) {
                dragOffset = Math.max(0f, dragOffset + (float) dy);
                return true;
            }
            if (!content.mouseDragged(mx, my, button, dx, dy) && maxContentScroll() > 0f) {
                float next = Math.max(0f, Math.min(maxContentScroll(), contentScroll.value() - (float) dy));
                contentScroll.snap(next);
            }
            return true;
        }

        @Override
        public boolean mouseReleased(double mx, double my, int button) {
            if (draggingHandle) {
                draggingHandle = false;
                if (dragOffset > Math.max(20f, sheetH * 0.25f)) dismiss();
                return true;
            }
            content.mouseReleased(mx, my, button);
            return true;
        }

        @Override
        public boolean mouseScrolled(double mx, double my, double scrollX, double scrollY) {
            if (!content.mouseScrolled(mx, my, scrollX, scrollY) && maxContentScroll() > 0f) {
                float next = Math.max(0f, Math.min(maxContentScroll(), contentScroll.target() - (float) (scrollY * 14)));
                contentScroll.setTarget(next);
            }
            return true;
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            if (ModernKeyCodes.isEscape(keyCode, scanCode) && !content.capturesKeyboard()) {
                dismiss();
                return true;
            }
            if (ModernKeyCodes.isEscape(keyCode, scanCode)) {
                content.onFocusChanged(false);
                return true;
            }
            return content.keyPressed(keyCode, scanCode, modifiers);
        }

        @Override
        public boolean charTyped(int codePoint, int modifiers) {
            return content.charTyped(codePoint, modifiers);
        }

        @Override
        public boolean capturesKeyboard() {
            return content.capturesKeyboard();
        }

        @Override
        public boolean onBack() {
            dismiss();
            return true;
        }

        @Override
        public void onInputCancelled() {
            draggingHandle = false;
            content.onInputCancelled();
        }
    }

    // ================================================================
    //  锚点菜单（⋮）
    // ================================================================

    static final class Menu implements ModernOverlay {

        private static final int ITEM_H = 16;

        private record Item(Glyph glyph, String label, Runnable action) {}

        private final List<Item> items = new ArrayList<>();
        private final int anchorRight;
        private final int anchorTop;
        private final SmoothValue open = new SmoothValue(0f, 18f);
        private boolean dismissing;
        private boolean finished;
        private int sx, sy, sw, sh;
        private int mx, my, mw, mh;

        Menu(int anchorRight, int anchorTop) {
            this.anchorRight = anchorRight;
            this.anchorTop = anchorTop;
            this.open.setTarget(1f);
        }

        Menu add(Glyph glyph, String label, Runnable action) {
            items.add(new Item(glyph, label, action));
            return this;
        }

        @Override
        public void layout(int screenX, int screenY, int screenWidth, int screenHeight) {
            sx = screenX;
            sy = screenY;
            sw = screenWidth;
            sh = screenHeight;
            int w = 0;
            for (Item it : items) w = Math.max(w, Ui.tw(it.label()));
            mw = Math.min(screenWidth - 8, w + Glyph.S + 3 + 20);
            mh = items.size() * ITEM_H + 6;
            mx = Ui.clamp(anchorRight - mw, screenX + 4, screenX + screenWidth - mw - 4);
            my = Ui.clamp(anchorTop, screenY + 2, screenY + screenHeight - mh - 2);
        }

        @Override
        public void render(AeroGraphics g) {
            float p = open.update(g.deltaSeconds());
            if (dismissing && p <= 0.04f) {
                finished = true;
                return;
            }
            float a = Ui.clamp01(p);
            AeroPalette pal = g.palette();
            int slide = Math.round((1f - a) * -4);
            int y0 = my + slide;
            g.raw().fill(sx, sy, sx + sw, sy + sh, Math.round(a * 0x26) << 24);
            g.fillRounded(mx, y0 + 2, mw, mh, 7, AeroPalette.scaleAlpha(0x66000000, a));
            g.fillRounded(mx, y0, mw, mh, 7, AeroPalette.scaleAlpha(Ui.sheetBg(pal), a));
            for (int i = 0; i < items.size(); i++) {
                Item it = items.get(i);
                int iy = y0 + 3 + i * ITEM_H;
                boolean hov = g.hovered(mx + 2, iy, mw - 4, ITEM_H);
                if (hov) g.fillRounded(mx + 2, iy, mw - 4, ITEM_H, 6, AeroPalette.scaleAlpha(Ui.tonal(pal), a));
                int fg = AeroPalette.scaleAlpha(hov ? pal.accentColor() : pal.textPrimary(), a);
                it.glyph().draw(g, mx + 8, iy + (ITEM_H - Glyph.S) / 2, fg);
                Ui.text(g, it.label(), mx + 8 + Glyph.S + 4, iy + (ITEM_H - Ui.LINE_H) / 2, fg);
            }
        }

        @Override
        public void dismiss() {
            if (dismissing) return;
            dismissing = true;
            open.setTarget(0f);
        }

        @Override public boolean isFinished() { return finished; }
        @Override public boolean isDismissing() { return dismissing; }

        @Override
        public boolean mouseClicked(double x, double y, int button) {
            if (dismissing) return true;
            if (button == ModernWidget.BUTTON_LEFT && x >= mx && x < mx + mw && y >= my && y < my + mh) {
                int idx = (int) ((y - my - 3) / ITEM_H);
                if (idx >= 0 && idx < items.size()) {
                    Runnable action = items.get(idx).action();
                    dismiss();
                    if (action != null) action.run();
                }
                return true;
            }
            dismiss();
            return true;
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            if (ModernKeyCodes.isEscape(keyCode, scanCode)) {
                dismiss();
                return true;
            }
            return false;
        }
    }

    // ================================================================
    //  确认对话框
    // ================================================================

    static final class Confirm implements ModernOverlay {

        private final String title;
        private final String message;
        private final Widgets.BtnRow buttons = new Widgets.BtnRow().gap(4);
        private final SmoothValue open = new SmoothValue(0f, 16f);
        private boolean dismissing;
        private boolean finished;
        private int sx, sy, sw, sh;
        private int bx, by, bw, bh;

        Confirm(String title, String message, String negative, String positive, Runnable onPositive) {
            this.title = title;
            this.message = message == null ? "" : message;
            this.open.setTarget(1f);
            buttons.add(new Widgets.Btn(negative, this::dismiss).style(Widgets.Btn.Style.TONAL));
            buttons.add(new Widgets.Btn(positive, () -> {
                if (onPositive != null) onPositive.run();
                dismiss();
            }).style(Widgets.Btn.Style.DANGER));
        }

        @Override
        public void layout(int screenX, int screenY, int screenWidth, int screenHeight) {
            sx = screenX;
            sy = screenY;
            sw = screenWidth;
            sh = screenHeight;
            bw = Ui.clamp(screenWidth - 18, 80, 150);
            int innerW = bw - 20;
            int lines = Ui.wrap(message, innerW, 5).size();
            int titleLines = Ui.wrap(title, innerW, 2).size();
            int btnH = buttons.preferredHeight(innerW);
            bh = 10 + titleLines * 11 + 4 + lines * 11 + 8 + btnH + 10;
            bx = screenX + (screenWidth - bw) / 2;
            by = screenY + (screenHeight - bh) / 2;
        }

        @Override
        public void render(AeroGraphics g) {
            float p = open.update(g.deltaSeconds());
            if (dismissing && p <= 0.04f) {
                finished = true;
                return;
            }
            float a = Ui.clamp01(p);
            AeroPalette pal = g.palette();
            g.raw().fill(sx, sy, sx + sw, sy + sh, Math.round(a * 0x78) << 24);
            int y0 = by + Math.round((1f - a) * 6);
            g.fillRounded(bx, y0 + 2, bw, bh, 10, AeroPalette.scaleAlpha(0x55000000, a));
            g.fillRounded(bx, y0, bw, bh, 10, AeroPalette.scaleAlpha(Ui.sheetBg(pal), a));

            int innerW = bw - 20;
            int cy = y0 + 10;
            for (String line : Ui.wrap(title, innerW, 2)) {
                Ui.bold(g, line, bx + 10, cy, AeroPalette.scaleAlpha(pal.textPrimary(), a));
                cy += 11;
            }
            cy += 4;
            for (String line : Ui.wrap(message, innerW, 5)) {
                Ui.text(g, line, bx + 10, cy, AeroPalette.scaleAlpha(pal.textSecondary(), a));
                cy += 11;
            }
            cy += 8;
            buttons.layout(bx + 10, cy, innerW, buttons.preferredHeight(innerW));
            buttons.render(g);
        }

        @Override
        public void dismiss() {
            if (dismissing) return;
            dismissing = true;
            open.setTarget(0f);
            buttons.onInputCancelled();
        }

        @Override public boolean isFinished() { return finished; }
        @Override public boolean isDismissing() { return dismissing; }

        @Override
        public boolean mouseClicked(double x, double y, int button) {
            if (dismissing) return true;
            if (!(x >= bx && x < bx + bw && y >= by && y < by + bh)) {
                dismiss();
                return true;
            }
            buttons.mouseClicked(x, y, button);
            return true;
        }

        @Override
        public boolean mouseReleased(double x, double y, int button) {
            buttons.mouseReleased(x, y, button);
            return true;
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            if (ModernKeyCodes.isEscape(keyCode, scanCode)) {
                dismiss();
                return true;
            }
            return false;
        }

        @Override
        public void onInputCancelled() {
            buttons.onInputCancelled();
        }
    }
}
