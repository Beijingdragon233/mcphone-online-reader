package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.data.OnlineSourceLibrary;
import com.mcphone.addon.onlinereader.data.ReaderPrefs;
import com.mcphone.addon.onlinereader.data.SourceDiagnostics;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 失败源诊断清单底部抽屉：
 * <ul>
 *   <li>列出本轮搜索或历史运行中失败的书源及其可读失败原因 + 底层技术详情；</li>
 *   <li>支持单行一键停用失效书源，以及顶部「全部停用」批量清理死源。</li>
 * </ul>
 */
final class FailedSourcesSheet extends AbstractModernWidget {

    private final List<SourceDiagnostics.Failure> failures;
    private final Runnable onSourcesChanged;
    private final Consumer<String> onToast;

    private final Widgets.BtnRow topActions = new Widgets.BtnRow().gap(3).stretch(true);
    private final Widgets.Btn tlsBtn;
    private final Widgets.Btn disableAllBtn;
    private final FailureList list;

    FailedSourcesSheet(List<SourceDiagnostics.Failure> failures,
                       Runnable onSourcesChanged,
                       Consumer<String> onToast) {
        this.failures = new ArrayList<>(failures == null ? List.of() : failures);
        this.onSourcesChanged = onSourcesChanged;
        this.onToast = onToast;

        this.tlsBtn = new Widgets.Btn(
                () -> ReaderPrefs.isLenientTls()
                        ? tr("mcphoneonlinereader.diag.lenient_tls_chip_on", "宽容证书：开")
                        : tr("mcphoneonlinereader.diag.lenient_tls_chip_off", "宽容证书：关"),
                this::toggleLenientTls
        ).style(ReaderPrefs.isLenientTls() ? Widgets.Btn.Style.FILLED : Widgets.Btn.Style.TONAL)
                .glyph(Glyph.SHIELD).pad(3);
        this.disableAllBtn = new Widgets.Btn(
                () -> tr("mcphoneonlinereader.diag.disable_all", "全部停用"),
                this::disableAllEnabled
        ).style(Widgets.Btn.Style.DANGER).pad(3);
        this.topActions.add(tlsBtn).add(disableAllBtn);
        this.list = new FailureList();
    }

    private boolean hasTlsFailure() {
        for (SourceDiagnostics.Failure f : failures) {
            if (f.category() == SourceDiagnostics.Category.TLS_ERROR) return true;
        }
        return false;
    }

    private void toggleLenientTls() {
        boolean next = !ReaderPrefs.isLenientTls();
        ReaderPrefs.setLenientTls(next);
        tlsBtn.style(next ? Widgets.Btn.Style.FILLED : Widgets.Btn.Style.TONAL);
        if (onToast != null) {
            onToast.accept(next
                    ? tr("mcphoneonlinereader.diag.lenient_tls_on", "已开启宽容证书模式（允许过期/自签名站点）")
                    : tr("mcphoneonlinereader.diag.lenient_tls_off", "已关闭宽容证书模式（恢复严格校验）"));
        }
    }

    private static String tr(String key, String fallback, Object... args) {
        return ModernI18n.tr(key, fallback, args);
    }

    private int enabledFailureCount() {
        int count = 0;
        for (SourceDiagnostics.Failure f : failures) {
            if (isSourceEnabled(f.sourceKey())) count++;
        }
        return count;
    }

    private static boolean isSourceEnabled(String sourceKey) {
        if (sourceKey == null || sourceKey.isBlank()) return false;
        for (OnlineSourceLibrary.Entry e : OnlineSourceLibrary.all()) {
            if (e.source.sourceKey().equals(sourceKey)) return e.enabled;
        }
        return false;
    }

    private static boolean sourceExists(String sourceKey) {
        return sourceKey != null && !sourceKey.isBlank() && OnlineSourceLibrary.byKey(sourceKey) != null;
    }

    private void disableOne(SourceDiagnostics.Failure f) {
        if (f == null || !sourceExists(f.sourceKey())) return;
        if (!isSourceEnabled(f.sourceKey())) return;
        OnlineSourceLibrary.setEnabled(f.sourceKey(), false);
        if (onSourcesChanged != null) onSourcesChanged.run();
        if (onToast != null) {
            onToast.accept(tr("mcphoneonlinereader.page.source_toggled_off", "已停用书源：%s", f.sourceName()));
        }
    }

