package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.compat.ReaderPlatform;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.input.ModernKeyCodes;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;
import net.minecraft.client.Minecraft;

import java.lang.reflect.Method;
import java.util.function.Predicate;

/**
 * 零硬依赖嵌入式 Chromium WebView 控件：
 * <ul>
 *   <li>通过反射桥接 {@code com.mcphone.addon.browser.api.WebViewApi} 与 {@code IEmbeddedWebView}，
 *       无需对 {@code mcphone-browser} 或 {@code rinku} 产生编译/运行期硬依赖；</li>
 *   <li>按控件纵横比维护最小 360px 虚拟宽度帧缓冲，确保在手机 110px 窄屏与平板分栏内均清晰可读、零拉伸变形；</li>
 *   <li>自动将 GUI 坐标映射为真实像素坐标，并在渲染帧同步转发悬停坐标以支持网页 hover 与拖拽交互；</li>
 *   <li>支持同步 URL 拦截器（例如拦截 {@code legado://} 按钮点击直接触发源导入）。</li>
 * </ul>
 */
final class EmbeddedWebViewWidget extends AbstractModernWidget implements AutoCloseable {

    private static final int MIN_VIRTUAL_W = 360;
    private static final int MAX_VIRTUAL_W = 1280;
    private static final int MIN_VIRTUAL_H = 160;
    private static final int MAX_VIRTUAL_H = 1280;
    private static final long REUSE_FADE_GUARD_MS = 180L;

    /** 单槽温热 WebView 复用池：连续打开多篇订阅文章时免去 Chromium 进程/OSR 冷启动开销，关机/退 App 时统一释放。 */
    private static Object warmHandle;
    private static boolean warmMobileMode;
    private static int warmPixelW;
    private static int warmPixelH;

    private Object handle;
    private boolean closed;
    private boolean createAttemptedFailed;
    private boolean recycleOnClose;
    private boolean reusedFromPool;
    private long reusedLoadStartMs;
    private String initialNavUrl = "";

    private String pendingUrl;
    private String pendingHtml;
    private String pendingBaseUrl = "";
    private boolean mobileMode = true;
    private Predicate<String> navigationInterceptor;

    private int pixelW = 400;
    private int pixelH = 560;
    private int pressedButtons;
    private int lastHoverMx = Integer.MIN_VALUE;
    private int lastHoverMy = Integer.MIN_VALUE;
    private float loadAnim;

