package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.data.AggregatedHit;
import com.mcphone.addon.onlinereader.data.BookAggregator;
import com.mcphone.addon.onlinereader.data.BookOrigin;
import com.mcphone.addon.onlinereader.data.BookStore;
import com.mcphone.addon.onlinereader.data.OnlineBook;
import com.mcphone.addon.onlinereader.data.OnlineHttpClient;
import com.mcphone.addon.onlinereader.data.OnlineSearch;
import com.mcphone.addon.onlinereader.data.OnlineSourceLibrary;
import com.mcphone.addon.onlinereader.data.SearchHistoryStore;
import com.mcphone.addon.onlinereader.data.SourceDiagnostics;
import com.mcphone.addon.onlinereader.data.rule.LegadoSource;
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
 * 搜索页（对齐 Legado MD3）：
 * <ul>
 *   <li>搜索栏下方提供紧凑工具条：<b>书源范围（全部 / 分组 / 单源）</b> + <b>精确搜索开关</b> + 实时 <b>X/Y 源进度</b>；</li>
 *   <li>搜索前 / 清空输入框时自动展示<b>书架即时匹配</b>与持久化<b>搜索历史胶囊</b>（支持一键搜索、右键单删与清空）；</li>
 *   <li>并发流式检索并按 Legado 相关性 + 命中源数动态重排，支持底部<b>加载下一页</b>继续补搜。</li>
 * </ul>
 */
final class SearchTab extends TabPage {

    private static final int CHIP_BAR_H = 14;
    private static final long RANK_COALESCE_MS = 45L;

    private final BookAggregator aggregator = new BookAggregator();
    private List<AggregatedHit> hits = List.of();
    private boolean hitsDirty;
    private long lastRankFlushMs;
    private String selectedKey;
    private String activeKeyword = "";
    private String draftQuery = "";
    private OnlineSearch.SearchScope scope = OnlineSearch.SearchScope.all();
    private boolean precisionSearch;
    private boolean searching;
    private boolean loadingMore;
    private int currentPage;
    private int completedSources;
    private int totalSources;
    private int generation;
    private boolean searchedOnce;
    private boolean noSourcesError;
    private boolean failedError;
    private String statusText = "";
    private AggregatedHit retryHit;
    private BookOrigin retryOrigin;
    private String lastOpenError = "";
    private final List<SourceDiagnostics.Failure> searchFailures = new ArrayList<>();

    private List<BookStore.CachedBook> cachedShelf = List.of();
    private List<BookStore.CachedBook> shelfMatches = List.of();
    private List<String> historyItems = List.of();

    private final AeroTextField field;
    private final Widgets.IconBtn searchBtn;
    private final Widgets.Btn retryBtn;
    private final HitList list;
    private final DetailPanels.HitDetail detail;
    private final DiscoveryPanel discoveryPanel;

    private final EmptyState emptyIdle;
    private final EmptyState emptyLoading;
    private final EmptyState emptyNoSources;
    private final EmptyState emptyNoResult;
    private final EmptyState emptyFailed;

    private int barY;
    private int chipBarY;
    private int statusY;
    private int masterX, masterY, masterW, masterH;
    private boolean laidOutSearching;
    private boolean laidOutRetry;

    // 工具条胶囊命中区域 [x, y, w, h]
    private int scopeX, scopeY, scopeW, scopeH;
    private int precX, precY, precW, precH;
    private int failX, failY, failW, failH;

    SearchTab(OnlineReaderPage page) {
        super(page);
        this.precisionSearch = SearchHistoryStore.isPrecisionSearch();
        this.historyItems = SearchHistoryStore.list();

        this.field = new AeroTextField(tr("mcphoneonlinereader.page.search_hint", "输入书名或作者后回车"))
                .maxLength(64)
                .clearable(true)
                .onChanged(this::onQueryChanged)
                .onSubmit(q -> startSearch(q == null ? "" : q.strip()));
        this.searchBtn = new Widgets.IconBtn(
                () -> searching ? Glyph.STOP : Glyph.SEARCH,
                () -> {
                    if (searching) stopSearch();
                    else startSearch(field.text().strip());
                }).filled(true);
        this.retryBtn = new Widgets.Btn(() -> tr("mcphoneonlinereader.page.retry", "重试"), () -> {
            if (retryHit != null) openAggregated(retryHit, retryOrigin);
        }).style(Widgets.Btn.Style.TONAL).pad(4);
        this.list = new HitList(this::onHitTap);
        this.list.setOnLoadMore(this::loadNextPage);
        this.detail = new DetailPanels.HitDetail(true, this::openAggregated, this::openOriginPicker);
        this.discoveryPanel = new DiscoveryPanel();

        this.emptyIdle = new EmptyState(EmptyState.Art.SEARCH,
                () -> tr("mcphoneonlinereader.search.idle_title", "探索在线书库"),
                () -> tr("mcphoneonlinereader.search.idle_hint", "输入书名或作者，实时聚合已启用的书源"));
        this.emptyLoading = new EmptyState(EmptyState.Art.LOADING,
                () -> tr("mcphoneonlinereader.page.searching", "正在搜索…"),
                this::loadingProgressSubtitle);
        this.emptyNoSources = new EmptyState(EmptyState.Art.SOURCES,
                () -> tr("mcphoneonlinereader.sources.empty_title", "暂无可用书源"),
                () -> tr("mcphoneonlinereader.sources.empty_hint", "请先导入或启用至少一个 Legado 书源"))
                .action(new Widgets.Btn(() -> tr("mcphoneonlinereader.page.sources", "书源"),
                        () -> page.selectTab(OnlineReaderPage.TAB_SOURCES))
                        .style(Widgets.Btn.Style.FILLED).glyph(Glyph.GLOBE));
        this.emptyNoResult = new EmptyState(EmptyState.Art.SEARCH,
                () -> tr("mcphoneonlinereader.page.no_result", "没有搜索结果"),
                () -> precisionSearch
                        ? tr("mcphoneonlinereader.search.no_result_precision", "当前已开精确搜索，可关闭精确或切换书源范围")
                        : tr("mcphoneonlinereader.search.no_result_hint", "试试换个关键词，或切换书源分组"));
        this.emptyFailed = new EmptyState(EmptyState.Art.SEARCH,
                () -> tr("mcphoneonlinereader.page.failed", "加载失败，点按重试"),
                () -> {
                    String title = retryHit != null ? retryHit.title() : "";
                    if (lastOpenError.isBlank()) return title;
                    return title.isBlank() ? lastOpenError : (title + " · " + lastOpenError);
                })
                .action(new Widgets.Btn(() -> tr("mcphoneonlinereader.page.retry", "重试"), () -> {
                    if (retryHit != null) openAggregated(retryHit, retryOrigin);
                }).style(Widgets.Btn.Style.FILLED).glyph(Glyph.REFRESH));
    }

