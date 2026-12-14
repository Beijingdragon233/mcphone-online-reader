package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.data.BookOrigin;
import com.mcphone.addon.onlinereader.data.BookStore;
import com.mcphone.addon.onlinereader.data.OnlineHttpClient;
import com.mcphone.addon.onlinereader.data.OnlineSearch;
import com.mcphone.addon.onlinereader.data.OnlineSourceLibrary;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;
import net.minecraft.client.Minecraft;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * 换源 / 选源底部抽屉内容：
 * <ul>
 *   <li>虚拟化 {@link VList} 展示全部候选书源，当前生效源以强调色条 + 对勾高亮</li>
 *   <li>支持「搜索更多书源」实时并发检索同类书源并流式合并（自动持久化至 {@code meta.json}）</li>
 * </ul>
 */
final class SourceSwitcherSheet extends AbstractModernWidget {

    private final String bookTitle;
    private final String bookAuthor;
    private final Path bookDir;
    private final String activeSourceKey;
    private final String activeDetailUrl;
    private final boolean allowLiveSearch;
    private final BiConsumer<BookOrigin, List<BookOrigin>> onPick;

    private List<BookOrigin> origins;
    private boolean searching;
    private int searchGen;
    private boolean closed;

    private final Widgets.Btn findBtn;
    private final OriginList list;

    SourceSwitcherSheet(String bookTitle,
                        String bookAuthor,
                        Path bookDir,
                        String activeSourceKey,
                        String activeDetailUrl,
                        List<BookOrigin> initialOrigins,
                        boolean allowLiveSearch,
                        BiConsumer<BookOrigin, List<BookOrigin>> onPick) {
        this.bookTitle = bookTitle == null ? "" : bookTitle;
        this.bookAuthor = bookAuthor == null ? "" : bookAuthor;
        this.bookDir = bookDir;
        this.activeSourceKey = activeSourceKey == null ? "" : activeSourceKey;
        this.activeDetailUrl = activeDetailUrl == null ? "" : activeDetailUrl;
        this.allowLiveSearch = allowLiveSearch;
        this.onPick = onPick;
        this.origins = new ArrayList<>(initialOrigins == null ? List.of() : initialOrigins);

        this.findBtn = new Widgets.Btn(
                () -> searching
                        ? tr("mcphoneonlinereader.page.stop_short", "停止")
                        : tr("mcphoneonlinereader.source.find_more", "搜索更多书源"),
                () -> {
                    if (searching) stopSearch();
                    else startLiveSearch();
                }
        ).style(Widgets.Btn.Style.TONAL).glyph(Glyph.SEARCH).pad(4);

        this.list = new OriginList();
    }

    private static String tr(String key, String fallback, Object... args) {
        return ModernI18n.tr(key, fallback, args);
    }

    private void stopSearch() {
        searchGen++;
        searching = false;
        findBtn.glyph(Glyph.SEARCH);
    }

    private void startLiveSearch() {
        if (bookTitle.isBlank()) return;
        stopSearch();
        int run = ++searchGen;
        searching = true;
        findBtn.glyph(Glyph.STOP);

        OnlineHttpClient.ioExecutor().execute(() -> {
            OnlineSearch.searchOrigins(bookTitle, bookAuthor, new OnlineSearch.OriginSink() {
                @Override
                public void onOrigins(List<BookOrigin> batch) {
                    Minecraft.getInstance().execute(() -> mergeIncoming(run, batch));
                }

                @Override
                public boolean stopped() {
                    return closed || searchGen != run;
                }
            });
            Minecraft.getInstance().execute(() -> {
                if (closed || searchGen != run) return;
                searching = false;
                findBtn.glyph(Glyph.SEARCH);
            });
        });
    }

    private void mergeIncoming(int run, List<BookOrigin> batch) {
        if (closed || searchGen != run || batch == null || batch.isEmpty()) return;
        int before = origins.size();
        List<BookOrigin> merged = BookOrigin.mergeDistinct(origins, batch);
        if (merged.size() != before) {
            origins = new ArrayList<>(merged);
            list.clampAfterDataChange();
            if (bookDir != null) {
                List<BookOrigin> ordered = BookOrigin.preferWithCover(origins);
                String bestCover = ordered.isEmpty() ? "" : ordered.get(0).coverUrl();
                BookStore.mergeOrigins(bookDir, bookAuthor, origins, bestCover);
            }
        }
    }

