package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.data.BookStore;
import com.mcphone.addon.onlinereader.data.OfflineCacheManager;
import com.mcphone.addon.onlinereader.data.OnlineBook;
import com.mcphone.addon.onlinereader.data.OnlineHttpClient;
import com.mcphone.addon.onlinereader.data.ProgressStore;
import com.mcphone.addon.onlinereader.data.ReaderPrefs;
import com.mcphone.addon.onlinereader.data.SourceDiagnostics;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 书架：手机为「顶栏 + 下划线筛选 + 列表/封面网格」，平板为「工具栏 + Master 书目 + Detail 详情」。 */
final class ShelfTab extends TabPage {

    enum Group { ALL, READING, UNREAD, FINISHED }

    private List<BookStore.CachedBook> shelf = List.of();
    private List<BookStore.CachedBook> filtered = List.of();
    private Group group = Group.ALL;
    private String selectedKey;

    private final BookshelfView list;
    private final Widgets.TextTabs tabsFull;
    private final Widgets.TextTabs tabsShort;
    private Widgets.TextTabs activeTabs;
    private final Widgets.IconBtn viewBtn;
    private final Widgets.IconBtn moreBtn;
    private final List<Widgets.IconBtn> actions = new ArrayList<>();
    private final DetailPanels.BookDetail detail;
    private DetailPanels.BookDetail activeSheetDetail;
    private final Set<String> introRequestedKeys = new HashSet<>();
    private final Set<String> introFetchingKeys = new HashSet<>();
    private final Set<String> updatingKeys = new HashSet<>();
    private final DetailPanels.BookDetail.ExtraActions extraActions;
    private final EmptyState emptyAll;
    private final EmptyState emptyGroup;

    private int masterX, masterY, masterW, masterH;

    ShelfTab(OnlineReaderPage page) {
        super(page);
        this.list = new BookshelfView(this::onBookTap, this::openBookSheet);
        this.tabsFull = new Widgets.TextTabs(() -> group.ordinal(), i -> {
            group = Group.values()[i];
            apply();
        })
                .add(() -> tr("mcphoneonlinereader.shelf.group_all", "全部"))
                .add(() -> tr("mcphoneonlinereader.shelf.group_reading", "在读"))
                .add(() -> tr("mcphoneonlinereader.shelf.group_unread", "未读"))
                .add(() -> tr("mcphoneonlinereader.shelf.group_finished_short", "读完"));
        this.tabsShort = new Widgets.TextTabs(() -> group.ordinal(), i -> {
            group = Group.values()[i];
            apply();
        })
                .add(() -> tr("mcphoneonlinereader.shelf.group_all", "全部"))
                .add(() -> tr("mcphoneonlinereader.shelf.group_reading_short", "在读"))
                .add(() -> tr("mcphoneonlinereader.shelf.group_unread_short", "未读"))
                .add(() -> tr("mcphoneonlinereader.shelf.group_finished_short", "读完"));
        this.activeTabs = this.tabsFull;
        this.viewBtn = new Widgets.IconBtn(
                () -> ReaderPrefs.isShelfGrid() ? Glyph.LIST : Glyph.GRID,
                () -> {
                    ReaderPrefs.setShelfGrid(!ReaderPrefs.isShelfGrid());
                    apply();
                });
        this.moreBtn = new Widgets.IconBtn(Glyph.MORE, this::openMenu);
        actions.add(viewBtn);
        actions.add(moreBtn);
        this.extraActions = new DetailPanels.BookDetail.ExtraActions() {
            @Override public void onFetchIntro(BookStore.CachedBook b) { requestIntro(b, true); }
            @Override public void onCacheNext50(BookStore.CachedBook b) { startBookCache(b, 50); }
            @Override public void onCacheAll(BookStore.CachedBook b) { startBookCache(b, 0); }
            @Override public void onCancelCache(BookStore.CachedBook b) { cancelBookCache(b); }
            @Override public void onCheckUpdate(BookStore.CachedBook b) { checkBookUpdate(b); }
        };
        this.detail = new DetailPanels.BookDetail(true,
                page::openCached,
                page::openSourceSwitcherForCached,
                page::confirmRemoveCachedBook,
                extraActions);
        this.emptyAll = new EmptyState(EmptyState.Art.BOOKS,
                () -> tr("mcphoneonlinereader.shelf.empty_title", "书架还是空的"),
                () -> tr("mcphoneonlinereader.shelf.empty_hint", "搜索在线书籍，或导入书源后开始阅读"))
                .action(new Widgets.Btn(() -> tr("mcphoneonlinereader.page.search", "搜索"),
                        () -> page.selectTab(OnlineReaderPage.TAB_SEARCH))
                        .style(Widgets.Btn.Style.FILLED).glyph(Glyph.SEARCH))
                .action(new Widgets.Btn(() -> tr("mcphoneonlinereader.page.sources", "书源"),
                        () -> page.selectTab(OnlineReaderPage.TAB_SOURCES))
                        .style(Widgets.Btn.Style.TONAL).glyph(Glyph.GLOBE));
        this.emptyGroup = new EmptyState(EmptyState.Art.BOOKS,
                () -> tr("mcphoneonlinereader.shelf.group_empty", "当前分组暂无书籍。"),
                () -> tr("mcphoneonlinereader.shelf.group_empty_hint", "试试切换上方的筛选"));
    }

