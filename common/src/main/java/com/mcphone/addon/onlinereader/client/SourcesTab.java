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
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 书源页：O(visible) 虚拟化渲染，轻松承载 841+ 真实 Legado 书源。
 * 支持常规单条管理与批量多选（全选 / 反选 / 批量启用 / 批量停用 / 批量删除），
 * 手机与平板双端自适应布局。
 */
final class SourcesTab extends TabPage {

    enum Filter { ALL, ENABLED, DISABLED, FAILED }

    private static final int BATCH_BAR_H = 34;

    private Filter filter = Filter.ALL;
    private String query = "";
    private String selectedKey;
    private int totalCount;
    private int enabledCount;
    private List<OnlineSourceLibrary.Entry> visibleEntries = List.of();

    // 批量选择状态
    private boolean batchMode;
    private final Set<String> checkedKeys = new LinkedHashSet<>();

    private final Widgets.TextTabs tabs;
    private final AeroTextField filterField;
    private final Widgets.IconBtn batchBtn;
    private final Widgets.IconBtn tlsBtn;
    private final Widgets.IconBtn urlImportBtn;
    private final Widgets.IconBtn importBtn;
    private final Widgets.IconBtn refreshBtn;
    private final List<Widgets.IconBtn> actions = new ArrayList<>();
    private final SourcesListWidget list;
    private final DetailPanels.SourceDetail detail;
    private final EmptyState empty;

    // 批量底部操作栏几何与按钮命中区
    private int batchX, batchY, batchW, batchH;
    private int selAllX, selAllY, selAllW, selAllH;
    private int invertX, invertY, invertW, invertH;
    private final Widgets.Btn batchEnableBtn;
    private final Widgets.Btn batchDisableBtn;
    private final Widgets.Btn batchDeleteBtn;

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
        this.batchBtn = new Widgets.IconBtn(
                () -> batchMode ? Glyph.CLOSE : Glyph.CHECK,
                this::toggleBatchMode);
        this.tlsBtn = new Widgets.IconBtn(Glyph.SHIELD, this::toggleLenientTls);
        this.urlImportBtn = new Widgets.IconBtn(Glyph.LINK,
                () -> page.openUrlImportSheet(LegadoImportLink.Kind.BOOK_SOURCE));
        this.importBtn = new Widgets.IconBtn(Glyph.IMPORT, page::scanAndImportSources);
        this.refreshBtn = new Widgets.IconBtn(Glyph.REFRESH, this::refreshWithToast);
        actions.add(batchBtn);
        actions.add(tlsBtn);
        actions.add(urlImportBtn);
        actions.add(importBtn);
        actions.add(refreshBtn);

        this.batchEnableBtn = new Widgets.Btn(
                () -> tr("mcphoneonlinereader.page.source_enabled", "启用"),
                () -> applyBatchEnabled(true))
                .style(Widgets.Btn.Style.TONAL).pad(2);
        this.batchDisableBtn = new Widgets.Btn(
                () -> tr("mcphoneonlinereader.page.source_disabled", "停用"),
                () -> applyBatchEnabled(false))
                .style(Widgets.Btn.Style.TONAL).pad(2);
        this.batchDeleteBtn = new Widgets.Btn(
                () -> tr("mcphoneonlinereader.page.delete", "删除"),
                this::confirmBatchDelete)
                .style(Widgets.Btn.Style.DANGER).pad(2);

