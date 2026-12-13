package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.data.OnlineSourceLibrary;
import com.mcphone.addon.onlinereader.data.SourceDiagnostics;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 虚拟化书源列表：即便导入 841+ 条 Legado 书源也只绘制当前可见的几行。
 * 行内迷你开关一键启停；点行选中 / 查看详情。
 */
final class SourcesListWidget extends VList {

    private static final int ROW_H = 25;
    private static final int SWITCH_ZONE = 28;

    private List<OnlineSourceLibrary.Entry> entries = List.of();
    private String selectedKey;
    private final Consumer<OnlineSourceLibrary.Entry> onSelect;
    private final BiConsumer<OnlineSourceLibrary.Entry, Boolean> onToggle;

    SourcesListWidget(Consumer<OnlineSourceLibrary.Entry> onSelect,
                      BiConsumer<OnlineSourceLibrary.Entry, Boolean> onToggle) {
        this.onSelect = onSelect;
        this.onToggle = onToggle;
    }

    void setEntries(List<OnlineSourceLibrary.Entry> entries, String selectedKey) {
        this.entries = entries == null ? List.of() : entries;
        this.selectedKey = selectedKey;
        clampAfterDataChange();
    }

    void setSelectedKey(String selectedKey) {
        this.selectedKey = selectedKey;
    }

    int count() {
        return entries.size();
    }

    @Override
    protected int rowHeight() {
        return ROW_H;
    }

    @Override
    protected int rowCount() {
        return entries.size();
    }

    @Override
    protected void drawEmpty(AeroGraphics g) {
        AeroPalette p = g.palette();
        String msg = ModernI18n.tr("mcphoneonlinereader.sources.no_match", "没有匹配的书源");
        Ui.textCenter(g, msg, x + width / 2, y + Math.min(height / 2, 30) - 4, p.textSecondary());
    }

    @Override
    protected void drawRow(AeroGraphics g, int index, int rx, int ry, int rw, boolean hov) {
        AeroPalette p = g.palette();
        OnlineSourceLibrary.Entry entry = entries.get(index);
        boolean selected = selectedKey != null && selectedKey.equals(entry.source.sourceKey());
        if (selected) {
            g.fillRounded(rx, ry + 1, rw, ROW_H - 2, 5, Ui.tonal(p));
            Ui.rect(g, rx, ry + 7, 2, ROW_H - 14, p.accentColor());
        } else if (hov) {
            g.fillRounded(rx, ry + 1, rw, ROW_H - 2, 5, Ui.hover(p));
        }

        int swX = rx + rw - 24;
        int swY = ry + (ROW_H - 10) / 2;
        Ui.miniSwitch(g, swX, swY, entry.enabled, p);

        int textX = rx + 5;
        int textW = Math.max(12, swX - textX - 5);
        SourceDiagnostics.Failure fail = SourceDiagnostics.latestOf(entry.source.sourceKey());
        g.drawText(g.ellipsize(entry.source.name(), textW), textX, ry + 3,
                entry.enabled ? p.textPrimary() : p.textSecondary());
        if (fail != null) {
            g.fillCircle(textX, ry + 15, 3, Ui.danger(p));
            g.drawText(g.ellipsize(fail.summary(), Math.max(10, textW - 6)), textX + 6, ry + 13, Ui.danger(p));
        } else {
            g.drawText(g.ellipsize(Ui.hostOf(entry.source.url()), textW), textX, ry + 13,
                    AeroPalette.scaleAlpha(p.textSecondary(), 0.8f));
        }

        if (!selected && !hov) {
            Ui.hline(g, textX, ry + ROW_H - 1, Math.max(0, rx + rw - textX), AeroPalette.scaleAlpha(Ui.hair(p), 0.5f));
        }
    }

    @Override
    protected void rowClicked(int index, double mx, double my, int rx, int ry, int rw, int button) {
        OnlineSourceLibrary.Entry entry = entries.get(index);
        if (button == 0 && mx >= rx + rw - SWITCH_ZONE) {
            if (onToggle != null) onToggle.accept(entry, !entry.enabled);
        } else if (onSelect != null) {
            onSelect.accept(entry);
        }
    }
}