    private static String tr(String key, String fallback, Object... args) {
        return ModernI18n.tr(key, fallback, args);
    }

    @Override
    String title() {
        return tr("mcphoneonlinereader.page.shelf", "书架");
    }

    @Override
    String chip() {
        return shelf.isEmpty() ? null : String.valueOf(shelf.size());
    }

    @Override
    void onShown() {
        reload();
    }

    @Override
    void refresh() {
        reload();
    }

    int bookCount() {
        return shelf.size();
    }

    void reload() {
        shelf = BookStore.list();
        apply();
    }

    private void apply() {
        filtered = filterByGroup(shelf, group);
        BookStore.CachedBook active = null;
        if (selectedKey != null) {
            for (BookStore.CachedBook b : filtered) {
                if (b.cacheKey().equals(selectedKey)) {
                    active = b;
                    break;
                }
            }
        }
        if (active == null && !filtered.isEmpty()) active = filtered.get(0);
        selectedKey = active != null ? active.cacheKey() : null;
        detail.setSelected(active);
        if (active != null) {
            detail.setLoadingIntro(introFetchingKeys.contains(active.cacheKey()));
            detail.setCheckingUpdate(updatingKeys.contains(active.cacheKey()));
            if (tablet) requestIntro(active, false);
        }
        list.setSelectedCacheKey(selectedKey);
        list.setBooks(filtered, ReaderPrefs.isShelfGrid());
        if (width > 0) layout(x, y, width, height);
    }

    private static List<BookStore.CachedBook> filterByGroup(List<BookStore.CachedBook> all, Group group) {
        if (group == Group.ALL || all.isEmpty()) return all;
        List<BookStore.CachedBook> out = new ArrayList<>();
        for (BookStore.CachedBook cached : all) {
            ProgressStore.Spot spot = ProgressStore.get(cached.cacheKey());
            int total = Math.max(1, cached.chapters().size());
            boolean unread = spot.chapter() <= 0 && spot.page() <= 0;
            boolean finished = total > 1 && spot.chapter() >= total - 1;
            switch (group) {
                case UNREAD -> { if (unread) out.add(cached); }
                case FINISHED -> { if (finished) out.add(cached); }
                case READING -> { if (!unread && !finished) out.add(cached); }
                default -> out.add(cached);
            }
        }
        return out;
    }

    private void onBookTap(BookStore.CachedBook book) {
        if (tablet) {
            if (book.cacheKey().equals(selectedKey)) {
                page.openCached(book);
            } else {
                selectedKey = book.cacheKey();
                detail.setSelected(book);
                detail.setLoadingIntro(introFetchingKeys.contains(book.cacheKey()));
                detail.setCheckingUpdate(updatingKeys.contains(book.cacheKey()));
                requestIntro(book, false);
                list.setSelectedCacheKey(selectedKey);
            }
        } else {
            page.openCached(book);
        }
    }

    private void openMenu() {
        Overlays.Menu menu = new Overlays.Menu(moreBtn.x() + moreBtn.width(), moreBtn.y() + moreBtn.height())
                .add(Glyph.IMPORT, tr("mcphoneonlinereader.page.scan_sources", "扫描导入"), page::scanAndImportSources)
                .add(Glyph.REFRESH, tr("mcphoneonlinereader.shelf.menu_refresh", "刷新书架"), () -> {
                    reload();
                    page.showToast(tr("mcphoneonlinereader.shelf.refreshed", "书架已刷新"));
                });
        page.showOverlay(menu);
    }

