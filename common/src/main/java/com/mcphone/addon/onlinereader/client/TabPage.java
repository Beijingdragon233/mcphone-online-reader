package com.mcphone.addon.onlinereader.client;

import com.mcphone.modernui.api.component.AeroTextField;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;

import java.util.List;

/**
 * 根导航下的单个标签页基类。同一个页面实例同时服务手机竖屏与平板横屏两种形态，
 * 由 {@link RootShell} 在布局前通过 {@link #setTablet(boolean)} 告知当前形态。
 */
abstract class TabPage extends AbstractModernWidget {

    static final int PHONE_BAR_H = 20;
    static final int TABLET_BAR_H = 17;

    protected final OnlineReaderPage page;
    protected boolean tablet;

    TabPage(OnlineReaderPage page) {
        this.page = page;
    }

    abstract String title();

    /** 标题旁的小胶囊（如数量），无则返回 null。 */
    String chip() {
        return null;
    }

    void setTablet(boolean tablet) {
        this.tablet = tablet;
    }

    /** 切换到本页时调用。 */
    void onShown() {}

    /** 离开本页或宿主关闭时调用（用于释放嵌入式 WebView 等重量级资源）。 */
    void onHidden() {}

    /** 数据刷新（书架 / 书源变化）。 */
    void refresh() {}

    /** 返回键拦截，true 表示已消费。 */
    boolean handleBack() {
        return false;
    }

    @Override
    public int preferredHeight(int availableWidth) {
        return Math.max(60, height);
    }

    // ------------------------------------------------------------------
    // 公共绘制 / 布局
    // ------------------------------------------------------------------

    /** 手机顶栏：粗体标题 + 数量胶囊（仅在右侧有余量时绘制，绝不与图标按钮重叠）。 */
    protected void drawPhoneBar(AeroGraphics g, int rightLimitX) {
        AeroPalette p = g.palette();
        String t = title();
        int tx = x + 8;
        int ty = y + (PHONE_BAR_H - Ui.LINE_H) / 2;
        Ui.bold(g, t, tx, ty, p.textPrimary());
        String chip = chip();
        if (chip != null && !chip.isEmpty()) {
            int cx = tx + Ui.boldWidth(t) + 5;
            int cw = Ui.tw(chip) + 8;
            if (cx + cw <= rightLimitX - 3) {
                g.fillRounded(cx, y + (PHONE_BAR_H - 11) / 2, cw, 11, 5, Ui.tonal(p));
                Ui.text(g, chip, cx + 4, ty, p.accentColor());
            }
        }
    }

    /** 手机顶栏（无右侧限制的便捷重载）。 */
    protected void drawPhoneBar(AeroGraphics g) {
        drawPhoneBar(g, x + width - 4);
    }

    /** 将图标按钮自右向左排布。 */
    protected static void layoutActions(List<Widgets.IconBtn> actions, int rightX, int y, int h) {
        int cx = rightX;
        for (int i = actions.size() - 1; i >= 0; i--) {
            Widgets.IconBtn b = actions.get(i);
            cx -= Widgets.IconBtn.SIZE;
            b.layout(cx, y + (h - Widgets.IconBtn.SIZE) / 2, Widgets.IconBtn.SIZE, Widgets.IconBtn.SIZE);
            cx -= 1;
        }
    }

    protected static boolean clickField(AeroTextField f, double mx, double my, int button) {
        if (f.contains(mx, my) && f.mouseClicked(mx, my, button)) return true;
        f.onFocusChanged(false);
        return false;
    }

    /** 平板：Master 面板宽度（约 50%，夹在 74~120 之间，给 Detail 留足呼吸空间）。 */
    protected static int masterWidth(int avail) {
        return Ui.clamp(Math.round(avail * 0.50f), 74, 120);
    }
}
