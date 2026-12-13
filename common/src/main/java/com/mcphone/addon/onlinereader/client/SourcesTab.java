package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.data.OnlineSourceLibrary;
import com.mcphone.addon.onlinereader.data.ReaderPrefs;
import com.mcphone.addon.onlinereader.data.SourceDiagnostics;
import com.mcphone.addon.onlinereader.data.rss.LegadoImportLink;
import com.mcphone.modernui.api.component.AeroTextField;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 书源页：O(visible) 虚拟化渲染，轻松承载 841+ 真实 Legado 书源。
 * 手机为「顶栏 + 筛选 + 过滤输入框 + 虚拟化列表 + 底部详情抽屉」；
 * 平板为「筛选 + 过滤输入框 + 操作图标 + Master 列表 + Detail 检视」。
 */
final class SourcesTab extends TabPage {

    enum Filter { ALL, ENABLED, DISABLED, FAILED }

    private Filter filter = Filter.ALL;
    private String query = "";
    private String selectedKey;
    private int totalCount;
    private int enabledCount;

    private final Widgets.TextTabs tabs;
    private final AeroTextField filterField;
    private final Widgets.IconBtn tlsBtn;
    private final Widgets.IconBtn urlImportBtn;
    private final Widgets.IconBtn importBtn;
    private final Widgets.IconBtn refreshBtn;
    private final List<Widgets.IconBtn> actions = new ArrayList<>();
    private final SourcesListWidget list;
    private final DetailPanels.SourceDetail detail;
    private final EmptyState empty;

    private int masterX, masterY, masterW, masterH;

    SourcesTab(OnlineReaderPage page) {
        super(page);
        this.tabs = new Widgets.TextTabs(() -> filter.ordinal(), i -> {
            filter = Filter.values()[i];
            rebuild();
        })
                .add(() -> tr("mcphoneonlinereader.shelf.group_all", "全部"))
                .add(() -> tr("mcphoneonlinereader.page.source_enabled", "启用"))
                .add(() -> tr("mcphoneonlinereader.page.source_disabled", "停用"))
                .add(() -> tr("mcphoneonlinereader.diag.filter_failed", "异常"));
        this.filterField = new AeroTextField(tr("mcphoneonlinereader.sources.filter_hint", "过滤书源名或网址…"))
                .maxLength(48)
                .clearable(true)
                .onChanged(q -> {
                    query = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
                    rebuild();
                });
        this.tlsBtn = new Widgets.IconBtn(Glyph.SHIELD, this::toggleLenientTls);
        this.urlImportBtn = new Widgets.IconBtn(Glyph.LINK,
                () -> page.openUrlImportSheet(LegadoImportLink.Kind.BOOK_SOURCE));
        this.importBtn = new Widgets.IconBtn(Glyph.IMPORT, page::scanAndImportSources);
        this.refreshBtn = new Widgets.IconBtn(Glyph.REFRESH, this::refreshWithToast);
        actions.add(tlsBtn);
        actions.add(urlImportBtn);
        actions.add(importBtn);
        actions.add(refreshBtn);

        this.list = new SourcesListWidget(this::onRowTap, this::toggleEntry);
        this.detail = new DetailPanels.SourceDetail(true,
                e -> toggleEntry(e, !e.enabled),
                e -> page.openSourceSite(e.source),
                page::confirmDeleteSource);
        this.empty = new EmptyState(EmptyState.Art.SOURCES,
                () -> tr("mcphoneonlinereader.sources.empty_title", "暂无可用书源"),
                () -> tr("mcphoneonlinereader.sources.empty_dir_hint", "将 Legado JSON 放入 config/mcphone-online-reader/sources/ 后导入"))
                .action(new Widgets.Btn(() -> tr("mcphoneonlinereader.import.url_short", "网络导入"),
                        () -> page.openUrlImportSheet(LegadoImportLink.Kind.BOOK_SOURCE))
                        .style(Widgets.Btn.Style.FILLED).glyph(Glyph.LINK))
                .action(new Widgets.Btn(() -> tr("mcphoneonlinereader.page.scan_sources_short", "导入"),
                        page::scanAndImportSources).style(Widgets.Btn.Style.TONAL).glyph(Glyph.IMPORT));
    }

    private static String tr(String key, String fallback, Object... args) {
        return ModernI18n.tr(key, fallback, args);
    }

    @Override
    String title() {
        return tr("mcphoneonlinereader.page.sources", "书源");
    }

    @Override
    String chip() {
        return totalCount <= 0 ? null : enabledCount + "/" + totalCount;
    }

    @Override
    void onShown() {
        rebuild();
    }

    @Override
    void refresh() {
        rebuild();
    }

