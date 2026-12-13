package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.data.OnlineHttpClient;
import com.mcphone.addon.onlinereader.data.rule.LegadoSource;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;
import net.minecraft.client.Minecraft;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/**
 * 书源原站 / 登录交互页（基于 {@link EmbeddedWebViewWidget}）：
 * <ul>
 *   <li>供玩家在可见浏览器中自主访问书源网站或完成账号登录；</li>
 *   <li>点击顶栏 ✓ 按钮后，将当前页可读 Cookie 同步写入 {@link OnlineHttpClient} 并持久化到 {@code cookies.json}，
 *       供后续搜索、目录与正文抓取共享会话。</li>
 * </ul>
 */
final class SourceBrowserView extends AbstractModernWidget {

    private static final int HEADER_H = 19;
    private static final int HINT_H = 13;
    private static final String COOKIE_SCHEME = "mcphone-cookie://sync?c=";
    private static final String SYNC_COOKIE_JS =
            "(function(){try{var c=document.cookie||'';location.href='" + COOKIE_SCHEME
            + "'+encodeURIComponent(c);}catch(e){}})();";

    private final LegadoSource source;
    private final String startUrl;
    private final Runnable onBack;
    private final Consumer<String> onOpenExternal;
    private final Consumer<String> onToast;

    private final Widgets.IconBtn backBtn;
    private final Widgets.IconBtn syncBtn;
    private final Widgets.IconBtn refreshBtn;
    private final Widgets.IconBtn externalBtn;
    private final EmbeddedWebViewWidget webView;
    private boolean disposed;

    SourceBrowserView(LegadoSource source, String startUrl,
                      Runnable onBack, Consumer<String> onOpenExternal, Consumer<String> onToast) {
        this.source = source;
        this.startUrl = startUrl == null ? "" : startUrl.trim();
        this.onBack = onBack;
        this.onOpenExternal = onOpenExternal;
        this.onToast = onToast;

        this.webView = new EmbeddedWebViewWidget()
                .mobileMode(true)
                .recycleOnClose(true)
                .navigationInterceptor(this::interceptNavigation);
        if (!this.startUrl.isEmpty()) {
            this.webView.loadUrl(this.startUrl);
        }

        this.backBtn = new Widgets.IconBtn(Glyph.BACK, () -> {
            if (handleBack()) return;
            if (this.onBack != null) this.onBack.run();
        });
        this.syncBtn = new Widgets.IconBtn(Glyph.CHECK, this::requestCookieSync);
        this.refreshBtn = new Widgets.IconBtn(Glyph.REFRESH, () -> {
            if (!disposed) this.webView.reload();
        });
        this.externalBtn = new Widgets.IconBtn(Glyph.LINK, () -> {
            String target = currentUrl();
            if (this.onOpenExternal != null && !target.isBlank()) this.onOpenExternal.accept(target);
        });
    }

    private static String tr(String key, String fallback, Object... args) {
        return ModernI18n.tr(key, fallback, args);
    }

    private String currentUrl() {
        String u = webView != null ? webView.currentUrl() : "";
        return (u == null || u.isBlank()) ? startUrl : u;
    }

    private void requestCookieSync() {
        if (webView == null || disposed) return;
        webView.executeJavaScript(SYNC_COOKIE_JS);
    }

    private boolean interceptNavigation(String url) {
        if (url == null || !url.startsWith(COOKIE_SCHEME)) return false;
        String encoded = url.substring(COOKIE_SCHEME.length());
        String cookie = "";
        try {
            cookie = URLDecoder.decode(encoded, StandardCharsets.UTF_8).trim();
        } catch (IllegalArgumentException ignored) {
            cookie = encoded.trim();
        }
        String activeUrl = currentUrl();
        final String finalCookie = cookie;
        Minecraft.getInstance().execute(() -> {
            if (disposed) return;
            if (finalCookie.isEmpty()) {
                if (onToast != null) {
                    onToast.accept(tr("mcphoneonlinereader.source.cookie_empty",
                            "当前页无可同步的 Cookie（未登录或受 HttpOnly 限制）"));
                }
                return;
            }
            if (!activeUrl.isBlank()) {
                OnlineHttpClient.setCookie(activeUrl, finalCookie);
            }
            if (source != null && !source.url().isBlank()) {
                OnlineHttpClient.setCookie(source.url(), finalCookie);
            }
            OnlineHttpClient.flushCookiesNow();
            if (onToast != null) {
                onToast.accept(tr("mcphoneonlinereader.source.cookie_synced",
                        "已同步 %s 的会话 Cookie", source != null ? source.name() : ""));
            }
        });
        return true;
    }