    @Override
    public int preferredHeight(int availableWidth) {
        return Math.max(100, height);
    }

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        int cy = y + 13;
        if (allowLiveSearch) {
            findBtn.setVisible(true);
            findBtn.layout(x, cy, width, Widgets.BTN_H);
            cy += Widgets.BTN_H + 5;
        } else {
            findBtn.setVisible(false);
        }
        list.layout(x, cy, width, Math.max(24, y + height - cy));
    }

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 16) return;
        AeroPalette p = g.palette();

        String t = tr("mcphoneonlinereader.source.switch", "换源");
        Ui.bold(g, t, x, y, p.textPrimary());
        String cnt = String.valueOf(origins.size());
        int cx = x + Ui.boldWidth(t) + 5;
        int cw = Ui.tw(cnt) + 8;
        if (cx + cw <= x + width) {
            g.fillRounded(cx, y - 1, cw, 11, 5, Ui.tonal(p));
            Ui.text(g, cnt, cx + 4, y, p.accentColor());
        }

        if (allowLiveSearch) {
            findBtn.render(g);
            if (searching) {
                Ui.indeterminate(g, x, findBtn.y() + findBtn.height() + 2, width, 2, p);
            }
        }
        list.render(g);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (!visible || !enabled || !contains(mx, my)) return false;
        if (allowLiveSearch && findBtn.contains(mx, my) && findBtn.mouseClicked(mx, my, button)) return true;
        return list.contains(mx, my) && list.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        return list.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        boolean r = false;
        if (allowLiveSearch) r |= findBtn.mouseReleased(mx, my, button);
        r |= list.mouseReleased(mx, my, button);
        return r;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        return list.contains(mx, my) && list.mouseScrolled(mx, my, sx, sy);
    }

    @Override
    public void onInputCancelled() {
        closed = true;
        stopSearch();
        findBtn.onInputCancelled();
        list.onInputCancelled();
    }

    private final class OriginList extends VList {

        private static final int ROW_H = 26;

        @Override
        protected int rowHeight() {
            return ROW_H;
        }

        @Override
        protected int rowCount() {
            return origins.size();
        }

        @Override
        protected void drawEmpty(AeroGraphics g) {
            AeroPalette p = g.palette();
            String msg = searching
                    ? tr("mcphoneonlinereader.page.searching", "正在搜索…")
                    : tr("mcphoneonlinereader.source.empty_origins", "暂无其他可用书源");
            Ui.textCenter(g, msg, x + width / 2, y + Math.min(height / 2, 24) - 4, p.textSecondary());
        }

        @Override
        protected void drawRow(AeroGraphics g, int index, int rx, int ry, int rw, boolean hov) {
            AeroPalette p = g.palette();
            BookOrigin origin = origins.get(index);
            boolean active = !activeSourceKey.isEmpty() && origin.matches(activeSourceKey, activeDetailUrl);
            boolean installed = OnlineSourceLibrary.byKey(origin.sourceKey()) != null;

            if (active) {
                g.fillRounded(rx, ry + 1, rw, ROW_H - 2, 5, Ui.tonal(p));
                Ui.rect(g, rx, ry + 7, 2, ROW_H - 14, p.accentColor());
            } else if (hov) {
                g.fillRounded(rx, ry + 1, rw, ROW_H - 2, 5, Ui.hover(p));
            }

            int right = rx + rw - 4;
            if (active) {
                Glyph.CHECK.draw(g, right - Glyph.S, ry + (ROW_H - Glyph.S) / 2, p.accentColor());
                right -= Glyph.S + 4;
            }

            int textX = rx + 5;
            int line1W = Math.max(12, right - textX);
            String name = origin.sourceName().isBlank() ? Ui.hostOf(origin.detailUrl()) : origin.sourceName();
            int nameColor = active ? p.accentColor() : (installed ? p.textPrimary() : p.textSecondary());
            g.drawText(g.ellipsize(name, line1W), textX, ry + 3, nameColor);

            String tag = active
                    ? tr("mcphoneonlinereader.source.current_tag", "当前")
                    : (!installed ? tr("mcphoneonlinereader.source.missing_tag", "缺失") : "");
            int tagW = tag.isEmpty() ? 0 : Ui.tw(tag) + 4;
            if (!tag.isEmpty()) {
                Ui.textRight(g, tag, right, ry + 14, active ? p.accentColor() : p.textSecondary());
            }
            int hostW = Math.max(10, right - tagW - textX);
            g.drawText(g.ellipsize(Ui.hostOf(origin.detailUrl()), hostW), textX, ry + 14,
                    AeroPalette.scaleAlpha(p.textSecondary(), 0.85f));

            if (!active && !hov) {
                Ui.hline(g, textX, ry + ROW_H - 1, Math.max(0, rx + rw - textX),
                        AeroPalette.scaleAlpha(Ui.hair(p), 0.5f));
            }
        }

        @Override
        protected void rowClicked(int index, double mx, double my, int rx, int ry, int rw, int button) {
            if (button != 0 || index < 0 || index >= origins.size()) return;
            BookOrigin picked = origins.get(index);
            closed = true;
            stopSearch();
            if (onPick != null) onPick.accept(picked, List.copyOf(origins));
        }
    }
}