        this.list = new SourcesListWidget(this::onRowTap, this::toggleEntry);
        this.list.setBatchCallbacks(this::toggleCheck, this::enterBatchWithEntry);
        this.detail = new DetailPanels.SourceDetail(true,
                e -> toggleEntry(e, !e.enabled),
                e -> {
                    if (e.source.hasLoginSupport()) page.openSourceLogin(e.source);
                    else page.openSourceSite(e.source);
                },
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

    @Override
    boolean handleBack() {
        if (batchMode) {
            exitBatchMode();
            return true;
        }
        return false;
    }

    void rebuild() {
        List<OnlineSourceLibrary.Entry> all = OnlineSourceLibrary.all();
        totalCount = all.size();
        Set<String> existingKeys = new HashSet<>(all.size() * 2);
        int en = 0;
        List<OnlineSourceLibrary.Entry> filtered = new ArrayList<>();
        for (OnlineSourceLibrary.Entry entry : all) {
            String key = entry.source.sourceKey();
            existingKeys.add(key);
            if (entry.enabled) en++;
            if (filter == Filter.ENABLED && !entry.enabled) continue;
            if (filter == Filter.DISABLED && entry.enabled) continue;
            SourceDiagnostics.Failure fail = SourceDiagnostics.latestOf(key);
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
        visibleEntries = List.copyOf(filtered);

        checkedKeys.retainAll(existingKeys);
        if (totalCount == 0 && batchMode) {
            batchMode = false;
            checkedKeys.clear();
        }
        syncBatchButtonsState();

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
        list.setBatchState(batchMode, checkedKeys);
        list.setEntries(filtered, tablet ? selectedKey : null);
        if (width > 0 && height > 0) {
            layout(x, y, width, height);
        }
    }

    // ------------------------------------------------------------------
    // 批量选择与操作
    // ------------------------------------------------------------------

    private void toggleBatchMode() {
        if (totalCount == 0) return;
        if (batchMode) {
            exitBatchMode();
        } else {
            filterField.onFocusChanged(false);
            batchMode = true;
            checkedKeys.clear();
            syncBatchButtonsState();
            list.setBatchState(true, checkedKeys);
            if (width > 0 && height > 0) layout(x, y, width, height);
        }
    }

    private void enterBatchWithEntry(OnlineSourceLibrary.Entry entry) {
        filterField.onFocusChanged(false);
        batchMode = true;
        if (entry != null) {
            checkedKeys.add(entry.source.sourceKey());
        }
        syncBatchButtonsState();
        list.setBatchState(true, checkedKeys);
        if (width > 0 && height > 0) layout(x, y, width, height);
    }

    private void exitBatchMode() {
        batchMode = false;
        checkedKeys.clear();
        syncBatchButtonsState();
        list.setBatchState(false, checkedKeys);
        if (width > 0 && height > 0) layout(x, y, width, height);
    }

    private void toggleCheck(OnlineSourceLibrary.Entry entry) {
        if (entry == null) return;
        String key = entry.source.sourceKey();
        if (!checkedKeys.remove(key)) {
            checkedKeys.add(key);
        }
        syncBatchButtonsState();
        list.setBatchState(batchMode, checkedKeys);
    }

    private boolean allVisibleChecked() {
        if (visibleEntries.isEmpty()) return false;
        for (OnlineSourceLibrary.Entry e : visibleEntries) {
            if (!checkedKeys.contains(e.source.sourceKey())) return false;
        }
        return true;
    }

    private void toggleSelectAllVisible() {
        if (visibleEntries.isEmpty()) return;
        if (allVisibleChecked()) {
            for (OnlineSourceLibrary.Entry e : visibleEntries) {
                checkedKeys.remove(e.source.sourceKey());
            }
        } else {
            for (OnlineSourceLibrary.Entry e : visibleEntries) {
                checkedKeys.add(e.source.sourceKey());
            }
        }
        syncBatchButtonsState();
        list.setBatchState(batchMode, checkedKeys);
    }

    private void invertSelectionVisible() {
        if (visibleEntries.isEmpty()) return;
        for (OnlineSourceLibrary.Entry e : visibleEntries) {
            String key = e.source.sourceKey();
            if (!checkedKeys.remove(key)) {
                checkedKeys.add(key);
            }
        }
        syncBatchButtonsState();
        list.setBatchState(batchMode, checkedKeys);
    }

    private void syncBatchButtonsState() {
        boolean hasSelection = !checkedKeys.isEmpty();
        batchEnableBtn.setEnabled(hasSelection);
        batchDisableBtn.setEnabled(hasSelection);
        batchDeleteBtn.setEnabled(hasSelection);
    }

    private void applyBatchEnabled(boolean nextEnabled) {
        if (checkedKeys.isEmpty()) return;
        int totalSelected = checkedKeys.size();
        int changed = OnlineSourceLibrary.setEnabledBatch(checkedKeys, nextEnabled);
        page.refreshSourcesUi();
        if (nextEnabled) {
            page.showToast(changed > 0
                    ? tr("mcphoneonlinereader.sources.batch_enabled_ok", "已启用 %s 个书源", changed)
                    : tr("mcphoneonlinereader.sources.batch_already_enabled", "选中的 %s 个书源均已启用", totalSelected));
        } else {
            page.showToast(changed > 0
                    ? tr("mcphoneonlinereader.sources.batch_disabled_ok", "已停用 %s 个书源", changed)
                    : tr("mcphoneonlinereader.sources.batch_already_disabled", "选中的 %s 个书源均已停用", totalSelected));
        }
    }

    private void confirmBatchDelete() {
        if (checkedKeys.isEmpty()) return;
        List<String> snapshot = List.copyOf(checkedKeys);
        int count = snapshot.size();
        Overlays.Confirm dialog = new Overlays.Confirm(
                tr("mcphoneonlinereader.sources.batch_confirm_delete", "确定删除选中的 %s 个书源？", count),
                tr("mcphoneonlinereader.page.confirm_delete_source_msg", "删除后不会清除已缓存的章节内容。"),
                tr("mcphoneonlinereader.page.cancel", "取消"),
                tr("mcphoneonlinereader.page.delete", "删除"),
                () -> {
                    int removed = OnlineSourceLibrary.removeBatch(snapshot);
                    checkedKeys.removeAll(snapshot);
                    if (checkedKeys.isEmpty() && OnlineSourceLibrary.all().isEmpty()) {
                        batchMode = false;
                    }
                    page.refreshSourcesUi();
                    if (removed > 0) {
                        page.showToast(tr("mcphoneonlinereader.sources.batch_deleted_ok", "已删除 %s 个书源", removed));
                    } else {
                        page.showToast(tr("mcphoneonlinereader.sources.mod_cannot_delete", "模组内置书源不可删除（仅支持停用）"));
                    }
                });
        page.showOverlay(dialog);
    }

    // ------------------------------------------------------------------
    // 单条操作
    // ------------------------------------------------------------------

    private void toggleEntry(OnlineSourceLibrary.Entry entry, boolean nextEnabled) {
        String key = entry.source.sourceKey();
        String name = entry.source.name();
        OnlineSourceLibrary.setEnabled(key, nextEnabled);
        page.refreshSourcesUi();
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
                    if (e.source.hasLoginSupport()) page.openSourceLogin(e.source);
                    else page.openSourceSite(e.source);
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
        boolean showBatchBar = batchMode && totalCount > 0;
        if (!tablet) {
            layoutActions(actions, x + width - 4, y, PHONE_BAR_H);
            int tabGap = width < 126 ? 5 : 8;
            int tabsW = Math.min(Math.max(36, width - 12), tabs.naturalWidth(tabGap));
            tabs.layout(x + 6, y + PHONE_BAR_H, tabsW, Widgets.TextTabs.H);
            int fy = y + PHONE_BAR_H + Widgets.TextTabs.H + 2;
            filterField.layout(x + 6, fy, Math.max(24, width - 12), 16);
            int ly = fy + 18;
            int barSpace = showBatchBar ? BATCH_BAR_H + 4 : 0;
            int lh = Math.max(0, y + height - ly - barSpace);
            list.layout(x + 5, ly, Math.max(20, width - 10), lh);
            if (showBatchBar) {
                layoutBatchBar(x + 5, ly + lh + 2, Math.max(40, width - 10), BATCH_BAR_H);
            } else {
                batchW = 0;
            }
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
        int barSpace = showBatchBar ? BATCH_BAR_H + 3 : 0;
        int lh = Math.max(0, ph - 6 - barSpace);
        list.layout(masterX + 3, py + 3, Math.max(20, mw - 6), lh);
        if (showBatchBar) {
            layoutBatchBar(masterX + 3, py + 3 + lh + 2, Math.max(40, mw - 6), BATCH_BAR_H);
        } else {
            batchW = 0;
        }
        detail.layout(masterX + mw + 3, py, dw, ph);
        empty.layout(x + 3, py, width - 6, ph);
    }

    private void layoutBatchBar(int bx, int by, int bw, int bh) {
        batchX = bx;
        batchY = by;
        batchW = bw;
        batchH = bh;

        // 第二行：等宽三枚按钮（启用 / 停用 / 删除）
        int padX = 4;
        int gap = 3;
        int innerW = Math.max(24, bw - padX * 2);
        int btnW = Math.max(14, (innerW - gap * 2) / 3);
        int btnY = by + bh - Widgets.BTN_H - 3;
        int rem = innerW - btnW * 3 - gap * 2;
        batchEnableBtn.layout(bx + padX, btnY, btnW, Widgets.BTN_H);
        batchDisableBtn.layout(bx + padX + btnW + gap, btnY, btnW, Widgets.BTN_H);
        batchDeleteBtn.layout(bx + padX + (btnW + gap) * 2, btnY, btnW + Math.max(0, rem), Widgets.BTN_H);
    }

    // ------------------------------------------------------------------
    // 绘制
    // ------------------------------------------------------------------

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 20 || height <= 20) return;
        batchBtn.active(batchMode);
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
            String ratio = enabledCount + "/" + totalCount;
            if (tabs.x() + tabs.width() + Ui.tw(ratio) + 6 <= x + width - 8) {
                Ui.textRight(g, ratio, x + width - 8, tabs.y() + 1, p.textSecondary());
            }
            filterField.render(g);
            list.render(g);
            if (batchMode && batchW > 0) renderBatchBar(g);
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
        if (batchMode && batchW > 0) renderBatchBar(g);
        detail.render(g);
    }

    private void renderBatchBar(AeroGraphics g) {
        AeroPalette p = g.palette();
        g.fillRounded(batchX, batchY, batchW, batchH, 7, Ui.surfaceHi(p));
        Ui.hline(g, batchX + 6, batchY, Math.max(0, batchW - 12), AeroPalette.withAlpha(p.accentColor(), 0x40));

        int topRowY = batchY + 3;
        int padX = 5;
        String countText = tr("mcphoneonlinereader.sources.batch_selected", "已选 %s", checkedKeys.size());
        Ui.bold(g, countText, batchX + padX, topRowY + 1, checkedKeys.isEmpty() ? p.textSecondary() : p.accentColor());

        String allLabel = allVisibleChecked()
                ? tr("mcphoneonlinereader.sources.batch_deselect_all", "取消全选")
                : tr("mcphoneonlinereader.sources.batch_select_all", "全选");
        String invLabel = tr("mcphoneonlinereader.sources.batch_invert", "反选");
        int invW = Ui.tw(invLabel) + 6;
        int allW = Ui.tw(allLabel) + 6;
        int rightEdge = batchX + batchW - padX;
        int minLeft = batchX + padX + Ui.boldWidth(countText) + 4;

        invertW = 0;
        selAllW = 0;
        int curRight = rightEdge;
        if (curRight - invW >= minLeft) {
            invertX = curRight - invW;
            invertY = topRowY;
            invertW = invW;
            invertH = 11;
            boolean hov = g.hovered(invertX, invertY, invertW, invertH);
            if (hov) g.fillRounded(invertX, invertY, invertW, invertH, 4, Ui.hover(p));
            Ui.textCenter(g, invLabel, invertX + invertW / 2, invertY + 1,
                    hov ? p.accentColor() : p.textSecondary());
            curRight = invertX - 2;
        }
        if (curRight - allW >= minLeft) {
            selAllX = curRight - allW;
            selAllY = topRowY;
            selAllW = allW;
            selAllH = 11;
            boolean hov = g.hovered(selAllX, selAllY, selAllW, selAllH);
            if (hov) g.fillRounded(selAllX, selAllY, selAllW, selAllH, 4, Ui.hover(p));
            Ui.textCenter(g, allLabel, selAllX + selAllW / 2, selAllY + 1, p.accentColor());
        }

        batchEnableBtn.render(g);
        batchDisableBtn.render(g);
        batchDeleteBtn.render(g);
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
        if (batchMode && batchW > 0 && mx >= batchX && mx < batchX + batchW && my >= batchY && my < batchY + batchH) {
            if (button == 0 && selAllW > 0 && mx >= selAllX && mx < selAllX + selAllW && my >= selAllY && my < selAllY + selAllH) {
                toggleSelectAllVisible();
                return true;
            }
            if (button == 0 && invertW > 0 && mx >= invertX && mx < invertX + invertW && my >= invertY && my < invertY + invertH) {
                invertSelectionVisible();
                return true;
            }
            if (batchEnableBtn.contains(mx, my) && batchEnableBtn.mouseClicked(mx, my, button)) return true;
            if (batchDisableBtn.contains(mx, my) && batchDisableBtn.mouseClicked(mx, my, button)) return true;
            if (batchDeleteBtn.contains(mx, my) && batchDeleteBtn.mouseClicked(mx, my, button)) return true;
            return true;
        }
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
        r |= batchEnableBtn.mouseReleased(mx, my, button);
        r |= batchDisableBtn.mouseReleased(mx, my, button);
        r |= batchDeleteBtn.mouseReleased(mx, my, button);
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
        batchEnableBtn.onInputCancelled();
        batchDisableBtn.onInputCancelled();
        batchDeleteBtn.onInputCancelled();
        list.onInputCancelled();
        detail.onInputCancelled();
        empty.onInputCancelled();
    }
}
