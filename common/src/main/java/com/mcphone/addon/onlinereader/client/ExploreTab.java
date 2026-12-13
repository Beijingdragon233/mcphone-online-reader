package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.data.AggregatedHit;
import com.mcphone.addon.onlinereader.data.BookAggregator;
import com.mcphone.addon.onlinereader.data.BookOrigin;
import com.mcphone.addon.onlinereader.data.OnlineBook;
import com.mcphone.addon.onlinereader.data.OnlineExplore;
import com.mcphone.addon.onlinereader.data.OnlineHttpClient;
import com.mcphone.addon.onlinereader.data.OnlineSearch;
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
import java.util.function.Consumer;

/**
 * 发现 / 书城页：自动读取已启用书源的 Legado {@code exploreUrl} 榜单与分类，
 * 支持书源切换、分类搜索切换、分页加载、封面与完整简介预览、一键开始阅读。
 */
final class ExploreTab extends TabPage {

    private static final int CHIP_BAR_H = 15;

    private List<LegadoSource> sources = List.of();
    private LegadoSource selectedSource;
    private List<OnlineExplore.Category> categories = List.of();
    private OnlineExplore.Category selectedCategory;

    private final BookAggregator aggregator = new BookAggregator();
    private List<AggregatedHit> hits = List.of();
    private String selectedKey;
    private int currentPage;
    private int generation;
    private boolean loadingCategories;
    private boolean loading;
    private boolean loadingMore;
    private boolean failed;
    private String errorReason = "";
    private boolean openedOnce;

    private final Widgets.IconBtn refreshBtn;
    private final HitList list;
    private final DetailPanels.HitDetail detail;
    private final EmptyState emptyNoSources;
    private final EmptyState emptyNoCategories;
    private final EmptyState emptyLoading;
    private final EmptyState emptyNoResult;
    private final EmptyState emptyFailed;

    private int chipBarY;
    private int srcX, srcY, srcW, srcH;
    private int catX, catY, catW, catH;
    private int masterX, masterY, masterW, masterH;

    ExploreTab(OnlineReaderPage page) {
        super(page);
        this.refreshBtn = new Widgets.IconBtn(Glyph.REFRESH, this::reloadCurrent);
        this.list = new HitList(this::onHitTap);
        this.list.setOnLoadMore(this::loadNextPage);
        this.detail = new DetailPanels.HitDetail(true, this::openBook, null);

        this.emptyNoSources = new EmptyState(EmptyState.Art.SOURCES,
                () -> tr("mcphoneonlinereader.explore.no_sources_title", "暂无支持发现的书源"),
                () -> tr("mcphoneonlinereader.explore.no_sources_hint", "启用含榜单/分类规则的 Legado 书源即可逛书城"))
                .action(new Widgets.Btn(() -> tr("mcphoneonlinereader.page.sources", "书源"),
                        () -> page.selectTab(OnlineReaderPage.TAB_SOURCES))
                        .style(Widgets.Btn.Style.FILLED).glyph(Glyph.GLOBE));
        this.emptyNoCategories = new EmptyState(EmptyState.Art.SEARCH,
                () -> tr("mcphoneonlinereader.explore.no_cat_title", "该书源未解析到分类"),
                () -> tr("mcphoneonlinereader.explore.no_cat_hint", "点击上方胶囊切换其他书源或重试"))
                .action(new Widgets.Btn(() -> tr("mcphoneonlinereader.explore.pick_source", "切换书源"),
                        this::openSourcePicker)
                        .style(Widgets.Btn.Style.TONAL).glyph(Glyph.GLOBE));
        this.emptyLoading = new EmptyState(EmptyState.Art.LOADING,
                () -> tr("mcphoneonlinereader.page.loading", "正在加载…"),
                () -> {
                    String s = selectedSource != null ? selectedSource.name() : "";
                    String c = selectedCategory != null ? selectedCategory.title() : "";
                    if (!s.isBlank() && !c.isBlank()) return s + " · " + c;
                    return s;
                });
        this.emptyNoResult = new EmptyState(EmptyState.Art.BOOKS,
                () -> tr("mcphoneonlinereader.explore.empty_list", "当前榜单暂无书籍"),
                () -> tr("mcphoneonlinereader.explore.empty_list_hint", "试试切换其他分类或刷新"))
                .action(new Widgets.Btn(() -> tr("mcphoneonlinereader.page.refresh", "刷新"),
                        this::reloadCurrent)
                        .style(Widgets.Btn.Style.TONAL).glyph(Glyph.REFRESH));
        this.emptyFailed = new EmptyState(EmptyState.Art.SEARCH,
                () -> tr("mcphoneonlinereader.page.failed", "加载失败，点按重试"),
                () -> errorReason)
                .action(new Widgets.Btn(() -> tr("mcphoneonlinereader.page.retry", "重试"),
                        this::reloadCurrent)
                        .style(Widgets.Btn.Style.FILLED).glyph(Glyph.REFRESH));
    }

