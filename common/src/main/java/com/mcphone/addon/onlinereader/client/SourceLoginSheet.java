package com.mcphone.addon.onlinereader.client;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcphone.addon.onlinereader.data.OnlineHttpClient;
import com.mcphone.addon.onlinereader.data.SourceAuthStore;
import com.mcphone.addon.onlinereader.data.rule.LegadoJsRuntime;
import com.mcphone.addon.onlinereader.data.rule.LegadoSource;
import com.mcphone.modernui.api.component.AeroTextField;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.motion.SmoothValue;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 标准 Legado 书源登录与正版账号配置抽屉：
 * <ul>
 *   <li>解析书源 {@code loginUi}（支持静态 JSON 数组与 {@code <js>...</js>} 动态表单），
 *       渲染 {@code text} / {@code password} / {@code select} / {@code button} 控件；</li>
 *   <li>点击 {@code button}（如番茄小说的「网页登录」）在后台执行 {@code loginUrl} 中的对应动作函数，
 *       当脚本调用 {@code java.startBrowser} / {@code java.startBrowserAwait} 时直接拉起内置浏览器登录并同步完整 Cookie（含 HttpOnly）；</li>
 *   <li>同时内置「手动 Cookie / 清除登录态」区域，未安装浏览器模组也可粘贴自有正版账号 Cookie 使用；</li>
 *   <li>保存的表单与登录头持久化到 {@link SourceAuthStore}（{@code source_auth.json}）。</li>
 * </ul>
 */
final class SourceLoginSheet extends AbstractModernWidget {

    private static final Gson GSON = new Gson();
    private static final int HEADER_H = 18;
    private static final int FOOTER_GAP = 6;

    enum FieldType { TEXT, PASSWORD, SELECT, BUTTON }

    record UiItem(String name, FieldType type, List<String> options, String defaultVal, String action) {}

    private static final class RowState {
        final UiItem item;
        final AeroTextField field;
        final Widgets.Btn button;
        int selectIndex;
        int chipX, chipY, chipW, chipH;

        RowState(UiItem item, String initialVal, Runnable onAction) {
            this.item = item;
            if (item.type() == FieldType.TEXT || item.type() == FieldType.PASSWORD) {
                this.field = new AeroTextField(item.name())
                        .maxLength(512)
                        .password(item.type() == FieldType.PASSWORD)
                        .clearable(true);
                if (initialVal != null && !initialVal.isEmpty()) {
                    this.field.setText(initialVal);
                }
                this.button = null;
            } else if (item.type() == FieldType.BUTTON) {
                this.field = null;
                this.button = new Widgets.Btn(item.name(), onAction).style(Widgets.Btn.Style.TONAL).pad(4);
            } else {
                this.field = null;
                this.button = null;
                int idx = 0;
                if (initialVal != null && !initialVal.isEmpty()) {
                    int found = item.options().indexOf(initialVal);
                    if (found >= 0) idx = found;
                } else if (!item.defaultVal().isEmpty()) {
                    int found = item.options().indexOf(item.defaultVal());
                    if (found >= 0) idx = found;
                }
                this.selectIndex = idx;
            }
        }

        String currentValue() {
            return switch (item.type()) {
                case TEXT, PASSWORD -> field != null ? field.text().trim() : "";
                case SELECT -> item.options().isEmpty()
                        ? ""
                        : item.options().get(Math.max(0, Math.min(selectIndex, item.options().size() - 1)));
                case BUTTON -> "";
            };
        }
    }

    private final LegadoSource source;
    private final BiConsumer<String, String> onOpenBrowser;
    private final Consumer<String> onToast;
    private final Runnable onAuthChanged;
    private final Runnable onClose;

    private final List<RowState> rows = new ArrayList<>();
    private final AeroTextField cookieField;
    private final Widgets.Btn clearCookieBtn;
    private final Widgets.BtnRow footer = new Widgets.BtnRow().gap(3);
    private final Widgets.Btn saveBtn;
    private final Widgets.Btn webLoginBtn;
    private final Widgets.Btn closeBtn;