    void rebuild() {
        List<OnlineSourceLibrary.Entry> all = OnlineSourceLibrary.all();
        totalCount = all.size();
        int en = 0;
        List<OnlineSourceLibrary.Entry> filtered = new ArrayList<>();
        for (OnlineSourceLibrary.Entry entry : all) {
            if (entry.enabled) en++;
            if (filter == Filter.ENABLED && !entry.enabled) continue;
            if (filter == Filter.DISABLED && entry.enabled) continue;
            SourceDiagnostics.Failure fail = SourceDiagnostics.latestOf(entry.source.sourceKey());
            if (filter == Filter.FAILED && fail == null) continue;
            if (!query.isEmpty()) {
                boolean match = entry.source.name().toLowerCase(Locale.ROOT).contains(query)
                        || entry.source.url().toLowerCase(Locale.ROOT).contains(query)
                        || (fail != null && (fail.summary().toLowerCase(Locale.ROOT).contains(query)
                                || fail.detail().toLowerCase(Locale.ROOT).contains(query)));
                if (!match) continue;
            }
            filtered.add(entry);
        }
        enabledCount = en;

        OnlineSourceLibrary.Entry active = null;
        if (selectedKey != null) {
            for (OnlineSourceLibrary.Entry e : filtered) {
                if (e.source.sourceKey().equals(selectedKey)) {
                    active = e;
                    break;
                }
            }
        }
        if (active == null && !filtered.isEmpty()) {
            active = filtered.get(0);
            selectedKey = active.source.sourceKey();
        }
        detail.setSelected(active);
        list.setEntries(filtered, tablet ? selectedKey : null);
    }

    private void toggleEntry(OnlineSourceLibrary.Entry entry, boolean nextEnabled) {
        String key = entry.source.sourceKey();
        String name = entry.source.name();
        OnlineSourceLibrary.setEnabled(key, nextEnabled);
        rebuild();
        page.showToast(nextEnabled
                ? tr("mcphoneonlinereader.page.source_toggled_on", "已启用书源：%s", name)
                : tr("mcphoneonlinereader.page.source_toggled_off", "已停用书源：%s", name));
    }

    private void toggleLenientTls() {
        boolean next = !ReaderPrefs.isLenientTls();
        ReaderPrefs.setLenientTls(next);
        page.showToast(next
                ? tr("mcphoneonlinereader.diag.lenient_tls_on", "已开启宽容证书模式（允许过期/自签名站点）")
                : tr("mcphoneonlinereader.diag.lenient_tls_off", "已关闭宽容证书模式（恢复严格校验）"), 2.4f);
    }

    private void refreshWithToast() {
        OnlineSourceLibrary.refresh();
        rebuild();
        page.showToast(tr("mcphoneonlinereader.page.sources_refreshed", "书源列表已刷新"));
    }

    private void onRowTap(OnlineSourceLibrary.Entry entry) {
        filterField.onFocusChanged(false);
        selectedKey = entry.source.sourceKey();
        if (tablet) {
            detail.setSelected(entry);
            list.setSelectedKey(selectedKey);
        } else {
            openSourceSheet(entry);
        }
    }

    private void openSourceSheet(OnlineSourceLibrary.Entry entry) {
        final Overlays.Sheet[] ref = new Overlays.Sheet[1];
        DetailPanels.SourceDetail content = new DetailPanels.SourceDetail(false,
                e -> {
                    if (ref[0] != null) ref[0].dismiss();
                    toggleEntry(e, !e.enabled);
                },
                e -> {
                    if (ref[0] != null) ref[0].dismiss();
                    page.openSourceSite(e.source);
                },
                e -> {
                    if (ref[0] != null) ref[0].dismiss();
                    page.confirmDeleteSource(e);
                });
        content.setSelected(entry);
        ref[0] = new Overlays.Sheet(content);
        page.showOverlay(ref[0]);
    }

    // ------------------------------------------------------------------
    // 布局
    // ------------------------------------------------------------------

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        if (!tablet) {
            layoutActions(actions, x + width - 4, y, PHONE_BAR_H);
            int tabGap = width < 126 ? 5 : 8;
            int tabsW = Math.min(Math.max(36, width - 12), tabs.naturalWidth(tabGap));
            tabs.layout(x + 6, y + PHONE_BAR_H, tabsW, Widgets.TextTabs.H);
            int fy = y + PHONE_BAR_H + Widgets.TextTabs.H + 2;
            filterField.layout(x + 6, fy, Math.max(24, width - 12), 16);
            int ly = fy + 18;
            list.layout(x + 5, ly, Math.max(20, width - 10), Math.max(0, y + height - ly));
            empty.layout(x, y + PHONE_BAR_H, width, Math.max(0, y + height - (y + PHONE_BAR_H)));
            return;
        }
        int ty = y + 3;
        layoutActions(actions, x + width - 5, ty, Widgets.IconBtn.SIZE);
        int actionsLeft = x + width - 5 - actions.size() * (Widgets.IconBtn.SIZE + 1);
        int tx = x + 6;
        int tabGap = width < 180 ? 4 : 7;
        int tw = Math.min(Math.max(36, actionsLeft - tx - 44), tabs.naturalWidth(tabGap));
        tabs.layout(tx, ty + 2, tw, Widgets.TextTabs.H);
        int fx = tx + tw + 6;
        filterField.layout(fx, ty, Math.max(32, actionsLeft - 4 - fx), 16);