    private static String tr(String key, String fallback, Object... args) {
        return ModernI18n.tr(key, fallback, args);
    }

    @Override
    String title() {
        return tr("mcphoneonlinereader.page.explore", "发现");
    }

    @Override
    String chip() {
        return hits.isEmpty() ? null : String.valueOf(hits.size());
    }

    @Override
    void onShown() {
        syncSources(!openedOnce);
        openedOnce = true;
    }

    @Override
    void refresh() {
        syncSources(false);
    }

    void stopLoading() {
        generation++;
        loading = false;
        loadingMore = false;
        loadingCategories = false;
    }

    private void syncSources(boolean autoLoad) {
        List<LegadoSource> next = OnlineExplore.exploreSources();
        this.sources = next;
        if (next.isEmpty()) {
            selectedSource = null;
            categories = List.of();
            selectedCategory = null;
            hits = List.of();
            selectedKey = null;
            detail.setSelected(null);
            list.setHits(hits, null);
            list.setLoadMoreState(false, false, 2);
            return;
        }
        boolean stillPresent = false;
        if (selectedSource != null) {
            String key = selectedSource.sourceKey();
            for (LegadoSource s : next) {
                if (s.sourceKey().equals(key)) {
                    selectedSource = s;
                    stillPresent = true;
                    break;
                }
            }
        }
        if (!stillPresent) {
            selectSource(next.get(0));
        } else if (autoLoad && hits.isEmpty() && !loading && !loadingCategories) {
            if (selectedCategory != null) {
                fetchCategory(0, false);
            } else {
                selectSource(selectedSource);
            }
        }
    }

    private void selectSource(LegadoSource src) {
        if (src == null) return;
        selectedSource = src;
        categories = List.of();
        selectedCategory = null;
        hits = List.of();
        selectedKey = null;
        aggregator.clear();
        detail.setSelected(null);
        list.setHits(hits, null);
        list.setLoadMoreState(false, false, 2);
        list.scrollToTop();
        failed = false;
        errorReason = "";

        int run = ++generation;
        loadingCategories = true;
        loading = true;
        loadingMore = false;

        OnlineHttpClient.ioExecutor().execute(() -> {
            List<OnlineExplore.Category> parsed;
            try {
                parsed = OnlineExplore.parseCategories(src);
            } catch (Throwable t) {
                OnlineReaderAddon.warn("解析书源 {} 发现分类失败: {}", src.name(), t.toString());
                parsed = List.of();
            }
            List<OnlineExplore.Category> finalCats = parsed;
            Minecraft.getInstance().execute(() -> {
                if (page.isClosed() || generation != run) return;
                loadingCategories = false;
                categories = finalCats;
                OnlineExplore.Category first = OnlineExplore.firstFetchable(finalCats);
                selectedCategory = first;
                if (first == null) {
                    loading = false;
                    return;
                }
                fetchCategory(0, false);
            });
        });
    }

    private void selectCategory(OnlineExplore.Category cat) {
        if (cat == null || cat.header() || selectedSource == null) return;
        selectedCategory = cat;
        fetchCategory(0, false);
    }

    private void reloadCurrent() {
        if (selectedSource == null) {
            syncSources(true);
            return;
        }
        if (selectedCategory == null || categories.isEmpty()) {
            selectSource(selectedSource);
            return;
        }
        fetchCategory(0, false);
    }

    private void loadNextPage() {
        if (loading || loadingMore || selectedSource == null || selectedCategory == null) return;
        fetchCategory(currentPage + 1, true);
    }

