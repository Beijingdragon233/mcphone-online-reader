package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.data.BookOrigin;
import com.mcphone.addon.onlinereader.data.BookStore;
import com.mcphone.addon.onlinereader.data.BookmarkStore;
import com.mcphone.addon.onlinereader.data.OfflineCacheManager;
import com.mcphone.addon.onlinereader.data.OnlineBook;
import com.mcphone.addon.onlinereader.data.OnlineHttpClient;
import com.mcphone.addon.onlinereader.data.OnlineSourceLibrary;
import com.mcphone.addon.onlinereader.data.ProgressStore;
import com.mcphone.addon.onlinereader.data.ReaderPrefs;
import com.mcphone.addon.onlinereader.data.SourceDiagnostics;
import com.mcphone.addon.onlinereader.data.TocStore;
import com.mcphone.addon.onlinereader.data.audio.AudiobookPlayer;
import com.mcphone.addon.onlinereader.data.rule.LegadoSource;
import com.mcphone.addon.onlinereader.data.rss.LegadoImportLink;
import com.mcphone.addon.onlinereader.data.rss.RssArticle;
import com.mcphone.addon.onlinereader.data.rss.RssFeedCache;
import com.mcphone.addon.onlinereader.data.rss.RssFeedFetcher;
import com.mcphone.addon.onlinereader.data.rss.RssSource;
import com.mcphone.addon.onlinereader.data.rss.RssSourceLibrary;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.input.ModernKeyCodes;
import com.mcphone.modernui.api.page.ModernPhonePage;
import com.mcphone.modernui.api.page.ModernSubPage;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;
import com.mcphone.modernui.api.widget.ModernWidget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 编辑风双形态在线阅读器主页面：
 * <ul>
 *   <li><b>手机竖屏</b>：极简顶栏 + 下划线筛选 + 展开胶囊底栏 + 底部抽屉详情 / 目录 / 排版 + 全出血沉浸阅读</li>
 *   <li><b>平板横屏</b>：22px 纤细左侧 Navigation Rail + Master-Detail 双栏工作区（空状态合并居中无重复）+ 可折叠常驻目录宽屏阅读</li>
 * </ul>
 */
public final class OnlineReaderPage extends ModernPhonePage {

    static final int TAB_SHELF = 0;
    static final int TAB_EXPLORE = 1;
    static final int TAB_SEARCH = 2;
    static final int TAB_RSS = 3;
    static final int TAB_SOURCES = 4;

    // GLFW & MC 26.3 SDL3 翻页与快捷键码
    private static final int GLFW_KEY_SPACE = 32;
    private static final int GLFW_KEY_B = 66;
    private static final int GLFW_KEY_F = 70;
    private static final int GLFW_KEY_L = 76;
    private static final int GLFW_MOD_CONTROL = 2;
    private static final int GLFW_MOD_ALT = 4;
    private static final int GLFW_KEY_PAGE_UP = 266;
    private static final int GLFW_KEY_PAGE_DOWN = 267;
    private static final int SDL_SCANCODE_SPACE = 44;
    private static final int SDL_SCANCODE_PAGE_UP = 75;
    private static final int SDL_SCANCODE_PAGE_DOWN = 78;
    private static final int SDL_KEYCODE_PAGE_UP = 1073741899;
    private static final int SDL_KEYCODE_PAGE_DOWN = 1073741902;

    private static final Set<String> IN_FLIGHT_CHAPTER_PREFETCH = ConcurrentHashMap.newKeySet();

    private boolean closed;
    private boolean showedGestureHint;

    private final ShelfTab shelfTab;
    private final ExploreTab exploreTab;
    private final SearchTab searchTab;
    private final RssTab rssTab;
    private final SourcesTab sourcesTab;
    private final RootShell shell;

    // 当前阅读状态
    private OnlineBook.Opened book;
    private String bookKey;
    private int chapter;
    private int page;
    private int readerGeneration;
    private int rssArticleGen;
    private int chapterLoadSeq;
    private ReaderTextView activeReaderView;
    private ImmersiveReaderHost activeReaderHost;
    private int lastSyncedAudioChapter = -1;
    private int lastSyncedAudioSegment = -1;

    public OnlineReaderPage() {
        super();
        this.shelfTab = new ShelfTab(this);
        this.exploreTab = new ExploreTab(this);
        this.searchTab = new SearchTab(this);
        this.rssTab = new RssTab(this);
        this.sourcesTab = new SourcesTab(this);
        this.shell = new RootShell(
                List.of(shelfTab, exploreTab, searchTab, rssTab, sourcesTab),
                new Glyph[]{Glyph.SHELF, Glyph.GRID, Glyph.SEARCH, Glyph.RSS, Glyph.GLOBE},
                this::openAudiobookSheetFromMini);
        setRoot(buildRootPage());
    }

    private static String tr(String key, String fallback, Object... args) {
        return ModernI18n.tr(key, fallback, args);
    }

    boolean isClosed() {
        return closed;
    }

    void selectTab(int index) {
        shell.select(index);
    }

    void refreshSourcesUi() {
        sourcesTab.rebuild();
        exploreTab.refresh();
        searchTab.refresh();
    }

    @Override
    public void onOpen() {
        super.onOpen();
        closed = false;
        OnlineHttpClient.setLenientTls(ReaderPrefs.isLenientTls());
        OnlineSourceLibrary.refresh();
        RssSourceLibrary.refresh();
        int imported = BookStore.ingestSourceFiles();
        int rssImported = RssSourceLibrary.ingestLocalFiles();
        shelfTab.reload();
        exploreTab.refresh();
        rssTab.rebuild();
        sourcesTab.rebuild();
        if (imported > 0 && rssImported > 0) {
            showToast(tr("mcphoneonlinereader.import.both_ok", "已导入 %s 个书源、%s 个订阅源", imported, rssImported));
        } else if (imported > 0) {
            showToast(tr("mcphoneonlinereader.page.imported_sources", "已导入 %s 个书源", imported));
        } else if (rssImported > 0) {
            showToast(tr("mcphoneonlinereader.rss.imported_count", "已导入 %s 个订阅源", rssImported));
        }
    }

    @Override
    public void onClose() {
        closed = true;
        exploreTab.stopLoading();
        searchTab.stopSearch();
        rssTab.onHidden();
        EmbeddedWebViewWidget.disposeWarmPool();
        OnlineHttpClient.flushCookiesNow();
        AudiobookPlayer.get().flushProgressNow();
        saveProgress();
        super.onClose();
    }

