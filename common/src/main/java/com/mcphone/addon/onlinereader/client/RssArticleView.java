package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.compat.ReaderPlatform;
import com.mcphone.addon.onlinereader.data.OnlineTextLayout;
import com.mcphone.addon.onlinereader.data.ReaderPrefs;
import com.mcphone.addon.onlinereader.data.rss.LegadoImportLink;
import com.mcphone.addon.onlinereader.data.rss.RssArticle;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.motion.SmoothValue;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;
import com.mcphone.modernui.api.widget.ModernWidget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;
import java.util.Locale;

/**
 * 订阅文章阅读视图（双模式）：
 * <ul>
 *   <li><b>内嵌网页模式（WebView）</b>：当客户端安装了支持嵌入式接口的 {@code mcphone-browser} + {@code rinku} 时，
 *       直接在手机/平板窗口内容区渲染 HTML 富文本、表格、图片与交互脚本（如 {@code lyc.json} 的导入按钮），
 *       拦截 {@code legado://} 协议点击直接触发一键源导入，无需跳出全屏浏览器；</li>
 *   <li><b>纯净文本模式</b>：沿用 {@link ReaderPrefs} 护眼纸张配色与阅读节奏，支持滚轮与拖拽平滑滚动；
 *       顶栏可随时一键在「网页 / 纯文本」间切换，或右上角外链弹出到全屏浏览器。</li>
 * </ul>
 */
final class RssArticleView extends AbstractModernWidget {

    private static final int HEADER_H = 19;
    private static final int IMPORT_BAR_H = 22;
    private static final int MAX_TEXT_W = 300;

    interface Callbacks {
        void onBack();
        void onRefresh();
        void onOpenBrowser(String url);
        void onImportLinks(List<LegadoImportLink.Parsed> links);
        void onInterceptImportUrl(String url);
    }

    private final RssArticle article;
    private final Callbacks callbacks;
    private final boolean webViewSupported;

    private final Widgets.IconBtn backBtn;
    private final Widgets.IconBtn modeBtn;
    private final Widgets.IconBtn refreshBtn;
    private final Widgets.IconBtn browserBtn;
    private final Widgets.Btn retryBtn;
    private final Widgets.Btn importLinksBtn;

    private String statusText = "";
    private boolean failed;
    private String bodyText = "";
    private String rawHtml = "";
    private List<LegadoImportLink.Parsed> detectedLinks = List.of();
    private List<FormattedCharSequence> lines = List.of();
    private int laidOutWidth = -1;
    private int bodyVersion = 0;
    private int laidOutVersion = -1;

    private boolean webMode;
    private EmbeddedWebViewWidget webView;
    private boolean disposed;

    private final SmoothValue scroll = new SmoothValue(0f, 18f);
    private boolean dragging;
    private double dragLastY;

    RssArticleView(RssArticle article, Callbacks callbacks) {
        this.article = article;
        this.callbacks = callbacks;
        this.webViewSupported = EmbeddedWebViewWidget.isSupported();

        this.backBtn = new Widgets.IconBtn(Glyph.BACK, () -> {
            if (handleBack()) return;
            if (callbacks != null) callbacks.onBack();
        });
        this.modeBtn = new Widgets.IconBtn(() -> webMode ? Glyph.TYPE : Glyph.GLOBE, this::toggleWebMode);
        this.refreshBtn = new Widgets.IconBtn(Glyph.REFRESH, () -> {
            if (webMode && webView != null) {
                webView.reload();
            } else if (callbacks != null) {
                callbacks.onRefresh();
            }
        });
        this.browserBtn = new Widgets.IconBtn(Glyph.LINK, () -> {
            String target = currentExternalUrl();
            if (callbacks != null && !target.isBlank()) callbacks.onOpenBrowser(target);
        });
        this.retryBtn = new Widgets.Btn(() -> tr("mcphoneonlinereader.page.retry", "重试"), () -> {
            if (callbacks != null) callbacks.onRefresh();
        }).style(Widgets.Btn.Style.FILLED).glyph(Glyph.REFRESH);

        this.importLinksBtn = new Widgets.Btn(
                () -> detectedLinks.size() == 1
                        ? tr("mcphoneonlinereader.rss.import_found_one", "一键导入文内源")
                        : tr("mcphoneonlinereader.rss.import_found_many", "导入文内源 (%s)", detectedLinks.size()),
                () -> {
                    if (callbacks != null && !detectedLinks.isEmpty()) callbacks.onImportLinks(detectedLinks);
                }
        ).style(Widgets.Btn.Style.FILLED).glyph(Glyph.IMPORT).pad(6);
    }