    boolean handleBack() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return true;
        }
        return false;
    }

    void dispose() {
        if (disposed) return;
        disposed = true;
        if (webView != null) {
            webView.close();
        }
    }

    @Override
    public int preferredHeight(int availableWidth) {
        return Math.max(120, height);
    }

    @Override
    public void layout(int bx, int by, int bw, int bh) {
        // 全出血铺满宿主视口（与 RssArticleView 一致）
        int fx = bx - Ui.HOST_PAD_X;
        int fy = by - Ui.HOST_HEADER;
        int fw = bw + Ui.HOST_PAD_X * 2;
        int fh = bh + Ui.HOST_HEADER;
        super.layout(fx, fy, fw, fh);
        int s = Widgets.IconBtn.SIZE;
        int btnY = y + (HEADER_H - s) / 2;
        backBtn.layout(x + 2, btnY, s, s);
        int rx = x + width - 2;
        rx -= s; externalBtn.layout(rx, btnY, s, s);
        rx -= (s + 1); refreshBtn.layout(rx, btnY, s, s);
        rx -= (s + 1); syncBtn.layout(rx, btnY, s, s);

        int webY = y + HEADER_H;
        int webH = Math.max(0, height - HEADER_H - HINT_H);
        webView.layout(x, webY, width, webH);
    }

    @Override
    public void tick() {
        webView.tick();
    }

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 8 || height <= 8) return;
        AeroPalette p = g.palette();
        int bg = 0xFF000000 | (p.backdropTop() & 0x00FFFFFF);
        g.raw().fill(x, y, x + width, y + height, bg);

        // 顶栏
        Ui.rect(g, x, y, width, HEADER_H, Ui.surface(p));
        Ui.hline(g, x, y + HEADER_H - 1, width, Ui.hair(p));
        backBtn.render(g);
        syncBtn.render(g);
        refreshBtn.render(g);
        externalBtn.render(g);

        int titleX = backBtn.x() + backBtn.width() + 3;
        int titleW = Math.max(10, syncBtn.x() - 3 - titleX);
        String name = source != null ? source.name() : "";
        Ui.bold(g, g.ellipsize(name, titleW), titleX, y + (HEADER_H - Ui.LINE_H) / 2, p.textPrimary());

        // WebView 正文区
        webView.render(g);

        // 底部提示条（自适应 110px 窄屏与平板宽屏）
        int hy = y + height - HINT_H;
        Ui.rect(g, x, hy, width, HINT_H, Ui.tonal(p));
        Ui.hline(g, x, hy, width, Ui.hair(p));
        String hintFull = tr("mcphoneonlinereader.source.browser_hint", "登录后点右上角 ✓ 同步 Cookie");
        String hintShort = tr("mcphoneonlinereader.source.browser_hint_short", "点 ✓ 同步 Cookie");
        String text = Ui.tw(hintFull) <= width - 8 ? hintFull : hintShort;
        Ui.textCenter(g, Ui.fit(g, text, Math.max(12, width - 6)), x + width / 2, hy + (HINT_H - Ui.LINE_H) / 2, p.accentColor());
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (backBtn.mouseClicked(mx, my, button)) return true;
        if (syncBtn.mouseClicked(mx, my, button)) return true;
        if (refreshBtn.mouseClicked(mx, my, button)) return true;
        if (externalBtn.mouseClicked(mx, my, button)) return true;
        return webView.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        boolean r = false;
        r |= backBtn.mouseReleased(mx, my, button);
        r |= syncBtn.mouseReleased(mx, my, button);
        r |= refreshBtn.mouseReleased(mx, my, button);
        r |= externalBtn.mouseReleased(mx, my, button);
        r |= webView.mouseReleased(mx, my, button);
        return r;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        return webView.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        return webView.mouseScrolled(mx, my, sx, sy);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return webView.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(int codePoint, int modifiers) {
        return webView.charTyped(codePoint, modifiers);
    }

    @Override
    public boolean capturesKeyboard() {
        return webView.capturesKeyboard();
    }

    @Override
    public void onInputCancelled() {
        backBtn.onInputCancelled();
        syncBtn.onInputCancelled();
        refreshBtn.onInputCancelled();
        externalBtn.onInputCancelled();
        webView.onInputCancelled();
    }
}