    private void disableAllEnabled() {
        int disabled = 0;
        for (SourceDiagnostics.Failure f : failures) {
            if (isSourceEnabled(f.sourceKey())) {
                OnlineSourceLibrary.setEnabled(f.sourceKey(), false);
                disabled++;
            }
        }
        if (disabled > 0) {
            if (onSourcesChanged != null) onSourcesChanged.run();
            if (onToast != null) {
                onToast.accept(tr("mcphoneonlinereader.diag.disabled_count", "已停用 %s 个失败书源", disabled));
            }
        } else if (onToast != null) {
            onToast.accept(tr("mcphoneonlinereader.diag.all_already_disabled", "这些书源均已停用"));
        }
    }

    static String stageLabel(SourceDiagnostics.Stage stage) {
        if (stage == null) return tr("mcphoneonlinereader.diag.stage_search", "搜索");
        return switch (stage) {
            case SEARCH -> tr("mcphoneonlinereader.diag.stage_search", "搜索");
            case DETAIL -> tr("mcphoneonlinereader.diag.stage_detail", "目录");
            case CHAPTER -> tr("mcphoneonlinereader.diag.stage_chapter", "正文");
            case RSS_FEED -> tr("mcphoneonlinereader.diag.stage_rss_feed", "订阅列表");
            case RSS_ARTICLE -> tr("mcphoneonlinereader.diag.stage_rss_article", "订阅正文");
        };
    }

    static String relativeAge(long timestampMs) {
        long diffSec = Math.max(0L, (System.currentTimeMillis() - timestampMs) / 1000L);
        if (diffSec < 60L) return tr("mcphoneonlinereader.diag.age_just_now", "刚刚");
        long mins = diffSec / 60L;
        if (mins < 60L) return tr("mcphoneonlinereader.diag.age_minutes", "%s分钟前", mins);
        long hours = mins / 60L;
        return tr("mcphoneonlinereader.diag.age_hours", "%s小时前", hours);
    }