    @Override
    public boolean onBack() {
        if (hasOverlay()) {
            return super.onBack();
        }
        if (stackDepth() > 1 && activeReaderView != null && activeReaderView.isSearchOpen()) {
            activeReaderView.closeSearch();
            return true;
        }
        if (stackDepth() > 1 && activeReaderView != null && activeReaderView.isMenuOpen()) {
            activeReaderView.setMenuOpen(false);
            return true;
        }
        if (stackDepth() > 1) {
            ModernSubPage top = currentSubPage();
            if (top != null && top.rootWidget() instanceof RssArticleView rssView && rssView.handleBack()) {
                return true;
            }
            if (top != null && top.rootWidget() instanceof SourceBrowserView browserView && browserView.handleBack()) {
                return true;
            }
            saveProgress();
            boolean popped = super.onBack();
            shelfTab.reload();
            return popped;
        }
        if (shell.activePage().handleBack()) {
            return true;
        }
        if (shell.selectedIndex() != TAB_SHELF) {
            exploreTab.stopLoading();
            searchTab.stopSearch();
            shell.select(TAB_SHELF);
            shelfTab.reload();
            return true;
        }
        return false;
    }

    private ModernSubPage buildRootPage() {
        return new ModernSubPage() {
            @Override
            public String title() {
                // 根页面由 RootShell 全出血自绘顶栏与导航，返回空标题避免宿主顶栏重复绘制文字
                return "";
            }

            @Override
            public ModernWidget rootWidget() {
                return shell;
            }

            @Override
            public void onEnter() {
                shelfTab.reload();
                exploreTab.refresh();
                rssTab.rebuild();
                sourcesTab.rebuild();
            }
        };
    }

    // ============================================================
    //  共享动作（书源导入、删书、删源、打开书籍）
    // ============================================================

    void scanAndImportSources() {
        OnlineSourceLibrary.refresh();
        RssSourceLibrary.refresh();
        int imported = BookStore.ingestSourceFiles();
        int rssImported = RssSourceLibrary.ingestLocalFiles();
        sourcesTab.rebuild();
        exploreTab.refresh();
        rssTab.rebuild();
        shelfTab.reload();
        if (imported > 0 && rssImported > 0) {
            showToast(tr("mcphoneonlinereader.import.both_ok", "已导入 %s 个书源、%s 个订阅源", imported, rssImported));
        } else if (imported > 0) {
            showToast(tr("mcphoneonlinereader.page.imported_sources", "已导入 %s 个书源", imported));
        } else if (rssImported > 0) {
            showToast(tr("mcphoneonlinereader.rss.imported_count", "已导入 %s 个订阅源", rssImported));
        } else {
            showToast(tr("mcphoneonlinereader.page.no_new_sources", "目录中没有新的书源 JSON"));
        }
    }

    void scanAndImportRssSources() {
        RssSourceLibrary.refresh();
        int imported = RssSourceLibrary.ingestLocalFiles();
        rssTab.rebuild();
        if (imported > 0) {
            showToast(tr("mcphoneonlinereader.rss.imported_count", "已导入 %s 个订阅源", imported));
        } else {
            showToast(tr("mcphoneonlinereader.rss.no_new_sources", "目录中没有新的订阅源 JSON"));
        }
    }

    void openUrlImportSheet(LegadoImportLink.Kind preferredKind) {
        final Overlays.Sheet[] ref = new Overlays.Sheet[1];
        UrlImportSheet sheet = new UrlImportSheet(preferredKind,
                url -> {
                    if (ref[0] != null) ref[0].dismiss();
                    executeUrlImport(url, preferredKind);
                },
                () -> {
                    if (ref[0] != null) ref[0].dismiss();
                });
        ref[0] = new Overlays.Sheet(sheet);
        showOverlay(ref[0]);
    }

    void executeUrlImport(String urlOrLegadoUri, LegadoImportLink.Kind preferredKind) {
        if (urlOrLegadoUri == null || urlOrLegadoUri.isBlank()) {
            showToast(tr("mcphoneonlinereader.import.empty_url", "请先输入或粘贴有效链接"), 2.0f);
            return;
        }
        showToast(tr("mcphoneonlinereader.import.fetching", "正在网络导入…"), 3.0f);
        OnlineHttpClient.ioExecutor().execute(() -> {
            LegadoImportLink.ImportResult res = LegadoImportLink.importFromUrl(urlOrLegadoUri, preferredKind);
            Minecraft.getInstance().execute(() -> {
                if (closed) return;
                sourcesTab.rebuild();
                exploreTab.refresh();
                rssTab.rebuild();
                shelfTab.reload();
                if (res.ok()) {
                    if (res.bookSources() > 0 && res.rssSources() > 0) {
                        showToast(tr("mcphoneonlinereader.import.both_ok", "已导入 %s 个书源、%s 个订阅源",
                                res.bookSources(), res.rssSources()), 3.0f);
                    } else if (res.bookSources() > 0) {
                        if (shell.selectedIndex() != TAB_SOURCES) {
                            showToast(tr("mcphoneonlinereader.import.book_in_other_tab",
                                    "已导入 %s 个书源（请在「书源」页查看）", res.bookSources()), 3.2f);
                        } else {
                            showToast(tr("mcphoneonlinereader.page.imported_sources", "已导入 %s 个书源",
                                    res.bookSources()), 2.6f);
                        }
                    } else {
                        if (shell.selectedIndex() != TAB_RSS) {
                            showToast(tr("mcphoneonlinereader.import.rss_in_other_tab",
                                    "已导入 %s 个订阅源（请在「订阅」页查看）", res.rssSources()), 3.2f);
                        } else {
                            showToast(tr("mcphoneonlinereader.rss.imported_count", "已导入 %s 个订阅源",
                                    res.rssSources()), 2.6f);
                        }
                    }
                } else {
                    showToast(tr("mcphoneonlinereader.import.failed", "导入失败：%s",
                            res.error() == null ? "未知错误" : res.error()), 3.2f);
                }
            });
        });
    }

    void confirmDeleteRssSource(RssSourceLibrary.Entry entry) {
        String key = entry.source.sourceKey();
        String name = entry.source.name();
        showOverlay(new Overlays.Confirm(
                tr("mcphoneonlinereader.rss.confirm_delete", "确定删除这个订阅源？"),
                name + "\n" + entry.source.url(),
                tr("mcphoneonlinereader.page.cancel", "取消"),
                tr("mcphoneonlinereader.page.delete", "删除"),
                () -> {
                    RssSourceLibrary.remove(key);
                    rssTab.rebuild();
                    showToast(tr("mcphoneonlinereader.rss.deleted", "已删除订阅源：%s", name));
                }));
    }