    private void fetchCategory(int pageIndex, boolean append) {
        LegadoSource src = selectedSource;
        OnlineExplore.Category cat = selectedCategory;
        if (src == null || cat == null || cat.header()) return;

        int run = ++generation;
        currentPage = pageIndex;
        loading = !append;
        loadingMore = append;
        failed = false;
        errorReason = "";
        if (!append) {
            aggregator.clear();
            hits = List.of();
            selectedKey = null;
            detail.setSelected(null);
            list.setHits(hits, null);
            list.setLoadMoreState(false, false, 2);
            list.scrollToTop();
        } else {
            list.setLoadMoreState(true, true, pageIndex + 2);
        }

        OnlineHttpClient.ioExecutor().execute(() -> {
            try {
                List<OnlineSearch.Hit> batch = OnlineExplore.fetchPage(src, cat, pageIndex);
                Minecraft.getInstance().execute(() -> {
                    if (page.isClosed() || generation != run) return;
                    loading = false;
                    loadingMore = false;
                    if (!batch.isEmpty()) {
                        aggregator.addAll(batch);
                        hits = aggregator.snapshot("", false);
                        syncSelection();
                        list.setHits(hits, selectedKey);
                        list.setLoadMoreState(true, false, currentPage + 2);
                    } else {
                        if (append) {
                            list.setLoadMoreState(false, false, currentPage + 2);
                            page.showToast(tr("mcphoneonlinereader.explore.no_more", "没有更多书籍了"), 1.6f);
                        } else {
                            hits = List.of();
                            list.setHits(hits, null);
                            list.setLoadMoreState(false, false, 2);
                        }
                    }
                });
            } catch (Throwable t) {
                String reason = SourceDiagnostics.shortReason(t);
                OnlineReaderAddon.warn("发现书城加载失败 {} / {} ({}): {}",
                        src.name(), cat.title(), reason, t.toString());
                Minecraft.getInstance().execute(() -> {
                    if (page.isClosed() || generation != run) return;
                    loading = false;
                    loadingMore = false;
                    errorReason = reason;
                    if (append) {
                        list.setLoadMoreState(!hits.isEmpty(), false, currentPage + 1);
                        page.showToast(tr("mcphoneonlinereader.diag.failed_with_reason", "加载失败：%s", reason), 2.4f);
                    } else {
                        failed = true;
                    }
                });
            }
        });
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
        String key = HitList.keyOf(hit);
        if (tablet) {
            if (key.equals(selectedKey)) {
                openBook(hit, hit.primaryOrigin());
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
                    openBook(h, origin);
                },
                null);
        content.setSelected(hit);
        ref[0] = new Overlays.Sheet(content).pinHeight(true);
        page.showOverlay(ref[0]);
    }

    private void openBook(AggregatedHit hit, BookOrigin origin) {
        if (hit == null) return;
        BookOrigin target = origin != null ? origin : hit.primaryOrigin();
        if (target == null) return;
        page.showToast(tr("mcphoneonlinereader.page.loading_book", "正在加载目录：%s…", hit.title()));
        String preCover = !target.coverUrl().isBlank() ? target.coverUrl() : hit.coverUrl();
        if (!preCover.isBlank()) {
            CoverTextureCache.getOrRequest(preCover, target.detailUrl());
        }
        int run = ++generation;
        OnlineHttpClient.ioExecutor().execute(() -> {
            try {
                OnlineBook.Opened opened = OnlineBook.openAggregated(hit, target);
                if (opened.chapterCount() == 0) throw new IllegalStateException("目录为空");
                Minecraft.getInstance().execute(() -> {
                    if (page.isClosed() || generation != run) return;
                    page.openOpenedBook(opened);
                });
            } catch (Throwable error) {
                String reason = SourceDiagnostics.shortReason(error);
                OnlineReaderAddon.warn("从书城打开书籍失败 {} ({}): {}", target.detailUrl(), reason, error.toString());
                Minecraft.getInstance().execute(() -> {
                    if (page.isClosed()) return;
                    page.showToast(tr("mcphoneonlinereader.diag.failed_with_reason", "加载失败：%s", reason), 2.8f);
                });
            }
        });
    }

    // ------------------------------------------------------------------
    // 书源 / 分类选择抽屉
    // ------------------------------------------------------------------

