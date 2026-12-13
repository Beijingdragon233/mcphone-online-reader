package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.data.OnlineHttpClient;
import com.mcphone.addon.onlinereader.data.SourceDiagnostics;
import com.mcphone.addon.onlinereader.data.rss.LegadoImportLink;
import com.mcphone.addon.onlinereader.data.rss.RssArticle;
import com.mcphone.addon.onlinereader.data.rss.RssFeedCache;
import com.mcphone.addon.onlinereader.data.rss.RssFeedFetcher;
import com.mcphone.addon.onlinereader.data.rss.RssSource;
import com.mcphone.addon.onlinereader.data.rss.RssSourceLibrary;
import com.mcphone.modernui.api.component.AeroTextField;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 双形态「订阅」标签页：
 * <ul>
 *   <li><b>手机竖屏</b>：源列表 ↔ 文章流两级视图切换（返回键退回源列表），支持过滤、网络导入、本地扫描、源管理抽屉；</li>
 *   <li><b>平板横屏</b>：左侧 Master 订阅源列表 + 右侧 Detail 分类文章流（单页网页源展示快速打开卡片）。</li>
 * </ul>
 */
final class RssTab extends TabPage {

    private String query = "";
    private List<RssSourceLibrary.Entry> filteredSources = List.of();
    private int totalSources;

    private String selectedKey;
    private RssSource activeSource;
    /** 手机竖屏下是否已进入选中订阅源的文章流视图。 */
    private boolean phoneFeedOpen;

    private List<RssSource.SortEntry> sorts = List.of();
    private int selectedSortIndex;
    private List<RssArticle> articles = List.of();
    private boolean loadingFeed;
    private String feedError = "";
    private int loadGen;

    private final AeroTextField filterField;
    private final Widgets.IconBtn urlImportBtn;
    private final Widgets.IconBtn scanImportBtn;
    private final Widgets.IconBtn refreshBtn;
    private final List<Widgets.IconBtn> sourceActions = new ArrayList<>();

    private final Widgets.IconBtn feedBackBtn;
    private final Widgets.IconBtn feedRefreshBtn;
    private final Widgets.IconBtn feedBrowserBtn;
    private final Widgets.IconBtn feedManageBtn;

    private final RssSourceListWidget sourceList;
    private final ArticleListWidget articleList;
    private final SingleUrlPanel singleUrlPanel;
    private final EmptyState empty;

    /** 单页网页订阅源的内嵌 Chromium WebView（仅在选中 singleUrl 源且浏览器内核可用时懒创建）。 */
    private EmbeddedWebViewWidget singleUrlWebView;
    private String singleUrlLoaded = "";

    private int masterX, masterY, masterW, masterH;
    private int detailX, detailY, detailW, detailH;
    private int sortBarX, sortBarY, sortBarW, sortBarH;
    private final List<int[]> sortPillRects = new ArrayList<>();

    RssTab(OnlineReaderPage page) {
        super(page);

        this.filterField = new AeroTextField(tr("mcphoneonlinereader.rss.filter_hint", "过滤订阅源名或网址…"))
                .maxLength(48)
                .clearable(true)
                .onChanged(q -> {
                    query = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
                    rebuild();
                });

        this.urlImportBtn = new Widgets.IconBtn(Glyph.LINK,
                () -> page.openUrlImportSheet(LegadoImportLink.Kind.RSS_SOURCE));
        this.scanImportBtn = new Widgets.IconBtn(Glyph.IMPORT, page::scanAndImportRssSources);
        this.refreshBtn = new Widgets.IconBtn(Glyph.REFRESH, this::refreshWithToast);
        sourceActions.add(urlImportBtn);
        sourceActions.add(scanImportBtn);
        sourceActions.add(refreshBtn);

        this.feedBackBtn = new Widgets.IconBtn(Glyph.BACK, () -> {
            if (singleUrlWebView != null && singleUrlWebView.canGoBack()) {
                singleUrlWebView.goBack();
                return;
            }
            phoneFeedOpen = false;
            disposeSingleUrlWebView();
            relayoutCurrent();
        });
        this.feedRefreshBtn = new Widgets.IconBtn(Glyph.REFRESH, () -> {
            if (activeSource == null) return;
            if (activeSource.singleUrl() && singleUrlWebView != null) {
                singleUrlWebView.reload();
            } else if (sorts.isEmpty()) {
                loadSourceWithSorts(activeSource, true);
            } else {
                loadFeed(activeSource, currentSortUrl(), true);
            }
        });
        this.feedBrowserBtn = new Widgets.IconBtn(Glyph.LINK, () -> {
            if (activeSource == null) return;
            String target = activeSource.url();
            if (activeSource.singleUrl() && singleUrlWebView != null) {
                String cur = singleUrlWebView.currentUrl();
                if (cur != null && (cur.startsWith("http://") || cur.startsWith("https://"))) {
                    target = cur;
                }
            }
            page.openWebUrl(target);
        });
        this.feedManageBtn = new Widgets.IconBtn(Glyph.MORE, () -> {
            RssSourceLibrary.Entry entry = findEntry(selectedKey);
            if (entry != null) openSourceSheet(entry);
        });

        this.sourceList = new RssSourceListWidget();
        this.articleList = new ArticleListWidget();
        this.singleUrlPanel = new SingleUrlPanel();
        this.empty = new EmptyState(EmptyState.Art.RSS,
                () -> tr("mcphoneonlinereader.rss.empty_title", "暂无订阅源"),
                () -> tr("mcphoneonlinereader.rss.empty_hint", "粘贴 Legado 订阅源 JSON / RSS 链接，或放入 config/mcphone-online-reader/rss/"))
                .action(new Widgets.Btn(() -> tr("mcphoneonlinereader.import.url_short", "网络导入"),
                        () -> page.openUrlImportSheet(LegadoImportLink.Kind.RSS_SOURCE))
                        .style(Widgets.Btn.Style.FILLED).glyph(Glyph.LINK))
                .action(new Widgets.Btn(() -> tr("mcphoneonlinereader.page.scan_sources_short", "导入"),
                        page::scanAndImportRssSources)
                        .style(Widgets.Btn.Style.TONAL).glyph(Glyph.IMPORT));
    }