    void openWebUrl(String url) {
        BrowserLauncher.Outcome outcome = BrowserLauncher.openUrl(url);
        switch (outcome) {
            case IN_GAME_BROWSER -> showToast(tr("mcphoneonlinereader.rss.opened_ingame", "已在游戏浏览器打开"), 1.6f);
            case SYSTEM_BROWSER -> showToast(tr("mcphoneonlinereader.rss.opened_system", "已在系统浏览器打开"), 1.8f);
            case INVALID_URL -> showToast(tr("mcphoneonlinereader.rss.invalid_url", "链接格式无效"), 1.8f);
            case FAILED -> showToast(tr("mcphoneonlinereader.rss.open_failed", "无法打开该网页"), 2.0f);
        }
    }

    /** 打开书源正版账号登录/配置抽屉（有 loginUi 或登录脚本时）或直达内置登录浏览器。 */
    void openSourceLogin(LegadoSource source) {
        if (source == null) return;
        if (!source.loginUi().isBlank() || (!source.loginUrl().isBlank() && !source.hasLoginUrlHttp())) {
            final Overlays.Sheet[] ref = new Overlays.Sheet[1];
            SourceLoginSheet sheet = new SourceLoginSheet(
                    source,
                    (url, title) -> openSourceBrowser(source, url, title),
                    msg -> showToast(msg, 2.4f),
                    this::refreshSourcesUi,
                    () -> {
                        if (ref[0] != null) ref[0].dismiss();
                    });
            ref[0] = new Overlays.Sheet(sheet).pinHeight(true);
            showOverlay(ref[0]);
            return;
        }
        openSourceSite(source);
    }

    /** 在内置浏览器中打开书源登录页/首页，供玩家手动访问、登录并同步会话 Cookie（含 HttpOnly）。 */
    void openSourceSite(LegadoSource source) {
        if (source == null) return;
        String target = source.hasLoginUrlHttp() ? source.loginUrl() : source.url();
        openSourceBrowser(source, target, source.name());
    }

    void openSourceBrowser(LegadoSource source, String rawTargetUrl, String customTitle) {
        if (source == null) return;
        String target = rawTargetUrl == null ? "" : rawTargetUrl.trim();
        int hash = target.indexOf('#');
        if (hash >= 0) target = target.substring(0, hash).trim();
        if (!target.startsWith("http://") && !target.startsWith("https://")) {
            showToast(tr("mcphoneonlinereader.rss.invalid_url", "链接格式无效"), 1.8f);
            return;
        }
        if (!EmbeddedWebViewWidget.isSupported()) {
            openWebUrl(target);
            return;
        }
        SourceBrowserView view = new SourceBrowserView(source, target, customTitle,
                this::onBack,
                this::openWebUrl,
                msg -> showToast(msg, 2.2f),
                this::refreshSourcesUi);
        if (stackDepth() > 1) pop();
        push(new ModernSubPage() {
            @Override public String title() { return source.name(); }
            @Override public ModernWidget rootWidget() { return view; }
            @Override public void onLeave() { view.dispose(); }
        });
    }

    void openRssArticle(RssSource source, RssArticle article, String sortName) {
        if (article == null) return;
        rssTab.onHidden();
        int run = ++rssArticleGen;
        final RssArticleView[] viewRef = new RssArticleView[1];
        RssArticleView view = new RssArticleView(article, new RssArticleView.Callbacks() {
            @Override public void onBack() { OnlineReaderPage.this.onBack(); }
            @Override public void onRefresh() { loadRssArticleBody(source, article, sortName, viewRef[0], ++rssArticleGen, true); }
            @Override public void onOpenBrowser(String url) { openWebUrl(url); }
            @Override public void onImportLinks(List<LegadoImportLink.Parsed> links) { openDetectedLinksSheet(links); }
            @Override public void onInterceptImportUrl(String url) { executeUrlImport(url, LegadoImportLink.Kind.AUTO); }
        });
        viewRef[0] = view;

        if (stackDepth() > 1) pop();
        push(new ModernSubPage() {
            @Override public String title() { return article.title(); }
            @Override public ModernWidget rootWidget() { return view; }
            @Override public void onLeave() {
                rssArticleGen++;
                view.dispose();
            }
        });
        loadRssArticleBody(source, article, sortName, view, run, false);
    }

    private void loadRssArticleBody(RssSource source, RssArticle article, String sortName,
                                    RssArticleView view, int run, boolean forceRefresh) {
        if (view == null) return;
        String srcKey = source != null ? source.sourceKey() : article.sourceKey();
        if (forceRefresh) {
            RssFeedCache.invalidateBody(srcKey, article.link(), sortName);
        } else {
            RssFeedFetcher.ArticleBody cached = RssFeedCache.getBody(srcKey, article.link(), sortName);
            if (cached != null) {
                String text = cached.text().isBlank()
                        ? tr("mcphoneonlinereader.rss.no_body_hint", "该页面暂无纯文本正文，可点击右上角在浏览器中查看。")
                        : cached.text();
                view.setContent(text, cached.rawHtml(), cached.importLinks());
                return;
            }
        }
        view.setStatus(tr("mcphoneonlinereader.page.loading", "正在加载…"), false);
        OnlineHttpClient.ioExecutor().execute(() -> {
            try {
                RssFeedFetcher.ArticleBody body = RssFeedFetcher.fetchContent(source, article, sortName,
                        msg -> Minecraft.getInstance().execute(() -> showToast(msg, 2.0f)));
                RssFeedCache.putBody(srcKey, article.link(), sortName, body);
                Minecraft.getInstance().execute(() -> {
                    if (closed || run != rssArticleGen) return;
                    String text = body.text().isBlank()
                            ? tr("mcphoneonlinereader.rss.no_body_hint", "该页面暂无纯文本正文，可点击右上角在浏览器中查看。")
                            : body.text();
                    view.setContent(text, body.rawHtml(), body.importLinks());
                });
            } catch (Throwable t) {
                String reason = SourceDiagnostics.shortReason(t);
                OnlineReaderAddon.warn("拉取订阅文章正文失败 {} ({}): {}", article.link(), reason, t.toString());
                Minecraft.getInstance().execute(() -> {
                    if (closed || run != rssArticleGen) return;
                    view.setStatus(tr("mcphoneonlinereader.diag.failed_with_reason", "加载失败：%s", reason), true);
                });
            }
        });
    }

