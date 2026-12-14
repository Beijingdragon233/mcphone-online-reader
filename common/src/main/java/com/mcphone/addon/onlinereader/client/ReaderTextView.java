package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.compat.ReaderPlatform;
import com.mcphone.addon.onlinereader.data.OnlineTextLayout;
import com.mcphone.addon.onlinereader.data.ReaderPrefs;
import com.mcphone.addon.onlinereader.data.audio.AudiobookPlayer;
import com.mcphone.addon.onlinereader.data.audio.TextSegmenter;
import com.mcphone.modernui.api.component.AeroTextField;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.input.ModernKeyCodes;
import com.mcphone.modernui.api.motion.SmoothValue;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;
import com.mcphone.modernui.api.widget.ModernWidget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.IntFunction;

/**
 * 全出血沉浸阅读视图：
 * <ul>
 *   <li>5 套护眼纸张配色（跟随主题 / 羊皮纸 / 护眼绿 / 墨水屏 / 深夜暗）与完整排版偏好</li>
 *   <li>平板宽屏双页并排阅读模式（自动按宽屏视口分左右两栏并绘制中缝细线，步进 2 页）</li>
 *   <li>页眉书签指示灯 + 快捷键 {@code B} 切换书签；{@code Ctrl+F} / HUD 启动章内实时查找与高亮跳转</li>
 *   <li>三区触控：左 32% 上页 | 中 36% 呼出浮动 HUD | 右 32% 下页</li>
 *   <li>自适应浮动 HUD：手机 4+3 紧凑双行 / 宽屏单行 7 枚工具按钮，中英文零省略</li>
 * </ul>
 */
final class ReaderTextView extends AbstractModernWidget {

    private static final int HEADER_H = 14;
    private static final int FOOTER_H = 12;
    private static final int MAX_TEXT_W = 300;
    private static final int MAX_SPREAD_W = 460;
    private static final int SPREAD_GUTTER = 14;
    private static final int TWO_PAGE_MIN_W = 200;
    private static final int MENU_H_WIDE = 56;
    private static final int MENU_H_NARROW = 74;
    private static final int SEARCH_BAR_H = 18;

    private static final int GLFW_MOD_SHIFT = 1;

    interface HostCallbacks {
        void prevPage();
        void nextPage();
        void prevChapter();
        void nextChapter();
        void jumpToChapter(int chapterIndex);
        void openToc();
        void openTypography();
        void openAudiobook();
        void toggleDayNight();
        void openSourceSwitcher();
        void refreshChapter();
        void retryChapter();
        void onPageClamped(int clampedPage);
        boolean isCurrentBookmarked();
        void toggleBookmark(String excerpt);
    }

    private final HostCallbacks callbacks;
    private final IntFunction<String> chapterTitleLookup;
    private final Widgets.Btn retryButton;
    private final Widgets.Btn audioOpenBtn;

    // 浮动阅读 HUD
    private final SmoothValue menuAnim = new SmoothValue(0f, 16f);
    private boolean menuOpen;
    private boolean showBackChevron = true;

    private final Widgets.IconBtn prevChapBtn;
    private final Widgets.IconBtn nextChapBtn;
    private final Widgets.Btn tocBtn;
    private final Widgets.Btn styleBtn;
    private final Widgets.Btn listenBtn;
    private final Widgets.Btn searchBtn;
    private final Widgets.Btn bookmarkBtn;
    private final Widgets.Btn dayNightBtn;
    private final Widgets.Btn sourceBtn;
    private final Widgets.Btn refreshBtn;

    // 章内查找浮动条（覆盖顶栏，不改变正文排版与分页）
    private boolean searchBarOpen;
    private final AeroTextField searchField;
    private final Widgets.IconBtn searchPrevBtn;
    private final Widgets.IconBtn searchNextBtn;
    private final Widgets.IconBtn searchCloseBtn;
    private String searchQuery = "";
    private List<Integer> matchedLines = List.of();
    private Set<Integer> matchedLineSet = Set.of();
    private int activeMatchIdx = -1;

    // 页眉书签与听书指示点击热区
    private int bmHitX, bmHitY, bmHitW, bmHitH;
    private int audioHitX, audioHitY, audioHitW, audioHitH;

    // 听书朗读同步高亮 & 纯有声章节态
    private String activeBookKey = "";
    private String spokenText = "";
    private double spokenHintFraction = -1.0;
    private double spokenSegmentProgress = 0.0;
    private boolean pendingSpokenAutoFollow;
    private boolean spokenMatchAttempted;
    private int spokenStartLine = -1;
    private int spokenEndLine = -1;
    private int spokenMatchPos = -1;
    private int spokenMatchEnd = -1;
    private int lastAutoFollowedPage = -1;
    private Set<Integer> spokenLineSet = Set.of();
    private boolean audioOnlyChapter;

    private boolean sliderDragging;
    private float sliderValue;
    private int previewChapter = -1;
    private int menuTopY;
    private int trackX;
    private int trackY;
    private int trackW;
    private int trackH = 15;

    // 排版与章节状态
    private String bookTitle = "";
    private int chapterIndex;
    private int totalChapters = 1;
    private String chapterText = "";
    private int chapterVersion = -1;
    private int currentPage;
    private boolean jumpToLastOnLayout;

    private String statusMessage = "";
    private boolean failed;

    private List<FormattedCharSequence> lines = List.of();
    private List<String> lineTexts = List.of();
    private String layoutHay = "";
    private int[] layoutLineOffsets = new int[0];
    private int laidOutVersion = -1;
    private int laidOutWidth = -1;
    private int laidOutSpacing = -1;
    private boolean laidOutIndent;
    private boolean laidOutTwoPage;
    private int lastLineHeight = 9;