    /** 检测当前客户端是否安装了支持嵌入式 WebView API 的 mcphone-browser + Rinku。 */
    static boolean isSupported() {
        Bridge b = Bridge.get();
        if (b == null) return false;
        try {
            return Boolean.TRUE.equals(b.isBackendInstalled.invoke(null));
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean isBackendReady() {
        Bridge b = Bridge.get();
        if (b == null) return false;
        try {
            return Boolean.TRUE.equals(b.isAvailable.invoke(null));
        } catch (Throwable ignored) {
            return false;
        }
    }

    EmbeddedWebViewWidget mobileMode(boolean mobile) {
        this.mobileMode = mobile;
        return this;
    }

    EmbeddedWebViewWidget recycleOnClose(boolean recycle) {
        this.recycleOnClose = recycle;
        return this;
    }

    /** 释放温热复用池中的 Chromium 实例（在离开阅读器 App 时调用，确保零后台残留）。 */
    static void disposeWarmPool() {
        Object h = warmHandle;
        warmHandle = null;
        warmPixelW = 0;
        warmPixelH = 0;
        if (h == null) return;
        Bridge b = Bridge.get();
        if (b != null) {
            try {
                b.close.invoke(h);
            } catch (Throwable ignored) {
            }
        }
    }

    EmbeddedWebViewWidget navigationInterceptor(Predicate<String> interceptor) {
        this.navigationInterceptor = interceptor;
        Bridge b = Bridge.get();
        if (b != null && handle != null && !closed) {
            try {
                b.setNavigationInterceptor.invoke(handle, interceptor);
            } catch (Throwable ignored) {
            }
        }
        return this;
    }

    void loadUrl(String url) {
        this.pendingUrl = url == null ? "" : url.trim();
        this.pendingHtml = null;
        this.pendingBaseUrl = "";
        this.createAttemptedFailed = false;
        Bridge b = Bridge.get();
        if (b != null && handle != null && !closed && !pendingUrl.isEmpty()) {
            try {
                b.loadUrl.invoke(handle, pendingUrl);
            } catch (Throwable t) {
                OnlineReaderAddon.warn("嵌入式 WebView loadUrl 失败: {}", t.toString());
            }
        }
    }

    void loadHtml(String html, String baseUrl) {
        this.pendingHtml = html == null ? "" : html;
        this.pendingBaseUrl = baseUrl == null ? "" : baseUrl;
        this.pendingUrl = null;
        this.createAttemptedFailed = false;
        Bridge b = Bridge.get();
        if (b != null && handle != null && !closed) {
            try {
                b.loadHtml.invoke(handle, pendingHtml, pendingBaseUrl);
            } catch (Throwable t) {
                OnlineReaderAddon.warn("嵌入式 WebView loadHtml 失败: {}", t.toString());
            }
        }
    }

    void reload() {
        Bridge b = Bridge.get();
        if (b != null && handle != null && !closed) {
            try {
                b.reload.invoke(handle);
            } catch (Throwable ignored) {
            }
        } else {
            createAttemptedFailed = false;
        }
    }

    void executeJavaScript(String script) {
        if (script == null || script.isBlank()) return;
        Bridge b = Bridge.get();
        if (b != null && b.executeJavaScript != null && handle != null && !closed) {
            try {
                b.executeJavaScript.invoke(handle, script);
            } catch (Throwable t) {
                OnlineReaderAddon.warn("嵌入式 WebView executeJavaScript 失败: {}", t.toString());
            }
        }
    }

    boolean canGoBack() {
        Bridge b = Bridge.get();
        if (b == null || handle == null || closed) return false;
        try {
            if (!Boolean.TRUE.equals(b.canGoBack.invoke(handle))) return false;
            if (reusedFromPool) {
                Object raw = b.currentUrl.invoke(handle);
                String cur = raw == null ? "" : raw.toString().trim();
                if (cur.isEmpty() || "about:blank".equals(cur) || cur.startsWith("data:")) {
                    return false;
                }
                if (!initialNavUrl.isEmpty() && cur.equals(initialNavUrl)) {
                    return false;
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    void goBack() {
        Bridge b = Bridge.get();
        if (b != null && handle != null && !closed) {
            try {
                b.goBack.invoke(handle);
            } catch (Throwable ignored) {
            }
        }
    }

    boolean canGoForward() {
        Bridge b = Bridge.get();
        if (b == null || handle == null || closed) return false;
        try {
            return Boolean.TRUE.equals(b.canGoForward.invoke(handle));
        } catch (Throwable ignored) {
            return false;
        }
    }

    void goForward() {
        Bridge b = Bridge.get();
        if (b != null && handle != null && !closed) {
            try {
                b.goForward.invoke(handle);
            } catch (Throwable ignored) {
            }
        }
    }

    String currentUrl() {
        Bridge b = Bridge.get();
        if (b == null || handle == null || closed) return pendingUrl != null ? pendingUrl : "";
        try {
            Object u = b.currentUrl.invoke(handle);
            String s = u == null ? "" : u.toString();
            if (!s.isBlank() && !s.startsWith("data:") && !"about:blank".equals(s)) return s;
        } catch (Throwable ignored) {
        }
        return pendingUrl != null ? pendingUrl : pendingBaseUrl;
    }

    boolean isLoading() {
        Bridge b = Bridge.get();
        if (b == null || handle == null || closed) return false;
        try {
            return Boolean.TRUE.equals(b.isLoading.invoke(handle));
        } catch (Throwable ignored) {
            return false;
        }
    }

    boolean isReady() {
        Bridge b = Bridge.get();
        if (b == null || handle == null || closed) return false;
        try {
            return Boolean.TRUE.equals(b.isReady.invoke(handle));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void computeVirtualPixels(int guiW, int guiH) {
        if (guiW <= 4 || guiH <= 4) return;
        double scale = 2.0;
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getWindow() != null) {
            scale = Math.max(1.0, mc.getWindow().getGuiScale());
        }
        int targetW = (int) Math.round(guiW * scale);
        int vw = clampInt(Math.max(MIN_VIRTUAL_W, targetW), MIN_VIRTUAL_W, MAX_VIRTUAL_W);
        int vh = (int) Math.round(vw * (guiH / (double) guiW));
        vh = clampInt(vh, MIN_VIRTUAL_H, MAX_VIRTUAL_H);
        this.pixelW = vw;
        this.pixelH = vh;
    }

    private void ensureCreatedAndSized() {
        if (closed || width <= 8 || height <= 8) return;
        Bridge b = Bridge.get();
        if (b == null) return;

        int prevW = pixelW;
        int prevH = pixelH;
        computeVirtualPixels(width, height);

        if (handle != null) {
            if (pixelW != prevW || pixelH != prevH) {
                try {
                    b.resize.invoke(handle, pixelW, pixelH);
                } catch (Throwable ignored) {
                }
            }
            return;
        }

        if (createAttemptedFailed) return;
        boolean hasTarget = pendingHtml != null || (pendingUrl != null && !pendingUrl.isBlank());
        if (!hasTarget) return;

        try {
            if (!Boolean.TRUE.equals(b.isAvailable.invoke(null))) return;

            // 优先从温热复用池拿现成 Chromium 实例，避免重复冷启动
            if (warmHandle != null && warmMobileMode == mobileMode) {
                Object pooled = warmHandle;
                warmHandle = null;
                this.handle = pooled;
                this.reusedFromPool = true;
                this.reusedLoadStartMs = System.currentTimeMillis();
                this.initialNavUrl = pendingUrl != null ? pendingUrl : "";
                if (pixelW != warmPixelW || pixelH != warmPixelH) {
                    b.resize.invoke(pooled, pixelW, pixelH);
                }
                b.setNavigationInterceptor.invoke(pooled, navigationInterceptor);
                if (pendingHtml != null) {
                    b.loadHtml.invoke(pooled, pendingHtml, pendingBaseUrl);
                } else {
                    b.loadUrl.invoke(pooled, pendingUrl);
                }
                return;
            }

            Object created;
            this.reusedFromPool = false;
            this.initialNavUrl = pendingUrl != null ? pendingUrl : "";
            if (pendingHtml != null) {
                created = b.createHtml.invoke(null, pendingHtml, pendingBaseUrl, pixelW, pixelH, mobileMode, navigationInterceptor);
            } else {
                created = b.createUrl.invoke(null, pendingUrl, pixelW, pixelH, mobileMode, navigationInterceptor);
            }
            if (created != null) {
                this.handle = created;
            } else {
                this.createAttemptedFailed = true;
            }
        } catch (Throwable t) {
            this.createAttemptedFailed = true;
            OnlineReaderAddon.warn("创建嵌入式 WebView 失败: {}", t.toString());
        }
    }

    private int toPxX(double mx) {
        if (width <= 0) return 0;
        double norm = clampDouble((mx - x) / (double) width, 0.0, 1.0);
        return (int) Math.round(norm * pixelW);
    }

    private int toPxY(double my) {
        if (height <= 0) return 0;
        double norm = clampDouble((my - y) / (double) height, 0.0, 1.0);
        return (int) Math.round(norm * pixelH);
    }

    // Math.clamp 是 Java 21 API；common 需要同时编译到 Java 17（1.20.1）。
    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double clampDouble(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    @Override
    public int preferredHeight(int availableWidth) {
        return Math.max(80, height);
    }

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        ensureCreatedAndSized();
    }

    @Override
    public void tick() {
        ensureCreatedAndSized();
    }

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 8 || height <= 8) return;
        ensureCreatedAndSized();

        AeroPalette p = g.palette();
        // 网页底幕（避免透明或首帧绘制前的闪屏）
        g.raw().fill(x, y, x + width, y + height, 0xFF141820);

        Bridge b = Bridge.get();
        boolean reuseWaiting = reusedFromPool && isLoading()
                && (System.currentTimeMillis() - reusedLoadStartMs) < REUSE_FADE_GUARD_MS;
        if (b != null && handle != null && !closed && isReady() && !reuseWaiting) {
            // 渲染帧同步转发悬停指针坐标，提供真实 CSS :hover 反馈
            int mx = g.mouseX();
            int my = g.mouseY();
            if ((pressedButtons != 0 || contains(mx, my)) && (mx != lastHoverMx || my != lastHoverMy)) {
                lastHoverMx = mx;
                lastHoverMy = my;
                try {
                    b.mouseMove.invoke(handle, toPxX(mx), toPxY(my));
                } catch (Throwable ignored) {
                }
            }

            g.clipped(x, y, width, height, () -> {
                try {
                    b.render.invoke(handle, g.raw(), x, y, width, height);
                } catch (Throwable t) {
                    OnlineReaderAddon.warn("嵌入式 WebView 绘制异常: {}", t.toString());
                }
            });

            if (isLoading()) {
                loadAnim = (loadAnim + g.deltaSeconds() * 1.4f) % 1.0f;
                int barW = Math.max(16, width / 3);
                int barX = x + Math.round((width + barW) * loadAnim) - barW;
                g.clipped(x, y, width, 2, () ->
                        g.raw().fill(barX, y, barX + barW, y + 2, p.accentColor()));
            }
            return;
        }

        // 启动中 / 首帧渲染中占位态
        int cx = x + width / 2;
        int cy = y + height / 2;
        String msg;
        boolean showSpinner = true;
        if (b == null || !isSupported()) {
            msg = ModernI18n.tr("mcphoneonlinereader.webview.unavailable", "未检测到可用浏览器内核");
            showSpinner = false;
        } else if (createAttemptedFailed) {
            msg = ModernI18n.tr("mcphoneonlinereader.webview.failed", "嵌入式网页创建失败");
            showSpinner = false;
        } else {
            boolean starting = false;
            try {
                starting = Boolean.TRUE.equals(b.isStarting.invoke(null));
            } catch (Throwable ignored) {
            }
            msg = starting
                    ? ModernI18n.tr("mcphoneonlinereader.webview.starting", "正在启动浏览器内核…")
                    : ModernI18n.tr("mcphoneonlinereader.webview.rendering", "正在渲染网页…");
        }
        if (showSpinner) {
            Ui.loadingDots(g, cx, cy - 8, p.accentColor());
        }
        int ly = showSpinner ? cy + 4 : cy - 4;
        for (String line : Ui.wrap(msg, Math.max(40, width - 12), 3)) {
            Ui.textCenter(g, line, cx, ly, p.textSecondary());
            ly += 10;
        }
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (!visible || !enabled) return false;
        Bridge b = Bridge.get();
        if (b == null || handle == null || closed) return false;
        if (!contains(mx, my)) {
            onFocusChanged(false);
            return false;
        }
        onFocusChanged(true);
        int px = toPxX(mx);
        int py = toPxY(my);
        pressedButtons |= (1 << clampInt(button, 0, 7));
        try {
            b.mouseMove.invoke(handle, px, py);
            b.mousePress.invoke(handle, px, py, button);
        } catch (Throwable ignored) {
        }
        return true;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (pressedButtons == 0) return false;
        Bridge b = Bridge.get();
        if (b == null || handle == null || closed) return false;
        try {
            b.mouseMove.invoke(handle, toPxX(mx), toPxY(my));
        } catch (Throwable ignored) {
        }
        return true;
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        int mask = 1 << clampInt(button, 0, 7);
        if ((pressedButtons & mask) == 0) return false;
        pressedButtons &= ~mask;
        Bridge b = Bridge.get();
        if (b != null && handle != null && !closed) {
            try {
                b.mouseRelease.invoke(handle, toPxX(mx), toPxY(my), button);
            } catch (Throwable ignored) {
            }
        }
        return true;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        if (!visible || !enabled || !contains(mx, my)) return false;
        Bridge b = Bridge.get();
        if (b == null || handle == null || closed) return false;
        int mods = currentWheelModifiers();
        try {
            b.mouseWheel.invoke(handle, toPxX(mx), toPxY(my), sy, mods);
        } catch (Throwable ignored) {
        }
        return true;
    }

    private static int currentWheelModifiers() {
        try {
            return ReaderPlatform.get().wheelModifiers();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (!focused || handle == null || closed) return false;
        if (ModernKeyCodes.isEscape(keyCode, scanCode)) return false;
        Bridge b = Bridge.get();
        if (b == null) return false;
        try {
            b.keyPress.invoke(handle, keyCode, (long) scanCode, modifiers);
            b.keyRelease.invoke(handle, keyCode, (long) scanCode, modifiers);
        } catch (Throwable ignored) {
        }
        return true;
    }

    @Override
    public boolean charTyped(int codePoint, int modifiers) {
        if (!focused || handle == null || closed || !Character.isValidCodePoint(codePoint)) return false;
        Bridge b = Bridge.get();
        if (b == null) return false;
        try {
            for (char c : Character.toChars(codePoint)) {
                b.charTyped.invoke(handle, c, modifiers);
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    @Override
    public boolean focusable() {
        return enabled && visible && handle != null && !closed;
    }

    @Override
    public boolean capturesKeyboard() {
        return focused && handle != null && !closed;
    }

    @Override
    public void onFocusChanged(boolean focus) {
        super.onFocusChanged(focus);
        Bridge b = Bridge.get();
        if (b != null && handle != null && !closed) {
            try {
                b.setFocus.invoke(handle, focus);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void onInputCancelled() {
        Bridge b = Bridge.get();
        if (b != null && handle != null && !closed) {
            for (int btn = 0; btn <= 5; btn++) {
                if ((pressedButtons & (1 << btn)) != 0) {
                    try {
                        b.mouseRelease.invoke(handle, 0, 0, btn);
                    } catch (Throwable ignored) {
                    }
                }
            }
            try {
                b.setFocus.invoke(handle, false);
            } catch (Throwable ignored) {
            }
        }
        pressedButtons = 0;
        focused = false;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        Object h = this.handle;
        this.handle = null;
        pressedButtons = 0;
        focused = false;
        Bridge b = Bridge.get();
        if (b != null && h != null) {
            if (recycleOnClose && isReadyHandle(b, h)) {
                try {
                    b.setFocus.invoke(h, false);
                    b.setNavigationInterceptor.invoke(h, new Object[]{null});
                    b.loadUrl.invoke(h, "about:blank");
                    Object prev = warmHandle;
                    warmHandle = h;
                    warmMobileMode = this.mobileMode;
                    warmPixelW = this.pixelW;
                    warmPixelH = this.pixelH;
                    if (prev != null && prev != h) {
                        try { b.close.invoke(prev); } catch (Throwable ignored) {}
                    }
                    return;
                } catch (Throwable ignored) {
                    // 回收异常则回落正常销毁
                }
            }
            try {
                b.close.invoke(h);
            } catch (Throwable t) {
                OnlineReaderAddon.warn("关闭嵌入式 WebView 失败: {}", t.toString());
            }
        }
    }

    private static boolean isReadyHandle(Bridge b, Object h) {
        try {
            return Boolean.TRUE.equals(b.isReady.invoke(h));
        } catch (Throwable ignored) {
            return false;
        }
    }

    // =========================================================================
    //  反射方法表缓存
    // =========================================================================

    private static final class Bridge {
        private static final String API_CLASS = "com.mcphone.addon.browser.api.WebViewApi";
        private static final String VIEW_CLASS = "com.mcphone.addon.browser.api.IEmbeddedWebView";
        private static volatile boolean initialized;
        private static volatile Bridge instance;

        final Method isBackendInstalled;
        final Method isAvailable;
        final Method isStarting;
        final Method createUrl;
        final Method createHtml;

        final Method render;
        final Method resize;
        final Method loadUrl;
        final Method loadHtml;
        final Method executeJavaScript;
        final Method reload;
        final Method canGoBack;
        final Method goBack;
        final Method canGoForward;
        final Method goForward;
        final Method currentUrl;
        final Method isLoading;
        final Method isReady;
        final Method setNavigationInterceptor;
        final Method mouseMove;
        final Method mousePress;
        final Method mouseRelease;
        final Method mouseWheel;
        final Method keyPress;
        final Method keyRelease;
        final Method charTyped;
        final Method setFocus;
        final Method close;

        private Bridge(Class<?> api, Class<?> view) throws NoSuchMethodException {
            this.isBackendInstalled = api.getMethod("isBackendInstalled");
            this.isAvailable = api.getMethod("isAvailable");
            this.isStarting = api.getMethod("isStarting");
            this.createUrl = api.getMethod("create", String.class, int.class, int.class, boolean.class, Predicate.class);
            this.createHtml = api.getMethod("createHtml", String.class, String.class, int.class, int.class, boolean.class, Predicate.class);

            this.render = findRenderMethod(view);
            this.resize = view.getMethod("resize", int.class, int.class);
            this.loadUrl = view.getMethod("loadUrl", String.class);
            this.loadHtml = view.getMethod("loadHtml", String.class, String.class);
            Method execJs = null;
            try {
                execJs = view.getMethod("executeJavaScript", String.class);
            } catch (NoSuchMethodException ignored) {
            }
            this.executeJavaScript = execJs;
            this.reload = view.getMethod("reload");
            this.canGoBack = view.getMethod("canGoBack");
            this.goBack = view.getMethod("goBack");
            this.canGoForward = view.getMethod("canGoForward");
            this.goForward = view.getMethod("goForward");
            this.currentUrl = view.getMethod("currentUrl");
            this.isLoading = view.getMethod("isLoading");
            this.isReady = view.getMethod("isReady");
            this.setNavigationInterceptor = view.getMethod("setNavigationInterceptor", Predicate.class);
            this.mouseMove = view.getMethod("mouseMove", int.class, int.class);
            this.mousePress = view.getMethod("mousePress", int.class, int.class, int.class);
            this.mouseRelease = view.getMethod("mouseRelease", int.class, int.class, int.class);
            this.mouseWheel = view.getMethod("mouseWheel", int.class, int.class, double.class, int.class);
            this.keyPress = view.getMethod("keyPress", int.class, long.class, int.class);
            this.keyRelease = view.getMethod("keyRelease", int.class, long.class, int.class);
            this.charTyped = view.getMethod("charTyped", char.class, int.class);
            this.setFocus = view.getMethod("setFocus", boolean.class);
            this.close = view.getMethod("close");
        }

        /**
         * 浏览器模组的渲染入口在各 MC 版本上分别接收 {@code GuiGraphics} / {@code PhoneGraphics} /
         * {@code GuiGraphicsExtractor}。这里不再写死画布类型，而是匹配唯一稳定的形状：
         * {@code render(canvas, int x, int y, int width, int height)}。
         */
        private static Method findRenderMethod(Class<?> view) throws NoSuchMethodException {
            for (Method candidate : view.getMethods()) {
                if (!"render".equals(candidate.getName())) continue;
                Class<?>[] params = candidate.getParameterTypes();
                if (params.length == 5
                        && params[1] == int.class
                        && params[2] == int.class
                        && params[3] == int.class
                        && params[4] == int.class) {
                    return candidate;
                }
            }
            throw new NoSuchMethodException("IEmbeddedWebView.render(<canvas>, int, int, int, int)");
        }

        static Bridge get() {
            if (!initialized) {
                synchronized (Bridge.class) {
                    if (!initialized) {
                        try {
                            ClassLoader cl = EmbeddedWebViewWidget.class.getClassLoader();
                            Class<?> api = Class.forName(API_CLASS, true, cl);
                            Class<?> view = Class.forName(VIEW_CLASS, true, cl);
                            instance = new Bridge(api, view);
                        } catch (Throwable ignored) {
                            instance = null;
                        }
                        initialized = true;
                    }
                }
            }
            return instance;
        }
    }
}