    private void openDetectedLinksSheet(List<LegadoImportLink.Parsed> links) {
        if (links == null || links.isEmpty()) return;
        if (links.size() == 1) {
            LegadoImportLink.Parsed one = links.get(0);
            executeUrlImport(one.targetUrl(), one.kind());
            return;
        }
        final Overlays.Sheet[] ref = new Overlays.Sheet[1];
        AbstractModernWidget picker = new AbstractModernWidget() {
            private final VList list = new VList() {
                @Override protected int rowHeight() { return 24; }
                @Override protected int rowCount() { return links.size(); }
                @Override protected void drawEmpty(AeroGraphics g) {}
                @Override protected void drawRow(AeroGraphics g, int index, int rx, int ry, int rw, boolean hov) {
                    AeroPalette p = g.palette();
                    LegadoImportLink.Parsed item = links.get(index);
                    if (hov) g.fillRounded(rx, ry + 1, rw, 22, 5, Ui.hover(p));
                    Ui.text(g, Ui.fit(g, item.label(), Math.max(16, rw - 10)), rx + 5, ry + 3, p.textPrimary());
                    Ui.text(g, Ui.fit(g, item.targetUrl(), Math.max(16, rw - 10)), rx + 5, ry + 13,
                            AeroPalette.scaleAlpha(p.textSecondary(), 0.8f));
                }
                @Override protected void rowClicked(int index, double mx, double my, int rx, int ry, int rw, int button) {
                    if (index >= 0 && index < links.size()) {
                        if (ref[0] != null) ref[0].dismiss();
                        LegadoImportLink.Parsed picked = links.get(index);
                        executeUrlImport(picked.targetUrl(), picked.kind());
                    }
                }
            };
            @Override public int preferredHeight(int availableWidth) { return 18 + Math.min(5, links.size()) * 24 + 4; }
            @Override public void layout(int x, int y, int width, int height) {
                super.layout(x, y, width, height);
                list.layout(x, y + 16, width, Math.max(24, height - 18));
            }
            @Override public void render(AeroGraphics g) {
                Ui.bold(g, tr("mcphoneonlinereader.rss.pick_import_title", "选择要导入的源"), x, y + 1, g.palette().textPrimary());
                list.render(g);
            }
            @Override public boolean mouseClicked(double mx, double my, int button) { return list.mouseClicked(mx, my, button); }
            @Override public boolean mouseDragged(double mx, double my, int button, double dx, double dy) { return list.mouseDragged(mx, my, button, dx, dy); }
            @Override public boolean mouseReleased(double mx, double my, int button) { return list.mouseReleased(mx, my, button); }
            @Override public boolean mouseScrolled(double mx, double my, double sx, double sy) { return list.mouseScrolled(mx, my, sx, sy); }
        };
        ref[0] = new Overlays.Sheet(picker);
        showOverlay(ref[0]);
    }

    void confirmRemoveCachedBook(BookStore.CachedBook cached) {
        showOverlay(new Overlays.Confirm(
                tr("mcphoneonlinereader.shelf.confirm_remove_book", "移除这本书的缓存？"),
                cached.title() + "\n" + tr("mcphoneonlinereader.shelf.confirm_remove_book_msg",
                        "将删除本地已缓存目录与章节，可随时重新搜索获取。"),
                tr("mcphoneonlinereader.page.cancel", "取消"),
                tr("mcphoneonlinereader.page.delete", "删除"),
                () -> {
                    AudiobookPlayer.get().stopIfBook(cached.cacheKey());
                    OfflineCacheManager.cancel(cached.cacheKey());
                    BookmarkStore.clearBook(cached.cacheKey());
                    TocStore.forget(cached.cacheKey());
                    BookStore.deleteBook(cached.dir());
                    shelfTab.reload();
                    showToast(tr("mcphoneonlinereader.shelf.book_removed", "已移除：%s", cached.title()));
                }));
    }

    void confirmDeleteSource(OnlineSourceLibrary.Entry entry) {
        String sourceKey = entry.source.sourceKey();
        String sourceName = entry.source.name();
        showOverlay(new Overlays.Confirm(
                tr("mcphoneonlinereader.page.confirm_delete_source", "确定删除这个书源？"),
                sourceName + "\n" + tr("mcphoneonlinereader.page.confirm_delete_source_msg",
                        "删除后不会清除已缓存的章节内容。"),
                tr("mcphoneonlinereader.page.cancel", "取消"),
                tr("mcphoneonlinereader.page.delete", "删除"),
                () -> {
                    OnlineSourceLibrary.remove(sourceKey);
                    sourcesTab.rebuild();
                    showToast(tr("mcphoneonlinereader.page.source_deleted", "已删除书源：%s", sourceName));
                }));
    }

    void openOpenedBook(OnlineBook.Opened opened) {
        openReader(opened, opened.cacheKey());
    }

    void openCached(BookStore.CachedBook cached) {
        OnlineBook.Opened hot = TocStore.find(cached.cacheKey());
        if (hot != null) {
            openReader(hot, cached.cacheKey());
            return;
        }
        OnlineBook.Opened opened = OnlineBook.Opened.fromCached(cached);
        openReader(opened, cached.cacheKey());
    }

    void openSourceSwitcherForCached(BookStore.CachedBook cached) {
        if (cached == null) return;
        ProgressStore.Spot spot = ProgressStore.get(cached.cacheKey());
        int total = Math.max(1, cached.chapters().size());
        int idx = Math.max(0, Math.min(spot.chapter(), total - 1));
        String curTitle = cached.chapters().isEmpty() ? "" : cached.chapters().get(idx).title();
        String activeKey = cached.source() != null ? cached.source().sourceKey() : "";

        final Overlays.Sheet[] ref = new Overlays.Sheet[1];
        SourceSwitcherSheet switcher = new SourceSwitcherSheet(
                cached.title(),
                cached.author(),
                cached.dir(),
                activeKey,
                cached.detailUrl(),
                cached.origins(),
                true,
                (picked, allOrigins) -> {
                    if (ref[0] != null) ref[0].dismiss();
                    performSwitchOrigin(cached.dir(), picked, allOrigins, curTitle, idx, false);
                });
        ref[0] = new Overlays.Sheet(switcher).fill(true);
        showOverlay(ref[0]);
    }

    private void openSourceSwitcherForReader() {
        if (book == null) return;
        String activeKey = book.source != null ? book.source.sourceKey() : "";
        String curTitle = chapterName(chapter);
        int curIdx = chapter;

        final Overlays.Sheet[] ref = new Overlays.Sheet[1];
        SourceSwitcherSheet switcher = new SourceSwitcherSheet(
                book.title,
                book.author(),
                book.dir(),
                activeKey,
                book.detailUrl,
                book.origins(),
                true,
                (picked, allOrigins) -> {
                    if (ref[0] != null) ref[0].dismiss();
                    performSwitchOrigin(book.dir(), picked, allOrigins, curTitle, curIdx, true);
                });
        ref[0] = new Overlays.Sheet(switcher).fill(true);
        showOverlay(ref[0]);
    }