    @Override
    public int preferredHeight(int availableWidth) {
        return Math.max(100, height);
    }

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        int cy = y + 14;
        boolean showTls = hasTlsFailure() || ReaderPrefs.isLenientTls();
        boolean showDisable = enabledFailureCount() > 0;
        tlsBtn.setVisible(showTls);
        tlsBtn.style(ReaderPrefs.isLenientTls() ? Widgets.Btn.Style.FILLED : Widgets.Btn.Style.TONAL);
        disableAllBtn.setVisible(showDisable);
        if (showTls || showDisable) {
            int ah = topActions.preferredHeight(width);
            topActions.setVisible(true);
            topActions.layout(x, cy, width, ah);
            cy += ah + 5;
        } else {
            topActions.setVisible(false);
        }
        list.layout(x, cy, width, Math.max(24, y + height - cy));
    }

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 16) return;
        AeroPalette p = g.palette();

        String title = tr("mcphoneonlinereader.diag.failed_title", "失败源原因");
        Ui.bold(g, title, x, y, p.textPrimary());
        String cnt = String.valueOf(failures.size());
        int cx = x + Ui.boldWidth(title) + 5;
        int cw = Ui.tw(cnt) + 8;
        if (cx + cw <= x + width) {
            g.fillRounded(cx, y - 1, cw, 11, 5, Ui.dangerBg(p));
            Ui.text(g, cnt, cx + 4, y, Ui.danger(p));
        }

        if (topActions.visible()) {
            topActions.render(g);
        }
        list.render(g);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (!visible || !enabled || !contains(mx, my)) return false;
        if (topActions.visible() && topActions.contains(mx, my)
                && topActions.mouseClicked(mx, my, button)) return true;
        return list.contains(mx, my) && list.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        return list.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        boolean r = false;
        if (topActions.visible()) r |= topActions.mouseReleased(mx, my, button);
        r |= list.mouseReleased(mx, my, button);
        return r;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        return list.contains(mx, my) && list.mouseScrolled(mx, my, sx, sy);
    }

    @Override
    public void onInputCancelled() {
        topActions.onInputCancelled();
        list.onInputCancelled();
    }

    private final class FailureList extends VList {

        private static final int ROW_H = 38;

        @Override
        protected int rowHeight() {
            return ROW_H;
        }

        @Override
        protected int rowCount() {
            return failures.size();
        }

        @Override
        protected void drawEmpty(AeroGraphics g) {
            Ui.textCenter(g, tr("mcphoneonlinereader.diag.none_failed", "暂无失败源"),
                    x + width / 2, y + Math.min(height / 2, 24) - 4, g.palette().textSecondary());
        }

        @Override
        protected void drawRow(AeroGraphics g, int index, int rx, int ry, int rw, boolean hov) {
            AeroPalette p = g.palette();
            SourceDiagnostics.Failure f = failures.get(index);
            if (hov) {
                g.fillRounded(rx, ry + 1, rw, ROW_H - 2, 5, Ui.hover(p));
            }

            boolean exists = sourceExists(f.sourceKey());
            boolean enabledNow = exists && isSourceEnabled(f.sourceKey());
            int rightLimit = rx + rw - 4;
            if (exists) {
                String tag = enabledNow
                        ? tr("mcphoneonlinereader.page.source_disabled", "停用")
                        : tr("mcphoneonlinereader.diag.already_disabled_short", "已停");
                int bw = Ui.tw(tag) + 8;
                int bx = rightLimit - bw;
                if (bx > rx + 34) {
                    int bg = enabledNow ? Ui.dangerBg(p) : Ui.track(p);
                    int fg = enabledNow ? Ui.danger(p) : p.textSecondary();
                    g.fillRounded(bx, ry + 3, bw, 11, 5, bg);
                    Ui.textCenter(g, tag, bx + bw / 2, ry + 4, fg);
                    rightLimit = bx - 4;
                }
            }

            int tx = rx + 5;
            String name = f.sourceName().isBlank() ? Ui.hostOf(f.sourceKey()) : f.sourceName();
            Ui.bold(g, Ui.fit(g, name, Math.max(12, rightLimit - tx)), tx, ry + 3, p.textPrimary());

            // 第 2 行：可读失败原因（红色高亮）
            String summary = f.summary().isBlank()
                    ? tr("mcphoneonlinereader.diag.unknown_error", "未知错误") : f.summary();
            Ui.text(g, Ui.fit(g, summary, Math.max(12, rw - 10)), tx, ry + 15, Ui.danger(p));

            // 第 3 行：原始技术详情或域名
            String sub = !f.detail().isBlank() ? f.detail() : Ui.hostOf(f.sourceKey());
            Ui.text(g, Ui.fit(g, sub, Math.max(12, rw - 10)), tx, ry + 26,
                    AeroPalette.scaleAlpha(p.textSecondary(), 0.8f));

            if (!hov) {
                Ui.hline(g, tx, ry + ROW_H - 1, Math.max(0, rw - 6),
                        AeroPalette.scaleAlpha(Ui.hair(p), 0.5f));
            }
        }

        @Override
        protected void rowClicked(int index, double mx, double my, int rx, int ry, int rw, int button) {
            if (button != 0 || index < 0 || index >= failures.size()) return;
            SourceDiagnostics.Failure f = failures.get(index);
            boolean exists = sourceExists(f.sourceKey());
            boolean enabledNow = exists && isSourceEnabled(f.sourceKey());
            if (enabledNow) {
                String tag = tr("mcphoneonlinereader.page.source_disabled", "停用");
                int bw = Ui.tw(tag) + 8;
                int bx = rx + rw - 4 - bw;
                if (mx >= bx - 2 && my <= ry + 16) {
                    disableOne(f);
                    return;
                }
            }
            // 点行其余区域，弹出完整可读原因提示（适合手机窄屏查看完整错误信息）
            if (onToast != null) {
                String full = f.sourceName() + "：" + f.summary();
                if (!f.detail().isBlank() && !f.detail().contains(f.summary())) {
                    full += " (" + f.detail() + ")";
                }
                onToast.accept(full);
            }
        }
    }
}
