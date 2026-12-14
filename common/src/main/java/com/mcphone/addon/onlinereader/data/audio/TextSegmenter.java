package com.mcphone.addon.onlinereader.data.audio;

import java.util.ArrayList;
import java.util.List;

/**
 * 章节正文听书分段器：
 * <ul>
 *   <li>保留自然段索引（{@link Segment#paragraphIndex()}），便于阅读页精确定位高亮行与自动翻页；</li>
 *   <li>自动过滤空行与纯符号装饰线（如 {@code "---"} / {@code "★★★"}）；</li>
 *   <li>将超过 {@value #MAX_SEGMENT_CHARS} 字的长段落按句末标点（{@code 。！？；…!?;}）或逗号平滑拆分为低延迟朗读片段。</li>
 * </ul>
 */
public final class TextSegmenter {

    public static final int MAX_SEGMENT_CHARS = 180;
    private static final int MIN_SPLIT_CHARS = 48;

    private TextSegmenter() {}

    /** 一段可朗读文本片段。 */
    public record Segment(int index, String text, int paragraphIndex) {
        public Segment {
            text = text == null ? "" : text.trim();
        }
    }

    /** 将整章纯文本切分为有序朗读片段列表（可选 prepend 章节标题作为首句）。 */
    public static List<Segment> segment(String chapterTitle, String chapterText) {
        List<Segment> out = new ArrayList<>();
        if (chapterTitle != null && !chapterTitle.isBlank()) {
            String cleanTitle = cleanLine(chapterTitle);
            if (hasSpeakableContent(cleanTitle)) {
                out.add(new Segment(out.size(), cleanTitle, -1));
            }
        }
        if (chapterText == null || chapterText.isBlank()) {
            return out;
        }
        String normalized = chapterText.replace("\r\n", "\n").replace('\r', '\n');
        String[] paragraphs = normalized.split("\n", -1);
        for (int pIdx = 0; pIdx < paragraphs.length; pIdx++) {
            String cleaned = cleanLine(paragraphs[pIdx]);
            if (!hasSpeakableContent(cleaned)) continue;
            if (cleaned.length() <= MAX_SEGMENT_CHARS) {
                out.add(new Segment(out.size(), cleaned, pIdx));
            } else {
                for (String chunk : splitLongParagraph(cleaned)) {
                    if (hasSpeakableContent(chunk)) {
                        out.add(new Segment(out.size(), chunk, pIdx));
                    }
                }
            }
        }
        return out;
    }