    private void performSwitchOrigin(Path bookDir,
                                     BookOrigin targetOrigin,
                                     List<BookOrigin> allOrigins,
                                     String currentChapterTitle,
                                     int currentChapterIndex,
                                     boolean inReader) {
        if (bookDir == null || targetOrigin == null) return;
        int run = ++readerGeneration;
        String srcName = targetOrigin.sourceName().isBlank()
                ? Ui.hostOf(targetOrigin.detailUrl())
                : targetOrigin.sourceName();
        showToast(tr("mcphoneonlinereader.source.switching", "正在换源：%s…", srcName), 2.0f);
        if (inReader && activeReaderView != null) {
            activeReaderView.setStatus(tr("mcphoneonlinereader.source.switching", "正在换源：%s…", srcName), false);
        }

        OnlineHttpClient.ioExecutor().execute(() -> {
            try {
                OnlineBook.SwitchResult result = OnlineBook.switchOrigin(
                        bookDir, targetOrigin, allOrigins, currentChapterTitle, currentChapterIndex);
                OnlineBook.Opened switched = result.opened();
                int aligned = Math.max(0, Math.min(Math.max(0, switched.chapterCount() - 1), result.alignedChapterIndex()));
                Minecraft.getInstance().execute(() -> {
                    if (closed || run != readerGeneration) return;
                    ProgressStore.set(switched.cacheKey(), aligned, 0);
                    shelfTab.reload();
                    if (inReader && stackDepth() > 1 && activeReaderView != null) {
                        book = switched;
                        bookKey = switched.cacheKey();
                        chapter = aligned;
                        page = 0;
                        if (activeReaderHost != null) {
                            activeReaderHost.updateChapters(switched.chapters, chapter);
                        }
                        ensureChapter(false);
                    } else {
                        openReader(switched, switched.cacheKey());
                    }
                    showToast(tr("mcphoneonlinereader.source.switched", "已切换至：%s", srcName), 1.8f);
                });
            } catch (Throwable error) {
                String reason = SourceDiagnostics.shortReason(error);
                OnlineReaderAddon.warn("换源失败 {} ({}): {}", targetOrigin.detailUrl(), reason, error.toString());
                Minecraft.getInstance().execute(() -> {
                    if (closed || run != readerGeneration) return;
                    if (inReader && activeReaderView != null && book != null) {
                        ensureChapter(false);
                    }
                    showToast(tr("mcphoneonlinereader.diag.switch_failed_reason", "换源失败：%s", reason), 2.6f);
                });
            }
        });
    }

    // ============================================================
    //  阅读子页面（全出血沉浸 + 平板可折叠常驻目录栏）
    // ============================================================

    private void openReader(OnlineBook.Opened opened, String key) {
        saveProgress();
        readerGeneration++;
        book = opened;
        bookKey = key;
        ProgressStore.Spot spot = ProgressStore.get(bookKey);
        chapter = Math.max(0, Math.min(spot.chapter(), Math.max(0, opened.chapterCount() - 1)));
        page = Math.max(0, spot.page());
        TocStore.remember(opened);

        if (stackDepth() > 1) {
            pop();
        }
        push(buildReaderSubPage());
        ensureChapter(false);
        if (!showedGestureHint) {
            showedGestureHint = true;
            showToast(tr("mcphoneonlinereader.reader.gesture_hint", "轻触画面中央呼出阅读菜单"), 2.2f);
        }
    }

    private ModernSubPage buildReaderSubPage() {
        ReaderTextView textView = new ReaderTextView(new ReaderTextView.HostCallbacks() {
            @Override public void prevPage() { OnlineReaderPage.this.previousPage(); }
            @Override public void nextPage() { OnlineReaderPage.this.nextPage(); }
            @Override public void prevChapter() { goToChapter(chapter - 1); }
            @Override public void nextChapter() { goToChapter(chapter + 1); }
            @Override public void jumpToChapter(int idx) {
                goToChapter(idx);
                showToast(chapterName(idx), 1.4f);
            }
            @Override public void openToc() {
                if (activeReaderHost != null && activeReaderHost.isTabletActive()) {
                    activeReaderHost.toggleSidebarToc();
                } else {
                    openTocSheet();
                }
            }
            @Override public void openTypography() { openTypographySheet(); }
            @Override public void openAudiobook() { openAudiobookSheetFromReader(); }
            @Override public void toggleDayNight() {
                ReaderPrefs.PaperTheme next = ReaderPrefs.toggleDayNight();
                showToast(tr(next.i18nKey, next.fallbackName), 1.4f);
            }
            @Override public void openSourceSwitcher() {
                openSourceSwitcherForReader();
            }
            @Override public void refreshChapter() {
                if (book != null) {
                    OnlineBook.deleteChapter(book.dir(), book.source.sourceKey(), chapter);
                    OfflineCacheManager.invalidateCount(bookKey);
                    ensureChapter(false);
                    showToast(tr("mcphoneonlinereader.reader.refreshing_chapter", "正在重新拉取本章…"), 1.6f);
                }
            }
            @Override public void retryChapter() { ensureChapter(false); }
            @Override public void onPageClamped(int clampedPage) {
                page = clampedPage;
                saveProgress();
            }
            @Override public boolean isCurrentBookmarked() {
                if (bookKey == null || activeReaderView == null) return false;
                int spanEnd = activeReaderView.isTwoPageActive() ? (page + 1) : page;
                return BookmarkStore.hasBookmarkInRange(bookKey, chapter, page, spanEnd);
            }
            @Override public void toggleBookmark(String excerpt) {
                toggleCurrentBookmark(excerpt);
            }
        }, this::chapterHeaderName);
        if (book != null) {
            textView.setBookContext(bookKey, book.title, chapter, book.chapterCount());
        }
        this.activeReaderView = textView;
        this.lastSyncedAudioChapter = -1;
        this.lastSyncedAudioSegment = -1;

        ImmersiveReaderHost hostWidget = new ImmersiveReaderHost(textView);
        this.activeReaderHost = hostWidget;

        return new ModernSubPage() {
            @Override
            public String title() {
                return book != null ? book.title : tr("mcphoneonlinereader.page.reader", "阅读");
            }

            @Override
            public ModernWidget rootWidget() {
                return hostWidget;
            }

            @Override
            public void onLeave() {
                HostReaderKeys.resetHudEdge();
                saveProgress();
                shelfTab.reload();
            }
        };
    }