    private static String tr(String key, String fallback, Object... args) {
        return ModernI18n.tr(key, fallback, args);
    }

    @Override
    String title() {
        return tr("mcphoneonlinereader.page.rss", "订阅");
    }

    @Override
    String chip() {
        return totalSources <= 0 ? null : String.valueOf(totalSources);
    }

    @Override
    void onShown() {
        rebuild();
    }

    @Override
    void onHidden() {
        disposeSingleUrlWebView();
    }

    @Override
    void refresh() {
        rebuild();
    }

    @Override
    boolean handleBack() {
        if (!tablet && phoneFeedOpen) {
            if (singleUrlWebView != null && singleUrlWebView.canGoBack()) {
                singleUrlWebView.goBack();
                return true;
            }
            phoneFeedOpen = false;
            disposeSingleUrlWebView();
            relayoutCurrent();
            return true;
        }
        if (tablet && activeSource != null && activeSource.singleUrl()
                && singleUrlWebView != null && singleUrlWebView.canGoBack()) {
            singleUrlWebView.goBack();
            return true;
        }
        return false;
    }

    private void disposeSingleUrlWebView() {
        if (singleUrlWebView != null) {
            singleUrlWebView.close();
            singleUrlWebView = null;
        }
        singleUrlLoaded = "";
    }

    private boolean isEmbeddedSingleUrlActive() {
        return activeSource != null && activeSource.singleUrl()
                && EmbeddedWebViewWidget.isSupported()
                && (tablet || phoneFeedOpen);
    }

    private void ensureSingleUrlWebView(String url) {
        if (url == null || url.isBlank() || !EmbeddedWebViewWidget.isSupported()) {
            disposeSingleUrlWebView();
            return;
        }
        if (singleUrlWebView == null) {
            singleUrlWebView = new EmbeddedWebViewWidget()
                    .mobileMode(true)
                    .recycleOnClose(true)
                    .navigationInterceptor(target -> {
                        if (target == null) return false;
                        String lower = target.trim().toLowerCase(Locale.ROOT);
                        if (lower.startsWith("legado://")) {
                            Minecraft.getInstance().execute(() -> {
                                if (!page.isClosed()) {
                                    page.executeUrlImport(target.trim(), LegadoImportLink.Kind.AUTO);
                                }
                            });
                            return true;
                        }
                        if (lower.startsWith("yuedu://opapp/")) {
                            String raw = target.trim().substring("yuedu://opapp/".length()).trim();
                            if (!raw.isBlank()) {
                                Minecraft.getInstance().execute(() -> {
                                    if (!page.isClosed()) page.openWebUrl(raw);
                                });
                            }
                            return true;
                        }
                        return false;
                    });
            singleUrlLoaded = url;
            singleUrlWebView.loadUrl(url);
        } else if (!url.equals(singleUrlLoaded)) {
            singleUrlLoaded = url;
            singleUrlWebView.loadUrl(url);
        }
    }

    void rebuild() {
        List<RssSourceLibrary.Entry> all = RssSourceLibrary.all();
        totalSources = all.size();
        List<RssSourceLibrary.Entry> filtered = new ArrayList<>();
        for (RssSourceLibrary.Entry e : all) {
            if (!query.isEmpty()) {
                boolean match = e.source.name().toLowerCase(Locale.ROOT).contains(query)
                        || e.source.url().toLowerCase(Locale.ROOT).contains(query)
                        || e.source.group().toLowerCase(Locale.ROOT).contains(query);
                if (!match) continue;
            }
            filtered.add(e);
        }
        filteredSources = List.copyOf(filtered);
        sourceList.clampAfterDataChange();

        RssSourceLibrary.Entry matched = findEntry(selectedKey);
        if (matched == null && !filteredSources.isEmpty()) {
            matched = filteredSources.get(0);
            selectedKey = matched.source.sourceKey();
            if (tablet) {
                selectSource(matched, false);
            }
        } else if (matched == null) {
            selectedKey = null;
            activeSource = null;
            phoneFeedOpen = false;
            disposeSingleUrlWebView();
            sorts = List.of();
            articles = List.of();
            feedError = "";
            loadingFeed = false;
        }
        relayoutCurrent();
    }

    private RssSourceLibrary.Entry findEntry(String key) {
        if (key == null) return null;
        for (RssSourceLibrary.Entry e : RssSourceLibrary.all()) {
            if (e.source.sourceKey().equals(key)) return e;
        }
        return null;
    }

    private void refreshWithToast() {
        RssFeedCache.clearAll();
        RssSourceLibrary.refresh();
        rebuild();
        if (activeSource != null && !activeSource.singleUrl() && (tablet || phoneFeedOpen)) {
            loadSourceWithSorts(activeSource, true);
        }
        page.showToast(tr("mcphoneonlinereader.rss.refreshed", "订阅源已刷新"));
    }

    private void onSourceTap(RssSourceLibrary.Entry entry) {
        filterField.onFocusChanged(false);
        selectSource(entry, true);
    }

    private void selectSource(RssSourceLibrary.Entry entry, boolean userTriggered) {
        if (entry == null) return;
        selectedKey = entry.source.sourceKey();
        activeSource = entry.source;
        selectedSortIndex = 0;
        sorts = List.of();

        if (entry.source.singleUrl()) {
            articles = List.of();
            feedError = "";
            loadingFeed = false;
            if (EmbeddedWebViewWidget.isSupported()) {
                if (!tablet && userTriggered) {
                    phoneFeedOpen = true;
                }
                if (tablet || phoneFeedOpen) {
                    ensureSingleUrlWebView(entry.source.url());
                }
            } else if (!tablet && userTriggered) {
                page.openWebUrl(entry.source.url());
            }
            relayoutCurrent();
            return;
        }

        disposeSingleUrlWebView();
        if (!tablet && userTriggered) {
            phoneFeedOpen = true;
        }
        relayoutCurrent();
        loadSourceWithSorts(entry.source, false);
    }