    private final SmoothValue scroll = new SmoothValue(0f, 16f);
    private float maxScroll;
    private boolean draggingScroll;
    private int viewTop;
    private int viewBottom;
    private int contentH;

    SourceLoginSheet(LegadoSource source,
                     BiConsumer<String, String> onOpenBrowser,
                     Consumer<String> onToast,
                     Runnable onAuthChanged,
                     Runnable onClose) {
        this.source = source;
        this.onOpenBrowser = onOpenBrowser;
        this.onToast = onToast;
        this.onAuthChanged = onAuthChanged;
        this.onClose = onClose;

        Map<String, String> savedInfo = SourceAuthStore.getLoginInfoMap(source.sourceKey());
        List<UiItem> parsed = parseLoginUi(source);
        boolean hasBrowserButton = false;
        for (UiItem item : parsed) {
            if (item.type() == FieldType.BUTTON && item.action().toLowerCase(Locale.ROOT).contains("login")) {
                hasBrowserButton = true;
            }
            rows.add(new RowState(item, savedInfo.getOrDefault(item.name(), item.defaultVal()),
                    () -> runButtonAction(item)));
        }

        this.cookieField = new AeroTextField(tr("mcphoneonlinereader.login.cookie_hint", "可选：粘贴浏览器 Cookie"))
                .maxLength(4096)
                .clearable(true);
        String existingCookie = OnlineHttpClient.getCookie(cleanBaseUrl(source.url()));
        if (!existingCookie.isBlank()) {
            this.cookieField.setText(existingCookie);
        }
        this.clearCookieBtn = new Widgets.Btn(
                () -> tr("mcphoneonlinereader.login.logout_short", "退出"),
                this::clearSession)
                .style(Widgets.Btn.Style.DANGER).pad(3);

        this.saveBtn = new Widgets.Btn(
                () -> tr("mcphoneonlinereader.login.save", "保存"),
                this::saveAndLogin)
                .style(Widgets.Btn.Style.FILLED).glyph(Glyph.CHECK).pad(4);
        this.webLoginBtn = new Widgets.Btn(
                () -> tr("mcphoneonlinereader.login.web", "网页登录"),
                this::openDirectWebLogin)
                .style(Widgets.Btn.Style.TONAL).glyph(Glyph.GLOBE).pad(4);
        this.closeBtn = new Widgets.Btn(
                () -> tr("mcphoneonlinereader.page.cancel", "取消"),
                () -> { if (onClose != null) onClose.run(); })
                .style(Widgets.Btn.Style.TONAL).pad(4);

        footer.add(saveBtn);
        if (!hasBrowserButton && (source.hasLoginUrlHttp() || !source.url().isBlank())) {
            footer.add(webLoginBtn);
        }
        footer.add(closeBtn);
    }

    private static String tr(String key, String fallback, Object... args) {
        return ModernI18n.tr(key, fallback, args);
    }

    private static String cleanBaseUrl(String url) {
        if (url == null) return "";
        String t = url.trim();
        int hash = t.indexOf('#');
        return hash >= 0 ? t.substring(0, hash).trim() : t;
    }

