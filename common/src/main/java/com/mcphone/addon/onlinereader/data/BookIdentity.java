package com.mcphone.addon.onlinereader.data;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 跨书源书籍同一性判定与规范化工具（纯 Java）。
 *
 * <p>判定规则（对齐 Legado 聚合逻辑）：
 * <ul>
 *   <li>规范化书名一致（去空白、去书名号/括号、去标点、全角转半角、小写）；</li>
 *   <li>且满足：双方规范化作者一致，<b>或</b>至少一方作者为空。</li>
 * </ul>
 */
public final class BookIdentity {

    private static final Pattern AUTHOR_PREFIX = Pattern.compile(
            "^(?:作\\s*者|原\\s*著|编\\s*著|文|author|by)\\s*[:：/／\\-]*\\s*",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final Pattern AUTHOR_SUFFIX = Pattern.compile(
            "\\s*[/／\\-]*\\s*(?:著|作品|原著|编著|写)$");

    private static final Pattern STRIP_CHARS = Pattern.compile(
            "[\\s\\p{P}\\p{S}\\u200B\\u200C\\u200D\\uFEFF]+");

    private BookIdentity() {}

    /** 规范化书名：全角转半角 → 去括号/标点/空白/零宽字符 → 小写。 */
    public static String normalizeTitle(String title) {
        if (title == null) return "";
        String half = toHalfWidth(title).trim();
        if (half.isEmpty()) return "";
        String stripped = STRIP_CHARS.matcher(half).replaceAll("").toLowerCase(Locale.ROOT);
        return stripped.isEmpty() ? half.toLowerCase(Locale.ROOT) : stripped;
    }

    /** 规范化作者：全角转半角 → 去常见前缀（作者：/by）与后缀（著/作品）→ 去标点空白 → 小写。 */
    public static String normalizeAuthor(String author) {
        if (author == null) return "";
        String s = toHalfWidth(author).trim();
        if (s.isEmpty()) return "";

        for (int i = 0; i < 3; i++) {
            String prev = s;
            s = AUTHOR_PREFIX.matcher(s).replaceFirst("").trim();
            String withoutSuffix = AUTHOR_SUFFIX.matcher(s).replaceFirst("").trim();
            if (!withoutSuffix.isEmpty()) {
                s = withoutSuffix;
            }
            if (s.equals(prev)) break;
        }
        String stripped = STRIP_CHARS.matcher(s).replaceAll("").toLowerCase(Locale.ROOT);
        if (stripped.equals("未知") || stripped.equals("佚名") || stripped.equals("unknown")) {
            return "";
        }
        return stripped;
    }

    /** 清理用于展示的作者名（去掉「作者：」「著」等噪声，但保留原始可读字符）。 */
    public static String cleanDisplayAuthor(String author) {
        if (author == null) return "";
        String s = toHalfWidth(author).trim();
        if (s.isEmpty()) return "";
        for (int i = 0; i < 3; i++) {
            String prev = s;
            s = AUTHOR_PREFIX.matcher(s).replaceFirst("").trim();
            String withoutSuffix = AUTHOR_SUFFIX.matcher(s).replaceFirst("").trim();
            if (!withoutSuffix.isEmpty()) {
                s = withoutSuffix;
            }
            if (s.equals(prev)) break;
        }
        return s;
    }

    /** 清理用于展示的书名（去除首尾成对书名号或括号）。 */
    public static String cleanDisplayTitle(String title) {
        if (title == null) return "";
        String s = title.trim();
        while (s.length() >= 2 && isWrappingPair(s.charAt(0), s.charAt(s.length() - 1))) {
            s = s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    /** 仅按规范化书名生成的分桶键，供快速索引候选。 */
    public static String titleKey(String title) {
        return normalizeTitle(title);
    }

    /** 确定性规范键：有作者时 {@code title|author}，无作者时 {@code title}。 */
    public static String canonicalKey(String title, String author) {
        String nt = normalizeTitle(title);
        if (nt.isEmpty()) return "";
        String na = normalizeAuthor(author);
        return na.isEmpty() ? nt : nt + "|" + na;
    }

    /**
     * 判断两条记录是否指向同一本书：
     * 规范化书名一致，且（规范化作者一致，或至少一方作者为空）。
     */
    public static boolean sameBook(String titleA, String authorA, String titleB, String authorB) {
        String ntA = normalizeTitle(titleA);
        String ntB = normalizeTitle(titleB);
        if (ntA.isEmpty() || !ntA.equals(ntB)) return false;

        String naA = normalizeAuthor(authorA);
        String naB = normalizeAuthor(authorB);
        return naA.isEmpty() || naB.isEmpty() || naA.equals(naB);
    }

    /** 全角 ASCII（FF01–FF5E）与全角空格（3000）转半角。 */
    public static String toHalfWidth(String input) {
        if (input == null || input.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '\u3000') {
                sb.append(' ');
            } else if (c >= '\uFF01' && c <= '\uFF5E') {
                sb.append((char) (c - 0xFEE0));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean isWrappingPair(char open, char close) {
        return (open == '《' && close == '》')
                || (open == '【' && close == '】')
                || (open == '[' && close == ']')
                || (open == '(' && close == ')')
                || (open == '（' && close == '）')
                || (open == '「' && close == '」')
                || (open == '『' && close == '』');
    }
}