    private String currentSortUrl() {
        if (selectedSortIndex >= 0 && selectedSortIndex < sorts.size()) {
            return sorts.get(selectedSortIndex).url();
        }
        return activeSource != null ? activeSource.url() : "";
    }

    private void loadSourceWithSorts(RssSource source, boolean forceRefresh) {
        if (source == null) return;
        String srcKey = source.sourceKey();
        if (forceRefresh) {
            RssFeedCache.invalidateSource(srcKey);
        } else {
            List<RssSource.SortEntry> cachedSorts = RssFeedCache.getSorts(srcKey);
            if (cachedSorts != null) {
                sorts = cachedSorts;
                selectedSortIndex = 0;
                String targetUrl = !cachedSorts.isEmpty() ? cachedSorts.get(0).url() : source.url();
                List<RssArticle> cachedArticles = RssFeedCache.getArticles(srcKey, targetUrl);
                if (cachedArticles != null) {
                    ++loadGen;
                    articles = cachedArticles;
                    loadingFeed = false;
                    feedError = cachedArticles.isEmpty()
                            ? tr("mcphoneonlinereader.rss.empty_articles", "暂无可展示的文章") : "";
                    articleList.clampAfterDataChange();
                    relayoutCurrent();
                    prefetchAdjacentSorts(source, cachedSorts, 0);
                    return;
                }
                relayoutCurrent();
                loadFeed(source, targetUrl, false);
                return;
            }
        }

        int run = ++loadGen;
        loadingFeed = true;
        feedError = "";
        articles = List.of();
        articleList.clampAfterDataChange();

        OnlineHttpClient.ioExecutor().execute(() -> {
            try {
                var ctx = RssFeedFetcher.contextFor(source, source.url(),
                        msg -> Minecraft.getInstance().execute(() -> page.showToast(msg, 2.0f)));
                List<RssSource.SortEntry> resolvedSorts = source.resolveSorts(ctx);
                RssFeedCache.putSorts(srcKey, resolvedSorts);
                String targetUrl = !resolvedSorts.isEmpty() ? resolvedSorts.get(0).url() : source.url();
                List<RssArticle> list = RssFeedFetcher.fetchArticles(source, targetUrl,
                        msg -> Minecraft.getInstance().execute(() -> page.showToast(msg, 2.0f)));
                RssFeedCache.putArticles(srcKey, targetUrl, list);
                Minecraft.getInstance().execute(() -> {
                    if (page.isClosed() || run != loadGen) return;
                    sorts = resolvedSorts;
                    selectedSortIndex = 0;
                    articles = list;
                    loadingFeed = false;
                    feedError = list.isEmpty() ? tr("mcphoneonlinereader.rss.empty_articles", "暂无可展示的文章") : "";
                    articleList.clampAfterDataChange();
                    relayoutCurrent();
                    prefetchAdjacentSorts(source, resolvedSorts, 0);
                });
            } catch (Throwable t) {
                String reason = SourceDiagnostics.shortReason(t);
                OnlineReaderAddon.warn("拉取订阅源失败 {} ({}): {}", source.name(), reason, t.toString());
                Minecraft.getInstance().execute(() -> {
                    if (page.isClosed() || run != loadGen) return;
                    loadingFeed = false;
                    articles = List.of();
                    feedError = tr("mcphoneonlinereader.diag.failed_with_reason", "加载失败：%s", reason);
                    articleList.clampAfterDataChange();
                });
            }
        });
    }

    private void loadFeed(RssSource source, String targetUrl, boolean forceRefresh) {
        if (source == null) return;
        String srcKey = source.sourceKey();
        if (forceRefresh) {
            RssFeedCache.invalidateArticles(srcKey, targetUrl);
        } else {
            List<RssArticle> cached = RssFeedCache.getArticles(srcKey, targetUrl);
            if (cached != null) {
                ++loadGen;
                articles = cached;
                loadingFeed = false;
                feedError = cached.isEmpty()
                        ? tr("mcphoneonlinereader.rss.empty_articles", "暂无可展示的文章") : "";
                articleList.clampAfterDataChange();
                relayoutCurrent();
                prefetchAdjacentSorts(source, sorts, selectedSortIndex);
                return;
            }
        }

        int run = ++loadGen;
        loadingFeed = true;
        feedError = "";
        articles = List.of();
        articleList.clampAfterDataChange();

        OnlineHttpClient.ioExecutor().execute(() -> {
            try {
                List<RssArticle> list = RssFeedFetcher.fetchArticles(source, targetUrl,
                        msg -> Minecraft.getInstance().execute(() -> page.showToast(msg, 2.0f)));
                RssFeedCache.putArticles(srcKey, targetUrl, list);
                Minecraft.getInstance().execute(() -> {
                    if (page.isClosed() || run != loadGen) return;
                    articles = list;
                    loadingFeed = false;
                    feedError = list.isEmpty() ? tr("mcphoneonlinereader.rss.empty_articles", "暂无可展示的文章") : "";
                    articleList.clampAfterDataChange();
                    relayoutCurrent();
                    prefetchAdjacentSorts(source, sorts, selectedSortIndex);
                });
            } catch (Throwable t) {
                String reason = SourceDiagnostics.shortReason(t);
                OnlineReaderAddon.warn("拉取订阅分类失败 {} ({}): {}", targetUrl, reason, t.toString());
                Minecraft.getInstance().execute(() -> {
                    if (page.isClosed() || run != loadGen) return;
                    loadingFeed = false;
                    articles = List.of();
                    feedError = tr("mcphoneonlinereader.diag.failed_with_reason", "加载失败：%s", reason);
                    articleList.clampAfterDataChange();
                });
            }
        });
    }