        int py = ty + TABLET_BAR_H + 2;
        int ph = Math.max(0, y + height - 3 - py);
        int avail = width - 6 - 3;
        int mw = masterWidth(avail);
        int dw = Math.max(40, avail - mw);
        masterX = x + 3;
        masterY = py;
        masterW = mw;
        masterH = ph;
        list.layout(masterX + 3, py + 3, Math.max(20, mw - 6), Math.max(0, ph - 6));
        detail.layout(masterX + mw + 3, py, dw, ph);
        empty.layout(x + 3, py, width - 6, ph);
    }

    // ------------------------------------------------------------------
    // 绘制
    // ------------------------------------------------------------------

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 20 || height <= 20) return;
        tlsBtn.active(ReaderPrefs.isLenientTls());
        AeroPalette p = g.palette();
        boolean isEmpty = totalCount == 0;
        if (!tablet) {
            int rightLimit = actions.isEmpty() ? x + width - 4 : actions.get(0).x();
            drawPhoneBar(g, rightLimit);
            for (Widgets.IconBtn b : actions) b.render(g);
            if (isEmpty) {
                empty.render(g);
                return;
            }
            tabs.render(g);
            // 若顶栏装不下完整计数，则在筛选行右侧安静展示
            String ratio = enabledCount + "/" + totalCount;
            if (tabs.x() + tabs.width() + Ui.tw(ratio) + 6 <= x + width - 8) {
                Ui.textRight(g, ratio, x + width - 8, tabs.y() + 1, p.textSecondary());
            }
            filterField.render(g);
            list.render(g);
            return;
        }
        if (isEmpty) {
            Ui.bold(g, title(), x + 7, y + 3 + (Widgets.IconBtn.SIZE - Ui.LINE_H) / 2 + 1, p.textPrimary());
            for (Widgets.IconBtn b : actions) b.render(g);
            empty.render(g);
            return;
        }
        tabs.render(g);
        filterField.render(g);
        for (Widgets.IconBtn b : actions) b.render(g);
        g.fillRounded(masterX, masterY, masterW, masterH, 8, Ui.surface(p));
        list.render(g);
        detail.render(g);
    }

    // ------------------------------------------------------------------
    // 输入
    // ------------------------------------------------------------------

    @Override
    public void tick() {
        filterField.tick();
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (!visible || !enabled) return false;
        for (Widgets.IconBtn b : actions) if (b.contains(mx, my) && b.mouseClicked(mx, my, button)) return true;
        if (totalCount == 0) return empty.mouseClicked(mx, my, button);
        if (clickField(filterField, mx, my, button)) return true;
        if (tabs.contains(mx, my) && tabs.mouseClicked(mx, my, button)) return true;
        if (list.contains(mx, my) && list.mouseClicked(mx, my, button)) return true;
        return tablet && detail.contains(mx, my) && detail.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        return list.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        boolean r = false;
        for (Widgets.IconBtn b : actions) r |= b.mouseReleased(mx, my, button);
        r |= list.mouseReleased(mx, my, button);
        r |= detail.mouseReleased(mx, my, button);
        r |= empty.mouseReleased(mx, my, button);
        return r;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        return totalCount > 0 && list.mouseScrolled(mx, my, sx, sy);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return filterField.capturesKeyboard() && filterField.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(int codePoint, int modifiers) {
        return filterField.capturesKeyboard() && filterField.charTyped(codePoint, modifiers);
    }

    @Override
    public boolean focusable() {
        return enabled && filterField.focusable();
    }

    @Override
    public boolean capturesKeyboard() {
        return filterField.capturesKeyboard();
    }

    @Override
    public void onFocusChanged(boolean focused) {
        super.onFocusChanged(focused);
        if (!focused) filterField.onFocusChanged(false);
    }

    @Override
    public void onInputCancelled() {
        filterField.onInputCancelled();
        for (Widgets.IconBtn b : actions) b.onInputCancelled();
        list.onInputCancelled();
        detail.onInputCancelled();
        empty.onInputCancelled();
    }
}