    private void ensureChapter(boolean jumpToLastPage) {
        if (book == null || activeReaderView == null) return;
        activeReaderView.setBookContext(bookKey, book.title, chapter, book.chapterCount());
        if (activeReaderHost != null) {
            activeReaderHost.syncCurrentChapter(chapter);
        }

        Path dir = book.dir();
        String sourceKey = book.source.sourceKey();
        String cached = OnlineBook.loadChapter(dir, sourceKey, chapter);
        if (cached != null) {
            activeReaderView.setChapterContent(++chapterLoadSeq, cached, page, jumpToLastPage);
            prefetchUpcomingChapters(book, chapter);
            return;
        }

        if (book.source != null && book.source.isAudioSource()) {
            activeReaderView.setChapterContent(++chapterLoadSeq, "", 0, false);
            activeReaderView.setAudioOnlyChapter(true);
            return;
        }

        int run = ++readerGeneration;
        int chap = chapter;
        OnlineBook.Opened currentBook = book;
        OnlineBook.Chapter target = currentBook.chapter(chap);
        activeReaderView.setStatus(tr("mcphoneonlinereader.page.loading", "正在加载…"), false);

        OnlineHttpClient.ioExecutor().execute(() -> {
            try {
                String text = OnlineBook.fetchChapter(currentBook.source, target);
                OnlineBook.saveChapter(dir, sourceKey, chap, text);
                OfflineCacheManager.invalidateCount(currentBook.cacheKey());
                Minecraft.getInstance().execute(() -> {
                    if (closed || run != readerGeneration || book == null || chap != chapter || activeReaderView == null) {
                        return;
                    }
                    activeReaderView.setChapterContent(++chapterLoadSeq, text, page, jumpToLastPage);
                    prefetchUpcomingChapters(currentBook, chap);
                });
            } catch (Throwable error) {
                String reason = SourceDiagnostics.shortReason(error);
                OnlineReaderAddon.warn("抓章节失败 {} ({}): {}", target.url(), reason, error.toString());
                Minecraft.getInstance().execute(() -> {
                    if (closed || run != readerGeneration || book == null || chap != chapter || activeReaderView == null) {
                        return;
                    }
                    activeReaderView.setStatus(
                            tr("mcphoneonlinereader.diag.failed_retry_reason", "加载失败（%s），点按重试", reason), true);
                });
            }
        });
    }

    /** 后台静默预取后续 1~2 章到磁盘缓存，翻章时实现 0ms 秒开。 */
    private void prefetchUpcomingChapters(OnlineBook.Opened opened, int currentChap) {
        if (opened == null || opened.source == null) return;
        Path dir = opened.dir();
        String sourceKey = opened.source.sourceKey();
        int total = opened.chapterCount();
        for (int offset = 1; offset <= 2; offset++) {
            int nextIdx = currentChap + offset;
            if (nextIdx >= total) break;
            if (OnlineBook.loadChapter(dir, sourceKey, nextIdx) != null) continue;
            String dedupKey = opened.cacheKey() + ":" + sourceKey + ":" + nextIdx;
            if (!IN_FLIGHT_CHAPTER_PREFETCH.add(dedupKey)) continue;
            OnlineBook.Chapter target = opened.chapter(nextIdx);
            OnlineHttpClient.ioExecutor().execute(() -> {
                try {
                    if (closed) return;
                    String text = OnlineBook.fetchChapter(opened.source, target);
                    OnlineBook.saveChapter(dir, sourceKey, nextIdx, text);
                    OfflineCacheManager.invalidateCount(opened.cacheKey());
                } catch (Throwable ignored) {
                } finally {
                    IN_FLIGHT_CHAPTER_PREFETCH.remove(dedupKey);
                }
            });
            // 每次只发一章未缓存的网络预取，避免连续翻章时触发源站限流
            break;
        }
    }

    private void nextPage() {
        if (book == null || activeReaderView == null) return;
        Font font = Minecraft.getInstance().font;
        int totalPages = activeReaderView.pageCount(font);
        int step = activeReaderView.pageStep();
        if (page + step < totalPages) {
            page += step;
            activeReaderView.setPage(page);
            saveProgress();
        } else if (chapter + 1 < book.chapterCount()) {
            chapter++;
            page = 0;
            ensureChapter(false);
            saveProgress();
        } else {
            showToast(tr("mcphoneonlinereader.page.reached_end", "已经是最后一页了"), 1.4f);
        }
    }

    private void previousPage() {
        if (book == null || activeReaderView == null) return;
        int step = activeReaderView.pageStep();
        if (page > 0) {
            page = Math.max(0, page - step);
            activeReaderView.setPage(page);
            saveProgress();
        } else if (chapter > 0) {
            chapter--;
            page = 0;
            ensureChapter(true);
            saveProgress();
        } else {
            showToast(tr("mcphoneonlinereader.page.reached_start", "已经是第一页了"), 1.4f);
        }
    }

    private void goToChapter(int index) {
        goToChapterPage(index, 0);
    }

    private void goToChapterPage(int index, int targetPage) {
        if (book == null) return;
        int clamped = Math.max(0, Math.min(book.chapterCount() - 1, index));
        if (clamped == chapter && index != chapter) {
            showToast(index < 0
                    ? tr("mcphoneonlinereader.page.reached_start", "已经是第一页了")
                    : tr("mcphoneonlinereader.page.reached_end", "已经是最后一页了"), 1.3f);
            return;
        }
        chapter = clamped;
        page = Math.max(0, targetPage);
        ensureChapter(false);
        saveProgress();
    }

    private void toggleCurrentBookmark(String excerpt) {
        if (book == null || bookKey == null) return;
        boolean added = BookmarkStore.toggle(bookKey, chapter, page, chapterName(chapter), excerpt);
        if (activeReaderHost != null) {
            activeReaderHost.refreshBookmarks();
        }
        showToast(added
                ? tr("mcphoneonlinereader.bookmark.added", "已添加书签")
                : tr("mcphoneonlinereader.bookmark.removed", "已移除书签"), 1.4f);
    }

    private void openTocSheet() {
        if (book == null || book.chapterCount() <= 0) return;
        final Overlays.Sheet[] ref = new Overlays.Sheet[1];
        ReaderSheets.TocSheetContent content = new ReaderSheets.TocSheetContent(
                bookKey,
                book.chapters,
                chapter,
                idx -> {
                    goToChapter(idx);
                    if (ref[0] != null) ref[0].dismiss();
                    showToast(chapterName(idx), 1.4f);
                },
                (chapIdx, pageIdx) -> {
                    goToChapterPage(chapIdx, pageIdx);
                    if (ref[0] != null) ref[0].dismiss();
                    showToast(chapterName(chapIdx), 1.4f);
                });
        ref[0] = new Overlays.Sheet(content).fill(true);
        showOverlay(ref[0]);
    }