    /** 静默后台预取当前分类之后的最多 3 个邻近分类，切换分类胶囊时实现 0ms 秒开。 */
    private void prefetchAdjacentSorts(RssSource source, List<RssSource.SortEntry> sortList, int activeIdx) {
        if (source == null || sortList == null || sortList.size() <= 1) return;
        String srcKey = source.sourceKey();
        int scheduled = 0;
        for (int offset = 1; offset <= 3 && scheduled < 3; offset++) {
            int idx = activeIdx + offset;
            if (idx < 0 || idx >= sortList.size()) continue;
            String url = sortList.get(idx).url();
            if (url == null || url.isBlank()) continue;
            if (!RssFeedCache.tryBeginPrefetch(srcKey, url)) continue;
            scheduled++;
            OnlineHttpClient.ioExecutor().execute(() -> {
                try {
                    if (page.isClosed()) return;
                    List<RssArticle> list = RssFeedFetcher.fetchArticles(source, url, null);
                    if (!list.isEmpty()) {
                        RssFeedCache.putArticles(srcKey, url, list);
                    }
                } catch (Throwable ignored) {
                } finally {
                    RssFeedCache.endPrefetch(srcKey, url);
                }
            });
        }
    }

    private String currentSortName() {
        if (selectedSortIndex >= 0 && selectedSortIndex < sorts.size()) {
            return sorts.get(selectedSortIndex).name();
        }
        return "";
    }

    private void onArticleTap(RssArticle art) {
        if (art == null) return;
        if (art.isLegadoImport() || art.isDirectJsonLink()) {
            page.executeUrlImport(art.link(), LegadoImportLink.Kind.AUTO);
            return;
        }
        page.openRssArticle(activeSource, art, currentSortName());
    }

    private void openSourceSheet(RssSourceLibrary.Entry entry) {
        final Overlays.Sheet[] ref = new Overlays.Sheet[1];
        RssSourceSheet content = new RssSourceSheet(entry,
                () -> {
                    if (ref[0] != null) ref[0].dismiss();
                    page.openWebUrl(entry.source.url());
                },
                () -> {
                    if (ref[0] != null) ref[0].dismiss();
                    boolean next = !entry.enabled;
                    RssSourceLibrary.setEnabled(entry.source.sourceKey(), next);
                    rebuild();
                    page.showToast(next
                            ? tr("mcphoneonlinereader.page.source_toggled_on", "已启用：%s", entry.source.name())
                            : tr("mcphoneonlinereader.page.source_toggled_off", "已停用：%s", entry.source.name()));
                },
                () -> {
                    if (ref[0] != null) ref[0].dismiss();
                    page.confirmDeleteRssSource(entry);
                });
        ref[0] = new Overlays.Sheet(content);
        page.showOverlay(ref[0]);
    }

    private void relayoutCurrent() {
        if (width > 0 && height > 0) {
            layout(x, y, width, height);
        }
    }

    // ------------------------------------------------------------------
    // 布局
    // ------------------------------------------------------------------

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        if (!tablet) {
            if (phoneFeedOpen && activeSource != null) {
                int barY = y + (PHONE_BAR_H - Widgets.IconBtn.SIZE) / 2;
                feedBackBtn.layout(x + 3, barY, Widgets.IconBtn.SIZE, Widgets.IconBtn.SIZE);
                List<Widgets.IconBtn> rightActs = List.of(feedRefreshBtn, feedBrowserBtn, feedManageBtn);
                layoutActions(rightActs, x + width - 3, y, PHONE_BAR_H);

                int top = y + PHONE_BAR_H;
                if (activeSource.singleUrl() && EmbeddedWebViewWidget.isSupported()) {
                    sortBarW = 0;
                    sortBarH = 0;
                    ensureSingleUrlWebView(activeSource.url());
                    if (singleUrlWebView != null) {
                        singleUrlWebView.layout(x, top, Math.max(20, width), Math.max(0, y + height - top));
                    }
                    return;
                }
                if (sorts.size() > 1) {
                    sortBarX = x + 5;
                    sortBarY = top + 1;
                    sortBarW = Math.max(20, width - 10);
                    sortBarH = 15;
                    top += sortBarH + 3;
                } else {
                    sortBarW = 0;
                    sortBarH = 0;
                }
                articleList.layout(x + 4, top, Math.max(20, width - 8), Math.max(0, y + height - top));
                return;
            }

            layoutActions(sourceActions, x + width - 4, y, PHONE_BAR_H);
            int fy = y + PHONE_BAR_H + 1;
            filterField.layout(x + 6, fy, Math.max(24, width - 12), 16);
            int ly = fy + 18;
            sourceList.layout(x + 5, ly, Math.max(20, width - 10), Math.max(0, y + height - ly));
            empty.layout(x, y + PHONE_BAR_H, width, Math.max(0, y + height - (y + PHONE_BAR_H)));
            return;
        }

        // 平板双栏
        int ty = y + 3;
        layoutActions(sourceActions, x + width - 5, ty, Widgets.IconBtn.SIZE);
        int actionsLeft = x + width - 5 - sourceActions.size() * (Widgets.IconBtn.SIZE + 1);
        int tx = x + 7;
        int fx = tx + Ui.boldWidth(title()) + 8;
        filterField.layout(fx, ty, Math.max(36, actionsLeft - 4 - fx), 16);

        int py = ty + TABLET_BAR_H + 2;
        int ph = Math.max(0, y + height - 3 - py);
        int avail = width - 6 - 3;
        int mw = Ui.clamp(Math.round(avail * 0.42f), 68, 108);
        int dw = Math.max(50, avail - mw);
        masterX = x + 3;
        masterY = py;
        masterW = mw;
        masterH = ph;
        detailX = masterX + mw + 3;
        detailY = py;
        detailW = dw;
        detailH = ph;

        sourceList.layout(masterX + 3, py + 3, Math.max(20, mw - 6), Math.max(0, ph - 6));
        empty.layout(x + 3, py, width - 6, ph);

