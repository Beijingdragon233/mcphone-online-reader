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