    private void openTypographySheet() {
        ReaderSheets.TypographyContent content = new ReaderSheets.TypographyContent(
                () -> { if (activeReaderView != null) activeReaderView.invalidateTypography(); },
                name -> showToast(name, 1.2f));
        showOverlay(new Overlays.Sheet(content));
    }

    private void openAudiobookSheetFromReader() {
        if (book == null) return;
        AudiobookPlayer player = AudiobookPlayer.get();
        AudiobookPlayer.Snapshot snap = player.snapshot();
        String textHint = activeReaderView != null ? activeReaderView.chapterText() : null;
        if (!snap.isForBook(bookKey) || snap.state() == AudiobookPlayer.State.STOPPED) {
            player.startOrResume(book, chapter, textHint);
        }
        final Overlays.Sheet[] ref = new Overlays.Sheet[1];
        AudiobookSheet sheet = new AudiobookSheet(
                book,
                chapter,
                textHint,
                msg -> showToast(msg, 2.0f),
                () -> { if (ref[0] != null) ref[0].dismiss(); });
        ref[0] = new Overlays.Sheet(sheet);
        showOverlay(ref[0]);
    }

    private void openAudiobookSheetFromMini() {
        AudiobookPlayer.Snapshot snap = AudiobookPlayer.get().snapshot();
        final Overlays.Sheet[] ref = new Overlays.Sheet[1];
        AudiobookSheet sheet = new AudiobookSheet(
                snap.book(),
                snap.chapterIndex(),
                null,
                msg -> showToast(msg, 2.0f),
                () -> { if (ref[0] != null) ref[0].dismiss(); });
        ref[0] = new Overlays.Sheet(sheet);
        showOverlay(ref[0]);
    }

    private void syncAudiobookWithReader() {
        if (book == null || bookKey == null || activeReaderView == null) return;
        AudiobookPlayer.Snapshot snap = AudiobookPlayer.get().snapshot();
        if (!snap.isForBook(bookKey) || !snap.isActive()) {
            activeReaderView.setSpokenHighlight("", false);
            lastSyncedAudioChapter = -1;
            lastSyncedAudioSegment = -1;
            return;
        }
        int audioChap = snap.chapterIndex();
        if (audioChap >= 0 && audioChap < book.chapterCount()
                && audioChap != chapter && audioChap != lastSyncedAudioChapter) {
            lastSyncedAudioChapter = audioChap;
            lastSyncedAudioSegment = -1;
            chapter = audioChap;
            page = 0;
            ensureChapter(false);
            saveProgress();
            return;
        }
        lastSyncedAudioChapter = audioChap;
        if (audioChap == chapter && !snap.currentText().isBlank() && snap.totalSegments() > 0) {
            boolean segChanged = snap.segmentIndex() != lastSyncedAudioSegment;
            lastSyncedAudioSegment = snap.segmentIndex();
            double hintFrac;
            if (snap.durationMs() > 0L) {
                hintFrac = Math.max(0.0, Math.min(1.0, (double) snap.positionMs() / (double) snap.durationMs()));
            } else {
                hintFrac = snap.totalSegments() > 1
                        ? (double) snap.segmentIndex() / (double) (snap.totalSegments() - 1)
                        : 0.0;
            }
            activeReaderView.setSpokenHighlight(snap.currentText(), hintFrac, snap.segmentProgress(), segChanged);
        } else {
            activeReaderView.setSpokenHighlight("", -1.0, 0.0, false);
        }
    }

    private void saveProgress() {
        if (book != null && bookKey != null) {
            ProgressStore.set(bookKey, chapter, page);
        }
    }

    private String chapterName(int index) {
        if (book == null || index < 0 || index >= book.chapterCount()) return "";
        String title = book.chapter(index).title();
        return (title == null || title.isBlank())
                ? tr("mcphoneonlinereader.page.chapter", "第 %s 章", index + 1)
                : title;
    }

    private String chapterHeaderName(int index) {
        String name = chapterName(index);
        if (book == null || index < 0 || index >= book.chapterCount()) return name;
        String vol = book.chapter(index).volume();
        if (vol == null || vol.isBlank()) return name;
        return name + " · " + vol;
    }

    // ============================================================
    //  全出血双形态阅读宿主：手机全屏 / 平板可折叠左侧目录 + 右侧宽幅正文
    // ============================================================

    private final class ImmersiveReaderHost extends AbstractModernWidget {

        private final ReaderTextView textView;
        private final ReaderSheets.SidebarTocPane sidebarToc;
        private boolean tabletActive;
        private boolean sidebarOpen;

        ImmersiveReaderHost(ReaderTextView textView) {
            this.textView = textView;
            this.sidebarToc = new ReaderSheets.SidebarTocPane(
                    bookKey,
                    book != null ? book.chapters : List.of(),
                    chapter,
                    idx -> {
                        goToChapter(idx);
                        showToast(chapterName(idx), 1.3f);
                    },
                    (chapIdx, pageIdx) -> {
                        goToChapterPage(chapIdx, pageIdx);
                        showToast(chapterName(chapIdx), 1.3f);
                    },
                    this::toggleSidebarToc);
        }

        boolean isTabletActive() {
            return tabletActive;
        }

        void toggleSidebarToc() {
            sidebarOpen = !sidebarOpen;
            if (sidebarOpen) {
                sidebarToc.refreshBookmarks(bookKey);
                sidebarToc.tocList.scrollToOriginalChapter(chapter, false);
            }
            relayoutChildren();
        }

        void refreshBookmarks() {
            sidebarToc.refreshBookmarks(bookKey);
        }

        void syncCurrentChapter(int chap) {
            sidebarToc.setCurrentChapter(chap);
        }

        void updateChapters(List<OnlineBook.Chapter> chapters, int chap) {
            sidebarToc.setChapters(bookKey, chapters, chap);
        }

        @Override
        public int preferredHeight(int availableWidth) {
            return Math.max(100, height);
        }

        @Override
        public void layout(int bx, int by, int bw, int bh) {
            int fx = bx - Ui.HOST_PAD_X;
            int fy = by - Ui.HOST_HEADER;
            int fw = bw + Ui.HOST_PAD_X * 2;
            int fh = bh + Ui.HOST_HEADER;
            super.layout(fx, fy, fw, fh);
            this.tabletActive = Ui.isTablet(fw, fh);
            relayoutChildren();
        }