    void openBookSheet(BookStore.CachedBook book) {
        final Overlays.Sheet[] ref = new Overlays.Sheet[1];
        DetailPanels.BookDetail content = new DetailPanels.BookDetail(false,
                b -> {
                    activeSheetDetail = null;
                    if (ref[0] != null) ref[0].dismiss();
                    page.openCached(b);
                },
                b -> {
                    activeSheetDetail = null;
                    if (ref[0] != null) ref[0].dismiss();
                    page.openSourceSwitcherForCached(b);
                },
                b -> {
                    activeSheetDetail = null;
                    if (ref[0] != null) ref[0].dismiss();
                    page.confirmRemoveCachedBook(b);
                },
                extraActions);
        content.setSelected(book);
        content.setLoadingIntro(introFetchingKeys.contains(book.cacheKey()));
        content.setCheckingUpdate(updatingKeys.contains(book.cacheKey()));
        activeSheetDetail = content;
        requestIntro(book, false);
        ref[0] = new Overlays.Sheet(content).pinHeight(true);
        page.showOverlay(ref[0]);
    }

    private void requestIntro(BookStore.CachedBook book, boolean force) {
        if (book == null || book.detailUrl().isBlank()) return;
        String key = book.cacheKey();
        if (!force && (!book.intro().isBlank() || introRequestedKeys.contains(key))) return;
        if (!introFetchingKeys.add(key)) return;
        introRequestedKeys.add(key);
        syncIntroLoadingState(key, true);

        BookStore.CachedBook target = force ? book.withIntro("") : book;
        OnlineHttpClient.ioExecutor().execute(() -> {
            String fetched = OnlineBook.fetchIntro(target);
            Minecraft.getInstance().execute(() -> {
                introFetchingKeys.remove(key);
                if (page.isClosed()) return;
                if (fetched != null && !fetched.isBlank()) {
                    applyFetchedIntro(key, fetched);
                } else if (force) {
                    page.showToast(tr("mcphoneonlinereader.shelf.intro_empty", "暂无简介"), 1.6f);
                }
                syncIntroLoadingState(key, false);
            });
        });
    }

    private void applyFetchedIntro(String cacheKey, String intro) {
        List<BookStore.CachedBook> updatedShelf = new ArrayList<>(shelf.size());
        BookStore.CachedBook updatedTarget = null;
        for (BookStore.CachedBook b : shelf) {
            if (b.cacheKey().equals(cacheKey)) {
                BookStore.CachedBook next = b.withIntro(intro);
                updatedShelf.add(next);
                updatedTarget = next;
            } else {
                updatedShelf.add(b);
            }
        }
        shelf = List.copyOf(updatedShelf);
        filtered = filterByGroup(shelf, group);
        list.setBooks(filtered, ReaderPrefs.isShelfGrid());
        if (updatedTarget != null) {
            if (detail.selected() != null && detail.selected().cacheKey().equals(cacheKey)) {
                detail.setSelected(updatedTarget);
            }
            if (activeSheetDetail != null && activeSheetDetail.selected() != null
                    && activeSheetDetail.selected().cacheKey().equals(cacheKey)) {
                activeSheetDetail.setSelected(updatedTarget);
            }
        }
    }

    private void syncIntroLoadingState(String cacheKey, boolean loading) {
        if (detail.selected() != null && detail.selected().cacheKey().equals(cacheKey)) {
            detail.setLoadingIntro(loading);
        }
        if (activeSheetDetail != null && activeSheetDetail.selected() != null
                && activeSheetDetail.selected().cacheKey().equals(cacheKey)) {
            activeSheetDetail.setLoadingIntro(loading);
        }
    }

    private void syncUpdateLoadingState(String cacheKey, boolean checking) {
        if (detail.selected() != null && detail.selected().cacheKey().equals(cacheKey)) {
            detail.setCheckingUpdate(checking);
        }
        if (activeSheetDetail != null && activeSheetDetail.selected() != null
                && activeSheetDetail.selected().cacheKey().equals(cacheKey)) {
            activeSheetDetail.setCheckingUpdate(checking);
        }
    }