    private void openSourcePicker() {
        if (sources.isEmpty()) return;
        final Overlays.Sheet[] ref = new Overlays.Sheet[1];
        SourcePickerSheet sheet = new SourcePickerSheet(sources, selectedSource, picked -> {
            if (ref[0] != null) ref[0].dismiss();
            selectSource(picked);
        });
        ref[0] = new Overlays.Sheet(sheet).fill(true);
        page.showOverlay(ref[0]);
    }

    private void openCategoryPicker() {
        if (categories.isEmpty()) return;
        final Overlays.Sheet[] ref = new Overlays.Sheet[1];
        CategoryPickerSheet sheet = new CategoryPickerSheet(categories, selectedCategory, picked -> {
            if (ref[0] != null) ref[0].dismiss();
            selectCategory(picked);
        });
        ref[0] = new Overlays.Sheet(sheet).fill(true);
        page.showOverlay(ref[0]);
    }

    private EmptyState activeEmpty() {
        if (sources.isEmpty()) return emptyNoSources;
        if (loading || loadingCategories) return emptyLoading;
        if (failed) return emptyFailed;
        if (categories.isEmpty() || selectedCategory == null) return emptyNoCategories;
        return emptyNoResult;
    }

    // ------------------------------------------------------------------
    // 布局 & 绘制
    // ------------------------------------------------------------------

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        if (!tablet) {
            refreshBtn.layout(x + width - 4 - Widgets.IconBtn.SIZE,
                    y + (PHONE_BAR_H - Widgets.IconBtn.SIZE) / 2,
                    Widgets.IconBtn.SIZE, Widgets.IconBtn.SIZE);
            chipBarY = y + PHONE_BAR_H + 1;
            layoutChips(x + 6, chipBarY, Math.max(40, width - 12));
            int ly = chipBarY + CHIP_BAR_H + 3;
            int lh = Math.max(0, y + height - ly);
            list.layout(x + 5, ly, Math.max(20, width - 10), lh);
            layoutEmpties(x, ly, width, lh);
            return;
        }
        int ty = y + 3;
        refreshBtn.layout(x + width - 5 - Widgets.IconBtn.SIZE, ty, Widgets.IconBtn.SIZE, Widgets.IconBtn.SIZE);
        chipBarY = ty;
        int sx = x + 7 + Ui.boldWidth(title()) + 8;
        int availW = Math.max(40, refreshBtn.x() - 4 - sx);
        layoutChips(sx, chipBarY + 1, availW);