    private static String tr(String key, String fallback, Object... args) {
        return ModernI18n.tr(key, fallback, args);
    }

    @Override
    String title() {
        return tr("mcphoneonlinereader.page.search", "搜索");
    }

    @Override
    String chip() {
        return hits.isEmpty() ? null : String.valueOf(hits.size());
    }

    @Override
    void onShown() {
        reloadLocalCaches();
    }

    @Override
    void refresh() {
        reloadLocalCaches();
    }

    @Override
    boolean handleBack() {
        if (searching) {
            stopSearch();
            return true;
        }
        if (searchedOnce) {
            searchedOnce = false;
            hits = List.of();
            selectedKey = null;
            detail.setSelected(null);
            list.setHits(hits, null);
            list.setLoadMoreState(false, false, 2);
            reloadLocalCaches();
            return true;
        }
        return false;
    }

    private void reloadLocalCaches() {
        cachedShelf = BookStore.list();
        historyItems = SearchHistoryStore.list();
        updateShelfMatches(draftQuery);
        // 若选中的单源已被删除，自动回到全部范围
        if (scope.kind() == OnlineSearch.SearchScope.Kind.SINGLE
                && OnlineSourceLibrary.byKey(scope.value()) == null) {
            scope = OnlineSearch.SearchScope.all();
        }
    }

    private void onQueryChanged(String raw) {
        draftQuery = raw == null ? "" : raw.strip();
        updateShelfMatches(draftQuery);
        if (draftQuery.isEmpty() && !searching) {
            searchedOnce = false;
            hits = List.of();
            selectedKey = null;
            detail.setSelected(null);
            list.setHits(hits, null);
            list.setLoadMoreState(false, false, 2);
        }
    }

    private void updateShelfMatches(String q) {
        if (q == null || q.isBlank() || cachedShelf.isEmpty()) {
            shelfMatches = List.of();
            return;
        }
        String lower = q.toLowerCase(Locale.ROOT);
        List<BookStore.CachedBook> matched = new ArrayList<>();
        for (BookStore.CachedBook b : cachedShelf) {
            if (b.title().toLowerCase(Locale.ROOT).contains(lower)
                    || b.author().toLowerCase(Locale.ROOT).contains(lower)) {
                matched.add(b);
                if (matched.size() >= 4) break;
            }
        }
        shelfMatches = List.copyOf(matched);
    }

    void stopSearch() {
        generation++;
        searching = false;
        loadingMore = false;
        list.setLoadMoreState(searchedOnce && !hits.isEmpty(), false, currentPage + 2);
    }

    private void startSearch(String keyword) {
        if (keyword == null || keyword.isBlank()) return;
        field.onFocusChanged(false);
        if (!keyword.equals(field.text().strip())) {
            field.setText(keyword);
        }
        draftQuery = keyword;
        updateShelfMatches(keyword);
        SearchHistoryStore.record(keyword);
        historyItems = SearchHistoryStore.list();

        stopSearch();
        int run = ++generation;
        activeKeyword = keyword;
        currentPage = 0;
        completedSources = 0;
        totalSources = 0;
        searchedOnce = true;
        searching = true;
        loadingMore = false;
        noSourcesError = false;
        failedError = false;
        statusText = "";
        retryHit = null;
        retryOrigin = null;
        lastOpenError = "";
        searchFailures.clear();
        selectedKey = null;
        aggregator.clear();
        hits = List.of();
        hitsDirty = false;
        lastRankFlushMs = 0L;
        detail.setSelected(null);
        list.setHits(hits, null);
        list.setLoadMoreState(false, false, 2);
        list.scrollToTop();

        if (OnlineSourceLibrary.enabledSources().isEmpty()) {
            searching = false;
            noSourcesError = true;
            statusText = tr("mcphoneonlinereader.page.no_sources",
                    "没有书源。请把 Legado JSON 放入 config/mcphone-online-reader/sources/");
            return;
        }

        launchSearchPage(run, keyword, 0, scope);
    }