    private void startBookCache(BookStore.CachedBook book, int maxChapters) {
        if (book == null) return;
        int from = maxChapters > 0 ? ProgressStore.get(book.cacheKey()).chapter() : 0;
        boolean started = OfflineCacheManager.startDownload(book, from, maxChapters, status ->
                Minecraft.getInstance().execute(() -> {
                    if (page.isClosed()) return;
                    if (status.failed() > 0) {
                        page.showToast(tr("mcphoneonlinereader.cache.done_partial",
                                "缓存完成：%s 成功，%s 失败", status.done(), status.failed()), 2.6f);
                    } else {
                        page.showToast(tr("mcphoneonlinereader.cache.done",
                                "离线缓存完成（%s/%s 章）", status.done(), status.total()), 2.2f);
                    }
                }));
        if (started) {
            page.showToast(maxChapters > 0
                    ? tr("mcphoneonlinereader.cache.started_n", "开始后台缓存后续 %s 章…", maxChapters)
                    : tr("mcphoneonlinereader.cache.started_all", "开始后台缓存全本…"), 2.0f);
        } else {
            page.showToast(tr("mcphoneonlinereader.cache.cannot_start", "无法启动缓存（可能已在缓存中或原书源已失效）"), 2.0f);
        }
    }

    private void cancelBookCache(BookStore.CachedBook book) {
        if (book == null) return;
        if (OfflineCacheManager.cancel(book.cacheKey())) {
            page.showToast(tr("mcphoneonlinereader.cache.cancelled", "已取消离线缓存"), 1.6f);
        }
    }

    private void checkBookUpdate(BookStore.CachedBook book) {
        if (book == null || book.detailUrl().isBlank()) return;
        String key = book.cacheKey();
        if (!updatingKeys.add(key)) return;
        syncUpdateLoadingState(key, true);
        page.showToast(tr("mcphoneonlinereader.cache.checking_toast", "正在检查《%s》目录更新…", book.title()), 1.8f);
        OnlineHttpClient.ioExecutor().execute(() -> {
            try {
                OfflineCacheManager.UpdateResult res = OfflineCacheManager.checkUpdates(book);
                Minecraft.getInstance().execute(() -> {
                    updatingKeys.remove(key);
                    if (page.isClosed()) return;
                    syncUpdateLoadingState(key, false);
                    reload();
                    if (activeSheetDetail != null && activeSheetDetail.selected() != null
                            && activeSheetDetail.selected().cacheKey().equals(key)) {
                        for (BookStore.CachedBook refreshed : shelf) {
                            if (refreshed.cacheKey().equals(key)) {
                                activeSheetDetail.setSelected(refreshed);
                                break;
                            }
                        }
                    }
                    if (res.added() > 0) {
                        page.showToast(tr("mcphoneonlinereader.cache.updated_added",
                                "发现 %s 章新内容（共 %s 章）", res.added(), res.newCount()), 2.6f);
                    } else {
                        page.showToast(tr("mcphoneonlinereader.cache.updated_none",
                                "已是最新目录（共 %s 章）", res.newCount()), 2.0f);
                    }
                });
            } catch (Throwable t) {
                String reason = SourceDiagnostics.shortReason(t);
                Minecraft.getInstance().execute(() -> {
                    updatingKeys.remove(key);
                    if (page.isClosed()) return;
                    syncUpdateLoadingState(key, false);
                    page.showToast(tr("mcphoneonlinereader.cache.update_failed",
                            "检查更新失败：%s", reason), 2.4f);
                });
            }
        });
    }