        int py = y + 3 + TABLET_BAR_H + 2;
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
        layoutEmpties(x + 3, py, width - 6, ph);
    }

    private void layoutChips(int sx, int sy, int availW) {
        int h = CHIP_BAR_H - 1;
        String srcLabel = (selectedSource != null ? selectedSource.name()
                : tr("mcphoneonlinereader.explore.pick_source", "选择书源")) + " ▾";
        String catLabel = (selectedCategory != null ? selectedCategory.title()
                : tr("mcphoneonlinereader.explore.pick_category", "分类")) + " ▾";
        int half = Math.max(26, (availW - 4) / 2);
        int wantSrc = Ui.tw(srcLabel) + 10;
        int wantCat = Ui.tw(catLabel) + 10;
        if (wantSrc + wantCat + 4 <= availW) {
            srcW = wantSrc;
            catW = wantCat;
        } else {
            srcW = Math.min(wantSrc, half);
            catW = Math.min(wantCat, Math.max(26, availW - srcW - 4));
        }
        srcX = sx;
        srcY = sy;
        srcH = h;
        catX = srcX + srcW + 4;
        catY = sy;
        catH = h;
    }

    private void layoutEmpties(int ex, int ey, int ew, int eh) {
        emptyNoSources.layout(ex, ey, ew, eh);
        emptyNoCategories.layout(ex, ey, ew, eh);
        emptyLoading.layout(ex, ey, ew, eh);
        emptyNoResult.layout(ex, ey, ew, eh);
        emptyFailed.layout(ex, ey, ew, eh);
    }

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 20 || height <= 20) return;
        AeroPalette p = g.palette();
        if (!tablet) {
            drawPhoneBar(g, refreshBtn.x());
        } else {
            Ui.bold(g, title(), x + 7, y + 3 + (Widgets.IconBtn.SIZE - Ui.LINE_H) / 2 + 1, p.textPrimary());
        }
        refreshBtn.render(g);

        if (!sources.isEmpty()) {
            int sx = tablet ? (x + 7 + Ui.boldWidth(title()) + 8) : (x + 6);
            int sy = tablet ? (y + 4) : (y + PHONE_BAR_H + 1);
            int availW = tablet ? Math.max(40, refreshBtn.x() - 4 - sx) : Math.max(40, width - 12);
            layoutChips(sx, sy, availW);

            String srcLabel = (selectedSource != null ? selectedSource.name()
                    : tr("mcphoneonlinereader.explore.pick_source", "选择书源")) + " ▾";
            boolean srcHov = g.hovered(srcX, srcY, srcW, srcH);
            g.fillRounded(srcX, srcY, srcW, srcH, srcH / 2, srcHov ? Ui.tonalStrong(p) : Ui.tonal(p));
            Ui.textCenter(g, Ui.fit(g, srcLabel, Math.max(12, srcW - 6)),
                    srcX + srcW / 2, srcY + (srcH - Ui.LINE_H) / 2, p.accentColor());

            if (!categories.isEmpty()) {
                String catLabel = (selectedCategory != null ? selectedCategory.title()
                        : tr("mcphoneonlinereader.explore.pick_category", "分类")) + " ▾";
                boolean catHov = g.hovered(catX, catY, catW, catH);
                g.fillRounded(catX, catY, catW, catH, catH / 2, catHov ? Ui.hover(p) : Ui.surfaceHi(p));
                Ui.textCenter(g, Ui.fit(g, catLabel, Math.max(12, catW - 6)),
                        catX + catW / 2, catY + (catH - Ui.LINE_H) / 2, p.textPrimary());
            }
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

    // ------------------------------------------------------------------
    // 输入
    // ------------------------------------------------------------------

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (!visible || !enabled) return false;
        if (refreshBtn.contains(mx, my) && refreshBtn.mouseClicked(mx, my, button)) return true;
        if (button == 0 && !sources.isEmpty()) {
            if (mx >= srcX && mx < srcX + srcW && my >= srcY && my < srcY + srcH) {
                openSourcePicker();
                return true;
            }
            if (!categories.isEmpty() && mx >= catX && mx < catX + catW && my >= catY && my < catY + catH) {
                openCategoryPicker();
                return true;
            }
        }
        if (hits.isEmpty()) {
            return activeEmpty().mouseClicked(mx, my, button);
        }
        if (list.contains(mx, my) && list.mouseClicked(mx, my, button)) return true;
        return tablet && detail.contains(mx, my) && detail.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (tablet && detail.mouseDragged(mx, my, button, dx, dy)) return true;
        return list.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        boolean r = refreshBtn.mouseReleased(mx, my, button);
        r |= list.mouseReleased(mx, my, button);
        r |= detail.mouseReleased(mx, my, button);
        r |= activeEmpty().mouseReleased(mx, my, button);
        return r;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        if (hits.isEmpty()) return false;
        if (tablet && detail.contains(mx, my) && detail.mouseScrolled(mx, my, sx, sy)) return true;
        return list.mouseScrolled(mx, my, sx, sy);
    }

    @Override
    public void onInputCancelled() {
        refreshBtn.onInputCancelled();
        list.onInputCancelled();
        detail.onInputCancelled();
        emptyNoSources.onInputCancelled();
        emptyNoCategories.onInputCancelled();
        emptyNoResult.onInputCancelled();
        emptyFailed.onInputCancelled();
    }

    // ------------------------------------------------------------------
    // 内部抽屉：书源选择 + 可搜索分类选择
    // ------------------------------------------------------------------

    private static final class SourcePickerSheet extends AbstractModernWidget {
        private final List<LegadoSource> all;
        private List<LegadoSource> filtered;
        private final String currentKey;
        private final AeroTextField searchBox;
        private final VList vlist;

        SourcePickerSheet(List<LegadoSource> all, LegadoSource current, Consumer<LegadoSource> onPick) {
            this.all = all;
            this.filtered = all;
            this.currentKey = current != null ? current.sourceKey() : "";
            this.searchBox = new AeroTextField(tr("mcphoneonlinereader.explore.search_source_hint", "筛选书源…"))
                    .maxLength(32).clearable(true).onChanged(this::filter);
            this.vlist = new VList() {
                @Override protected int rowHeight() { return 22; }
                @Override protected int rowCount() { return filtered.size(); }
                @Override protected void drawEmpty(AeroGraphics g) {}
                @Override protected void drawRow(AeroGraphics g, int idx, int rx, int ry, int rw, boolean hov) {
                    AeroPalette p = g.palette();
                    LegadoSource s = filtered.get(idx);
                    boolean sel = s.sourceKey().equals(currentKey);
                    if (sel) g.fillRounded(rx, ry + 1, rw, 20, 5, Ui.tonal(p));
                    else if (hov) g.fillRounded(rx, ry + 1, rw, 20, 5, Ui.hover(p));
                    Ui.text(g, Ui.fit(g, s.name(), Math.max(16, rw - 10)), rx + 5, ry + 3,
                            sel ? p.accentColor() : p.textPrimary());
                    String sub = s.group().isBlank() ? Ui.hostOf(s.url()) : s.group();
                    Ui.text(g, Ui.fit(g, sub, Math.max(16, rw - 10)), rx + 5, ry + 12,
                            AeroPalette.scaleAlpha(p.textSecondary(), 0.78f));
                }
                @Override protected void rowClicked(int idx, double mx, double my, int rx, int ry, int rw, int btn) {
                    if (idx >= 0 && idx < filtered.size()) onPick.accept(filtered.get(idx));
                }
            };
        }

        private void filter(String raw) {
            String q = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            if (q.isEmpty()) {
                filtered = all;
            } else {
                List<LegadoSource> out = new ArrayList<>();
                for (LegadoSource s : all) {
                    if (s.name().toLowerCase(Locale.ROOT).contains(q)
                            || s.group().toLowerCase(Locale.ROOT).contains(q)) {
                        out.add(s);
                    }
                }
                filtered = out;
            }
            vlist.scrollToTop();
        }

        @Override public int preferredHeight(int availableWidth) { return Math.max(100, height); }
        @Override public void layout(int x, int y, int w, int h) {
            super.layout(x, y, w, h);
            searchBox.layout(x, y + 13, w, 16);
            vlist.layout(x, y + 32, w, Math.max(24, h - 32));
        }
        @Override public void render(AeroGraphics g) {
            Ui.bold(g, tr("mcphoneonlinereader.explore.pick_source", "选择书源"), x, y, g.palette().textPrimary());
            searchBox.render(g);
            vlist.render(g);
        }
        @Override public void tick() { searchBox.tick(); }
        @Override public boolean mouseClicked(double mx, double my, int btn) {
            if (TabPage.clickField(searchBox, mx, my, btn)) return true;
            return vlist.contains(mx, my) && vlist.mouseClicked(mx, my, btn);
        }
        @Override public boolean mouseDragged(double mx, double my, int btn, double dx, double dy) { return vlist.mouseDragged(mx, my, btn, dx, dy); }
        @Override public boolean mouseReleased(double mx, double my, int btn) { return vlist.mouseReleased(mx, my, btn); }
        @Override public boolean mouseScrolled(double mx, double my, double sx, double sy) { return vlist.contains(mx, my) && vlist.mouseScrolled(mx, my, sx, sy); }
        @Override public boolean keyPressed(int k, int s, int m) { return searchBox.capturesKeyboard() && searchBox.keyPressed(k, s, m); }
        @Override public boolean charTyped(int cp, int m) { return searchBox.capturesKeyboard() && searchBox.charTyped(cp, m); }
        @Override public boolean focusable() { return enabled && searchBox.focusable(); }
        @Override public boolean capturesKeyboard() { return searchBox.capturesKeyboard(); }
        @Override public void onFocusChanged(boolean f) { super.onFocusChanged(f); if (!f) searchBox.onFocusChanged(false); }
        @Override public void onInputCancelled() { searchBox.onInputCancelled(); vlist.onInputCancelled(); }
    }

    private static final class CategoryPickerSheet extends AbstractModernWidget {
        private final List<OnlineExplore.Category> all;
        private List<OnlineExplore.Category> filtered;
        private final OnlineExplore.Category current;
        private final AeroTextField searchBox;
        private final VList vlist;

        CategoryPickerSheet(List<OnlineExplore.Category> all, OnlineExplore.Category current,
                            Consumer<OnlineExplore.Category> onPick) {
            this.all = all;
            this.filtered = all;
            this.current = current;
            this.searchBox = new AeroTextField(tr("mcphoneonlinereader.explore.search_category_hint", "筛选榜单或分类…"))
                    .maxLength(32).clearable(true).onChanged(this::filter);
            this.vlist = new VList() {
                @Override protected int rowHeight() { return 18; }
                @Override protected int rowCount() { return filtered.size(); }
                @Override protected void drawEmpty(AeroGraphics g) {}
                @Override protected void drawRow(AeroGraphics g, int idx, int rx, int ry, int rw, boolean hov) {
                    AeroPalette p = g.palette();
                    OnlineExplore.Category c = filtered.get(idx);
                    if (c.header()) {
                        Ui.bold(g, Ui.fit(g, c.title(), Math.max(16, rw - 8)), rx + 4, ry + 5, p.textSecondary());
                        return;
                    }
                    boolean sel = current != null && current.title().equals(c.title()) && current.url().equals(c.url());
                    if (sel) g.fillRounded(rx, ry + 1, rw, 16, 5, Ui.tonal(p));
                    else if (hov) g.fillRounded(rx, ry + 1, rw, 16, 5, Ui.hover(p));
                    Ui.text(g, Ui.fit(g, c.title(), Math.max(16, rw - 10)), rx + 6, ry + 5,
                            sel ? p.accentColor() : p.textPrimary());
                }
                @Override protected void rowClicked(int idx, double mx, double my, int rx, int ry, int rw, int btn) {
                    if (idx >= 0 && idx < filtered.size()) {
                        OnlineExplore.Category c = filtered.get(idx);
                        if (!c.header()) onPick.accept(c);
                    }
                }
            };
        }

        private void filter(String raw) {
            String q = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            if (q.isEmpty()) {
                filtered = all;
            } else {
                List<OnlineExplore.Category> out = new ArrayList<>();
                for (OnlineExplore.Category c : all) {
                    if (!c.header() && c.title().toLowerCase(Locale.ROOT).contains(q)) {
                        out.add(c);
                    }
                }
                filtered = out;
            }
            vlist.scrollToTop();
        }

        @Override public int preferredHeight(int availableWidth) { return Math.max(100, height); }
        @Override public void layout(int x, int y, int w, int h) {
            super.layout(x, y, w, h);
            searchBox.layout(x, y + 13, w, 16);
            vlist.layout(x, y + 32, w, Math.max(24, h - 32));
        }
        @Override public void render(AeroGraphics g) {
            Ui.bold(g, tr("mcphoneonlinereader.explore.pick_category", "选择榜单与分类"), x, y, g.palette().textPrimary());
            searchBox.render(g);
            vlist.render(g);
        }
        @Override public void tick() { searchBox.tick(); }
        @Override public boolean mouseClicked(double mx, double my, int btn) {
            if (TabPage.clickField(searchBox, mx, my, btn)) return true;
            return vlist.contains(mx, my) && vlist.mouseClicked(mx, my, btn);
        }
        @Override public boolean mouseDragged(double mx, double my, int btn, double dx, double dy) { return vlist.mouseDragged(mx, my, btn, dx, dy); }
        @Override public boolean mouseReleased(double mx, double my, int btn) { return vlist.mouseReleased(mx, my, btn); }
        @Override public boolean mouseScrolled(double mx, double my, double sx, double sy) { return vlist.contains(mx, my) && vlist.mouseScrolled(mx, my, sx, sy); }
        @Override public boolean keyPressed(int k, int s, int m) { return searchBox.capturesKeyboard() && searchBox.keyPressed(k, s, m); }
        @Override public boolean charTyped(int cp, int m) { return searchBox.capturesKeyboard() && searchBox.charTyped(cp, m); }
        @Override public boolean focusable() { return enabled && searchBox.focusable(); }
        @Override public boolean capturesKeyboard() { return searchBox.capturesKeyboard(); }
        @Override public void onFocusChanged(boolean f) { super.onFocusChanged(f); if (!f) searchBox.onFocusChanged(false); }
        @Override public void onInputCancelled() { searchBox.onInputCancelled(); vlist.onInputCancelled(); }
    }
}