    private void loadNextPage() {
        if (searching || loadingMore || activeKeyword.isBlank()) return;
        int nextPage = currentPage + 1;
        int run = ++generation;
        currentPage = nextPage;
        searching = true;
        loadingMore = true;
        completedSources = 0;
        totalSources = 0;
        list.setLoadMoreState(true, true, nextPage + 2);
        launchSearchPage(run, activeKeyword, nextPage, scope);
    }

    private void launchSearchPage(int run, String keyword, int pageIndex, OnlineSearch.SearchScope activeScope) {
        OnlineHttpClient.ioExecutor().execute(() -> {
            int sources = OnlineSearch.run(keyword, pageIndex, activeScope, new OnlineSearch.Sink() {
                @Override
                public void onHits(List<OnlineSearch.Hit> batch) {
                    Minecraft.getInstance().execute(() -> appendHits(run, batch));
                }

                @Override
                public void onProgress(int done, int total) {
                    Minecraft.getInstance().execute(() -> {
                        if (page.isClosed() || generation != run) return;
                        completedSources = done;
                        totalSources = total;
                    });
                }

                @Override
                public void onFailure(SourceDiagnostics.Failure failure) {
                    Minecraft.getInstance().execute(() -> {
                        if (page.isClosed() || generation != run || failure == null) return;
                        recordSearchFailure(failure);
                    });
                }

                @Override
                public boolean stopped() {
                    return page.isClosed() || generation != run;
                }
            });
            Minecraft.getInstance().execute(() -> {
                if (page.isClosed() || generation != run) return;
                searching = false;
                loadingMore = false;
                if (hitsDirty) {
                    rebuildRankedHits();
                } else {
                    list.setLoadMoreState(!hits.isEmpty(), false, currentPage + 2);
                }
                if (hits.isEmpty() || (pageIndex == 0 && sources == 0)) {
                    statusText = tr("mcphoneonlinereader.page.no_result", "没有搜索结果");
                }
            });
        });
    }

    private void appendHits(int run, List<OnlineSearch.Hit> batch) {
        if (page.isClosed() || generation != run || batch == null || batch.isEmpty()) return;
        aggregator.addAll(batch);
        long now = System.currentTimeMillis();
        // 首屏立刻呈现，高频并发流式到达时每 45ms 合并重排一次，兼顾响应速度与渲染帧率
        if (hits.isEmpty() || (now - lastRankFlushMs) >= RANK_COALESCE_MS) {
            rebuildRankedHits();
        } else {
            hitsDirty = true;
        }
    }

    private void rebuildRankedHits() {
        hitsDirty = false;
        lastRankFlushMs = System.currentTimeMillis();
        hits = aggregator.snapshot(activeKeyword, precisionSearch);
        syncSelection();
        list.setHits(hits, selectedKey);
        list.setLoadMoreState(!searching && searchedOnce && !hits.isEmpty(), loadingMore, currentPage + 2);
    }

    private void togglePrecisionSearch() {
        precisionSearch = !precisionSearch;
        SearchHistoryStore.setPrecisionSearch(precisionSearch);
        if (searchedOnce) {
            rebuildRankedHits();
        }
        page.showToast(precisionSearch
                ? tr("mcphoneonlinereader.search.precision_on", "已开启精确搜索")
                : tr("mcphoneonlinereader.search.precision_off", "已关闭精确搜索"), 1.5f);
    }

    private void recordSearchFailure(SourceDiagnostics.Failure failure) {
        for (int i = 0; i < searchFailures.size(); i++) {
            if (searchFailures.get(i).sourceKey().equals(failure.sourceKey())) {
                searchFailures.set(i, failure);
                return;
            }
        }
        searchFailures.add(failure);
    }

    private void openFailedSourcesSheet() {
        if (searchFailures.isEmpty()) return;
        field.onFocusChanged(false);
        FailedSourcesSheet sheet = new FailedSourcesSheet(
                List.copyOf(searchFailures),
                page::refreshSourcesUi,
                msg -> page.showToast(msg, 2.6f));
        page.showOverlay(new Overlays.Sheet(sheet).fill(true));
    }

    private void openScopeSheet() {
        field.onFocusChanged(false);
        final Overlays.Sheet[] ref = new Overlays.Sheet[1];
        SearchScopeSheet sheet = new SearchScopeSheet(scope, picked -> {
            if (ref[0] != null) ref[0].dismiss();
            scope = picked;
            if (searchedOnce && !activeKeyword.isBlank()) {
                startSearch(activeKeyword);
            }
        });
        ref[0] = new Overlays.Sheet(sheet).fill(true);
        page.showOverlay(ref[0]);
    }

    private String scopeChipLabel() {
        return switch (scope.kind()) {
            case ALL -> tr("mcphoneonlinereader.search.scope_all_short", "全部源");
            case GROUP, SINGLE -> scope.displayName();
        };
    }

    private String loadingProgressSubtitle() {
        if (!statusText.isBlank()) return statusText;
        if (totalSources > 0) {
            return tr("mcphoneonlinereader.search.progress_detail", "已搜 %s/%s 源 · 命中 %s 本",
                    completedSources, totalSources, hits.size());
        }
        return tr("mcphoneonlinereader.search.searching_hint", "正在并发检索已启用书源");
    }