    ReaderTextView(HostCallbacks callbacks, IntFunction<String> chapterTitleLookup) {
        this.callbacks = callbacks;
        this.chapterTitleLookup = chapterTitleLookup;

        this.retryButton = new Widgets.Btn(
                () -> ModernI18n.tr("mcphoneonlinereader.page.retry", "重试"),
                callbacks::retryChapter
        ).style(Widgets.Btn.Style.FILLED).glyph(Glyph.REFRESH);

        this.audioOpenBtn = new Widgets.Btn(
                () -> AudiobookPlayer.get().snapshot().isPlaying()
                        ? ModernI18n.tr("mcphoneonlinereader.audio.open_panel", "打开听书控制")
                        : ModernI18n.tr("mcphoneonlinereader.audio.start_listen", "开始听书"),
                callbacks::openAudiobook
        ).style(Widgets.Btn.Style.FILLED).glyph(Glyph.PLAY);

        this.prevChapBtn = new Widgets.IconBtn(Glyph.CHEV_L, () -> {
            callbacks.prevChapter();
            syncSliderToChapter();
        });
        this.nextChapBtn = new Widgets.IconBtn(Glyph.CHEV_R, () -> {
            callbacks.nextChapter();
            syncSliderToChapter();
        });

        this.tocBtn = new Widgets.Btn(
                () -> ModernI18n.tr("mcphoneonlinereader.page.toc", "目录"),
                () -> {
                    setMenuOpen(false);
                    callbacks.openToc();
                }
        ).style(Widgets.Btn.Style.TONAL).glyph(Glyph.TOC).pad(2);

        this.styleBtn = new Widgets.Btn(
                () -> ModernI18n.tr("mcphoneonlinereader.reader.typography", "排版"),
                () -> {
                    setMenuOpen(false);
                    callbacks.openTypography();
                }
        ).style(Widgets.Btn.Style.TONAL).glyph(Glyph.TYPE).pad(2);

        this.listenBtn = new Widgets.Btn(
                () -> AudiobookPlayer.get().snapshot().isForBook(activeBookKey)
                        ? ModernI18n.tr("mcphoneonlinereader.audio.listening_short", "听书中")
                        : ModernI18n.tr("mcphoneonlinereader.audio.listen_short", "听书"),
                () -> {
                    setMenuOpen(false);
                    callbacks.openAudiobook();
                }
        ).style(Widgets.Btn.Style.TONAL).glyph(Glyph.PLAY).pad(2);

        this.searchBtn = new Widgets.Btn(
                () -> ModernI18n.tr("mcphoneonlinereader.reader.find_short", "查找"),
                () -> {
                    setMenuOpen(false);
                    openSearch();
                }
        ).style(Widgets.Btn.Style.TONAL).glyph(Glyph.SEARCH).pad(2);

        this.bookmarkBtn = new Widgets.Btn(
                () -> callbacks.isCurrentBookmarked()
                        ? ModernI18n.tr("mcphoneonlinereader.bookmark.saved_short", "已存")
                        : ModernI18n.tr("mcphoneonlinereader.bookmark.tab", "书签"),
                () -> callbacks.toggleBookmark(currentExcerpt())
        ).style(Widgets.Btn.Style.TONAL).glyph(Glyph.CHECK).pad(2);

        this.dayNightBtn = new Widgets.Btn(
                () -> ReaderPrefs.paperTheme().dark
                        ? ModernI18n.tr("mcphoneonlinereader.reader.day_mode", "日间")
                        : ModernI18n.tr("mcphoneonlinereader.reader.night_mode", "夜间"),
                callbacks::toggleDayNight
        ).style(Widgets.Btn.Style.TONAL).glyph(Glyph.CONTRAST).pad(2);

        this.sourceBtn = new Widgets.Btn(
                () -> ModernI18n.tr("mcphoneonlinereader.source.switch_short", "换源"),
                () -> {
                    setMenuOpen(false);
                    callbacks.openSourceSwitcher();
                }
        ).style(Widgets.Btn.Style.TONAL).glyph(Glyph.GLOBE).pad(2);

        this.refreshBtn = new Widgets.Btn(
                () -> ModernI18n.tr("mcphoneonlinereader.reader.reload_short", "刷新"),
                () -> {
                    setMenuOpen(false);
                    callbacks.refreshChapter();
                }
        ).style(Widgets.Btn.Style.TONAL).glyph(Glyph.REFRESH).pad(2);

        this.searchField = new AeroTextField(ModernI18n.tr("mcphoneonlinereader.reader.find_hint", "章内查找…"))
                .maxLength(40)
                .clearable(true)
                .onChanged(this::onSearchQueryChanged)
                .onSubmit(q -> jumpSearchMatch(1));
        this.searchPrevBtn = new Widgets.IconBtn(Glyph.CHEV_L, () -> jumpSearchMatch(-1));
        this.searchNextBtn = new Widgets.IconBtn(Glyph.CHEV_R, () -> jumpSearchMatch(1));
        this.searchCloseBtn = new Widgets.IconBtn(Glyph.CLOSE, this::closeSearch);
    }

    void setShowBackChevron(boolean show) {
        this.showBackChevron = show;
    }

    void setBookContext(String bookTitle, int chapterIndex, int totalChapters) {
        setBookContext("", bookTitle, chapterIndex, totalChapters);
    }

    void setBookContext(String bookKey, String bookTitle, int chapterIndex, int totalChapters) {
        this.activeBookKey = bookKey == null ? "" : bookKey;
        this.bookTitle = bookTitle == null ? "" : bookTitle;
        this.chapterIndex = Math.max(0, chapterIndex);
        this.totalChapters = Math.max(1, totalChapters);
        syncSliderToChapter();
    }

    String chapterText() {
        return chapterText;
    }

    void setAudioOnlyChapter(boolean audioOnly) {
        this.audioOnlyChapter = audioOnly;
        if (audioOnly) {
            this.statusMessage = "";
            this.failed = false;
        }
    }

    /** 同步听书当前朗读片段高亮；{@code autoFollow == true} 时自动翻到该段所在页。 */
    void setSpokenHighlight(String text, boolean autoFollow) {
        setSpokenHighlight(text, -1.0, 0.0, autoFollow);
    }

    /**
     * 同步听书当前朗读片段高亮（支持按朗读进度比例 {@code hintFraction ∈ [0, 1]} 就近消歧，
     * 避免全章重复短句如「嗯。」误跳回章首）。
     */
    void setSpokenHighlight(String text, double hintFraction, boolean autoFollow) {
        setSpokenHighlight(text, hintFraction, 0.0, autoFollow);
    }

    /**
     * 同步听书当前朗读片段高亮与段内实时进度 {@code segmentProgress ∈ [0, 1]}：
     * <ul>
     *   <li>切换片段时自动定位到当前朗读位置所在页；</li>
     *   <li>同一长段跨页时，随段内朗读进度推进到被截断到下一页的行时自动翻页，无需等到下一段开始。</li>
     * </ul>
     */
    void setSpokenHighlight(String text, double hintFraction, double segmentProgress, boolean autoFollow) {
        String clean = text == null ? "" : text.trim();
        double normHint = (hintFraction >= 0.0 && hintFraction <= 1.0) ? hintFraction : -1.0;
        double normProg = Double.isFinite(segmentProgress) ? Math.max(0.0, Math.min(1.0, segmentProgress)) : 0.0;
        boolean textChanged = !clean.equals(this.spokenText);
        this.spokenSegmentProgress = normProg;
        if (clean.isEmpty()) {
            this.spokenText = "";
            this.spokenHintFraction = -1.0;
            this.pendingSpokenAutoFollow = false;
            clearSpokenMatch();
            return;
        }
        if (!statusMessage.isEmpty() || lineTexts.isEmpty()) {
            this.spokenText = clean;
            this.spokenHintFraction = normHint;
            this.pendingSpokenAutoFollow = this.pendingSpokenAutoFollow || autoFollow;
            return;
        }
        boolean needRematch = textChanged || autoFollow || !spokenMatchAttempted;
        this.spokenText = clean;
        if (needRematch) {
            this.spokenHintFraction = normHint;
            recomputeSpokenHighlight(autoFollow);
        } else {
            followActiveSpokenLine(false);
        }
    }

    private void clearSpokenMatch() {
        this.spokenMatchAttempted = false;
        this.spokenStartLine = -1;
        this.spokenEndLine = -1;
        this.spokenMatchPos = -1;
        this.spokenMatchEnd = -1;
        this.lastAutoFollowedPage = -1;
        this.spokenLineSet = Set.of();
    }

