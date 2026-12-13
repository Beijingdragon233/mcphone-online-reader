package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.data.rss.LegadoImportLink;
import com.mcphone.modernui.api.component.AeroTextField;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.input.ModernKeyCodes;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;

import java.util.List;
import java.util.function.Consumer;

/**
 * 网络 URL 导入底部抽屉：支持输入或粘贴书源 JSON、订阅源 JSON（如 lyc.json）、
 * {@code legado://import/...} 链接或标准 RSS / Atom XML 网址。
 */
final class UrlImportSheet extends AbstractModernWidget {

    private final String titleText;
    private final String hintText;
    private final AeroTextField urlField;
    private final Widgets.Btn cancelBtn;
    private final Widgets.Btn submitBtn;
    private final Widgets.BtnRow actions;
    private final Consumer<String> onSubmit;
    private final Runnable onCancel;

    UrlImportSheet(LegadoImportLink.Kind preferredKind, Consumer<String> onSubmit, Runnable onCancel) {
        this.onSubmit = onSubmit;
        this.onCancel = onCancel;
        this.titleText = preferredKind == LegadoImportLink.Kind.BOOK_SOURCE
                ? tr("mcphoneonlinereader.import.url_book_title", "网络导入书源")
                : tr("mcphoneonlinereader.import.url_rss_title", "网络导入订阅源");
        this.hintText = preferredKind == LegadoImportLink.Kind.BOOK_SOURCE
                ? tr("mcphoneonlinereader.import.url_book_hint", "粘贴 Legado 书源 JSON 或 legado:// 链接（支持 Ctrl+V）")
                : tr("mcphoneonlinereader.import.url_rss_hint", "粘贴订阅源 JSON、RSS/Atom 或 legado:// 链接（支持 Ctrl+V）");

        this.urlField = new AeroTextField(tr("mcphoneonlinereader.import.url_placeholder", "https://... 或 legado://..."))
                .maxLength(1024)
                .clearable(true);
        this.cancelBtn = new Widgets.Btn(() -> tr("mcphoneonlinereader.page.cancel", "取消"), () -> {
            if (this.onCancel != null) this.onCancel.run();
        }).style(Widgets.Btn.Style.TEXT).pad(4);
        this.submitBtn = new Widgets.Btn(() -> tr("mcphoneonlinereader.page.scan_sources_short", "导入"),
                this::submit).style(Widgets.Btn.Style.FILLED).glyph(Glyph.IMPORT).pad(5);
        this.actions = new Widgets.BtnRow().gap(4).stretch(true).add(cancelBtn).add(submitBtn);
    }

    private static String tr(String key, String fallback, Object... args) {
        return ModernI18n.tr(key, fallback, args);
    }

    private void submit() {
        String text = urlField.text().trim();
        urlField.onFocusChanged(false);
        if (onSubmit != null) onSubmit.accept(text);
    }

    @Override
    public int preferredHeight(int availableWidth) {
        int iw = Math.max(40, availableWidth);
        List<String> hints = Ui.wrap(hintText, iw, 3);
        int h = 13 + hints.size() * 10 + 4 + 18 + 8 + actions.preferredHeight(iw) + 4;
        return Math.max(66, h);
    }

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        int iw = Math.max(40, width);
        List<String> hints = Ui.wrap(hintText, iw, 3);
        int fy = y + 13 + hints.size() * 10 + 4;
        urlField.layout(x, fy, iw, 18);
        int ay = fy + 18 + 8;
        actions.layout(x, ay, iw, actions.preferredHeight(iw));
    }

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 20) return;
        AeroPalette p = g.palette();
        Ui.bold(g, titleText, x, y + 1, p.textPrimary());
        int hy = y + 13;
        for (String line : Ui.wrap(hintText, Math.max(40, width), 3)) {
            Ui.text(g, line, x, hy, p.textSecondary());
            hy += 10;
        }
        urlField.render(g);
        actions.render(g);
    }

    @Override
    public void tick() {
        urlField.tick();
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (!visible || !enabled) return false;
        if (urlField.contains(mx, my) && urlField.mouseClicked(mx, my, button)) return true;
        urlField.onFocusChanged(false);
        return actions.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        boolean r = urlField.mouseReleased(mx, my, button);
        r |= actions.mouseReleased(mx, my, button);
        return r;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (ModernKeyCodes.isEnter(keyCode, scanCode)) {
            submit();
            return true;
        }
        return urlField.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(int codePoint, int modifiers) {
        return urlField.charTyped(codePoint, modifiers);
    }

    @Override
    public boolean focusable() {
        return true;
    }

    @Override
    public boolean capturesKeyboard() {
        return urlField.capturesKeyboard();
    }

    @Override
    public void onFocusChanged(boolean focused) {
        super.onFocusChanged(focused);
        urlField.onFocusChanged(focused);
    }

    @Override
    public void onInputCancelled() {
        urlField.onInputCancelled();
        actions.onInputCancelled();
    }
}