        private void relayoutChildren() {
            if (width <= 0 || height <= 0) return;
            if (tabletActive && sidebarOpen) {
                int sideW = Ui.clamp(Math.round(width * 0.40f), 72, 102);
                sidebarToc.setVisible(true);
                sidebarToc.layout(x, y, sideW, height);
                textView.setShowBackChevron(false);
                textView.layout(x + sideW, y, Math.max(40, width - sideW), height);
            } else {
                sidebarToc.setVisible(false);
                textView.setShowBackChevron(true);
                textView.layout(x, y, width, height);
            }
        }

        @Override
        public void render(AeroGraphics g) {
            if (!visible) return;
            // 副手 HUD 挂机阅读时不会调用 screen.tick()，在渲染帧同步听书高亮/自动翻页与主模组翻页按键
            syncAudiobookWithReader();
            if (!textView.isMenuOpen() && !textView.isSearchOpen()) {
                int hudDir = HostReaderKeys.pollHudDirection();
                if (hudDir < 0) previousPage();
                else if (hudDir > 0) nextPage();
            }
            if (tabletActive && sidebarOpen) {
                sidebarToc.render(g);
            }
            textView.render(g);
        }

        @Override
        public void tick() {
            if (tabletActive && sidebarOpen) sidebarToc.tick();
            textView.tick();
            syncAudiobookWithReader();
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            if (tabletActive && sidebarOpen && sidebarToc.contains(mx, my)) {
                return sidebarToc.mouseClicked(mx, my, button);
            }
            if (tabletActive && sidebarOpen) sidebarToc.onFocusChanged(false);
            return textView.mouseClicked(mx, my, button);
        }

        @Override
        public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
            if (tabletActive && sidebarOpen && sidebarToc.mouseDragged(mx, my, button, dx, dy)) return true;
            return textView.mouseDragged(mx, my, button, dx, dy);
        }

        @Override
        public boolean mouseReleased(double mx, double my, int button) {
            boolean r = false;
            if (tabletActive && sidebarOpen) r |= sidebarToc.mouseReleased(mx, my, button);
            r |= textView.mouseReleased(mx, my, button);
            return r;
        }

        @Override
        public boolean mouseScrolled(double mx, double my, double sx, double sy) {
            if (tabletActive && sidebarOpen && sidebarToc.contains(mx, my)) {
                return sidebarToc.mouseScrolled(mx, my, sx, sy);
            }
            return textView.mouseScrolled(mx, my, sx, sy);
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            if (tabletActive && sidebarOpen && sidebarToc.capturesKeyboard()) {
                return sidebarToc.keyPressed(keyCode, scanCode, modifiers);
            }
            if (book == null) return false;
            boolean ctrl = (modifiers & GLFW_MOD_CONTROL) != 0;
            boolean alt = (modifiers & GLFW_MOD_ALT) != 0;
            if (ctrl && (keyCode == GLFW_KEY_F || keyCode == 'f')) {
                textView.openSearch();
                return true;
            }
            if (textView.isSearchOpen()) {
                if (textView.keyPressed(keyCode, scanCode, modifiers)) {
                    return true;
                }
            }
            if (ModernKeyCodes.isEscape(keyCode, scanCode) && textView.isMenuOpen()) {
                textView.setMenuOpen(false);
                return true;
            }
            if (!textView.isSearchOpen() && !ctrl && !alt && (keyCode == GLFW_KEY_B || keyCode == 'b')) {
                toggleCurrentBookmark(textView.currentExcerpt());
                return true;
            }
            if (!textView.isSearchOpen() && !ctrl && !alt && (keyCode == GLFW_KEY_L || keyCode == 'l')) {
                openAudiobookSheetFromReader();
                return true;
            }
            if (ModernKeyCodes.isEnter(keyCode, scanCode)) {
                textView.toggleMenu();
                return true;
            }
            if (textView.isMenuOpen()) return false;
            if (HostReaderKeys.matchesPrev(keyCode, scanCode)
                    || ModernKeyCodes.isLeft(keyCode, scanCode)
                    || ModernKeyCodes.isUp(keyCode, scanCode)
                    || isPageUp(keyCode, scanCode)) {
                previousPage();
                return true;
            }
            if (HostReaderKeys.matchesNext(keyCode, scanCode)
                    || ModernKeyCodes.isRight(keyCode, scanCode)
                    || ModernKeyCodes.isDown(keyCode, scanCode)
                    || isPageDown(keyCode, scanCode)
                    || isSpace(keyCode, scanCode)) {
                nextPage();
                return true;
            }
            return false;
        }

        @Override
        public boolean charTyped(int codePoint, int modifiers) {
            if (textView.capturesKeyboard()) {
                return textView.charTyped(codePoint, modifiers);
            }
            return tabletActive && sidebarOpen && sidebarToc.charTyped(codePoint, modifiers);
        }

        @Override
        public boolean capturesKeyboard() {
            return textView.capturesKeyboard()
                    || (tabletActive && sidebarOpen && sidebarToc.capturesKeyboard());
        }

        @Override
        public void onInputCancelled() {
            sidebarToc.onInputCancelled();
            textView.onInputCancelled();
        }
    }

    // ============================================================
    //  工具方法
    // ============================================================

    private static boolean isPageUp(int keyCode, int scanCode) {
        return keyCode == GLFW_KEY_PAGE_UP
                || keyCode == SDL_KEYCODE_PAGE_UP
                || scanCode == SDL_KEYCODE_PAGE_UP
                || (keyCode == SDL_KEYCODE_PAGE_UP && scanCode == SDL_SCANCODE_PAGE_UP)
                || (keyCode == SDL_SCANCODE_PAGE_UP && scanCode == SDL_KEYCODE_PAGE_UP);
    }

    private static boolean isPageDown(int keyCode, int scanCode) {
        return keyCode == GLFW_KEY_PAGE_DOWN
                || keyCode == SDL_KEYCODE_PAGE_DOWN
                || scanCode == SDL_KEYCODE_PAGE_DOWN
                || (keyCode == SDL_KEYCODE_PAGE_DOWN && scanCode == SDL_SCANCODE_PAGE_DOWN)
                || (keyCode == SDL_SCANCODE_PAGE_DOWN && scanCode == SDL_KEYCODE_PAGE_DOWN);
    }

    private static boolean isSpace(int keyCode, int scanCode) {
        return keyCode == GLFW_KEY_SPACE
                || (keyCode == GLFW_KEY_SPACE && scanCode == SDL_SCANCODE_SPACE)
                || (keyCode == SDL_SCANCODE_SPACE && scanCode == GLFW_KEY_SPACE);
    }
}