    // ------------------------------------------------------------------
    // 布局
    // ------------------------------------------------------------------

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        if (!tablet) {
            layoutActions(actions, x + width - 4, y, PHONE_BAR_H);
            int tabsW = Math.max(20, width - 16);
            activeTabs = tabsFull.minWidth() <= tabsW ? tabsFull : tabsShort;
            activeTabs.layout(x + 8, y + PHONE_BAR_H, tabsW, Widgets.TextTabs.H);
            int ly = y + PHONE_BAR_H + Widgets.TextTabs.H + 3;
            list.setShowMore(true);
            list.layout(x + 5, ly, Math.max(20, width - 10), Math.max(0, y + height - ly));
            emptyAll.layout(x, ly, width, Math.max(0, y + height - ly));
            emptyGroup.layout(x, ly, width, Math.max(0, y + height - ly));
            return;
        }
        int ty = y + 3;
        layoutActions(actions, x + width - 5, ty, Widgets.IconBtn.SIZE);
        int actionsLeft = x + width - 5 - actions.size() * (Widgets.IconBtn.SIZE + 1);
        int x0 = x + 7;
        String t = title();
        int titleW = Ui.boldWidth(t);
        int availFull = actionsLeft - 4 - x0;
        activeTabs = tabsFull.minWidth() <= availFull ? tabsFull : tabsShort;
        int natural = activeTabs.naturalWidth(8);
        if (titleW + 12 + natural + 6 <= actionsLeft - x0) x0 += titleW + 12;
        activeTabs.layout(x0, ty + 1, Math.max(20, Math.min(actionsLeft - 4 - x0, natural)), Widgets.TextTabs.H);

        int py = y + 3 + TABLET_BAR_H + 2;
        int ph = Math.max(0, y + height - 3 - py);
        int avail = width - 6 - 3;
        int mw = masterWidth(avail);
        int dw = Math.max(40, avail - mw);
        masterX = x + 3;
        masterY = py;
        masterW = mw;
        masterH = ph;
        list.setShowMore(false);
        list.layout(masterX + 3, py + 3, Math.max(20, mw - 6), Math.max(0, ph - 6));
        detail.layout(masterX + mw + 3, py, dw, ph);
        emptyAll.layout(x + 3, py, width - 6, ph);
        emptyGroup.layout(x + 3, py, width - 6, ph);
    }

    // ------------------------------------------------------------------
    // 绘制
    // ------------------------------------------------------------------

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 20 || height <= 20) return;
        AeroPalette p = g.palette();
        boolean empty = shelf.isEmpty();
        if (!tablet) {
            int rightLimit = actions.isEmpty() ? x + width - 4 : actions.get(0).x();
            drawPhoneBar(g, rightLimit);
            for (Widgets.IconBtn b : actions) b.render(g);
            if (empty) {
                emptyAll.render(g);
                return;
            }
            activeTabs.render(g);
            if (filtered.isEmpty()) emptyGroup.render(g);
            else list.render(g);
            return;
        }
        String t = title();
        if (activeTabs.x() > x + 20 || empty) {
            Ui.bold(g, t, x + 7, y + 3 + (Widgets.IconBtn.SIZE - Ui.LINE_H) / 2 + 1, p.textPrimary());
        }
        if (!empty) activeTabs.render(g);
        for (Widgets.IconBtn b : actions) b.render(g);
        if (empty) {
            emptyAll.render(g);
        } else if (filtered.isEmpty()) {
            emptyGroup.render(g);
        } else {
            g.fillRounded(masterX, masterY, masterW, masterH, 8, Ui.surface(p));
            list.render(g);
            detail.render(g);
        }
    }

    // ------------------------------------------------------------------
    // 输入
    // ------------------------------------------------------------------

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (!visible || !enabled) return false;
        boolean empty = shelf.isEmpty();
        for (Widgets.IconBtn b : actions) if (b.contains(mx, my) && b.mouseClicked(mx, my, button)) return true;
        if (empty) return emptyAll.mouseClicked(mx, my, button);
        if (activeTabs.contains(mx, my) && activeTabs.mouseClicked(mx, my, button)) return true;
        if (filtered.isEmpty()) return emptyGroup.mouseClicked(mx, my, button);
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
        boolean r = false;
        for (Widgets.IconBtn b : actions) r |= b.mouseReleased(mx, my, button);
        r |= list.mouseReleased(mx, my, button);
        r |= detail.mouseReleased(mx, my, button);
        r |= emptyAll.mouseReleased(mx, my, button);
        return r;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        if (shelf.isEmpty()) return false;
        if (tablet && detail.contains(mx, my) && detail.mouseScrolled(mx, my, sx, sy)) return true;
        return list.mouseScrolled(mx, my, sx, sy);
    }

    @Override
    public void onInputCancelled() {
        for (Widgets.IconBtn b : actions) b.onInputCancelled();
        list.onInputCancelled();
        detail.onInputCancelled();
        emptyAll.onInputCancelled();
    }
}