    private boolean showDiscoveryView() {
        if (searching || noSourcesError || failedError) return false;
        if (!searchedOnce) return true;
        return false;
    }

    private void syncSelection() {
        AggregatedHit active = null;
        if (selectedKey != null) {
            for (AggregatedHit h : hits) {
                if (HitList.keyOf(h).equals(selectedKey)) {
                    active = h;
                    break;
                }
            }
        }
        if (active == null && !hits.isEmpty()) {
            active = hits.get(0);
            selectedKey = HitList.keyOf(active);
        }
        detail.setSelected(active);
        list.setSelectedKey(selectedKey);
    }

    private void onHitTap(AggregatedHit hit) {
        field.onFocusChanged(false);
        String key = HitList.keyOf(hit);
        if (tablet) {
            if (key.equals(selectedKey)) {
                openAggregated(hit, hit.primaryOrigin());
            } else {
                selectedKey = key;
                detail.setSelected(hit);
                list.setSelectedKey(key);
            }
        } else {
            openHitSheet(hit);
        }
    }

    private void openHitSheet(AggregatedHit hit) {
        final Overlays.Sheet[] ref = new Overlays.Sheet[1];
        DetailPanels.HitDetail content = new DetailPanels.HitDetail(false,
                (h, origin) -> {
                    if (ref[0] != null) ref[0].dismiss();
                    openAggregated(h, origin);
                },
                h -> {
                    if (ref[0] != null) ref[0].dismiss();
                    openOriginPicker(h);
                });
        content.setSelected(hit);
        ref[0] = new Overlays.Sheet(content).pinHeight(true);
        page.showOverlay(ref[0]);
    }

    private void openOriginPicker(AggregatedHit hit) {
        if (hit == null || hit.origins().isEmpty()) return;
        final Overlays.Sheet[] ref = new Overlays.Sheet[1];
        BookOrigin primary = hit.primaryOrigin();
        SourceSwitcherSheet switcher = new SourceSwitcherSheet(
                hit.title(),
                hit.author(),
                null,
                primary != null ? primary.sourceKey() : "",
                primary != null ? primary.detailUrl() : "",
                hit.origins(),
                false,
                (picked, all) -> {
                    if (ref[0] != null) ref[0].dismiss();
                    openAggregated(hit, picked);
                });
        ref[0] = new Overlays.Sheet(switcher).fill(true);
        page.showOverlay(ref[0]);
    }

    void openAggregated(AggregatedHit hit, BookOrigin chosenOrigin) {
        if (hit == null) return;
        BookOrigin target = chosenOrigin != null ? chosenOrigin : hit.primaryOrigin();
        if (target == null) return;
        int run = ++generation;
        searching = true;
        failedError = false;
        retryHit = null;
        retryOrigin = null;
        statusText = tr("mcphoneonlinereader.page.loading_book", "正在加载目录：%s…", hit.title());
        page.showToast(statusText);

        String preCover = !target.coverUrl().isBlank() ? target.coverUrl() : hit.coverUrl();
        if (!preCover.isBlank()) {
            CoverTextureCache.getOrRequest(preCover, target.detailUrl());
        }

        OnlineHttpClient.ioExecutor().execute(() -> {
            try {
                OnlineBook.Opened opened = OnlineBook.openAggregated(hit, target);
                if (opened.chapterCount() == 0) throw new IllegalStateException("目录为空");
                Minecraft.getInstance().execute(() -> {
                    if (page.isClosed() || generation != run) return;
                    searching = false;
                    statusText = "";
                    page.openOpenedBook(opened);
                });
            } catch (Throwable error) {
                String reason = SourceDiagnostics.shortReason(error);
                OnlineReaderAddon.warn("打开在线书失败 {} ({}): {}", target.detailUrl(), reason, error.toString());
                Minecraft.getInstance().execute(() -> {
                    if (page.isClosed() || generation != run) return;
                    searching = false;
                    failedError = true;
                    retryHit = hit;
                    retryOrigin = target;
                    lastOpenError = reason;
                    statusText = tr("mcphoneonlinereader.diag.failed_with_reason", "加载失败：%s", reason);
                    page.showToast(statusText, 2.8f);
                });
            }
        });
    }

    private EmptyState activeEmpty() {
        if (noSourcesError) return emptyNoSources;
        if (failedError && retryHit != null) return emptyFailed;
        if (searching) return emptyLoading;
        if (searchedOnce) return emptyNoResult;
        return emptyIdle;
    }

    // ------------------------------------------------------------------
    // 布局
    // ------------------------------------------------------------------

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        laidOutSearching = searching;
        laidOutRetry = retryHit != null && !hits.isEmpty();
        int retryW = laidOutRetry ? retryBtn.prefW() + 3 : 0;