    private static String tr(String key, String fallback, Object... args) {
        return ModernI18n.tr(key, fallback, args);
    }

    void setStatus(String message, boolean isFailed) {
        this.statusText = message == null ? "" : message;
        this.failed = isFailed;
        if (isFailed) {
            this.bodyText = "";
            this.rawHtml = "";
            this.lines = List.of();
            disposeWebView();
            this.webMode = false;
        }
    }

    void setContent(String text, String html, List<LegadoImportLink.Parsed> links) {
        this.statusText = "";
        this.failed = false;
        this.bodyText = text == null ? "" : text;
        this.rawHtml = html == null ? "" : html;
        this.detectedLinks = links == null ? List.of() : List.copyOf(links);
        this.bodyVersion++;
        this.scroll.snap(0f);

        boolean preferWeb = webViewSupported && (looksLikeRichHtml(this.rawHtml) || (this.bodyText.isBlank() && article.hasWebUrl()));
        if (preferWeb) {
            enterWebMode();
        } else {
            this.webMode = false;
            disposeWebView();
        }
        relayoutIfReady();
    }

    private static boolean looksLikeRichHtml(String html) {
        if (html == null || html.isBlank()) return false;
        String lower = html.toLowerCase(Locale.ROOT);
        return lower.contains("<html")
                || lower.contains("<meta ")
                || lower.contains("<table")
                || lower.contains("<button")
                || lower.contains("<script")
                || lower.contains("<style")
                || lower.contains("<img")
                || lower.contains("<a ")
                || lower.contains("<p")
                || lower.contains("<div");
    }

    private void toggleWebMode() {
        if (!webViewSupported || disposed) return;
        if (webMode) {
            webMode = false;
            disposeWebView();
        } else {
            enterWebMode();
        }
        relayoutIfReady();
    }

    private void enterWebMode() {
        if (!webViewSupported || disposed) return;
        webMode = true;
        if (webView == null) {
            webView = new EmbeddedWebViewWidget()
                    .mobileMode(true)
                    .recycleOnClose(true)
                    .navigationInterceptor(this::interceptNavigation);
        }
        String baseUrl = article.hasWebUrl() ? article.link() : "";
        if (!rawHtml.isBlank() && rawHtml.indexOf('<') >= 0 && rawHtml.indexOf('>') >= 0) {
            webView.loadHtml(prepareHtmlForWebView(rawHtml), baseUrl);
        } else if (article.hasWebUrl()) {
            webView.loadUrl(article.link());
        } else {
            webView.loadHtml(wrapPlainTextHtml(bodyText), "");
        }
        layoutWebView();
    }

    private boolean interceptNavigation(String url) {
        if (url == null || url.isBlank()) return false;
        String lower = url.trim().toLowerCase(Locale.ROOT);
        if (lower.startsWith("legado://")) {
            Minecraft.getInstance().execute(() -> {
                if (!disposed && callbacks != null) callbacks.onInterceptImportUrl(url.trim());
            });
            return true;
        }
        if (lower.startsWith("yuedu://opapp/")) {
            String target = url.trim().substring("yuedu://opapp/".length()).trim();
            if (!target.isBlank()) {
                Minecraft.getInstance().execute(() -> {
                    if (!disposed && callbacks != null) callbacks.onOpenBrowser(target);
                });
            }
            return true;
        }
        return false;
    }