    private void recomputeSpokenHighlight(boolean autoFollow) {
        this.spokenMatchAttempted = true;
        if (spokenText.isEmpty() || lineTexts.isEmpty() || layoutLineOffsets.length < 2) {
            this.spokenStartLine = -1;
            this.spokenEndLine = -1;
            this.spokenMatchPos = -1;
            this.spokenMatchEnd = -1;
            this.spokenLineSet = Set.of();
            return;
        }
        String needle = stripForMatch(spokenText);
        if (needle.length() < 2) {
            this.spokenStartLine = -1;
            this.spokenEndLine = -1;
            this.spokenMatchPos = -1;
            this.spokenMatchEnd = -1;
            this.spokenLineSet = Set.of();
            return;
        }
        String probe = needle.length() > 14 ? needle.substring(0, 14) : needle;
        String tailProbe = needle.length() > 14 ? needle.substring(needle.length() - 10) : "";

        int startLine = -1;
        int endLine = -1;
        String hay = layoutHay;
        int matchPos = findBestMatchOffset(hay, probe, spokenHintFraction);
        if (matchPos < 0 && needle.length() > 14) {
            matchPos = findBestMatchOffset(hay, needle.substring(0, 8), spokenHintFraction);
        }
        int matchEnd = -1;
        if (matchPos >= 0) {
            matchEnd = Math.min(hay.length(), matchPos + needle.length());
            if (!tailProbe.isEmpty()) {
                int tailSearchFrom = Math.max(matchPos, matchPos + needle.length() - tailProbe.length() - 20);
                int tp = hay.indexOf(tailProbe, tailSearchFrom);
                if (tp >= matchPos && tp - matchPos < needle.length() + 40) {
                    matchEnd = Math.min(hay.length(), tp + tailProbe.length());
                }
            }
            matchEnd = Math.max(matchPos + 1, matchEnd);
            for (int i = 0; i < lineTexts.size(); i++) {
                int ls = layoutLineOffsets[i];
                int le = layoutLineOffsets[i + 1];
                if (le > matchPos && ls < matchEnd) {
                    if (startLine < 0) startLine = i;
                    endLine = i;
                }
            }
        }
        if (startLine < 0) {
            this.spokenStartLine = -1;
            this.spokenEndLine = -1;
            this.spokenMatchPos = -1;
            this.spokenMatchEnd = -1;
            this.spokenLineSet = Set.of();
            return;
        }
        Set<Integer> hl = new HashSet<>();
        for (int i = startLine; i <= endLine; i++) hl.add(i);
        this.spokenStartLine = startLine;
        this.spokenEndLine = endLine;
        this.spokenMatchPos = matchPos;
        this.spokenMatchEnd = matchEnd;
        this.spokenLineSet = hl;

        int activeLine = TextSegmenter.resolveActiveLine(layoutLineOffsets, matchPos, matchEnd,
                startLine, endLine, spokenSegmentProgress);
        int activePage = pageForLine(activeLine);
        this.lastAutoFollowedPage = activePage;
        if (autoFollow) {
            jumpToPage(activePage);
        }
    }

    private void followActiveSpokenLine(boolean forceFollow) {
        if (spokenStartLine < 0 || layoutLineOffsets.length < 2) return;
        int activeLine = TextSegmenter.resolveActiveLine(layoutLineOffsets, spokenMatchPos, spokenMatchEnd,
                spokenStartLine, spokenEndLine, spokenSegmentProgress);
        int activePage = pageForLine(activeLine);
        if (forceFollow || lastAutoFollowedPage < 0 || activePage != lastAutoFollowedPage) {
            lastAutoFollowedPage = activePage;
            jumpToPage(activePage);
        }
    }

    /** 若存在多个相同匹配片段且提供了进度提示，则选择距预期字符偏移最近的命中位置。 */
    private static int findBestMatchOffset(String hay, String probe, double hintFraction) {
        int first = hay.indexOf(probe);
        if (first < 0 || hintFraction < 0.0) return first;
        int second = hay.indexOf(probe, first + 1);
        if (second < 0) return first;
        int expected = (int) Math.round(hay.length() * hintFraction);
        int bestPos = first;
        int bestDist = Math.abs(first - expected);
        int cur = second;
        while (cur >= 0) {
            int dist = Math.abs(cur - expected);
            if (dist < bestDist) {
                bestDist = dist;
                bestPos = cur;
            }
            cur = hay.indexOf(probe, cur + 1);
        }
        return bestPos;
    }