        if (!tablet) {
            barY = y + PHONE_BAR_H;
            int rightX = x + width - 6;
            searchBtn.layout(rightX - Widgets.IconBtn.SIZE, barY + 1, Widgets.IconBtn.SIZE, Widgets.IconBtn.SIZE);
            int fieldEnd = searchBtn.x() - 3;
            if (laidOutRetry) {
                int rw = retryBtn.prefW();
                retryBtn.setVisible(true);
                retryBtn.layout(fieldEnd - rw, barY + 1, rw, Widgets.BTN_H);
                fieldEnd = retryBtn.x() - 3;
            } else {
                retryBtn.setVisible(false);
            }
            field.layout(x + 6, barY, Math.max(24, fieldEnd - (x + 6)), 17);

            chipBarY = barY + 19;
            layoutControlStrip(x + 6, chipBarY, Math.max(40, width - 12));
            statusY = chipBarY + CHIP_BAR_H + 2;
            int ly = statusY + (searching ? 12 : 1);
            int lh = Math.max(0, y + height - ly);
            list.layout(x + 5, ly, Math.max(20, width - 10), lh);
            discoveryPanel.layout(x + 6, ly, Math.max(20, width - 12), lh);
            layoutEmpties(x, ly, width, lh);
            return;
        }

        barY = y + 3;
        int rightX = x + width - 5;
        searchBtn.layout(rightX - Widgets.IconBtn.SIZE, barY + 1, Widgets.IconBtn.SIZE, Widgets.IconBtn.SIZE);
        int fieldEnd = searchBtn.x() - 3;
        if (laidOutRetry) {
            int rw = retryBtn.prefW();
            retryBtn.setVisible(true);
            retryBtn.layout(fieldEnd - rw, barY + 1, rw, Widgets.BTN_H);
            fieldEnd = retryBtn.x() - 3;
        } else {
            retryBtn.setVisible(false);
        }
        int fx = x + 6;
        String t = title();
        if (width >= 182 && retryW == 0) {
            fx += Ui.boldWidth(t) + 8;
        }
        field.layout(fx, barY, Math.max(36, fieldEnd - fx), 17);