    static List<UiItem> parseLoginUi(LegadoSource source) {
        if (source == null || source.loginUi().isBlank()) return List.of();
        String raw = source.loginUi().trim();
        if ((raw.startsWith("<js>") || raw.startsWith("@js:")) && LegadoJsRuntime.isAvailable()) {
            String script = raw.startsWith("@js:")
                    ? raw.substring(4)
                    : (raw.contains("</js>") ? raw.substring(4, raw.indexOf("</js>")) : raw.substring(4));
            LegadoJsRuntime.EvalContext ctx = new LegadoJsRuntime.EvalContext(
                    source.sourceKey(), source.url(), source.name(), cleanBaseUrl(source.url()),
                    source.header(), source.jsLib(), "", "", "",
                    new LinkedHashMap<>(), SourceAuthStore.VARIABLE_STORE, null);
            Object out = LegadoJsRuntime.eval(script, "", ctx);
            raw = LegadoJsRuntime.stringify(out).trim();
        }
        if (raw.isEmpty()) return List.of();
        List<UiItem> out = new ArrayList<>();
        try {
            JsonElement root = JsonParser.parseString(raw);
            if (!root.isJsonArray()) return List.of();
            JsonArray arr = root.getAsJsonArray();
            for (JsonElement el : arr) {
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                String name = str(o, "name");
                if (name.isEmpty()) continue;
                String t = str(o, "type").toLowerCase(Locale.ROOT);
                FieldType type = switch (t) {
                    case "password" -> FieldType.PASSWORD;
                    case "select" -> FieldType.SELECT;
                    case "button" -> FieldType.BUTTON;
                    default -> FieldType.TEXT;
                };
                List<String> options = new ArrayList<>();
                if (o.has("chars")) {
                    JsonElement ch = o.get("chars");
                    if (ch.isJsonArray()) {
                        for (JsonElement item : ch.getAsJsonArray()) {
                            if (item.isJsonPrimitive()) options.add(item.getAsString());
                        }
                    } else if (ch.isJsonPrimitive()) {
                        for (String part : ch.getAsString().split("[,，\\n]+")) {
                            String p = part.trim();
                            if (!p.isEmpty()) options.add(p);
                        }
                    }
                }
                String def = str(o, "default");
                String action = str(o, "action");
                out.add(new UiItem(name, type, List.copyOf(options), def, action));
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) return "";
        try {
            return e.isJsonPrimitive() ? e.getAsString().trim() : e.toString();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private Map<String, String> collectFormMap() {
        Map<String, String> map = new LinkedHashMap<>();
        for (RowState row : rows) {
            if (row.item.type() == FieldType.BUTTON) continue;
            map.put(row.item.name(), row.currentValue());
        }
        return map;
    }

    private void saveFormToStore() {
        Map<String, String> form = collectFormMap();
        if (!form.isEmpty()) {
            SourceAuthStore.putLoginInfo(source.sourceKey(), GSON.toJson(form));
        }
        String manualCookie = cookieField.text().trim();
        String baseUrl = cleanBaseUrl(source.url());
        if (!manualCookie.isEmpty() && !baseUrl.isEmpty()) {
            OnlineHttpClient.setCookie(baseUrl, manualCookie);
            OnlineHttpClient.flushCookiesNow();
        }
    }

    private void saveAndLogin() {
        unfocusAll();
        saveFormToStore();
        if (onAuthChanged != null) onAuthChanged.run();

        String loginJs = source.loginUrl();
        if (!loginJs.isBlank() && !source.hasLoginUrlHttp() && LegadoJsRuntime.isAvailable()) {
            String script = loginJs + "\nif (typeof login === 'function') { login(); }";
            runLoginScript(script, true);
            return;
        }
        if (onToast != null) {
            onToast.accept(tr("mcphoneonlinereader.login.saved", "已保存 %s 的登录配置", source.name()));
        }
        if (onClose != null) onClose.run();
    }

    private void runButtonAction(UiItem item) {
        unfocusAll();
        saveFormToStore();
        String action = item.action();
        if (action.isBlank()) return;
        if (action.startsWith("http://") || action.startsWith("https://")) {
            if (onClose != null) onClose.run();
            if (onOpenBrowser != null) onOpenBrowser.accept(action, item.name());
            return;
        }
        if (!LegadoJsRuntime.isAvailable()) {
            if (onToast != null) onToast.accept(tr("mcphoneonlinereader.login.js_unavailable", "当前环境不可执行登录脚本"));
            return;
        }
        String prefix = (!source.loginUrl().isBlank() && !source.hasLoginUrlHttp()) ? (source.loginUrl() + "\n") : "";
        runLoginScript(prefix + action, false);
    }

    private void runLoginScript(String script, boolean closeAfterWhenNoBrowser) {
        Map<String, String> form = collectFormMap();
        String formJson = GSON.toJson(form);
        OnlineHttpClient.ioExecutor().execute(() -> {
            final boolean[] openedBrowser = {false};
            final boolean[] toasted = {false};
            LegadoJsRuntime.EvalContext ctx = new LegadoJsRuntime.EvalContext(
                    source.sourceKey(),
                    source.url(),
                    source.name(),
                    cleanBaseUrl(source.url()),
                    source.header(),
                    source.jsLib(),
                    "",
                    "",
                    "",
                    new LinkedHashMap<>(),
                    SourceAuthStore.VARIABLE_STORE,
                    msg -> {
                        toasted[0] = true;
                        Minecraft.getInstance().execute(() -> {
                            if (onToast != null && msg != null && !msg.isBlank()) onToast.accept(msg);
                        });
                    },
                    (url, title) -> {
                        openedBrowser[0] = true;
                        Minecraft.getInstance().execute(() -> {
                            if (onClose != null) onClose.run();
                            if (onOpenBrowser != null) onOpenBrowser.accept(url, title);
                        });
                    }
            );
            LegadoJsRuntime.eval(script, formJson, ctx);
            Minecraft.getInstance().execute(() -> {
                if (onAuthChanged != null) onAuthChanged.run();
                if (!openedBrowser[0]) {
                    if (!toasted[0] && closeAfterWhenNoBrowser && onToast != null) {
                        onToast.accept(tr("mcphoneonlinereader.login.saved", "已保存 %s 的登录配置", source.name()));
                    }
                    if (closeAfterWhenNoBrowser && onClose != null) onClose.run();
                }
            });
        });
    }

    private void openDirectWebLogin() {
        unfocusAll();
        saveFormToStore();
        String url = source.hasLoginUrlHttp() ? cleanBaseUrl(source.loginUrl()) : cleanBaseUrl(source.url());
        if (onClose != null) onClose.run();
        if (onOpenBrowser != null && !url.isBlank()) {
            onOpenBrowser.accept(url, tr("mcphoneonlinereader.login.web_title", "登录 %s", source.name()));
        }
    }

    private void clearSession() {
        unfocusAll();
        String baseUrl = cleanBaseUrl(source.url());
        if (!baseUrl.isEmpty()) {
            OnlineHttpClient.removeCookie(baseUrl);
            OnlineHttpClient.flushCookiesNow();
        }
        SourceAuthStore.clearAuth(source.sourceKey());
        cookieField.setText("");
        if (onAuthChanged != null) onAuthChanged.run();
        if (onToast != null) {
            onToast.accept(tr("mcphoneonlinereader.login.cleared", "已清除 %s 的登录会话", source.name()));
        }
    }

    private void unfocusAll() {
        cookieField.onFocusChanged(false);
        for (RowState r : rows) {
            if (r.field != null) r.field.onFocusChanged(false);
        }
    }

    private int measureBodyHeight(int availW) {
        int h = 2;
        for (RowState row : rows) {
            switch (row.item.type()) {
                case TEXT, PASSWORD -> h += 10 + 17 + 5;
                case SELECT -> h += 16 + 4;
                case BUTTON -> h += Widgets.BTN_H + 5;
            }
        }
        // 会话 Cookie 区（标题 + 输入框/清除钮）
        h += 6 + 11 + 17 + 4;
        return h;
    }

    @Override
    public int preferredHeight(int availableWidth) {
        int innerW = Math.max(40, availableWidth);
        int bodyH = measureBodyHeight(innerW);
        int footH = footer.preferredHeight(innerW);
        return HEADER_H + bodyH + FOOTER_GAP + footH + 4;
    }

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        int innerW = Math.max(40, width);
        int footH = footer.preferredHeight(innerW);
        footer.layout(x, y + Math.max(0, height - footH - 2), innerW, footH);
    }

    @Override
    public void tick() {
        cookieField.tick();
        for (RowState row : rows) {
            if (row.field != null) row.field.tick();
        }
    }

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 16 || height <= 20) return;
        AeroPalette p = g.palette();
        int innerW = width;

        // 顶栏：书源名 + 会话状态胶囊
        boolean loggedIn = SourceAuthStore.hasSession(source.sourceKey(), cleanBaseUrl(source.url()));
        String status = loggedIn
                ? tr("mcphoneonlinereader.login.status_on", "已登录")
                : tr("mcphoneonlinereader.login.status_off", "未登录");
        int pillW = Ui.tw(status) + 10;
        int pillX = x + innerW - pillW;
        g.fillRounded(pillX, y + 2, pillW, 12, 6, loggedIn ? Ui.tonalStrong(p) : Ui.track(p));
        Ui.textCenter(g, status, pillX + pillW / 2, y + 4, loggedIn ? p.accentColor() : p.textSecondary());

        String title = tr("mcphoneonlinereader.login.title", "%s · 账号登录", source.name());
        Ui.bold(g, g.ellipsize(title, Math.max(16, pillX - x - 6)), x, y + 4, p.textPrimary());
        Ui.hline(g, x, y + HEADER_H - 1, innerW, Ui.hair(p));

        int footH = footer.preferredHeight(innerW);
        footer.layout(x, y + Math.max(HEADER_H, height - footH - 2), innerW, footH);

        viewTop = y + HEADER_H + 2;
        viewBottom = Math.max(viewTop, footer.y() - FOOTER_GAP);
        int viewH = Math.max(0, viewBottom - viewTop);

        contentH = measureBodyHeight(innerW);
        boolean scrollable = contentH > viewH && viewH > 8;
        int drawW = scrollable ? Math.max(24, innerW - 5) : innerW;
        maxScroll = scrollable ? Math.max(0f, contentH - viewH) : 0f;
        if (scroll.target() > maxScroll) scroll.setTarget(maxScroll);
        if (scroll.value() > maxScroll) scroll.snap(maxScroll);
        float scrollOff = scroll.update(g.deltaSeconds());

        g.clipped(x, viewTop, innerW, viewH, () -> {
            int cy = viewTop + 2 - Math.round(scrollOff);
            for (RowState row : rows) {
                row.chipW = 0;
                switch (row.item.type()) {
                    case TEXT, PASSWORD -> {
                        Ui.text(g, g.ellipsize(row.item.name(), drawW), x, cy, p.textSecondary());
                        cy += 10;
                        row.field.layout(x, cy, drawW, 17);
                        row.field.render(g);
                        cy += 17 + 5;
                    }
                    case SELECT -> {
                        String val = row.currentValue();
                        String chipText = (val.isEmpty() ? "-" : val) + " ▾";
                        int cw = Math.min(Math.max(28, drawW / 2), Ui.tw(chipText) + 10);
                        int cx = x + drawW - cw;
                        row.chipX = cx;
                        row.chipY = cy;
                        row.chipW = cw;
                        row.chipH = 14;
                        Ui.text(g, g.ellipsize(row.item.name(), Math.max(12, cx - x - 4)), x, cy + 3, p.textPrimary());
                        boolean hov = g.hovered(cx, cy, cw, 14) && cy + 14 >= viewTop && cy <= viewBottom;
                        g.fillRounded(cx, cy, cw, 14, 7, hov ? Ui.tonalStrong(p) : Ui.tonal(p));
                        Ui.textCenter(g, g.ellipsize(chipText, cw - 6), cx + cw / 2, cy + 3, p.accentColor());
                        cy += 16 + 4;
                    }
                    case BUTTON -> {
                        row.button.layout(x, cy, drawW, Widgets.BTN_H);
                        row.button.render(g);
                        cy += Widgets.BTN_H + 5;
                    }
                }
            }

            // 会话 Cookie 区块
            Ui.hline(g, x, cy + 1, drawW, AeroPalette.withAlpha(p.textSecondary(), 0x26));
            cy += 6;
            Ui.text(g, tr("mcphoneonlinereader.login.cookie_label", "会话 Cookie（网页登录自动同步）"), x, cy, p.textSecondary());
            cy += 11;
            int clrW = clearCookieBtn.prefW();
            int fieldW = Math.max(24, drawW - clrW - 3);
            cookieField.layout(x, cy, fieldW, 17);
            cookieField.render(g);
            clearCookieBtn.layout(x + fieldW + 3, cy + 1, clrW, Widgets.BTN_H);
            clearCookieBtn.render(g);
        });

        if (maxScroll > 0.5f && viewH > 12) {
            int trackX = x + innerW - 2;
            int thumbH = Math.max(14, Math.round(viewH * (viewH / (float) contentH)));
            int travel = Math.max(1, viewH - thumbH);
            int thumbY = viewTop + Math.round((scrollOff / maxScroll) * travel);
            g.fillRounded(trackX, viewTop, 2, viewH, 1, AeroPalette.withAlpha(p.textSecondary(), 0x22));
            g.fillRounded(trackX, thumbY, 2, thumbH, 1, AeroPalette.withAlpha(p.accentColor(), 0xB8));
            Ui.hline(g, x, viewBottom + 2, innerW, AeroPalette.withAlpha(p.textSecondary(), 0x28));
        }

        footer.render(g);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (!visible || !enabled) return false;
        if (footer.mouseClicked(mx, my, button)) return true;
        if (my >= viewTop && my < viewBottom) {
            if (cookieField.contains(mx, my)) {
                unfocusAll();
                cookieField.onFocusChanged(true);
                return cookieField.mouseClicked(mx, my, button);
            }
            if (clearCookieBtn.contains(mx, my) && clearCookieBtn.mouseClicked(mx, my, button)) {
                return true;
            }
            for (RowState row : rows) {
                if (row.field != null && row.field.contains(mx, my)) {
                    unfocusAll();
                    row.field.onFocusChanged(true);
                    return row.field.mouseClicked(mx, my, button);
                }
                if (row.button != null && row.button.contains(mx, my) && row.button.mouseClicked(mx, my, button)) {
                    return true;
                }
                if (row.item.type() == FieldType.SELECT && button == BUTTON_LEFT && row.chipW > 0
                        && mx >= row.chipX && mx < row.chipX + row.chipW
                        && my >= row.chipY && my < row.chipY + row.chipH) {
                    unfocusAll();
                    if (!row.item.options().isEmpty()) {
                        row.selectIndex = (row.selectIndex + 1) % row.item.options().size();
                    }
                    return true;
                }
            }
            unfocusAll();
            if (button == BUTTON_LEFT && maxScroll > 0f && mx >= x && mx < x + width) {
                draggingScroll = true;
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (!draggingScroll || maxScroll <= 0f) return false;
        float next = Math.max(0f, Math.min(maxScroll, scroll.value() - (float) dy));
        scroll.snap(next);
        return true;
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        boolean r = draggingScroll;
        draggingScroll = false;
        r |= footer.mouseReleased(mx, my, button);
        r |= clearCookieBtn.mouseReleased(mx, my, button);
        for (RowState row : rows) {
            if (row.button != null) r |= row.button.mouseReleased(mx, my, button);
        }
        return r;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        if (maxScroll <= 0f || !contains(mx, my)) return false;
        float next = Math.max(0f, Math.min(maxScroll, scroll.target() - (float) (sy * 16)));
        scroll.setTarget(next);
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (cookieField.capturesKeyboard()) return cookieField.keyPressed(keyCode, scanCode, modifiers);
        for (RowState row : rows) {
            if (row.field != null && row.field.capturesKeyboard()) {
                return row.field.keyPressed(keyCode, scanCode, modifiers);
            }
        }
        return false;
    }

    @Override
    public boolean charTyped(int codePoint, int modifiers) {
        if (cookieField.capturesKeyboard()) return cookieField.charTyped(codePoint, modifiers);
        for (RowState row : rows) {
            if (row.field != null && row.field.capturesKeyboard()) {
                return row.field.charTyped(codePoint, modifiers);
            }
        }
        return false;
    }

    @Override
    public boolean capturesKeyboard() {
        if (cookieField.capturesKeyboard()) return true;
        for (RowState row : rows) {
            if (row.field != null && row.field.capturesKeyboard()) return true;
        }
        return false;
    }

    @Override
    public void onFocusChanged(boolean focused) {
        super.onFocusChanged(focused);
        if (!focused) unfocusAll();
    }

    @Override
    public void onInputCancelled() {
        draggingScroll = false;
        unfocusAll();
        footer.onInputCancelled();
        clearCookieBtn.onInputCancelled();
        for (RowState row : rows) {
            if (row.button != null) row.button.onInputCancelled();
        }
    }
}