    private String prepareHtmlForWebView(String html) {
        String lower = html.toLowerCase(Locale.ROOT);
        // 完整 HTML 文档（如 lyc.json 交互表与 <meta refresh>）：原样保留文档结构与脚本，仅在缺少 body 背景时确保可读
        if (lower.contains("<html") || lower.contains("<meta ")) {
            return html;
        }
        // 标准 RSS 富文本片段：按当前纸张主题包裹自适应排版壳
        ReaderPrefs.PaperTheme theme = ReaderPrefs.paperTheme();
        boolean dark = theme == ReaderPrefs.PaperTheme.NIGHT
                || (theme == ReaderPrefs.PaperTheme.FOLLOW_THEME && isDarkUi());
        String bgHex = theme == ReaderPrefs.PaperTheme.FOLLOW_THEME
                ? (dark ? "#161920" : "#F8F9FC")
                : toHex(theme.backgroundArgb);
        String fgHex = theme == ReaderPrefs.PaperTheme.FOLLOW_THEME
                ? (dark ? "#E8ECF4" : "#1D222B")
                : toHex(theme.textArgb);
        String subHex = theme == ReaderPrefs.PaperTheme.FOLLOW_THEME
                ? (dark ? "#9AA6B8" : "#5F6B7C")
                : toHex(theme.subtleArgb);
        String linkHex = dark ? "#76B9FF" : "#1A6FD1";

        StringBuilder sb = new StringBuilder(html.length() + 640);
        sb.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1.0\">")
                .append("<style>")
                .append("body{margin:0;padding:12px 14px 20px;background:").append(bgHex)
                .append(";color:").append(fgHex)
                .append(";font:15px/1.65 -apple-system,BlinkMacSystemFont,'Segoe UI','Microsoft YaHei',sans-serif;")
                .append("word-break:break-word;overflow-wrap:anywhere;}")
                .append("h1.mc-title{font-size:18px;line-height:1.35;margin:0 0 6px;}")
                .append(".mc-meta{font-size:12px;color:").append(subHex)
                .append(";margin-bottom:10px;padding-bottom:8px;border-bottom:1px solid rgba(128,128,128,.25);}")
                .append("a{color:").append(linkHex).append(";text-decoration:none;}")
                .append("img,video,iframe{max-width:100%;height:auto;border-radius:6px;}")
                .append("pre,code{background:rgba(128,128,128,.14);border-radius:4px;padding:2px 4px;overflow-x:auto;}")
                .append("blockquote{margin:8px 0;padding:4px 10px;border-left:3px solid ").append(linkHex).append(";opacity:.9;}")
                .append("</style></head><body>");
        sb.append("<h1 class=\"mc-title\">").append(escapeHtml(article.title())).append("</h1>");
        String meta = article.sourceName();
        if (!article.pubDate().isBlank()) {
            meta = meta.isBlank() ? article.pubDate() : meta + " · " + article.pubDate();
        }
        if (!meta.isBlank()) {
            sb.append("<div class=\"mc-meta\">").append(escapeHtml(meta)).append("</div>");
        }
        sb.append(html).append("</body></html>");
        return sb.toString();
    }

    private String wrapPlainTextHtml(String plain) {
        StringBuilder sb = new StringBuilder();
        for (String line : (plain == null ? "" : plain).split("\n")) {
            sb.append("<p>").append(escapeHtml(line)).append("</p>");
        }
        return prepareHtmlForWebView(sb.toString());
    }

    private static boolean isDarkUi() {
        return ReaderPrefs.paperTheme() == ReaderPrefs.PaperTheme.NIGHT;
    }

    private static String toHex(int argb) {
        return String.format("#%06X", argb & 0x00FFFFFF);
    }

    private static String escapeHtml(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private String currentExternalUrl() {
        if (webMode && webView != null) {
            String cur = webView.currentUrl();
            if (cur != null) {
                String lower = cur.toLowerCase(Locale.ROOT);
                if (lower.startsWith("http://") || lower.startsWith("https://")) return cur;
            }
        }
        return article.hasWebUrl() ? article.link() : "";
    }

    private boolean hasExternalUrl() {
        return !currentExternalUrl().isBlank();
    }

    boolean handleBack() {
        if (webMode && webView != null && webView.canGoBack()) {
            webView.goBack();
            return true;
        }
        return false;
    }

    void dispose() {
        disposed = true;
        disposeWebView();
    }

    private void disposeWebView() {
        if (webView != null) {
            webView.close();
            webView = null;
        }
    }

    private void relayoutIfReady() {
        if (width > 0 && height > 0) {
            layoutHeaderAndContent();
        }
    }

    private int textAreaWidth() {
        int margin = Math.max(6, ReaderPrefs.horizontalMarginPixels());
        return Math.max(40, Math.min(MAX_TEXT_W, width - margin * 2));
    }

    private int contentTop() {
        return y + HEADER_H;
    }

    private int contentBottom() {
        return y + height - (detectedLinks.isEmpty() ? 0 : IMPORT_BAR_H);
    }

    private int lineStep() {
        return Ui.LINE_H + ReaderPrefs.lineSpacingPixels();
    }

    private int totalContentHeight() {
        int metaH = article.pubDate().isBlank() && article.sourceName().isBlank() ? 14 : 24;
        return metaH + lines.size() * lineStep() + 14;
    }

    private float maxScroll() {
        int viewH = Math.max(20, contentBottom() - contentTop());
        return Math.max(0f, totalContentHeight() - viewH);
    }

    private void ensureLayout(Font font) {
        if (font == null) return;
        int tw = textAreaWidth();
        if (laidOutVersion == bodyVersion && laidOutWidth == tw) return;
        this.lines = bodyText.isBlank()
                ? List.of()
                : OnlineTextLayout.layout(bodyText, font, tw);
        this.laidOutVersion = bodyVersion;
        this.laidOutWidth = tw;
    }

    private void layoutWebView() {
        if (webView != null && width > 8 && height > HEADER_H + 8) {
            int top = contentTop();
            int bot = contentBottom();
            webView.layout(x, top, width, Math.max(10, bot - top));
        }
    }

    private void layoutHeaderAndContent() {
        int btnY = y + (HEADER_H - Widgets.IconBtn.SIZE) / 2;
        backBtn.layout(x + 3, btnY, Widgets.IconBtn.SIZE, Widgets.IconBtn.SIZE);
        int rx = x + width - 3;
        if (hasExternalUrl()) {
            rx -= Widgets.IconBtn.SIZE;
            browserBtn.layout(rx, btnY, Widgets.IconBtn.SIZE, Widgets.IconBtn.SIZE);
            rx -= 1;
        } else {
            browserBtn.layout(-100, -100, 0, 0);
        }
        rx -= Widgets.IconBtn.SIZE;
        refreshBtn.layout(rx, btnY, Widgets.IconBtn.SIZE, Widgets.IconBtn.SIZE);
        rx -= 1;

        if (webViewSupported && statusText.isEmpty()) {
            rx -= Widgets.IconBtn.SIZE;
            modeBtn.layout(rx, btnY, Widgets.IconBtn.SIZE, Widgets.IconBtn.SIZE);
        } else {
            modeBtn.layout(-100, -100, 0, 0);
        }

        int rw = Math.min(width - 20, Math.max(46, retryBtn.prefW()));
        retryBtn.layout(x + (width - rw) / 2, y + height / 2 + 8, rw, Widgets.BTN_H);

        int iw = Math.min(width - 14, Math.max(72, importLinksBtn.prefW()));
        importLinksBtn.layout(x + (width - iw) / 2, y + height - IMPORT_BAR_H + 3, iw, Widgets.BTN_H);

        layoutWebView();
    }

    @Override
    public int preferredHeight(int availableWidth) {
        return Math.max(80, height);
    }

    @Override
    public void layout(int bx, int by, int bw, int bh) {
        // 全出血铺满宿主视口
        int fx = bx - Ui.HOST_PAD_X;
        int fy = by - Ui.HOST_HEADER;
        int fw = bw + Ui.HOST_PAD_X * 2;
        int fh = bh + Ui.HOST_HEADER;
        super.layout(fx, fy, fw, fh);
        layoutHeaderAndContent();
    }

    @Override
    public void tick() {
        if (webMode && webView != null) {
            webView.tick();
        }
    }

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 20 || height <= 20) return;
        AeroPalette p = g.palette();
        ReaderPrefs.PaperTheme theme = ReaderPrefs.paperTheme();
        boolean follow = theme == ReaderPrefs.PaperTheme.FOLLOW_THEME;
        int bg = follow ? (0xFF000000 | (p.backdropTop() & 0x00FFFFFF))
                : (0xFF000000 | (theme.backgroundArgb & 0x00FFFFFF));
        int fg = follow ? p.textPrimary() : theme.textArgb;
        int sub = follow ? p.textSecondary() : theme.subtleArgb;
        int hdrBg = 0xFF000000 | AeroPalette.mixRgb(bg, Ui.barBg(p), 0.30f);

        g.raw().fill(x, y, x + width, y + height, bg);

        // 顶栏
        Ui.rect(g, x, y, width, HEADER_H, hdrBg);
        Ui.hline(g, x, y + HEADER_H - 1, width, Ui.hair(p));
        backBtn.render(g);
        if (webViewSupported && statusText.isEmpty()) {
            modeBtn.active(webMode);
            modeBtn.render(g);
        }
        refreshBtn.render(g);
        if (hasExternalUrl()) browserBtn.render(g);

        int titleLeft = backBtn.x() + backBtn.width() + 2;
        int titleRight = (webViewSupported && statusText.isEmpty() ? modeBtn.x() : refreshBtn.x()) - 3;
        if (titleRight > titleLeft + 10) {
            Ui.text(g, Ui.fit(g, article.title(), titleRight - titleLeft),
                    titleLeft, y + (HEADER_H - Ui.LINE_H) / 2, fg);
        }

        // 正文区 / 嵌入式 WebView
        int top = contentTop();
        int bottom = contentBottom();
        int viewH = Math.max(10, bottom - top);
        if (!statusText.isEmpty()) {
            Ui.textCenter(g, statusText, x + width / 2, top + viewH / 2 - 8, sub);
            if (failed) retryBtn.render(g);
        } else if (webMode && webView != null) {
            if (webView.x() != x || webView.y() != top || webView.width() != width || webView.height() != viewH) {
                webView.layout(x, top, width, viewH);
            }
            webView.render(g);
        } else {
            Font font = Minecraft.getInstance().font;
            ensureLayout(font);
            float maxS = maxScroll();
            if (scroll.target() > maxS) scroll.setTarget(maxS);
            float curScroll = scroll.update(g.deltaSeconds());

            int tw = textAreaWidth();
            int tx = x + (width - tw) / 2;
            int step = lineStep();

            g.clipped(x, top, width, viewH, () -> {
                int cy = top + 5 - Math.round(curScroll);
                for (String tl : Ui.wrap(article.title(), tw, 2)) {
                    if (cy + Ui.LINE_H >= top && cy <= bottom) {
                        Ui.bold(g, tl, tx, cy, fg);
                    }
                    cy += 11;
                }
                String meta = article.sourceName();
                if (!article.pubDate().isBlank()) {
                    meta = meta.isBlank() ? article.pubDate() : meta + " · " + article.pubDate();
                }
                if (!meta.isBlank()) {
                    if (cy + Ui.LINE_H >= top && cy <= bottom) {
                        Ui.text(g, Ui.fit(g, meta, tw), tx, cy, sub);
                    }
                    cy += 11;
                }
                if (cy >= top && cy <= bottom) {
                    Ui.hline(g, tx, cy, tw, AeroPalette.withAlpha(sub, 0x40));
                }
                cy += 5;

                for (FormattedCharSequence seq : lines) {
                    if (cy + step >= top && cy <= bottom) {
                        ReaderPlatform.get().drawFormatted(font, g.raw(), seq, tx, cy, fg);
                    }
                    cy += step;
                    if (cy > bottom + step) break;
                }
            });

            if (maxS > 1f) {
                float frac = Ui.clamp01(curScroll / maxS);
                int barH = Math.max(12, Math.round(viewH * (viewH / (float) (viewH + maxS))));
                int barY = top + Math.round(frac * (viewH - barH));
                g.fillRounded(x + width - 3, barY, 2, barH, 1, AeroPalette.withAlpha(sub, 0x70));
            }
        }

        // 底部发现源一键导入条
        if (!detectedLinks.isEmpty()) {
            int barY = y + height - IMPORT_BAR_H;
            Ui.rect(g, x, barY, width, IMPORT_BAR_H, hdrBg);
            Ui.hline(g, x, barY, width, Ui.hair(p));
            importLinksBtn.render(g);
        }
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (!visible || !enabled) return false;
        if (backBtn.contains(mx, my) && backBtn.mouseClicked(mx, my, button)) return true;
        if (webViewSupported && statusText.isEmpty() && modeBtn.contains(mx, my) && modeBtn.mouseClicked(mx, my, button)) return true;
        if (refreshBtn.contains(mx, my) && refreshBtn.mouseClicked(mx, my, button)) return true;
        if (hasExternalUrl() && browserBtn.contains(mx, my) && browserBtn.mouseClicked(mx, my, button)) return true;
        if (!detectedLinks.isEmpty() && importLinksBtn.contains(mx, my)
                && importLinksBtn.mouseClicked(mx, my, button)) return true;
        if (failed && retryBtn.contains(mx, my) && retryBtn.mouseClicked(mx, my, button)) return true;

        if (webMode && webView != null && statusText.isEmpty()) {
            return webView.mouseClicked(mx, my, button);
        }
        if (button == ModernWidget.BUTTON_LEFT && my >= contentTop() && my < contentBottom()) {
            dragging = true;
            dragLastY = my;
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (webMode && webView != null && statusText.isEmpty()) {
            return webView.mouseDragged(mx, my, button, dx, dy);
        }
        if (!dragging) return false;
        float delta = (float) (dragLastY - my);
        dragLastY = my;
        float next = Math.max(0f, Math.min(maxScroll(), scroll.value() + delta));
        scroll.snap(next);
        return true;
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        dragging = false;
        boolean r = false;
        r |= backBtn.mouseReleased(mx, my, button);
        r |= modeBtn.mouseReleased(mx, my, button);
        r |= refreshBtn.mouseReleased(mx, my, button);
        if (hasExternalUrl()) r |= browserBtn.mouseReleased(mx, my, button);
        if (!detectedLinks.isEmpty()) r |= importLinksBtn.mouseReleased(mx, my, button);
        if (failed) r |= retryBtn.mouseReleased(mx, my, button);
        if (webMode && webView != null) r |= webView.mouseReleased(mx, my, button);
        return r;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        if (my < contentTop() || my >= contentBottom()) return false;
        if (webMode && webView != null && statusText.isEmpty()) {
            return webView.mouseScrolled(mx, my, sx, sy);
        }
        float next = Math.max(0f, Math.min(maxScroll(), scroll.target() - (float) (sy * 24)));
        scroll.setTarget(next);
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return webMode && webView != null && webView.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(int codePoint, int modifiers) {
        return webMode && webView != null && webView.charTyped(codePoint, modifiers);
    }

    @Override
    public boolean focusable() {
        return webMode && webView != null && webView.focusable();
    }

    @Override
    public boolean capturesKeyboard() {
        return webMode && webView != null && webView.capturesKeyboard();
    }

    @Override
    public void onFocusChanged(boolean focused) {
        super.onFocusChanged(focused);
        if (webView != null) webView.onFocusChanged(focused);
    }

    void pageScroll(int direction) {
        int step = Math.max(30, (contentBottom() - contentTop()) - 18);
        float next = Math.max(0f, Math.min(maxScroll(), scroll.target() + direction * step));
        scroll.setTarget(next);
    }

    @Override
    public void onInputCancelled() {
        dragging = false;
        backBtn.onInputCancelled();
        modeBtn.onInputCancelled();
        refreshBtn.onInputCancelled();
        browserBtn.onInputCancelled();
        retryBtn.onInputCancelled();
        importLinksBtn.onInputCancelled();
        if (webView != null) webView.onInputCancelled();
    }
}