        // 右侧详情顶栏与内容
        int dBarH = 18;
        List<Widgets.IconBtn> dActs = List.of(feedRefreshBtn, feedBrowserBtn, feedManageBtn);
        layoutActions(dActs, detailX + detailW - 4, detailY + 2, dBarH);
        int contentTop = detailY + dBarH + 3;
        if (activeSource != null && !activeSource.singleUrl() && sorts.size() > 1) {
            sortBarX = detailX + 5;
            sortBarY = contentTop;
            sortBarW = Math.max(20, detailW - 10);
            sortBarH = 15;
            contentTop += sortBarH + 3;
        } else {
            sortBarW = 0;
            sortBarH = 0;
        }
        articleList.layout(detailX + 4, contentTop, Math.max(20, detailW - 8),
                Math.max(0, detailY + detailH - 3 - contentTop));
        singleUrlPanel.layout(detailX + 6, contentTop + 2, Math.max(20, detailW - 12),
                Math.max(0, detailY + detailH - 6 - contentTop));
        if (activeSource != null && activeSource.singleUrl() && EmbeddedWebViewWidget.isSupported()) {
            ensureSingleUrlWebView(activeSource.url());
            if (singleUrlWebView != null) {
                singleUrlWebView.layout(detailX + 2, contentTop, Math.max(20, detailW - 4),
                        Math.max(0, detailY + detailH - 2 - contentTop));
            }
        }
    }

    // ------------------------------------------------------------------
    // 绘制
    // ------------------------------------------------------------------

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 20 || height <= 20) return;
        AeroPalette p = g.palette();
        boolean isEmpty = totalSources == 0;

        if (!tablet) {
            if (phoneFeedOpen && activeSource != null) {
                feedBackBtn.render(g);
                feedRefreshBtn.render(g);
                feedBrowserBtn.render(g);
                feedManageBtn.render(g);
                int tl = feedBackBtn.x() + feedBackBtn.width() + 2;
                int tr = feedRefreshBtn.x() - 3;
                if (tr > tl + 10) {
                    Ui.bold(g, Ui.fit(g, activeSource.name(), tr - tl),
                            tl, y + (PHONE_BAR_H - Ui.LINE_H) / 2, p.textPrimary());
                }
                if (isEmbeddedSingleUrlActive() && singleUrlWebView != null) {
                    singleUrlWebView.render(g);
                } else {
                    if (sortBarW > 0) renderSortBar(g);
                    articleList.render(g);
                }
                return;
            }

            int rightLimit = sourceActions.isEmpty() ? x + width - 4 : sourceActions.get(0).x();
            drawPhoneBar(g, rightLimit);
            for (Widgets.IconBtn b : sourceActions) b.render(g);
            if (isEmpty) {
                empty.render(g);
                return;
            }
            filterField.render(g);
            sourceList.render(g);
            return;
        }

        // 平板
        Ui.bold(g, title(), x + 7, y + 3 + (Widgets.IconBtn.SIZE - Ui.LINE_H) / 2 + 1, p.textPrimary());
        for (Widgets.IconBtn b : sourceActions) b.render(g);
        if (isEmpty) {
            empty.render(g);
            return;
        }
        filterField.render(g);
        g.fillRounded(masterX, masterY, masterW, masterH, 8, Ui.surface(p));
        sourceList.render(g);

        g.fillRounded(detailX, detailY, detailW, detailH, 8, Ui.surface(p));
        if (activeSource == null) {
            Ui.textCenter(g, tr("mcphoneonlinereader.rss.select_hint", "在左侧点选订阅源"),
                    detailX + detailW / 2, detailY + detailH / 2 - 4, p.textSecondary());
            return;
        }

        feedRefreshBtn.render(g);
        feedBrowserBtn.render(g);
        feedManageBtn.render(g);
        int tl = detailX + 7;
        int tr = feedRefreshBtn.x() - 3;
        if (tr > tl + 10) {
            Ui.bold(g, Ui.fit(g, activeSource.name(), tr - tl), tl, detailY + 6, p.textPrimary());
        }
        Ui.hline(g, detailX + 5, detailY + 20, detailW - 10, AeroPalette.scaleAlpha(Ui.hair(p), 0.6f));

        if (activeSource.singleUrl()) {
            if (isEmbeddedSingleUrlActive() && singleUrlWebView != null) {
                singleUrlWebView.render(g);
            } else {
                singleUrlPanel.render(g);
            }
        } else {
            if (sortBarW > 0) renderSortBar(g);
            articleList.render(g);
        }
    }

    private void renderSortBar(AeroGraphics g) {
        AeroPalette p = g.palette();
        sortPillRects.clear();
        int cx = sortBarX;
        int rightMax = sortBarX + sortBarW;
        for (int i = 0; i < sorts.size(); i++) {
            String name = sorts.get(i).name();
            int pw = Math.min(64, Ui.tw(name) + 10);
            if (cx + pw > rightMax) break;
            boolean active = i == selectedSortIndex;
            boolean hov = g.hovered(cx, sortBarY, pw, sortBarH);
            int bg = active ? Ui.tonalStrong(p) : (hov ? Ui.hover(p) : Ui.surfaceHi(p));
            int fg = active ? p.accentColor() : p.textSecondary();
            g.fillRounded(cx, sortBarY, pw, sortBarH, sortBarH / 2, bg);
            Ui.textCenter(g, Ui.fit(g, name, pw - 6), cx + pw / 2, sortBarY + (sortBarH - Ui.LINE_H) / 2, fg);
            sortPillRects.add(new int[]{cx, sortBarY, pw, sortBarH, i});
            cx += pw + 3;
        }
    }

    // ------------------------------------------------------------------
    // 输入
    // ------------------------------------------------------------------

    @Override
    public void tick() {
        filterField.tick();
        if (isEmbeddedSingleUrlActive() && singleUrlWebView != null) {
            singleUrlWebView.tick();
        }
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (!visible || !enabled) return false;
        if (!tablet && phoneFeedOpen && activeSource != null) {
            if (feedBackBtn.contains(mx, my) && feedBackBtn.mouseClicked(mx, my, button)) return true;
            if (feedRefreshBtn.contains(mx, my) && feedRefreshBtn.mouseClicked(mx, my, button)) return true;
            if (feedBrowserBtn.contains(mx, my) && feedBrowserBtn.mouseClicked(mx, my, button)) return true;
            if (feedManageBtn.contains(mx, my) && feedManageBtn.mouseClicked(mx, my, button)) return true;
            if (isEmbeddedSingleUrlActive() && singleUrlWebView != null) {
                return singleUrlWebView.mouseClicked(mx, my, button);
            }
            if (clickSortBar(mx, my, button)) return true;
            return articleList.contains(mx, my) && articleList.mouseClicked(mx, my, button);
        }

        for (Widgets.IconBtn b : sourceActions) if (b.contains(mx, my) && b.mouseClicked(mx, my, button)) return true;
        if (totalSources == 0) return empty.mouseClicked(mx, my, button);
        if (clickField(filterField, mx, my, button)) {
            if (singleUrlWebView != null) singleUrlWebView.onFocusChanged(false);
            return true;
        }
        if (sourceList.contains(mx, my) && sourceList.mouseClicked(mx, my, button)) {
            if (singleUrlWebView != null) singleUrlWebView.onFocusChanged(false);
            return true;
        }

        if (tablet && activeSource != null) {
            if (feedRefreshBtn.contains(mx, my) && feedRefreshBtn.mouseClicked(mx, my, button)) return true;
            if (feedBrowserBtn.contains(mx, my) && feedBrowserBtn.mouseClicked(mx, my, button)) return true;
            if (feedManageBtn.contains(mx, my) && feedManageBtn.mouseClicked(mx, my, button)) return true;
            if (activeSource.singleUrl()) {
                if (isEmbeddedSingleUrlActive() && singleUrlWebView != null) {
                    return singleUrlWebView.mouseClicked(mx, my, button);
                }
                return singleUrlPanel.contains(mx, my) && singleUrlPanel.mouseClicked(mx, my, button);
            }
            if (clickSortBar(mx, my, button)) return true;
            return articleList.contains(mx, my) && articleList.mouseClicked(mx, my, button);
        }
        return false;
    }

    private boolean clickSortBar(double mx, double my, int button) {
        if (button != 0 || sortBarW <= 0) return false;
        for (int[] r : sortPillRects) {
            if (mx >= r[0] && mx < r[0] + r[2] && my >= r[1] && my < r[1] + r[3]) {
                int idx = r[4];
                if (idx != selectedSortIndex && activeSource != null) {
                    selectedSortIndex = idx;
                    loadFeed(activeSource, sorts.get(idx).url(), false);
                }
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (isEmbeddedSingleUrlActive() && singleUrlWebView != null && singleUrlWebView.mouseDragged(mx, my, button, dx, dy)) {
            return true;
        }
        if (!tablet && phoneFeedOpen) return articleList.mouseDragged(mx, my, button, dx, dy);
        if (sourceList.mouseDragged(mx, my, button, dx, dy)) return true;
        return tablet && articleList.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        boolean r = false;
        for (Widgets.IconBtn b : sourceActions) r |= b.mouseReleased(mx, my, button);
        r |= feedBackBtn.mouseReleased(mx, my, button);
        r |= feedRefreshBtn.mouseReleased(mx, my, button);
        r |= feedBrowserBtn.mouseReleased(mx, my, button);
        r |= feedManageBtn.mouseReleased(mx, my, button);
        r |= sourceList.mouseReleased(mx, my, button);
        r |= articleList.mouseReleased(mx, my, button);
        r |= singleUrlPanel.mouseReleased(mx, my, button);
        if (singleUrlWebView != null) r |= singleUrlWebView.mouseReleased(mx, my, button);
        r |= empty.mouseReleased(mx, my, button);
        return r;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        if (isEmbeddedSingleUrlActive() && singleUrlWebView != null && singleUrlWebView.contains(mx, my)) {
            return singleUrlWebView.mouseScrolled(mx, my, sx, sy);
        }
        if (!tablet && phoneFeedOpen) return articleList.mouseScrolled(mx, my, sx, sy);
        if (totalSources == 0) return false;
        if (tablet && activeSource != null && !activeSource.singleUrl() && articleList.contains(mx, my)) {
            return articleList.mouseScrolled(mx, my, sx, sy);
        }
        return sourceList.mouseScrolled(mx, my, sx, sy);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (filterField.capturesKeyboard()) return filterField.keyPressed(keyCode, scanCode, modifiers);
        return isEmbeddedSingleUrlActive() && singleUrlWebView != null
                && singleUrlWebView.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(int codePoint, int modifiers) {
        if (filterField.capturesKeyboard()) return filterField.charTyped(codePoint, modifiers);
        return isEmbeddedSingleUrlActive() && singleUrlWebView != null
                && singleUrlWebView.charTyped(codePoint, modifiers);
    }

    @Override
    public boolean focusable() {
        return enabled && (filterField.focusable()
                || (isEmbeddedSingleUrlActive() && singleUrlWebView != null && singleUrlWebView.focusable()));
    }

    @Override
    public boolean capturesKeyboard() {
        return filterField.capturesKeyboard()
                || (isEmbeddedSingleUrlActive() && singleUrlWebView != null && singleUrlWebView.capturesKeyboard());
    }

    @Override
    public void onFocusChanged(boolean focused) {
        super.onFocusChanged(focused);
        if (!focused) {
            filterField.onFocusChanged(false);
            if (singleUrlWebView != null) singleUrlWebView.onFocusChanged(false);
        }
    }

    @Override
    public void onInputCancelled() {
        filterField.onInputCancelled();
        for (Widgets.IconBtn b : sourceActions) b.onInputCancelled();
        feedBackBtn.onInputCancelled();
        feedRefreshBtn.onInputCancelled();
        feedBrowserBtn.onInputCancelled();
        feedManageBtn.onInputCancelled();
        sourceList.onInputCancelled();
        articleList.onInputCancelled();
        singleUrlPanel.onInputCancelled();
        if (singleUrlWebView != null) singleUrlWebView.onInputCancelled();
        empty.onInputCancelled();
    }

    // =========================================================================
    //  内部虚拟化列表与子面板
    // =========================================================================

    private final class RssSourceListWidget extends VList {
        private static final int ROW_H = 26;
        private static final int MORE_ZONE = 18;

        @Override protected int rowHeight() { return ROW_H; }
        @Override protected int rowCount() { return filteredSources.size(); }

        @Override
        protected void drawEmpty(AeroGraphics g) {
            Ui.textCenter(g, tr("mcphoneonlinereader.rss.no_match", "没有匹配的订阅源"),
                    x + width / 2, y + Math.min(height / 2, 30) - 4, g.palette().textSecondary());
        }

        @Override
        protected void drawRow(AeroGraphics g, int index, int rx, int ry, int rw, boolean hov) {
            AeroPalette p = g.palette();
            RssSourceLibrary.Entry entry = filteredSources.get(index);
            RssSource s = entry.source;
            boolean sel = tablet && selectedKey != null && selectedKey.equals(s.sourceKey());
            if (sel) {
                g.fillRounded(rx, ry + 1, rw, ROW_H - 2, 5, Ui.tonal(p));
                Ui.rect(g, rx, ry + 7, 2, ROW_H - 14, p.accentColor());
            } else if (hov) {
                g.fillRounded(rx, ry + 1, rw, ROW_H - 2, 5, Ui.hover(p));
            }

            // 右侧管理点菜单图标
            int moreX = rx + rw - MORE_ZONE + 4;
            Glyph.MORE.draw(g, moreX, ry + (ROW_H - Glyph.S) / 2, p.textSecondary());

            // 可选状态小徽标（单页 / JS）
            String badge = s.singleUrl()
                    ? tr("mcphoneonlinereader.rss.tag_web", "网页")
                    : (s.usesJs() ? "JS" : "");
            int rightLimit = rx + rw - MORE_ZONE;
            if (!badge.isEmpty()) {
                int bw = Ui.tw(badge) + 6;
                int bx = rightLimit - bw - 2;
                if (bx > rx + 36) {
                    g.fillRounded(bx, ry + 3, bw, 10, 4, Ui.tonal(p));
                    Ui.text(g, badge, bx + 3, ry + 4, p.accentColor());
                    rightLimit = bx - 3;
                }
            }

            int tx = rx + 5;
            int nameW = Math.max(12, rightLimit - tx);
            g.drawText(g.ellipsize(s.name(), nameW), tx, ry + 3,
                    entry.enabled ? p.textPrimary() : p.textSecondary());

            SourceDiagnostics.Failure fail = SourceDiagnostics.latestOf(s.sourceKey());
            int subW = Math.max(12, rx + rw - MORE_ZONE - tx - 2);
            if (fail != null) {
                g.fillCircle(tx, ry + 16, 3, Ui.danger(p));
                g.drawText(g.ellipsize(fail.summary(), Math.max(10, subW - 6)), tx + 6, ry + 14, Ui.danger(p));
            } else {
                String sub = s.group().isBlank() ? s.host() : s.group() + " · " + s.host();
                g.drawText(g.ellipsize(sub, subW), tx, ry + 14,
                        AeroPalette.scaleAlpha(p.textSecondary(), 0.8f));
            }

            if (!sel && !hov) {
                Ui.hline(g, tx, ry + ROW_H - 1, Math.max(0, rx + rw - tx), AeroPalette.scaleAlpha(Ui.hair(p), 0.5f));
            }
        }

        @Override
        protected void rowClicked(int index, double mx, double my, int rx, int ry, int rw, int button) {
            if (index < 0 || index >= filteredSources.size()) return;
            RssSourceLibrary.Entry entry = filteredSources.get(index);
            if (button == 0 && mx >= rx + rw - MORE_ZONE) {
                openSourceSheet(entry);
            } else {
                onSourceTap(entry);
            }
        }
    }

    private final class ArticleListWidget extends VList {
        private static final int ROW_H = 29;

        @Override protected int rowHeight() { return ROW_H; }
        @Override protected int rowCount() { return articles.size(); }

        @Override
        protected void drawEmpty(AeroGraphics g) {
            AeroPalette p = g.palette();
            int cx = x + width / 2;
            int cy = y + Math.min(height / 2, 42);
            if (loadingFeed) {
                Ui.loadingDots(g, cx, cy - 8, p.accentColor());
                Ui.textCenter(g, tr("mcphoneonlinereader.page.loading", "正在加载…"), cx, cy + 4, p.textSecondary());
            } else if (!feedError.isEmpty()) {
                int ly = cy - 6;
                for (String line : Ui.wrap(feedError, Math.max(40, width - 12), 3)) {
                    Ui.textCenter(g, line, cx, ly, p.textSecondary());
                    ly += 10;
                }
            }
        }

        @Override
        protected void drawRow(AeroGraphics g, int index, int rx, int ry, int rw, boolean hov) {
            AeroPalette p = g.palette();
            RssArticle art = articles.get(index);
            if (hov) {
                g.fillRounded(rx, ry + 1, rw, ROW_H - 2, 5, Ui.hover(p));
            }

            int rightLimit = rx + rw - 4;
            if (art.isLegadoImport() || art.isDirectJsonLink()) {
                String tag = tr("mcphoneonlinereader.page.scan_sources_short", "导入");
                int bw = Ui.tw(tag) + 6;
                int bx = rightLimit - bw;
                if (bx > rx + 36) {
                    g.fillRounded(bx, ry + 4, bw, 10, 4, Ui.tonalStrong(p));
                    Ui.text(g, tag, bx + 3, ry + 5, p.accentColor());
                    rightLimit = bx - 3;
                }
            }

            int tx = rx + 5;
            Ui.text(g, Ui.fit(g, art.title(), Math.max(12, rightLimit - tx)), tx, ry + 4, p.textPrimary());

            String sub = !art.pubDate().isBlank() ? art.pubDate()
                    : (!art.description().isBlank() ? art.description().replaceAll("<[^>]+>", " ").trim()
                    : Ui.hostOf(art.link()));
            Ui.text(g, Ui.fit(g, sub, Math.max(12, rw - 10)), tx, ry + 16,
                    AeroPalette.scaleAlpha(p.textSecondary(), 0.85f));

            if (!hov) {
                Ui.hline(g, tx, ry + ROW_H - 1, Math.max(0, rw - 6), AeroPalette.scaleAlpha(Ui.hair(p), 0.5f));
            }
        }

        @Override
        protected void rowClicked(int index, double mx, double my, int rx, int ry, int rw, int button) {
            if (index >= 0 && index < articles.size()) {
                onArticleTap(articles.get(index));
            }
        }
    }

    private final class SingleUrlPanel extends AbstractModernWidget {
        private final Widgets.Btn openBtn = new Widgets.Btn(
                () -> BrowserLauncher.isInGameBrowserAvailable()
                        ? tr("mcphoneonlinereader.rss.open_in_browser", "在浏览器中打开")
                        : tr("mcphoneonlinereader.rss.open_external", "打开网页"),
                () -> {
                    if (activeSource != null) page.openWebUrl(activeSource.url());
                }
        ).style(Widgets.Btn.Style.FILLED).glyph(Glyph.LINK);

        @Override
        public int preferredHeight(int availableWidth) {
            return 80;
        }

        @Override
        public void layout(int x, int y, int width, int height) {
            super.layout(x, y, width, height);
            int bw = Math.min(width, Math.max(60, openBtn.prefW()));
            openBtn.layout(x, y + 48, bw, Widgets.BTN_H);
        }

        @Override
        public void render(AeroGraphics g) {
            if (activeSource == null || !visible) return;
            AeroPalette p = g.palette();
            Ui.text(g, tr("mcphoneonlinereader.rss.single_url_desc", "这是一个网页型单页订阅源"), x, y + 4, p.textPrimary());
            Ui.text(g, Ui.fit(g, activeSource.url(), Math.max(20, width)), x, y + 17, p.textSecondary());
            if (!activeSource.comment().isBlank()) {
                Ui.text(g, Ui.fit(g, activeSource.comment(), Math.max(20, width)), x, y + 30, p.textSecondary());
            }
            openBtn.render(g);
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            return openBtn.contains(mx, my) && openBtn.mouseClicked(mx, my, button);
        }

        @Override
        public boolean mouseReleased(double mx, double my, int button) {
            return openBtn.mouseReleased(mx, my, button);
        }

        @Override
        public void onInputCancelled() {
            openBtn.onInputCancelled();
        }
    }

    private static final class RssSourceSheet extends AbstractModernWidget {
        private final RssSourceLibrary.Entry entry;
        private final Widgets.BtnRow actions;

        RssSourceSheet(RssSourceLibrary.Entry entry, Runnable onOpenWeb, Runnable onToggle, Runnable onDelete) {
            this.entry = entry;
            Widgets.Btn webBtn = new Widgets.Btn(() -> tr("mcphoneonlinereader.rss.open_short", "打开网页"), onOpenWeb)
                    .style(Widgets.Btn.Style.FILLED).glyph(Glyph.LINK).pad(4);
            Widgets.Btn toggleBtn = new Widgets.Btn(
                    () -> entry.enabled
                            ? tr("mcphoneonlinereader.page.source_disabled", "停用")
                            : tr("mcphoneonlinereader.page.source_enabled", "启用"),
                    onToggle).style(Widgets.Btn.Style.TONAL).pad(4);
            Widgets.Btn delBtn = new Widgets.Btn(() -> tr("mcphoneonlinereader.page.delete", "删除"), onDelete)
                    .style(Widgets.Btn.Style.DANGER).glyph(Glyph.TRASH).pad(4);
            this.actions = new Widgets.BtnRow().gap(3).stretch(true).add(webBtn).add(toggleBtn).add(delBtn);
        }

        @Override
        public int preferredHeight(int availableWidth) {
            int iw = Math.max(40, availableWidth);
            boolean hasFail = SourceDiagnostics.hasFailure(entry.source.sourceKey());
            int h = 14 + 12 + (entry.source.comment().isBlank() ? 0 : 12) + (hasFail ? 14 : 0)
                    + 6 + actions.preferredHeight(iw) + 4;
            return Math.max(52, h);
        }

        @Override
        public void layout(int x, int y, int width, int height) {
            super.layout(x, y, width, height);
            boolean hasFail = SourceDiagnostics.hasFailure(entry.source.sourceKey());
            int ay = y + 26 + (entry.source.comment().isBlank() ? 0 : 12) + (hasFail ? 14 : 0) + 4;
            actions.layout(x, ay, Math.max(40, width), actions.preferredHeight(width));
        }

        @Override
        public void render(AeroGraphics g) {
            AeroPalette p = g.palette();
            Ui.bold(g, Ui.fit(g, entry.source.name(), width), x, y + 1, p.textPrimary());
            Ui.text(g, Ui.fit(g, entry.source.url(), width), x, y + 14, p.textSecondary());
            int cy = y + 26;
            if (!entry.source.comment().isBlank()) {
                Ui.text(g, Ui.fit(g, entry.source.comment(), width), x, cy, p.textSecondary());
                cy += 12;
            }
            SourceDiagnostics.Failure fail = SourceDiagnostics.latestOf(entry.source.sourceKey());
            if (fail != null) {
                String msg = tr("mcphoneonlinereader.diag.failed_with_reason", "加载失败：%s", fail.summary());
                Ui.text(g, Ui.fit(g, msg, width), x, cy, Ui.danger(p));
            }
            actions.render(g);
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            return actions.mouseClicked(mx, my, button);
        }

        @Override
        public boolean mouseReleased(double mx, double my, int button) {
            return actions.mouseReleased(mx, my, button);
        }

        @Override
        public void onInputCancelled() {
            actions.onInputCancelled();
        }
    }
}