    private static String stripForMatch(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c) && c != '\u3000'
                    && c != '\u200B' && c != '\u200C' && c != '\u200D' && c != '\uFEFF') {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    void setChapterContent(int version, String text, int page, boolean jumpToLast) {
        this.chapterVersion = version;
        this.chapterText = text == null ? "" : text;
        this.currentPage = Math.max(0, page);
        this.jumpToLastOnLayout = jumpToLast;
        this.audioOnlyChapter = false;
        this.statusMessage = "";
        this.failed = false;
        this.laidOutVersion = -1;
        this.lines = List.of();
        this.lineTexts = List.of();
        this.layoutHay = "";
        this.layoutLineOffsets = new int[0];
        this.matchedLines = List.of();
        this.matchedLineSet = Set.of();
        this.activeMatchIdx = -1;
        clearSpokenMatch();
        if (!this.spokenText.isEmpty()) {
            this.pendingSpokenAutoFollow = true;
        }
        syncSliderToChapter();
    }

    void setPage(int page) {
        int normalized = Math.max(0, page);
        if (isTwoPageActive()) {
            normalized -= (normalized % 2);
        }
        this.currentPage = normalized;
        this.jumpToLastOnLayout = false;
    }

    int currentPage() {
        return currentPage;
    }

    void setStatus(String message, boolean failed) {
        this.statusMessage = message == null ? "" : message;
        this.failed = failed;
    }

    void invalidateTypography() {
        this.laidOutVersion = -1;
        this.lines = List.of();
        this.lineTexts = List.of();
        this.layoutHay = "";
        this.layoutLineOffsets = new int[0];
        this.spokenMatchAttempted = false;
    }

    boolean isTwoPageActive() {
        return ReaderPrefs.isTwoPageSpread() && width >= TWO_PAGE_MIN_W;
    }

    int pageStep() {
        return isTwoPageActive() ? 2 : 1;
    }

    boolean isMenuOpen() {
        return menuOpen;
    }

    void setMenuOpen(boolean open) {
        this.menuOpen = open;
        this.menuAnim.setTarget(open ? 1f : 0f);
        if (open) {
            syncSliderToChapter();
        } else {
            sliderDragging = false;
            previewChapter = -1;
        }
    }

    void toggleMenu() {
        setMenuOpen(!menuOpen);
    }

    boolean isSearchOpen() {
        return searchBarOpen;
    }

    void openSearch() {
        if (!statusMessage.isEmpty()) return;
        setMenuOpen(false);
        searchBarOpen = true;
        searchField.onFocusChanged(true);
        layoutSearchBar();
        if (!searchQuery.isEmpty()) {
            recomputeSearchMatches(false);
        }
    }

    void closeSearch() {
        searchBarOpen = false;
        searchField.onFocusChanged(false);
        matchedLines = List.of();
        matchedLineSet = Set.of();
        activeMatchIdx = -1;
    }

    /** 提取当前页首段可见纯文本作为书签摘录。 */
    String currentExcerpt() {
        Font font = Minecraft.getInstance().font;
        ensureLayout(font);
        if (lineTexts.isEmpty()) return "";
        int perPage = linesPerPage(font);
        int from = Math.max(0, Math.min(lineTexts.size() - 1, currentPage * perPage));
        int to = Math.min(lineTexts.size(), from + 3);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            String t = lineTexts.get(i).trim();
            if (t.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(t);
            if (sb.length() >= 48) break;
        }
        return sb.toString();
    }

    private void onSearchQueryChanged(String raw) {
        searchQuery = raw == null ? "" : raw.trim();
        recomputeSearchMatches(true);
    }

    private void recomputeSearchMatches(boolean jumpToFirst) {
        if (searchQuery.isEmpty() || lineTexts.isEmpty()) {
            matchedLines = List.of();
            matchedLineSet = Set.of();
            activeMatchIdx = -1;
            return;
        }
        String needle = searchQuery.toLowerCase(Locale.ROOT);
        List<Integer> hits = new ArrayList<>();
        Set<Integer> hitSet = new HashSet<>();
        for (int i = 0; i < lineTexts.size(); i++) {
            if (lineTexts.get(i).toLowerCase(Locale.ROOT).contains(needle)) {
                hits.add(i);
                hitSet.add(i);
            }
        }
        matchedLines = hits;
        matchedLineSet = hitSet;
        if (hits.isEmpty()) {
            activeMatchIdx = -1;
            return;
        }
        if (jumpToFirst || activeMatchIdx < 0 || activeMatchIdx >= hits.size()) {
            // 优先定位到当前页或之后的第一个匹配项，找不到则回到第 0 项
            Font font = Minecraft.getInstance().font;
            int curLineStart = currentPage * linesPerPage(font);
            int picked = 0;
            for (int i = 0; i < hits.size(); i++) {
                if (hits.get(i) >= curLineStart) {
                    picked = i;
                    break;
                }
            }
            activeMatchIdx = picked;
            jumpToLine(hits.get(activeMatchIdx));
        }
    }

    private void jumpSearchMatch(int delta) {
        if (matchedLines.isEmpty()) return;
        if (activeMatchIdx < 0) {
            activeMatchIdx = 0;
        } else {
            activeMatchIdx = (activeMatchIdx + delta + matchedLines.size()) % matchedLines.size();
        }
        jumpToLine(matchedLines.get(activeMatchIdx));
    }

    private int pageForLine(int lineIndex) {
        Font font = Minecraft.getInstance().font;
        return TextSegmenter.pageIndexForLine(lineIndex, linesPerPage(font), isTwoPageActive());
    }

    private void jumpToPage(int targetPage) {
        if (targetPage != currentPage) {
            currentPage = targetPage;
            callbacks.onPageClamped(currentPage);
        }
    }

    private void jumpToLine(int lineIndex) {
        jumpToPage(pageForLine(lineIndex));
    }

    private void syncSliderToChapter() {
        if (sliderDragging) return;
        this.sliderValue = totalChapters <= 1 ? 0f : (float) chapterIndex / (totalChapters - 1);
        previewChapter = -1;
    }

    int pageCount(Font font) {
        ensureLayout(font);
        int perPage = linesPerPage(font);
        return Math.max(1, (lines.size() + perPage - 1) / perPage);
    }

    private int totalContentWidth() {
        int padX = ReaderPrefs.horizontalMarginPixels() + 2;
        int inner = Math.max(24, width - padX * 2);
        return isTwoPageActive()
                ? Math.min(Math.max(80, inner), MAX_SPREAD_W)
                : Math.min(inner, MAX_TEXT_W);
    }

    private int columnWidth() {
        int total = totalContentWidth();
        if (isTwoPageActive()) {
            return Math.max(36, (total - SPREAD_GUTTER) / 2);
        }
        return total;
    }

    private int bodyTopY() {
        return y + HEADER_H + 3;
    }

    private int bodyBottomY() {
        return y + height - FOOTER_H - 3;
    }

    private int linesPerPage(Font font) {
        int lineH = (font != null ? font.lineHeight : lastLineHeight) + ReaderPrefs.lineSpacingPixels();
        int availH = Math.max(lineH, bodyBottomY() - bodyTopY());
        return Math.max(1, availH / Math.max(1, lineH));
    }

    private void ensureLayout(Font font) {
        if (font == null) return;
        lastLineHeight = font.lineHeight;
        boolean twoPage = isTwoPageActive();
        int colW = columnWidth();
        int spacing = ReaderPrefs.lineSpacingPixels();
        boolean indent = ReaderPrefs.isFirstLineIndent();
        if (laidOutVersion == chapterVersion && laidOutWidth == colW
                && laidOutSpacing == spacing && laidOutIndent == indent
                && laidOutTwoPage == twoPage) {
            return;
        }
        laidOutVersion = chapterVersion;
        laidOutWidth = colW;
        laidOutSpacing = spacing;
        laidOutIndent = indent;
        laidOutTwoPage = twoPage;

        String prepared = indent ? applyFirstLineIndent(chapterText) : chapterText;
        lines = OnlineTextLayout.layout(prepared, font, colW);
        List<String> plains = new ArrayList<>(lines.size());
        StringBuilder joined = new StringBuilder();
        int[] offsets = new int[lines.size() + 1];
        for (int i = 0; i < lines.size(); i++) {
            String plain = extractPlainText(lines.get(i));
            plains.add(plain);
            offsets[i] = joined.length();
            joined.append(stripForMatch(plain));
        }
        offsets[lines.size()] = joined.length();
        lineTexts = plains;
        layoutHay = joined.toString();
        layoutLineOffsets = offsets;

        int perPage = linesPerPage(font);
        int pages = Math.max(1, (lines.size() + perPage - 1) / perPage);
        int nextPage = jumpToLastOnLayout
                ? Math.max(0, pages - 1)
                : Math.max(0, Math.min(currentPage, pages - 1));
        if (twoPage) {
            nextPage -= (nextPage % 2);
        }
        jumpToLastOnLayout = false;
        if (nextPage != currentPage) {
            currentPage = nextPage;
            callbacks.onPageClamped(currentPage);
        }
        if (searchBarOpen && !searchQuery.isEmpty()) {
            recomputeSearchMatches(false);
        }
        if (!spokenText.isEmpty()) {
            boolean follow = pendingSpokenAutoFollow;
            pendingSpokenAutoFollow = false;
            recomputeSpokenHighlight(follow);
        }
    }

    private static String extractPlainText(FormattedCharSequence seq) {
        if (seq == null || seq == FormattedCharSequence.EMPTY) return "";
        StringBuilder sb = new StringBuilder();
        seq.accept((idx, style, codePoint) -> {
            sb.appendCodePoint(codePoint);
            return true;
        });
        return sb.toString();
    }

    private static String applyFirstLineIndent(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String[] parts = raw.split("\n", -1);
        StringBuilder sb = new StringBuilder(raw.length() + parts.length * 2);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append('\n');
            String line = parts[i];
            if (!line.isBlank() && !line.startsWith("　") && !line.startsWith("  ")) {
                sb.append("　　");
            }
            sb.append(line);
        }
        return sb.toString();
    }

    @Override
    public int preferredHeight(int availableWidth) {
        return Math.max(100, height);
    }

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        int bw = Math.min(width - 16, Math.max(48, retryButton.prefW() + 8));
        retryButton.layout(x + (width - bw) / 2, y + height / 2 + 8, bw, Widgets.BTN_H);
        int abw = Math.min(width - 16, Math.max(64, audioOpenBtn.prefW() + 10));
        audioOpenBtn.layout(x + (width - abw) / 2, y + height / 2 + 12, abw, Widgets.BTN_H);
        layoutMenuAt(currentMenuTopY());
        layoutSearchBar();
    }

    private void layoutSearchBar() {
        int barX = x + 3;
        int barY = y + 1;
        int barW = Math.max(40, width - 6);
        int btnS = 14;
        int right = barX + barW - 2;
        searchCloseBtn.layout(right - btnS, barY + 2, btnS, btnS);
        right = searchCloseBtn.x() - 1;
        searchNextBtn.layout(right - btnS, barY + 2, btnS, btnS);
        right = searchNextBtn.x() - 1;
        searchPrevBtn.layout(right - btnS, barY + 2, btnS, btnS);
        int counterW = searchQuery.isEmpty() ? 0 : (Ui.tw(searchCounterText()) + 6);
        int fieldW = Math.max(24, searchPrevBtn.x() - (barX + 2) - counterW - 2);
        searchField.layout(barX + 2, barY + 1, fieldW, 16);
    }

    private String searchCounterText() {
        if (searchQuery.isEmpty()) return "";
        if (matchedLines.isEmpty()) return "0/0";
        return (activeMatchIdx + 1) + "/" + matchedLines.size();
    }

    private boolean isNarrowMenu() {
        return width < 268;
    }

    private int activeMenuHeight() {
        return isNarrowMenu() ? MENU_H_NARROW : MENU_H_WIDE;
    }

    private int currentMenuTopY() {
        float p = Ui.clamp01(menuAnim.value());
        int targetY = y + height - activeMenuHeight();
        int hiddenY = y + height + 6;
        return Math.round(hiddenY + (targetY - hiddenY) * p);
    }

    private void layoutMenuAt(int topY) {
        this.menuTopY = topY;
        int mx = x + 6;
        int mw = Math.max(40, width - 12);

        int seekY = topY + 18;
        int navW = Widgets.IconBtn.SIZE;
        prevChapBtn.layout(mx, seekY, navW, navW);
        nextChapBtn.layout(mx + mw - navW, seekY, navW, navW);
        this.trackX = mx + navW + 4;
        this.trackY = seekY;
        this.trackW = Math.max(16, mw - (navW + 4) * 2);
        this.trackH = navW;

        int toolsY = topY + 37;
        int gap = 3;
        boolean listeningThis = AudiobookPlayer.get().snapshot().isForBook(activeBookKey);
        listenBtn.style(listeningThis ? Widgets.Btn.Style.FILLED : Widgets.Btn.Style.TONAL);
        Glyph listenGlyph = (listeningThis && AudiobookPlayer.get().snapshot().isPlaying()) ? Glyph.PAUSE : Glyph.PLAY;

        if (isNarrowMenu()) {
            // 手机 & 中等宽度平板：对称 4+4 双行（目录/排版/听书/查找 + 书签/日夜/换源/刷新）
            int qW = Math.max(18, (mw - gap * 3) / 4);
            int qLast = Math.max(18, mw - (qW + gap) * 3);
            boolean g1 = qW >= 44;
            tocBtn.glyph(g1 ? Glyph.TOC : null).pad(2);
            styleBtn.glyph(g1 ? Glyph.TYPE : null).pad(2);
            listenBtn.glyph(g1 ? listenGlyph : null).pad(2);
            searchBtn.glyph(g1 ? Glyph.SEARCH : null).pad(2);
            tocBtn.layout(mx, toolsY, qW, Widgets.BTN_H);
            styleBtn.layout(mx + (qW + gap), toolsY, qW, Widgets.BTN_H);
            listenBtn.layout(mx + (qW + gap) * 2, toolsY, qW, Widgets.BTN_H);
            searchBtn.layout(mx + (qW + gap) * 3, toolsY, qLast, Widgets.BTN_H);

            int row2Y = toolsY + Widgets.BTN_H + gap;
            bookmarkBtn.glyph(g1 ? Glyph.CHECK : null).pad(2);
            dayNightBtn.glyph(g1 ? Glyph.CONTRAST : null).pad(2);
            sourceBtn.glyph(g1 ? Glyph.GLOBE : null).pad(2);
            refreshBtn.glyph(g1 ? Glyph.REFRESH : null).pad(2);
            bookmarkBtn.layout(mx, row2Y, qW, Widgets.BTN_H);
            dayNightBtn.layout(mx + (qW + gap), row2Y, qW, Widgets.BTN_H);
            sourceBtn.layout(mx + (qW + gap) * 2, row2Y, qW, Widgets.BTN_H);
            refreshBtn.layout(mx + (qW + gap) * 3, row2Y, qLast, Widgets.BTN_H);
        } else {
            // 宽屏单行 8 枚工具按钮
            int cellW = Math.max(22, (mw - gap * 7) / 8);
            int lastW = Math.max(22, mw - (cellW + gap) * 7);
            boolean showGlyph = cellW >= 46;
            tocBtn.glyph(showGlyph ? Glyph.TOC : null).pad(2);
            styleBtn.glyph(showGlyph ? Glyph.TYPE : null).pad(2);
            listenBtn.glyph(showGlyph ? listenGlyph : null).pad(2);
            searchBtn.glyph(showGlyph ? Glyph.SEARCH : null).pad(2);
            bookmarkBtn.glyph(showGlyph ? Glyph.CHECK : null).pad(2);
            dayNightBtn.glyph(showGlyph ? Glyph.CONTRAST : null).pad(2);
            sourceBtn.glyph(showGlyph ? Glyph.GLOBE : null).pad(2);
            refreshBtn.glyph(showGlyph ? Glyph.REFRESH : null).pad(2);
            tocBtn.layout(mx, toolsY, cellW, Widgets.BTN_H);
            styleBtn.layout(mx + (cellW + gap), toolsY, cellW, Widgets.BTN_H);
            listenBtn.layout(mx + (cellW + gap) * 2, toolsY, cellW, Widgets.BTN_H);
            searchBtn.layout(mx + (cellW + gap) * 3, toolsY, cellW, Widgets.BTN_H);
            bookmarkBtn.layout(mx + (cellW + gap) * 4, toolsY, cellW, Widgets.BTN_H);
            dayNightBtn.layout(mx + (cellW + gap) * 5, toolsY, cellW, Widgets.BTN_H);
            sourceBtn.layout(mx + (cellW + gap) * 6, toolsY, cellW, Widgets.BTN_H);
            refreshBtn.layout(mx + (cellW + gap) * 7, toolsY, lastW, Widgets.BTN_H);
        }
    }

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 4 || height <= 4) return;
        AeroPalette p = g.palette();
        Font font = g.font();
        ReaderPrefs.PaperTheme paper = ReaderPrefs.paperTheme();

        int paperBg;
        int textColor;
        int subtleColor;
        if (paper == ReaderPrefs.PaperTheme.FOLLOW_THEME) {
            paperBg = p.isLightTheme() ? 0xFFF6F7FB : 0xFF131720;
            textColor = p.textPrimary();
            subtleColor = p.textSecondary();
        } else {
            paperBg = 0xFF000000 | (paper.backgroundArgb & 0x00FFFFFF);
            textColor = paper.textArgb;
            subtleColor = paper.subtleArgb;
        }

        // 全出血纸张底幕
        Ui.rect(g, x, y, width, height, paperBg);

        boolean twoPage = isTwoPageActive();
        int totalW = totalContentWidth();
        int colW = columnWidth();
        int tx = x + (width - totalW) / 2;
        int topY = bodyTopY();
        int botY = bodyBottomY();

        // 1. 极简页眉（含可点击书签状态标识）
        String chapName = chapterTitleLookup.apply(chapterIndex);
        int totalPages = statusMessage.isEmpty() ? Math.max(1, pageCount(font)) : 1;
        int shownLastPage = twoPage ? Math.min(totalPages, currentPage + 2) : (currentPage + 1);
        float bookFrac = (chapterIndex + Math.min(1f, shownLastPage / (float) totalPages)) / Math.max(1, totalChapters);
        String pctLabel = String.format(Locale.ROOT, "%.0f%%", Math.max(0f, Math.min(100f, bookFrac * 100f)));
        int pctW = font.width(pctLabel);
        int hdrY = y + 3;

        bmHitW = 0;
        audioHitW = 0;
        if (!searchBarOpen) {
            int chapStartX = tx;
            if (showBackChevron) {
                boolean backHov = !menuOpen && g.hovered(x, y, 18, HEADER_H + 2);
                Glyph.BACK.draw(g, x + 5, y + 3, backHov ? textColor : subtleColor);
                chapStartX = Math.max(tx, x + 17);
            }
            // 右侧：[百分比] + [听书快捷图标(活跃时)] + [书签小标签]
            boolean bookmarked = statusMessage.isEmpty() && !audioOnlyChapter && callbacks.isCurrentBookmarked();
            int rightCursor = tx + totalW;
            if (statusMessage.isEmpty() && !audioOnlyChapter) {
                int bmW = 9;
                int bmX = rightCursor - bmW;
                int bmY = y + 2;
                boolean bmHov = !menuOpen && g.hovered(bmX - 2, bmY - 1, bmW + 4, 12);
                int ribbonColor = bookmarked
                        ? p.accentColor()
                        : (bmHov ? textColor : AeroPalette.withAlpha(subtleColor, 0x70));
                drawBookmarkRibbon(g, bmX + 2, bmY + 1, ribbonColor, bookmarked);
                bmHitX = bmX - 2;
                bmHitY = bmY - 1;
                bmHitW = bmW + 4;
                bmHitH = 12;
                rightCursor = bmX - 3;
            }
            AudiobookPlayer.Snapshot aSnap = AudiobookPlayer.get().snapshot();
            if (aSnap.isForBook(activeBookKey)) {
                int aw = 11;
                int ax = rightCursor - aw;
                int ay = y + 2;
                boolean aHov = !menuOpen && g.hovered(ax - 1, ay - 1, aw + 2, 12);
                g.fillRounded(ax - 1, ay, aw + 2, 10, 5, aHov ? Ui.tonalStrong(p) : Ui.tonal(p));
                (aSnap.isPlaying() ? Glyph.PAUSE : Glyph.PLAY).draw(g, ax + 1, ay + 1, 8, p.accentColor());
                audioHitX = ax - 1;
                audioHitY = ay - 1;
                audioHitW = aw + 2;
                audioHitH = 12;
                rightCursor = ax - 3;
            }
            Ui.text(g, pctLabel, rightCursor - pctW, hdrY, subtleColor);
            int chapAvailW = Math.max(12, rightCursor - pctW - 5 - chapStartX);
            Ui.marqueeText(g, chapName, chapStartX, hdrY, chapAvailW, subtleColor, 18f, 1.8f, 24);
            Ui.hline(g, tx, y + HEADER_H, totalW, AeroPalette.withAlpha(textColor, 0x18));
        }

        // 2. 正文 / 有声章节卡片 / 加载 / 错误态
        if (!statusMessage.isEmpty()) {
            g.clipped(x + 2, topY, Math.max(0, width - 4), Math.max(1, botY - topY), () -> {
                if (!failed) {
                    Ui.loadingDots(g, x + width / 2, y + height / 2 - 12, p.accentColor());
                }
                List<FormattedCharSequence> wrapped = font.split(Component.literal(statusMessage), Math.max(24, totalW));
                int blockH = wrapped.size() * (font.lineHeight + 2);
                int sy = failed
                        ? Math.max(topY + 4, y + height / 2 - blockH - 4)
                        : y + height / 2;
                int msgColor = failed ? p.accentColor() : subtleColor;
                for (FormattedCharSequence seq : wrapped) {
                    int lw = font.width(seq);
                    ReaderPlatform.get().drawFormatted(font, g.raw(), seq, x + (width - lw) / 2, sy, msgColor);
                    sy += font.lineHeight + 2;
                }
                if (failed) retryButton.render(g);
            });
        } else if (audioOnlyChapter) {
            renderAudioOnlyCard(g, font, p, textColor, subtleColor, topY, botY, totalW);
        } else {
            ensureLayout(font);
            int lineH = font.lineHeight + ReaderPrefs.lineSpacingPixels();
            int perPage = linesPerPage(font);
            int pages = Math.max(1, (lines.size() + perPage - 1) / perPage);
            if (currentPage >= pages) currentPage = Math.max(0, pages - 1);
            if (twoPage) currentPage -= (currentPage % 2);

            int activeMatchLine = (activeMatchIdx >= 0 && activeMatchIdx < matchedLines.size())
                    ? matchedLines.get(activeMatchIdx) : -1;

            if (twoPage) {
                int leftX = tx;
                int rightX = tx + colW + SPREAD_GUTTER;
                int divX = tx + colW + SPREAD_GUTTER / 2;
                Ui.rect(g, divX, topY + 2, 1, Math.max(0, botY - topY - 4), AeroPalette.withAlpha(textColor, 0x18));

                renderPageColumn(g, font, leftX, topY, colW, botY, currentPage, perPage, lineH, textColor, p, activeMatchLine);
                if (currentPage + 1 < pages) {
                    renderPageColumn(g, font, rightX, topY, colW, botY, currentPage + 1, perPage, lineH, textColor, p, activeMatchLine);
                }
            } else {
                renderPageColumn(g, font, tx, topY, colW, botY, currentPage, perPage, lineH, textColor, p, activeMatchLine);
            }
        }

        // 3. 极简页脚 + 底部细进度丝带
        String pageLabel;
        if (twoPage && currentPage + 1 < totalPages) {
            pageLabel = (currentPage + 1) + "-" + (currentPage + 2) + "/" + totalPages;
        } else {
            pageLabel = (currentPage + 1) + "/" + totalPages;
        }
        int pageW = font.width(pageLabel);
        int ftrY = y + height - FOOTER_H;
        Ui.text(g, pageLabel, tx + totalW - pageW, ftrY, subtleColor);
        Ui.text(g, g.ellipsize(bookTitle, Math.max(12, totalW - pageW - 5)), tx, ftrY, subtleColor);
        Ui.progress(g, tx, y + height - 2, totalW, 1, bookFrac,
                AeroPalette.withAlpha(p.accentColor(), 0xB8),
                AeroPalette.withAlpha(textColor, 0x18));

        // 4. 章内查找浮动条（覆盖顶栏区域）
        if (searchBarOpen) {
            layoutSearchBar();
            int barX = x + 3;
            int barY = y + 1;
            int barW = Math.max(40, width - 6);
            g.fillRounded(barX, barY, barW, SEARCH_BAR_H, 6, Ui.sheetBg(p));
            g.drawRoundedOutline(barX, barY, barW, SEARCH_BAR_H, 6, AeroPalette.withAlpha(p.accentColor(), 0x66));
            searchField.render(g);
            if (!searchQuery.isEmpty()) {
                String cnt = searchCounterText();
                int cw = Ui.tw(cnt);
                int cx = searchPrevBtn.x() - cw - 3;
                int cCol = matchedLines.isEmpty() ? Ui.danger(p) : p.accentColor();
                Ui.text(g, cnt, cx, barY + (SEARCH_BAR_H - Ui.LINE_H) / 2, cCol);
            }
            searchPrevBtn.render(g);
            searchNextBtn.render(g);
            searchCloseBtn.render(g);
        }

        // 5. 呼出式浮动阅读 HUD
        float anim = menuAnim.update(g.deltaSeconds());
        if (anim > 0.02f) {
            int top = currentMenuTopY();
            layoutMenuAt(top);
            g.clipped(x, y, width, height, () -> {
                int scrimAlpha = Math.round(anim * 0x2E);
                g.raw().fill(x, y, x + width, top, scrimAlpha << 24);

                int menuBg = Ui.sheetBg(p);
                g.fillRounded(x + 2, top, width - 4, activeMenuHeight() + 12, 10, menuBg);
                Ui.rect(g, x + 12, top + 1, Math.max(0, width - 24), 1,
                        AeroPalette.withAlpha(0xFFFFFF, Ui.light(p) ? 0x60 : 0x10));

                int shownChap = previewChapter >= 0 ? previewChapter : chapterIndex;
                String previewTitle = chapterTitleLookup.apply(shownChap);
                String counter = (shownChap + 1) + "/" + totalChapters;
                int cw = font.width(counter);
                Ui.text(g, counter, x + width - cw - 8, top + 5, p.accentColor());
                Ui.marqueeText(g, previewTitle, x + 8, top + 5, Math.max(14, width - cw - 20),
                        p.textPrimary(), 20f, 1.4f, 22);

                prevChapBtn.render(g);
                renderSeekTrack(g, p);
                nextChapBtn.render(g);
                tocBtn.render(g);
                styleBtn.render(g);
                listenBtn.render(g);
                searchBtn.render(g);
                bookmarkBtn.render(g);
                dayNightBtn.render(g);
                sourceBtn.render(g);
                refreshBtn.render(g);
            });
        }
    }

    private void renderAudioOnlyCard(AeroGraphics g, Font font, AeroPalette p, int textColor,
                                     int subtleColor, int topY, int botY, int totalW) {
        AudiobookPlayer.Snapshot snap = AudiobookPlayer.get().snapshot();
        int cy = topY + Math.max(12, (botY - topY) / 2 - 36);
        int cx = x + width / 2;
        g.fillCircle(cx - 12, cy, 24, Ui.tonal(p));
        (snap.isPlaying() && snap.isForBook(activeBookKey) ? Glyph.PAUSE : Glyph.PLAY)
                .drawCentered(g, cx, cy + 12, p.accentColor());
        cy += 30;
        String title = ModernI18n.tr("mcphoneonlinereader.audio.audio_chapter_title", "有声书章节");
        Ui.bold(g, title, cx - Ui.boldWidth(title) / 2, cy, textColor);
        cy += 13;
        String sub;
        if (snap.isForBook(activeBookKey) && snap.durationMs() > 0) {
            sub = AudiobookPlayer.formatDuration(snap.positionMs()) + " / " + AudiobookPlayer.formatDuration(snap.durationMs());
        } else if (snap.isForBook(activeBookKey) && snap.state() == AudiobookPlayer.State.LOADING) {
            sub = ModernI18n.tr("mcphoneonlinereader.audio.loading", "正在加载/合成语音…");
        } else if (snap.isForBook(activeBookKey) && snap.state() == AudiobookPlayer.State.ERROR) {
            sub = snap.errorMessage();
        } else {
            sub = ModernI18n.tr("mcphoneonlinereader.audio.audio_chapter_hint", "本章为原生音频流，点击下方按钮开始播放");
        }
        String fitted = g.ellipsize(sub, Math.max(24, totalW));
        Ui.text(g, fitted, cx - font.width(fitted) / 2, cy, subtleColor);
        int abw = Math.min(width - 16, Math.max(64, audioOpenBtn.prefW() + 10));
        audioOpenBtn.layout(cx - abw / 2, cy + 14, abw, Widgets.BTN_H);
        audioOpenBtn.render(g);
    }

    private void renderPageColumn(AeroGraphics g, Font font, int colX, int topY, int colW, int botY,
                                  int pageIdx, int perPage, int lineH, int textColor,
                                  AeroPalette p, int activeMatchLine) {
        int from = pageIdx * perPage;
        if (from >= lines.size()) return;
        int to = Math.min(lines.size(), from + perPage);
        g.clipped(colX - 2, topY - 1, colW + 4, Math.max(1, botY - topY + 2), () -> {
            int dy = topY;
            for (int i = from; i < to; i++) {
                if (searchBarOpen && matchedLineSet.contains(i)) {
                    boolean active = (i == activeMatchLine);
                    int hl = AeroPalette.withAlpha(p.accentColor(), active ? 0x42 : 0x20);
                    g.fillRounded(colX - 2, dy - 1, colW + 4, font.lineHeight + 2, 2, hl);
                    if (active) {
                        Ui.rect(g, colX - 2, dy - 1, 2, font.lineHeight + 2, p.accentColor());
                    }
                } else if (!spokenLineSet.isEmpty() && spokenLineSet.contains(i)) {
                    int hl = AeroPalette.withAlpha(p.accentColor(), 0x24);
                    g.fillRounded(colX - 2, dy - 1, colW + 4, font.lineHeight + 2, 2, hl);
                    Ui.rect(g, colX - 2, dy - 1, 2, font.lineHeight + 2, AeroPalette.withAlpha(p.accentColor(), 0xCC));
                }
                ReaderPlatform.get().drawFormatted(font, g.raw(), lines.get(i), colX, dy, textColor);
                dy += lineH;
            }
        });
    }

    private static void drawBookmarkRibbon(AeroGraphics g, int rx, int ry, int color, boolean filled) {
        if (filled) {
            Ui.rect(g, rx, ry, 5, 7, color);
            Ui.rect(g, rx, ry + 7, 2, 2, color);
            Ui.rect(g, rx + 3, ry + 7, 2, 2, color);
        } else {
            Ui.rect(g, rx, ry, 5, 1, color);
            Ui.rect(g, rx, ry, 1, 8, color);
            Ui.rect(g, rx + 4, ry, 1, 8, color);
            Ui.rect(g, rx + 1, ry + 7, 1, 1, color);
            Ui.rect(g, rx + 3, ry + 7, 1, 1, color);
            Ui.rect(g, rx + 2, ry + 6, 1, 1, color);
        }
    }

    private void renderSeekTrack(AeroGraphics g, AeroPalette p) {
        int barH = 3;
        int barY = trackY + (trackH - barH) / 2;
        int knob = sliderDragging ? 9 : 7;
        int knobX = trackX + Math.round((trackW - knob) * sliderValue);
        int knobY = trackY + (trackH - knob) / 2;

        g.fillRounded(trackX, barY, trackW, barH, 1, Ui.track(p));
        int fillW = knobX + knob / 2 - trackX;
        if (fillW > 0) {
            g.fillRounded(trackX, barY, Math.min(trackW, fillW), barH, 1, p.accentColor());
        }
        g.fillCircle(knobX, knobY, knob, p.accentColor());
        if (knob >= 7) {
            g.fillCircle(knobX + 2, knobY + 2, knob - 4, Ui.onAccent(p));
        }
    }

    private void updateSliderFromMouse(double mouseX) {
        if (trackW <= 2) return;
        float next = Ui.clamp01((float) ((mouseX - trackX) / trackW));
        sliderValue = next;
        int maxIdx = Math.max(0, totalChapters - 1);
        previewChapter = Math.max(0, Math.min(maxIdx, Math.round(next * maxIdx)));
    }

    @Override
    public void tick() {
        if (searchBarOpen) {
            searchField.tick();
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!visible || !enabled || button != ModernWidget.BUTTON_LEFT || !contains(mouseX, mouseY)) {
            return false;
        }
        if (searchBarOpen && mouseY <= y + SEARCH_BAR_H + 2) {
            if (searchCloseBtn.contains(mouseX, mouseY) && searchCloseBtn.mouseClicked(mouseX, mouseY, button)) return true;
            if (searchNextBtn.contains(mouseX, mouseY) && searchNextBtn.mouseClicked(mouseX, mouseY, button)) return true;
            if (searchPrevBtn.contains(mouseX, mouseY) && searchPrevBtn.mouseClicked(mouseX, mouseY, button)) return true;
            if (TabPage.clickField(searchField, mouseX, mouseY, button)) return true;
            return true;
        }
        if (searchBarOpen) {
            searchField.onFocusChanged(false);
        }
        if (menuOpen) {
            if (mouseY >= menuTopY) {
                if (prevChapBtn.contains(mouseX, mouseY) && prevChapBtn.mouseClicked(mouseX, mouseY, button)) return true;
                if (nextChapBtn.contains(mouseX, mouseY) && nextChapBtn.mouseClicked(mouseX, mouseY, button)) return true;
                if (mouseX >= trackX - 3 && mouseX <= trackX + trackW + 3
                        && mouseY >= trackY - 2 && mouseY <= trackY + trackH + 2) {
                    sliderDragging = true;
                    updateSliderFromMouse(mouseX);
                    return true;
                }
                if (tocBtn.contains(mouseX, mouseY) && tocBtn.mouseClicked(mouseX, mouseY, button)) return true;
                if (styleBtn.contains(mouseX, mouseY) && styleBtn.mouseClicked(mouseX, mouseY, button)) return true;
                if (listenBtn.contains(mouseX, mouseY) && listenBtn.mouseClicked(mouseX, mouseY, button)) return true;
                if (searchBtn.contains(mouseX, mouseY) && searchBtn.mouseClicked(mouseX, mouseY, button)) return true;
                if (bookmarkBtn.contains(mouseX, mouseY) && bookmarkBtn.mouseClicked(mouseX, mouseY, button)) return true;
                if (dayNightBtn.contains(mouseX, mouseY) && dayNightBtn.mouseClicked(mouseX, mouseY, button)) return true;
                if (sourceBtn.contains(mouseX, mouseY) && sourceBtn.mouseClicked(mouseX, mouseY, button)) return true;
                if (refreshBtn.contains(mouseX, mouseY) && refreshBtn.mouseClicked(mouseX, mouseY, button)) return true;
                return true;
            }
            setMenuOpen(false);
            return true;
        }

        if (!searchBarOpen && audioHitW > 0
                && mouseX >= audioHitX && mouseX < audioHitX + audioHitW
                && mouseY >= audioHitY && mouseY < audioHitY + audioHitH) {
            callbacks.openAudiobook();
            return true;
        }

        if (!searchBarOpen && bmHitW > 0
                && mouseX >= bmHitX && mouseX < bmHitX + bmHitW
                && mouseY >= bmHitY && mouseY < bmHitY + bmHitH) {
            callbacks.toggleBookmark(currentExcerpt());
            return true;
        }

        if (audioOnlyChapter && statusMessage.isEmpty() && audioOpenBtn.contains(mouseX, mouseY)) {
            return audioOpenBtn.mouseClicked(mouseX, mouseY, button);
        }

        if (failed && retryButton.contains(mouseX, mouseY)) {
            return retryButton.mouseClicked(mouseX, mouseY, button);
        }

        double relX = (mouseX - x) / Math.max(1.0, width);
        if (relX >= 0.32 && relX <= 0.68) {
            toggleMenu();
            return true;
        }
        if (!statusMessage.isEmpty()) {
            return true;
        }
        if (relX < 0.32) {
            callbacks.prevPage();
        } else {
            callbacks.nextPage();
        }
        return true;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dx, double dy) {
        if (sliderDragging && button == ModernWidget.BUTTON_LEFT) {
            updateSliderFromMouse(mouseX);
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (sliderDragging) {
            sliderDragging = false;
            if (previewChapter >= 0 && previewChapter != chapterIndex) {
                int target = previewChapter;
                previewChapter = -1;
                callbacks.jumpToChapter(target);
            } else {
                previewChapter = -1;
                syncSliderToChapter();
            }
            return true;
        }
        boolean r = false;
        r |= prevChapBtn.mouseReleased(mouseX, mouseY, button);
        r |= nextChapBtn.mouseReleased(mouseX, mouseY, button);
        r |= tocBtn.mouseReleased(mouseX, mouseY, button);
        r |= styleBtn.mouseReleased(mouseX, mouseY, button);
        r |= listenBtn.mouseReleased(mouseX, mouseY, button);
        r |= searchBtn.mouseReleased(mouseX, mouseY, button);
        r |= bookmarkBtn.mouseReleased(mouseX, mouseY, button);
        r |= dayNightBtn.mouseReleased(mouseX, mouseY, button);
        r |= sourceBtn.mouseReleased(mouseX, mouseY, button);
        r |= refreshBtn.mouseReleased(mouseX, mouseY, button);
        r |= retryButton.mouseReleased(mouseX, mouseY, button);
        r |= audioOpenBtn.mouseReleased(mouseX, mouseY, button);
        r |= searchPrevBtn.mouseReleased(mouseX, mouseY, button);
        r |= searchNextBtn.mouseReleased(mouseX, mouseY, button);
        r |= searchCloseBtn.mouseReleased(mouseX, mouseY, button);
        return r;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (!visible || !enabled || !contains(mouseX, mouseY)) return false;
        if (menuOpen || !statusMessage.isEmpty()) return true;
        if (scrollY > 0) callbacks.prevPage();
        else if (scrollY < 0) callbacks.nextPage();
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (!searchBarOpen) return false;
        if (ModernKeyCodes.isEscape(keyCode, scanCode)) {
            closeSearch();
            return true;
        }
        if (ModernKeyCodes.isEnter(keyCode, scanCode)) {
            jumpSearchMatch((modifiers & GLFW_MOD_SHIFT) != 0 ? -1 : 1);
            return true;
        }
        if (searchField.capturesKeyboard()) {
            return searchField.keyPressed(keyCode, scanCode, modifiers);
        }
        return false;
    }

    @Override
    public boolean charTyped(int codePoint, int modifiers) {
        return searchBarOpen && searchField.capturesKeyboard() && searchField.charTyped(codePoint, modifiers);
    }

    @Override
    public boolean capturesKeyboard() {
        return searchBarOpen && searchField.capturesKeyboard();
    }

    @Override
    public void onInputCancelled() {
        sliderDragging = false;
        previewChapter = -1;
        retryButton.onInputCancelled();
        audioOpenBtn.onInputCancelled();
        prevChapBtn.onInputCancelled();
        nextChapBtn.onInputCancelled();
        tocBtn.onInputCancelled();
        styleBtn.onInputCancelled();
        listenBtn.onInputCancelled();
        searchBtn.onInputCancelled();
        bookmarkBtn.onInputCancelled();
        dayNightBtn.onInputCancelled();
        sourceBtn.onInputCancelled();
        refreshBtn.onInputCancelled();
        searchField.onInputCancelled();
        searchPrevBtn.onInputCancelled();
        searchNextBtn.onInputCancelled();
        searchCloseBtn.onInputCancelled();
    }
}