    /** 根据单段字数估算基础朗读时长（毫秒），供无法回传结束事件的系统 Narrator 同步推进。 */
    public static long estimateDurationMs(String text, float speed) {
        if (text == null || text.isBlank()) return 400L;
        int cjk = 0;
        int latinWords = 0;
        boolean inWord = false;
        int majorPauses = 0;
        int minorPauses = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isCjk(c)) {
                cjk++;
                inWord = false;
            } else if (Character.isLetterOrDigit(c)) {
                if (!inWord) {
                    latinWords++;
                    inWord = true;
                }
            } else {
                inWord = false;
                if (isSentenceEnd(c)) majorPauses++;
                else if (isMinorPause(c)) minorPauses++;
            }
        }
        // 中文按约 4.4 字/秒，英文按约 2.6 词/秒，外加标点停顿
        double baseMs = cjk * 228.0 + latinWords * 380.0 + majorPauses * 280.0 + minorPauses * 120.0 + 320.0;
        float effSpeed = Math.max(0.5f, Math.min(2.5f, speed <= 0f ? 1.0f : speed));
        long ms = Math.round(baseMs / effSpeed);
        return Math.max(600L, Math.min(60_000L, ms));
    }

    /**
     * 为有序朗读片段构建按预估朗读时长加权的累计时间比例表（每项值域 {@code (0, 1]}，末项为 {@code 1.0}）。
     * 用于为整章连续的原生音频流（如番茄 AI 听书）实时映射当前在读段落。
     */
    public static double[] buildTimelineFractions(List<Segment> segments) {
        if (segments == null || segments.isEmpty()) return new double[0];
        int n = segments.size();
        double[] weights = new double[n];
        double total = 0.0;
        for (int i = 0; i < n; i++) {
            double w = Math.max(200.0, estimateDurationMs(segments.get(i).text(), 1.0f));
            weights[i] = w;
            total += w;
        }
        double[] cumEnd = new double[n];
        double acc = 0.0;
        for (int i = 0; i < n; i++) {
            acc += weights[i];
            cumEnd[i] = (i == n - 1) ? 1.0 : (acc / total);
        }
        return cumEnd;
    }

    /** O(log N) 二分定位音频进度比例 {@code fraction ∈ [0, 1]} 对应的朗读片段下标。 */
    public static int locateSegmentAtFraction(double[] cumEndFractions, double fraction) {
        if (cumEndFractions == null || cumEndFractions.length == 0) return -1;
        if (fraction <= 0.0) return 0;
        if (fraction >= 1.0) return cumEndFractions.length - 1;
        int lo = 0;
        int hi = cumEndFractions.length - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (cumEndFractions[mid] <= fraction) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /** 计算音频总进度 {@code fraction ∈ [0, 1]} 在指定片段 {@code segmentIndex} 内部的相对进度 {@code [0, 1]}。 */
    public static double segmentProgressAtFraction(double[] cumEndFractions, int segmentIndex, double fraction) {
        if (cumEndFractions == null || cumEndFractions.length == 0
                || segmentIndex < 0 || segmentIndex >= cumEndFractions.length) {
            return 0.0;
        }
        double segStart = segmentIndex == 0 ? 0.0 : cumEndFractions[segmentIndex - 1];
        double segEnd = cumEndFractions[segmentIndex];
        double span = segEnd - segStart;
        if (span <= 1e-9) {
            return fraction >= segEnd ? 1.0 : 0.0;
        }
        double p = (fraction - segStart) / span;
        return Math.max(0.0, Math.min(1.0, p));
    }

    /**
     * 按段内朗读进度 {@code segmentProgress ∈ [0, 1]} 与每行有效字符偏移 {@code lineOffsets}
     * （长度 = 行数 + 1），定位当前正在朗读的显示行下标。用于长段跨页时在朗读推进至下一页内容时及时自动翻页。
     */
    public static int resolveActiveLine(int[] lineOffsets, int matchPos, int matchEnd,
                                        int startLine, int endLine, double segmentProgress) {
        if (startLine < 0 || endLine < startLine || lineOffsets == null || lineOffsets.length < 2) {
            return startLine;
        }
        int maxLine = Math.min(endLine, lineOffsets.length - 2);
        int minLine = Math.max(0, Math.min(startLine, maxLine));
        if (minLine == maxLine) return minLine;
        double p = Double.isFinite(segmentProgress) ? Math.max(0.0, Math.min(1.0, segmentProgress)) : 0.0;
        int span = Math.max(1, matchEnd - matchPos);
        int activeOffset = matchPos + (int) Math.floor(Math.min(0.999999, p) * span);
        for (int i = minLine; i <= maxLine; i++) {
            int ls = lineOffsets[i];
            int le = lineOffsets[i + 1];
            if (le <= ls) continue;
            if (activeOffset < le) {
                return i;
            }
        }
        return maxLine;
    }

    /** 将目标行号转换为所属页码（双页模式自动对齐到偶页）。 */
    public static int pageIndexForLine(int lineIndex, int linesPerPage, boolean twoPage) {
        int targetPage = Math.max(0, lineIndex / Math.max(1, linesPerPage));
        if (twoPage) {
            targetPage -= (targetPage % 2);
        }
        return targetPage;
    }

    private static List<String> splitLongParagraph(String paragraph) {
        List<String> chunks = new ArrayList<>();
        int start = 0;
        int len = paragraph.length();
        while (start < len) {
            int remaining = len - start;
            if (remaining <= MAX_SEGMENT_CHARS) {
                chunks.add(paragraph.substring(start).trim());
                break;
            }
            int limit = start + MAX_SEGMENT_CHARS;
            int cut = findBestCut(paragraph, start, limit);
            String piece = paragraph.substring(start, cut).trim();
            if (!piece.isEmpty()) chunks.add(piece);
            start = cut;
            while (start < len && Character.isWhitespace(paragraph.charAt(start))) {
                start++;
            }
        }
        return chunks;
    }

    private static int findBestCut(String s, int start, int limit) {
        int minPos = Math.min(limit, start + MIN_SPLIT_CHARS);
        // 1. 优先在句末标点处断句（连带吸收后引号/右括号）
        for (int i = limit - 1; i >= minPos; i--) {
            if (isSentenceEnd(s.charAt(i))) {
                return consumeClosingQuotes(s, i + 1, limit + 3);
            }
        }
        // 2. 次优在逗号 / 顿号 / 冒号处断句
        for (int i = limit - 1; i >= minPos; i--) {
            if (isMinorPause(s.charAt(i))) {
                return consumeClosingQuotes(s, i + 1, limit + 2);
            }
        }
        // 3. 英文文本尽量在空格处断开
        for (int i = limit - 1; i >= minPos; i--) {
            if (Character.isWhitespace(s.charAt(i))) {
                return i + 1;
            }
        }
        return limit;
    }

    private static int consumeClosingQuotes(String s, int pos, int maxPos) {
        int end = pos;
        int cap = Math.min(s.length(), maxPos);
        while (end < cap) {
            char c = s.charAt(end);
            if (c == '”' || c == '’' || c == '」' || c == '』' || c == '）' || c == ')' || c == '"' || c == '\'') {
                end++;
            } else {
                break;
            }
        }
        return end;
    }

    private static String cleanLine(String raw) {
        return raw.replace('\u3000', ' ')
                .replaceAll("[\\u200B\\u200C\\u200D\\uFEFF]", "")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static boolean hasSpeakableContent(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c) || isCjk(c)) return true;
        }
        return false;
    }

    private static boolean isSentenceEnd(char c) {
        return c == '。' || c == '！' || c == '？' || c == '；' || c == '…'
                || c == '!' || c == '?' || c == ';' || c == '.';
    }

    private static boolean isMinorPause(char c) {
        return c == '，' || c == '、' || c == '：' || c == ',' || c == ':' || c == '—';
    }

    private static boolean isCjk(char c) {
        Character.UnicodeBlock b = Character.UnicodeBlock.of(c);
        return b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || b == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
                || b == Character.UnicodeBlock.HIRAGANA
                || b == Character.UnicodeBlock.KATAKANA
                || b == Character.UnicodeBlock.HANGUL_SYLLABLES;
    }
}
