package com.mcphone.addon.onlinereader.data.rule;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * legado 规则语法里【与解析器无关】的那一层 —— 字符串算术，不碰 DOM、不碰 Minecraft。
 *
 * <h2>它管什么</h2>
 *
 * legado 的一条规则长这样：
 *
 * <pre>
 *   class.item.0@tag.a@text || id.content@html ##正则##替换
 * </pre>
 *
 * 拆到最小是四种组合，全部在这一层实现，因为它们在 CSS / XPath / JSON 三种取数方式上
 * 语义完全一样：
 *
 * <ul>
 *   <li><b>{@code |} 或</b>：从左往右试，第一个取到非空值的赢；</li>
 *   <li><b>{@code &&} 且</b>：全部执行，结果拼起来（元素列表拼接、文本串接）；</li>
 *   <li><b>{@code ##正则##替换}</b>：对最终文本做 replaceAll；段尾的 {@code ##x} 是删匹配；</li>
 *   <li><b>选项后缀</b>：{@code :eq(n)} {@code :first} {@code :last} {@code :before}
 *       {@code :after} {@code :trim} {@code :nonEmptySizeNuit} {@code %n}——在取数之后、
 *       ##替换之前应用，顺序照 legado。</li>
 * </ul>
 *
 * <h2>谁调用它</h2>
 *
 * {@link RuleEngine} 把每一段"选择器"交给对应的解析器（自研 CSS / JDK XPath / Gson JSONPath），
 * 拿回原始值后回到这里走完剩下的管道。两层之间只传 {@link List}，没有别的耦合。
 */
public final class RuleParts {

    private RuleParts() {}

    /** 或/且的分隔符。legado 允许 {@code ||} 两侧带空格 */
    private static final Pattern OR_SPLIT = Pattern.compile("\\s*\\|\\|\\s*");
    private static final Pattern AND_SPLIT = Pattern.compile("&&");

    /** 选项后缀：冒号名（:eq(0)）或裸 %n（%1 取前一半，%2 取后一半） */
    private static final Pattern OPTION = Pattern.compile(":([a-zA-Z][\\w-]*)(?:\\(([^)]*)\\))?|(%)");

    /**
     * CSS 伪类名单：出现在选择器【内部】而不是尾部的选项。{@code class.a:first-child} 的
     * 冒号归选择器，{@code :eq(1)} 的冒号才是选项——不加这份名单，选项拆分会把前者拦腰截断。
     */
    private static final java.util.Set<String> CSS_PSEUDOS = java.util.Set.of(
            "first-child", "last-child", "nth-child", "not", "contains", "containsOwn",
            "matches", "matchesOwn", "empty", "has");

    /** 位置 pos 是否处在选择器【结构】之外（不在 [] 里、不在引号里、不在 () 里）。 */
    private static boolean isStructural(String s, int pos) {
        int depth = 0;
        int paren = 0;
        char quote = 0;
        for (int i = 0; i < pos; i++) {
            char c = s.charAt(i);
            if (quote != 0) { if (c == quote) quote = 0; continue; }
            if (c == '"' || c == '\'') { quote = c; continue; }
            if (c == '[') depth++;
            else if (c == ']') depth--;
            else if (c == '(') paren++;
            else if (c == ')') paren--;
        }
        return depth == 0 && quote == 0 && paren == 0;
    }

    // ============================================================
    //  ##正则##替换
    // ============================================================

    /** 剥掉尾部所有 ## 段后的规则，以及按出现顺序收集的 (正则, 替换)。 */
    public record Substituted(String rule, List<String[]> subs) {}

    /**
     * 拆 {@code ##regex##replacement}。可以连缀多条：{@code ##a##b##c##d} ＝ 先 a→b 再 c→d。
     *
     * legado 的实现是从前往后扫双井号；单独一个 {@code #} 不算分隔符（那是注释用的）。
     * 最后一段只有 {@code ##x}（后面没有第二个 ##）时，替换内容是空串——即删除。
     */
    public static Substituted stripSubstitutions(String rule) {
        int first = rule.indexOf("##");
        if (first < 0) return new Substituted(rule, List.of());

        String head = rule.substring(0, first);
        List<String[]> subs = new ArrayList<>();
        String rest = rule.substring(first + 2);
        while (!rest.isEmpty()) {
            int next = rest.indexOf("##");
            if (next < 0) {
                subs.add(new String[]{rest, ""});          // ##x —— 删掉匹配 x 的东西
                break;
            }
            String regex = rest.substring(0, next);
            rest = rest.substring(next + 2);
            int after = rest.indexOf("##");
            if (after < 0) {
                subs.add(new String[]{regex, rest});       // ##x##y —— 最后一对
                break;
            }
            subs.add(new String[]{regex, rest.substring(0, after)});
            rest = rest.substring(after + 2);
        }
        return new Substituted(head, subs);
    }

    /** 依次应用收集到的 ## 替换。坏正则跳过该条并继续，别为一处笔误放弃整页正文 */
    public static String applySubstitutions(String text, List<String[]> subs) {
        String out = text;
        for (String[] s : subs) {
            try {
                out = Pattern.compile(s[0]).matcher(out).replaceAll(s[1]);
            } catch (RuntimeException bad) {
                // 记录留给上层（RuleEngine 有日志权限）；这层保持纯净可单测
            }
        }
        return out;
    }

    // ============================================================
    //  拆分与选项
    // ============================================================

    /** 按 {@code ||} 拆（保留字面量里的转义：legado 没有转义 || 的写法，直接 split） */
    public static List<String> splitOr(String rule) {
        List<String> out = new ArrayList<>();
        for (String part : OR_SPLIT.split(rule)) {
            String p = part.trim();
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    /** 一段 {@code ||} 之内按 {@code &&} 拆 */
    public static List<String> splitAnd(String segment) {
        List<String> out = new ArrayList<>();
        for (String part : AND_SPLIT.split(segment)) {
            String p = part.trim();
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    /**
     * 去掉【所有】选项，返回剩下的选择器部分。
     *
     * <p>选项不在末尾的写法很常见（{@code class.item:eq(0)@tag.a@text}），所以是"摘除每一处
     * 选项"而不是"从第一处选项起截断"——后者会把 {@code @tag.a@text} 一起截丢，选择器塌成
     * {@code class.item}，取回来的就是整条列表的文本。
     */
    public static String stripOptions(String rulePart) {
        Matcher m = OPTION.matcher(rulePart);
        StringBuilder sb = new StringBuilder(rulePart.length());
        int last = 0;
        boolean any = false;
        while (m.find()) {
            if (m.start() == 0 || !isOption(rulePart, m)) continue;   // 开头的冒号（@XPath: 之类）不摘
            sb.append(rulePart, last, m.start());
            last = m.end();
            any = true;
        }
        if (!any) return rulePart;
        sb.append(rulePart, last, rulePart.length());
        return sb.toString();
    }

    /** 按出现顺序取出选项名（含参数），{@code %} 记成名字 "%"、参数为空 */
    public static List<String[]> parseOptions(String rulePart) {
        List<String[]> out = new ArrayList<>();
        Matcher m = OPTION.matcher(rulePart);
        while (m.find()) {
            if (!isOption(rulePart, m)) continue;
            if (m.group(1) != null) out.add(new String[]{m.group(1), m.group(2) == null ? "" : m.group(2)});
            else out.add(new String[]{"%", ""});
        }
        return out;
    }

    /**
     * 一次匹配是不是【管道选项】：在结构（{@code [...]} / 引号）之外，且名字不在
     * CSS 伪类名单里。{@code a[href^="x"]:eq(0)} 的 {@code :eq} 是选项，
     * {@code class.a:first-child} 的 {@code :first-child} 归选择器。
     */
    private static boolean isOption(String text, Matcher m) {
        if (m.group(1) == null) return true;                    // 裸 %n
        if (CSS_PSEUDOS.contains(m.group(1))) return false;
        // @XPath:count(...) / @XPath:string(...) 的冒号属于解析器前缀，
        // 不是 legado 的文本选项。把它摘掉会让整条 XPath 表达式只剩 "@XPath"。
        if (m.start() > 0 && text.substring(0, m.start()).endsWith("@XPath")) return false;
        return isStructural(text, m.start());
    }

    // ============================================================
    //  选项应用（文本）
    // ============================================================

    /**
     * 对文本依次应用选项。认得的：{@code :trim} {@code :before(x)} {@code :after(x)}
     * {@code %1/%2}（前后半）。{@code :eq/:first/:last} 作用于列表，由解析侧处理，这里透传不动。
     */
    public static String applyTextOptions(String text, List<String[]> options) {
        String out = text;
        for (String[] o : options) {
            switch (o[0]) {
                case "trim": out = out.trim(); break;
                case "before": {
                    int i = out.indexOf(o[1]);
                    if (i >= 0) out = out.substring(0, i);
                    break;
                }
                case "after": {
                    int i = out.indexOf(o[1]);
                    if (i >= 0) out = out.substring(i + o[1].length());
                    break;
                }
                case "%": {
                    // legado 里 %1 前半、%2 后半；裸 % 按前半处理
                    out = out.length() <= 1 ? out : out.substring(0, out.length() / 2);
                    break;
                }
                default: break;   // eq/first/last/nonEmptySizeNuit 等由列表侧或忽略
            }
        }
        return out;
    }

    /** 对元素列表依次应用 :eq/:first/:last/%。索引越界返回空列表，不抛 */
    public static <T> List<T> applyListOptions(List<T> items, List<String[]> options) {
        List<T> out = items;
        for (String[] o : options) {
            String name = o[0];
            switch (name) {
                case "eq": {
                    try {
                        int n = Integer.parseInt(o[1]);
                        out = n >= 0 && n < out.size() ? List.of(out.get(n)) : List.of();
                    } catch (NumberFormatException bad) { /* 忽略 */ }
                    break;
                }
                case "first": case "first-child":
                    out = out.isEmpty() ? out : List.of(out.get(0)); break;
                case "last": case "last-child":
                    out = out.isEmpty() ? out : List.of(out.get(out.size() - 1)); break;
                case "%": out = out.size() <= 1 ? out : new ArrayList<>(out.subList(0, out.size() / 2)); break;
                default: break;
            }
        }
        return out;
    }

    /** 合并多个 && 段的结果：全列表则拼接，有文本就串接（legado 的行为） */
    public static String joinResults(List<Object> parts) {
        StringBuilder sb = new StringBuilder();
        for (Object p : parts) {
            if (p instanceof String s) sb.append(s);
            else if (p instanceof List<?> l) {
                for (Object item : l) if (item instanceof String s) sb.append(s);
            }
        }
        return sb.toString();
    }
}
