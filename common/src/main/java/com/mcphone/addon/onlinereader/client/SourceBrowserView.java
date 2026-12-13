package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.data.OnlineHttpClient;
import com.mcphone.addon.onlinereader.data.rule.LegadoSource;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;
import net.minecraft.client.Minecraft;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 书源原站 / 正版账号登录交互页（基于 {@link EmbeddedWebViewWidget}）：
 * <ul>
 *   <li>供玩家在可见浏览器中自主访问正版小说官网或完成自有账号登录；</li>
 *   <li>点击顶栏 ✓（或在退出时自动）优先通过 JCEF {@code CefCookieManager} 读取包含
 *       {@code HttpOnly} 在内的完整会话 Cookie（零硬依赖反射），不可用时回退 {@code document.cookie}，
 *       同步写入 {@link OnlineHttpClient} 并持久化到 {@code cookies.json}。</li>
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
    private final String customTitle;
    private final Runnable onBack;
    private final Consumer<String> onOpenExternal;
    private final Consumer<String> onToast;
    private final Runnable onCookieSynced;

    private final Widgets.IconBtn backBtn;
    private final Widgets.IconBtn syncBtn;
    private final Widgets.IconBtn refreshBtn;
    private final Widgets.IconBtn externalBtn;
    private final EmbeddedWebViewWidget webView;
    private boolean disposed;

    SourceBrowserView(LegadoSource source, String startUrl,
                      Runnable onBack, Consumer<String> onOpenExternal, Consumer<String> onToast) {
        this(source, startUrl, "", onBack, onOpenExternal, onToast, null);
    }

    SourceBrowserView(LegadoSource source, String startUrl, String customTitle,
                      Runnable onBack, Consumer<String> onOpenExternal,
                      Consumer<String> onToast, Runnable onCookieSynced) {
        this.source = source;
        this.startUrl = startUrl == null ? "" : startUrl.trim();
        this.customTitle = customTitle == null ? "" : customTitle.trim();
        this.onBack = onBack;
        this.onOpenExternal = onOpenExternal;
        this.onToast = onToast;
        this.onCookieSynced = onCookieSynced;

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
        this.syncBtn = new Widgets.IconBtn(Glyph.CHECK, () -> requestCookieSync(false));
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

    private void requestCookieSync(boolean silent) {
        String activeUrl = currentUrl();
        String sourceUrl = source != null ? cleanUrl(source.url()) : "";
        OnlineHttpClient.ioExecutor().execute(() -> {
            String cefCookie = collectCefCookies(activeUrl, sourceUrl);
            if (!cefCookie.isEmpty()) {
                applySyncedCookie(activeUrl, cefCookie, silent);
                return;
            }
            if (!silent) {
                Minecraft.getInstance().execute(() -> {
                    if (webView != null && !disposed) {
                        webView.executeJavaScript(SYNC_COOKIE_JS);
                    }
                });
            }
        });
    }

    private void applySyncedCookie(String activeUrl, String cookie, boolean silent) {
        if (cookie == null || cookie.isBlank()) {
            if (!silent) {
                Minecraft.getInstance().execute(() -> {
                    if (disposed) return;
                    if (onToast != null) {
                        onToast.accept(tr("mcphoneonlinereader.source.cookie_empty",
                                "当前页无可同步的 Cookie（未登录或受 HttpOnly 限制）"));
                    }
                });
            }
            return;
        }
        if (activeUrl != null && !activeUrl.isBlank()) {
            OnlineHttpClient.setCookie(activeUrl, cookie);
        }
        String srcUrl = source != null ? cleanUrl(source.url()) : "";
        if (!srcUrl.isBlank()) {
            OnlineHttpClient.setCookie(srcUrl, cookie);
        }
        OnlineHttpClient.flushCookiesNow();
        Minecraft.getInstance().execute(() -> {
            if (onCookieSynced != null) onCookieSynced.run();
            if (!silent && !disposed && onToast != null) {
                onToast.accept(tr("mcphoneonlinereader.source.cookie_synced",
                        "已同步 %s 的会话 Cookie", source != null ? source.name() : ""));
            }
        });
    }

    private boolean interceptNavigation(String url) {
        if (url == null || !url.startsWith(COOKIE_SCHEME)) return false;
        String encoded = url.substring(COOKIE_SCHEME.length());
        String cookie;
        try {
            cookie = URLDecoder.decode(encoded, StandardCharsets.UTF_8).trim();
        } catch (IllegalArgumentException ignored) {
            cookie = encoded.trim();
        }
        applySyncedCookie(currentUrl(), cookie, false);
        return true;
    }

    private static String cleanUrl(String url) {
        if (url == null) return "";
        String t = url.trim();
        int hash = t.indexOf('#');
        return hash >= 0 ? t.substring(0, hash).trim() : t;
    }

    /**
     * 零硬依赖反射调用 JCEF {@code CefCookieManager.getGlobalManager().visitUrlCookies(url, true, visitor)}，
     * 完整读取包括 {@code HttpOnly} 在内的登录会话 Cookie（适配番茄、起点、晋江等正版站点）。
     */
    private static String collectCefCookies(String... urls) {
        try {
            ClassLoader cl = SourceBrowserView.class.getClassLoader();
            Class<?> mgrCls = Class.forName("org.cef.network.CefCookieManager", true, cl);
            Class<?> visitorCls = Class.forName("org.cef.callback.CefCookieVisitor", true, cl);
            Class<?> cookieCls = Class.forName("org.cef.network.CefCookie", true, cl);

            Method getGlobal = mgrCls.getMethod("getGlobalManager");
            Object mgr = getGlobal.invoke(null);
            if (mgr == null) return "";

            Method visitUrl = mgrCls.getMethod("visitUrlCookies", String.class, boolean.class, visitorCls);
            Field nameField = cookieCls.getField("name");
            Field valueField = cookieCls.getField("value");

            List<String> targets = new ArrayList<>();
            for (String u : urls) {
                if (u != null && (u.startsWith("http://") || u.startsWith("https://")) && !targets.contains(u)) {
                    targets.add(u);
                }
            }
            if (targets.isEmpty()) return "";

            Map<String, String> merged = new LinkedHashMap<>();
            for (String target : targets) {
                CompletableFuture<Void> done = new CompletableFuture<>();
                Map<String, String> perUrl = new LinkedHashMap<>();
                Object visitorProxy = Proxy.newProxyInstance(cl, new Class<?>[]{visitorCls}, (proxy, method, args) -> {
                    if ("visit".equals(method.getName()) && args != null && args.length >= 3) {
                        Object ck = args[0];
                        int count = ((Number) args[1]).intValue();
                        int total = ((Number) args[2]).intValue();
                        if (ck != null) {
                            Object n = nameField.get(ck);
                            Object v = valueField.get(ck);
                            if (n != null && v != null) {
                                String ns = String.valueOf(n).trim();
                                String vs = String.valueOf(v).trim();
                                if (!ns.isEmpty()) {
                                    synchronized (perUrl) {
                                        perUrl.put(ns, vs);
                                    }
                                }
                            }
                        }
                        if (count + 1 >= total) {
                            done.complete(null);
                        }
                        return Boolean.TRUE;
                    }
                    return null;
                });
                Boolean started = (Boolean) visitUrl.invoke(mgr, target, Boolean.TRUE, visitorProxy);
                if (Boolean.TRUE.equals(started)) {
                    try {
                        done.get(380L, TimeUnit.MILLISECONDS);
                    } catch (Exception ignored) {
                        // 目标域名暂无 Cookie 时 CEF 不会触发回调，超时即结束
                    }
                }
                synchronized (perUrl) {
                    merged.putAll(perUrl);
                }
            }

            if (merged.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : merged.entrySet()) {
                if (sb.length() > 0) sb.append("; ");
                sb.append(e.getKey()).append('=').append(e.getValue());
            }
            return sb.toString();
        } catch (ClassNotFoundException | NoClassDefFoundError ignored) {
            // 未安装 mcphone-browser / Rinku
            return "";
        } catch (Throwable err) {
            OnlineReaderAddon.warn("读取 JCEF Cookie 失败，将回退 JS 同步: {}", err.toString());
            return "";
        }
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
        // 离开登录浏览器前静默自动同步一次 JCEF Cookie，防止用户登录后忘记点右上角 ✓
        requestCookieSync(true);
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
        String name = !customTitle.isEmpty() ? customTitle : (source != null ? source.name() : "");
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
