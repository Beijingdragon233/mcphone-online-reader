package com.mcphone.addon.onlinereader.data;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;

/**
 * 在线正文的折行 —— 与 {@code TxtBook.layout} 同一套算术，抽出来是因为在线书没有
 * "整本一个字符串"的前提（一章一次抓取、一段一行存盘）。
 *
 * <p>规则照抄本地页：逐段送进 {@link Font#split}（整章一次会把段落换行当空白吞掉）、
 * 连续空行并成一行、行尾空白剥掉。改动排版行为时两边一起改，否则本地与在线读起来
 * 是两种字体节奏——那比丑更糟。</p>
 */
public final class OnlineTextLayout {

    private OnlineTextLayout() {}

    public static List<FormattedCharSequence> layout(String chapterText, Font font, int width) {
        List<FormattedCharSequence> out = new ArrayList<>();
        if (chapterText == null || chapterText.isEmpty()) return out;

        boolean lastBlank = false;
        for (String paragraph : chapterText.split("\n", -1)) {
            String line = stripTrailing(paragraph);

            if (line.isBlank()) {
                if (!lastBlank && !out.isEmpty()) out.add(FormattedCharSequence.EMPTY);
                lastBlank = true;
                continue;
            }

            lastBlank = false;
            out.addAll(font.split(FormattedText.of(line), width));
        }
        return out;
    }

    private static String stripTrailing(String line) {
        int end = line.length();
        while (end > 0 && Character.isWhitespace(line.charAt(end - 1))) end--;
        return end == line.length() ? line : line.substring(0, end);
    }
}