        chipBarY = barY + 19;
        layoutControlStrip(x + 6, chipBarY, Math.max(40, width - 12));
        statusY = chipBarY + CHIP_BAR_H + 1;
        int py = statusY + (searching ? 4 : 2);
        int ph = Math.max(0, y + height - 3 - py);
        int avail = width - 6 - 3;
        int mw = masterWidth(avail);
        int dw = Math.max(40, avail - mw);
        masterX = x + 3;
        masterY = py;
        masterW = mw;
        masterH = ph;
        list.layout(masterX + 3, py + 3, Math.max(20, mw - 6), Math.max(0, ph - 6));
        detail.layout(masterX + mw + 3, py, dw, ph);
        discoveryPanel.layout(x + 6, py + 2, Math.max(40, width - 12), Math.max(0, ph - 4));
        layoutEmpties(x + 3, py, width - 6, ph);
    }

    private void layoutControlStrip(int sx, int sy, int availW) {
        String precLabel = tr("mcphoneonlinereader.search.precision_short", "精确");
        precW = Ui.tw(precLabel) + 10;
        precH = CHIP_BAR_H - 1;

        boolean hasFail = !searchFailures.isEmpty();
        if (hasFail) {
            String failLabel = tr("mcphoneonlinereader.diag.fail_chip", "失败 %s", searchFailures.size());
            failW = Ui.tw(failLabel) + 10;
            failH = CHIP_BAR_H - 1;
        } else {
            failW = 0;
            failH = 0;
        }

        int reserved = precW + 4 + (hasFail ? failW + 4 : 0);
        int maxScopeW = Math.max(28, availW - reserved);
        String scopeLabel = scopeChipLabel() + " ▾";
        scopeW = Math.min(maxScopeW, Math.max(28, Ui.tw(scopeLabel) + 10));
        scopeH = CHIP_BAR_H - 1;
        scopeX = sx;
        scopeY = sy;
        precX = scopeX + scopeW + 4;
        precY = sy;
        failX = precX + precW + 4;
        failY = sy;
    }

    private void layoutEmpties(int ex, int ey, int ew, int eh) {
        emptyIdle.layout(ex, ey, ew, eh);
        emptyLoading.layout(ex, ey, ew, eh);
        emptyNoSources.layout(ex, ey, ew, eh);
        emptyNoResult.layout(ex, ey, ew, eh);
        emptyFailed.layout(ex, ey, ew, eh);
    }

    // ------------------------------------------------------------------
    // 绘制
    // ------------------------------------------------------------------

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 20 || height <= 20) return;
        AeroPalette p = g.palette();
        boolean hasInlineRetry = retryHit != null && !hits.isEmpty();
        if (searching != laidOutSearching || hasInlineRetry != laidOutRetry) {
            layout(x, y, width, height);
        }

        if (!tablet) {
            drawPhoneBar(g);
        } else if (field.x() > x + 16) {
            Ui.bold(g, title(), x + 6, barY + (17 - Ui.LINE_H) / 2, p.textPrimary());
        }
        field.render(g);
        if (retryBtn.visible()) retryBtn.render(g);
        searchBtn.render(g);

        renderControlStrip(g);

        if (searching) {
            int px = x + 6;
            int pw = width - 12;
            if (totalSources > 0) {
                float frac = Math.min(1f, completedSources / (float) totalSources);
                Ui.progress(g, px, statusY, pw, 2, frac, p.accentColor(), Ui.track(p));
            } else {
                Ui.indeterminate(g, px, statusY, pw, 2, p);
            }
            if (!tablet) {
                Ui.text(g, g.ellipsize(loadingProgressSubtitle(), pw), px, statusY + 3, p.textSecondary());
            }
        }

        if (showDiscoveryView()) {
            if (discoveryPanel.hasContent()) {
                discoveryPanel.render(g);
            } else {
                emptyIdle.render(g);
            }
            return;
        }

        if (hits.isEmpty()) {
            activeEmpty().render(g);
            return;
        }
        if (tablet) {
            g.fillRounded(masterX, masterY, masterW, masterH, 8, Ui.surface(p));
            list.render(g);
            detail.render(g);
        } else {
            list.render(g);
        }
    }

    private void renderControlStrip(AeroGraphics g) {
        AeroPalette p = g.palette();
        layoutControlStrip(x + 6, chipBarY, Math.max(40, width - 12));

        // 书源范围选择胶囊
        boolean scopeActive = !scope.isAll();
        boolean scopeHov = g.hovered(scopeX, scopeY, scopeW, scopeH);
        int scopeBg = scopeActive ? Ui.tonalStrong(p) : (scopeHov ? Ui.hover(p) : Ui.surfaceHi(p));
        int scopeFg = scopeActive ? p.accentColor() : p.textSecondary();
        g.fillRounded(scopeX, scopeY, scopeW, scopeH, scopeH / 2, scopeBg);
        Ui.textCenter(g, Ui.fit(g, scopeChipLabel() + " ▾", scopeW - 6),
                scopeX + scopeW / 2, scopeY + (scopeH - Ui.LINE_H) / 2, scopeFg);

        // 精确搜索开关胶囊
        boolean precHov = g.hovered(precX, precY, precW, precH);
        int precBg = precisionSearch ? Ui.tonalStrong(p) : (precHov ? Ui.hover(p) : Ui.surfaceHi(p));
        int precFg = precisionSearch ? p.accentColor() : p.textSecondary();
        g.fillRounded(precX, precY, precW, precH, precH / 2, precBg);
        Ui.textCenter(g, tr("mcphoneonlinereader.search.precision_short", "精确"),
                precX + precW / 2, precY + (precH - Ui.LINE_H) / 2, precFg);

        // 失败源数量胶囊（有失败时出现，点击展开失败原因清单）
        int stripEnd = precX + precW;
        if (failW > 0) {
            boolean failHov = g.hovered(failX, failY, failW, failH);
            int failBg = failHov ? AeroPalette.withAlpha(Ui.danger(p), Ui.light(p) ? 0x34 : 0x44) : Ui.dangerBg(p);
            g.fillRounded(failX, failY, failW, failH, failH / 2, failBg);
            Ui.textCenter(g, tr("mcphoneonlinereader.diag.fail_chip", "失败 %s", searchFailures.size()),
                    failX + failW / 2, failY + (failH - Ui.LINE_H) / 2, Ui.danger(p));
            stripEnd = failX + failW;
        }

        // 平板宽屏右侧展示实时进度 / 命中计数
        if (tablet) {
            int infoX = stripEnd + 6;
            int infoW = (x + width - 6) - infoX;
            if (infoW > 26) {
                String info = "";
                if (searching && totalSources > 0) {
                    info = tr("mcphoneonlinereader.search.progress_short", "%s/%s源 · %s本",
                            completedSources, totalSources, hits.size());
                } else if (searchedOnce && !hits.isEmpty()) {
                    info = tr("mcphoneonlinereader.search.result_summary", "共 %s 本", hits.size());
                }
                if (!info.isEmpty()) {
                    Ui.text(g, Ui.fit(g, info, infoW), infoX, chipBarY + (scopeH - Ui.LINE_H) / 2, p.textSecondary());
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 输入
    // ------------------------------------------------------------------

    @Override
    public void tick() {
        field.tick();
        if (hitsDirty && (System.currentTimeMillis() - lastRankFlushMs) >= RANK_COALESCE_MS) {
            rebuildRankedHits();
        }
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (!visible || !enabled) return false;
        if (clickField(field, mx, my, button)) return true;
        if (searchBtn.contains(mx, my) && searchBtn.mouseClicked(mx, my, button)) return true;
        if (retryBtn.visible() && retryBtn.contains(mx, my) && retryBtn.mouseClicked(mx, my, button)) return true;

        // 工具条胶囊点击
        if (button == 0 && mx >= scopeX && mx < scopeX + scopeW && my >= scopeY && my < scopeY + scopeH) {
            openScopeSheet();
            return true;
        }
        if (button == 0 && mx >= precX && mx < precX + precW && my >= precY && my < precY + precH) {
            togglePrecisionSearch();
            return true;
        }
        if (button == 0 && failW > 0 && mx >= failX && mx < failX + failW && my >= failY && my < failY + failH) {
            openFailedSourcesSheet();
            return true;
        }

        if (showDiscoveryView()) {
            if (discoveryPanel.hasContent()) {
                return discoveryPanel.contains(mx, my) && discoveryPanel.mouseClicked(mx, my, button);
            }
            return emptyIdle.mouseClicked(mx, my, button);
        }

        if (hits.isEmpty()) return activeEmpty().mouseClicked(mx, my, button);
        if (list.contains(mx, my) && list.mouseClicked(mx, my, button)) return true;
        return tablet && detail.contains(mx, my) && detail.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (showDiscoveryView()) return false;
        if (tablet && detail.mouseDragged(mx, my, button, dx, dy)) return true;
        return list.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        boolean r = false;
        r |= searchBtn.mouseReleased(mx, my, button);
        r |= retryBtn.mouseReleased(mx, my, button);
        r |= list.mouseReleased(mx, my, button);
        r |= detail.mouseReleased(mx, my, button);
        r |= activeEmpty().mouseReleased(mx, my, button);
        return r;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        if (showDiscoveryView() || hits.isEmpty()) return false;
        if (tablet && detail.contains(mx, my) && detail.mouseScrolled(mx, my, sx, sy)) return true;
        return list.mouseScrolled(mx, my, sx, sy);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return field.capturesKeyboard() && field.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(int codePoint, int modifiers) {
        return field.capturesKeyboard() && field.charTyped(codePoint, modifiers);
    }

    @Override
    public boolean focusable() {
        return enabled && field.focusable();
    }

    @Override
    public boolean capturesKeyboard() {
        return field.capturesKeyboard();
    }

    @Override
    public void onFocusChanged(boolean focused) {
        super.onFocusChanged(focused);
        if (!focused) field.onFocusChanged(false);
    }

    @Override
    public void onInputCancelled() {
        field.onInputCancelled();
        searchBtn.onInputCancelled();
        retryBtn.onInputCancelled();
        list.onInputCancelled();
        detail.onInputCancelled();
        emptyNoSources.onInputCancelled();
        emptyFailed.onInputCancelled();
    }

    // =========================================================================
    //  搜索前发现面板：书架即时匹配 + 持久化搜索历史胶囊
    // =========================================================================

    private final class DiscoveryPanel extends AbstractModernWidget {
        private final List<int[]> shelfRects = new ArrayList<>();
        private final List<int[]> historyRects = new ArrayList<>();
        private int clearX, clearY, clearW, clearH;

        boolean hasContent() {
            return !shelfMatches.isEmpty() || !historyItems.isEmpty();
        }

        @Override
        public int preferredHeight(int availableWidth) {
            return Math.max(40, height);
        }

        @Override
        public void render(AeroGraphics g) {
            if (!visible || width <= 20 || height <= 16) return;
            AeroPalette p = g.palette();
            shelfRects.clear();
            historyRects.clear();
            clearW = 0;

            int cy = y + 3;
            int maxBottom = y + height - 2;

            // 1. 书架即时匹配区
            if (!shelfMatches.isEmpty() && cy + 12 < maxBottom) {
                Ui.bold(g, tr("mcphoneonlinereader.search.in_shelf", "书架已有"), x, cy, p.accentColor());
                cy += 12;
                for (int i = 0; i < shelfMatches.size() && cy + 18 <= maxBottom; i++) {
                    BookStore.CachedBook book = shelfMatches.get(i);
                    boolean hov = g.hovered(x, cy, width, 17);
                    g.fillRounded(x, cy, width, 17, 5, hov ? Ui.hover(p) : Ui.surfaceHi(p));
                    String line = book.author().isBlank() ? book.title() : (book.title() + " · " + book.author());
                    Ui.text(g, Ui.fit(g, line, width - 10), x + 5, cy + (17 - Ui.LINE_H) / 2, p.textPrimary());
                    shelfRects.add(new int[]{x, cy, width, 17, i});
                    cy += 19;
                }
                cy += 3;
            }

            // 2. 搜索历史流式胶囊区
            if (!historyItems.isEmpty() && cy + 14 < maxBottom) {
                Ui.bold(g, tr("mcphoneonlinereader.search.history_title", "搜索历史"), x, cy, p.textSecondary());
                String clearLabel = tr("mcphoneonlinereader.search.history_clear", "清空");
                clearW = Ui.tw(clearLabel) + 6;
                clearH = 11;
                clearX = x + width - clearW;
                clearY = cy - 1;
                boolean chov = g.hovered(clearX, clearY, clearW, clearH);
                if (chov) g.fillRounded(clearX, clearY, clearW, clearH, 4, Ui.hover(p));
                Ui.textCenter(g, clearLabel, clearX + clearW / 2, cy, chov ? p.accentColor() : p.textSecondary());
                cy += 13;

                int cx = x;
                int pillH = 14;
                for (int i = 0; i < historyItems.size(); i++) {
                    String q = historyItems.get(i);
                    int pw = Math.min(width, Math.max(20, Ui.tw(q) + 10));
                    if (cx > x && cx + pw > x + width) {
                        cx = x;
                        cy += pillH + 3;
                    }
                    if (cy + pillH > maxBottom) break;
                    boolean hov = g.hovered(cx, cy, pw, pillH);
                    g.fillRounded(cx, cy, pw, pillH, pillH / 2, hov ? Ui.tonal(p) : Ui.surfaceHi(p));
                    Ui.textCenter(g, Ui.fit(g, q, pw - 8), cx + pw / 2, cy + (pillH - Ui.LINE_H) / 2,
                            hov ? p.accentColor() : p.textPrimary());
                    historyRects.add(new int[]{cx, cy, pw, pillH, i});
                    cx += pw + 3;
                }
            }
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            for (int[] r : shelfRects) {
                if (mx >= r[0] && mx < r[0] + r[2] && my >= r[1] && my < r[1] + r[3]) {
                    int idx = r[4];
                    if (idx >= 0 && idx < shelfMatches.size()) {
                        field.onFocusChanged(false);
                        page.openCached(shelfMatches.get(idx));
                        return true;
                    }
                }
            }
            if (button == 0 && clearW > 0 && mx >= clearX && mx < clearX + clearW
                    && my >= clearY && my < clearY + clearH) {
                SearchHistoryStore.clear();
                historyItems = List.of();
                page.showToast(tr("mcphoneonlinereader.search.history_cleared", "已清空搜索历史"), 1.5f);
                return true;
            }
            for (int[] r : historyRects) {
                if (mx >= r[0] && mx < r[0] + r[2] && my >= r[1] && my < r[1] + r[3]) {
                    int idx = r[4];
                    if (idx >= 0 && idx < historyItems.size()) {
                        String q = historyItems.get(idx);
                        if (button == 1) {
                            SearchHistoryStore.remove(q);
                            historyItems = SearchHistoryStore.list();
                        } else {
                            startSearch(q);
                        }
                        return true;
                    }
                }
            }
            return false;
        }
    }

    // =========================================================================
    //  搜索范围选择抽屉（全部书源 / 按分组 / 指定单源）
    // =========================================================================

    private static final class SearchScopeSheet extends AbstractModernWidget {
        private record Option(OnlineSearch.SearchScope scope, String label, String sub) {}

        private final OnlineSearch.SearchScope current;
        private final java.util.function.Consumer<OnlineSearch.SearchScope> onPick;
        private final List<Option> options = new ArrayList<>();
        private final VList list;

        SearchScopeSheet(OnlineSearch.SearchScope current,
                         java.util.function.Consumer<OnlineSearch.SearchScope> onPick) {
            this.current = current;
            this.onPick = onPick;
            List<LegadoSource> enabled = OnlineSourceLibrary.enabledSources();
            int runnableCount = 0;
            for (LegadoSource s : enabled) if (s.type() == 0 || s.type() == 3) runnableCount++;
            options.add(new Option(OnlineSearch.SearchScope.all(),
                    tr("mcphoneonlinereader.search.scope_all", "全部已启用书源"),
                    tr("mcphoneonlinereader.page.sources_count", "%s 个书源", runnableCount)));

            for (OnlineSourceLibrary.GroupCount gc : OnlineSourceLibrary.enabledGroups()) {
                options.add(new Option(OnlineSearch.SearchScope.group(gc.name()),
                        tr("mcphoneonlinereader.search.scope_group_item", "分组：%s", gc.name()),
                        tr("mcphoneonlinereader.page.sources_count", "%s 个书源", gc.count())));
            }

            // 同时列出前 60 个启用单源，方便定点测试单个书源
            int singleLimit = 0;
            for (LegadoSource s : enabled) {
                if (s.type() != 0 && s.type() != 3) continue;
                options.add(new Option(OnlineSearch.SearchScope.single(s.sourceKey(), s.name()),
                        s.name(),
                        s.group().isBlank() ? Ui.hostOf(s.url()) : s.group()));
                if (++singleLimit >= 60) break;
            }

            this.list = new VList() {
                @Override protected int rowHeight() { return 24; }
                @Override protected int rowCount() { return options.size(); }
                @Override protected void drawEmpty(AeroGraphics g) {}
                @Override protected void drawRow(AeroGraphics g, int index, int rx, int ry, int rw, boolean hov) {
                    AeroPalette p = g.palette();
                    Option opt = options.get(index);
                    boolean sel = opt.scope.kind() == SearchScopeSheet.this.current.kind()
                            && opt.scope.value().equals(SearchScopeSheet.this.current.value());
                    if (sel) {
                        g.fillRounded(rx, ry + 1, rw, 22, 5, Ui.tonal(p));
                        Ui.rect(g, rx, ry + 6, 2, 12, p.accentColor());
                    } else if (hov) {
                        g.fillRounded(rx, ry + 1, rw, 22, 5, Ui.hover(p));
                    }
                    Ui.text(g, Ui.fit(g, opt.label, Math.max(16, rw - 10)), rx + 5, ry + 3,
                            sel ? p.accentColor() : p.textPrimary());
                    Ui.text(g, Ui.fit(g, opt.sub, Math.max(16, rw - 10)), rx + 5, ry + 13,
                            AeroPalette.scaleAlpha(p.textSecondary(), 0.8f));
                }
                @Override protected void rowClicked(int index, double mx, double my, int rx, int ry, int rw, int button) {
                    if (index >= 0 && index < options.size() && onPick != null) {
                        onPick.accept(options.get(index).scope);
                    }
                }
            };
        }

        @Override
        public int preferredHeight(int availableWidth) {
            return 18 + Math.min(7, options.size()) * 24 + 4;
        }

        @Override
        public void layout(int x, int y, int width, int height) {
            super.layout(x, y, width, height);
            list.layout(x, y + 16, width, Math.max(24, height - 18));
        }

        @Override
        public void render(AeroGraphics g) {
            Ui.bold(g, tr("mcphoneonlinereader.search.scope_title", "选择搜索范围"),
                    x, y + 1, g.palette().textPrimary());
            list.render(g);
        }

        @Override public boolean mouseClicked(double mx, double my, int button) { return list.mouseClicked(mx, my, button); }
        @Override public boolean mouseDragged(double mx, double my, int button, double dx, double dy) { return list.mouseDragged(mx, my, button, dx, dy); }
        @Override public boolean mouseReleased(double mx, double my, int button) { return list.mouseReleased(mx, my, button); }
        @Override public boolean mouseScrolled(double mx, double my, double sx, double sy) { return list.mouseScrolled(mx, my, sx, sy); }
    }
}
