package com.mcphone.addon.onlinereader.data.rule.html;

import java.util.ArrayList;
import java.util.List;

/**
 * CSS 选择器子集 —— legado 书源规则实际会写到的那部分。
 *
 * <h2>支持的语法</h2>
 *
 * <ul>
 *   <li>组合：空格（后代）、{@code >}（子代）、逗号（分组并集）；</li>
 *   <li>简单选择器：标签名、{@code #id}、{@code .class}、{@code *}；</li>
 *   <li>属性：{@code [a]} {@code [a=v]} {@code [a^=v]} {@code [a$=v]} {@code [a*=v]}
 *       {@code [a~=v]}，值可带引号；</li>
 *   <li>伪类：{@code :first-child} {@code :last-child} {@code :nth-child(n)}
 *       {@code :empty} {@code :not(...)} {@code :contains(文本)} {@code :has(...)}。</li>
 * </ul>
 *
 * 不支持的（{@code :nth-of-type}、{@code ~}/{@code +} 兄弟组合、{@code ::} 伪元素）在小说
 * 书源里几乎不出现；真出现了表现为"这一条取不到值"，规则里的 {@code ||} 兜底段接住。
 *
 * <h2>语义对齐 jsoup 的一条关键规矩</h2>
 *
 * {@code 根元素.select(sel)} 只返回<b>后代</b>，不含根自己；但祖先匹配时根可以当祖先。
 * {@code >} 的父链检查不许越过查询范围。这两条不对齐的话，目录条目取值会多匹配一层。
 */
final class HtmlCss {

    private HtmlCss() {}

    /** 一个复合选择器：标签/类/id/属性/伪类的合取 */
    private static final class Compound {
        String tag;                       // null = 不限
        boolean star;                     // * —— 与 tag 互斥，留字段只为报错信息清楚
        String id;
        final List<String> classes = new ArrayList<>();
        final List<AttrCond> attrs = new ArrayList<>();
        final List<Pseudo> pseudos = new ArrayList<>();

        boolean matchesSelf(HtmlElement el) {
            if (tag != null && !el.tagName().equals(tag)) return false;
            if (id != null && !el.id().equals(id)) return false;
            if (!classes.isEmpty()) {
                java.util.Set<String> have = el.classSet();
                for (String c : classes) if (!have.contains(c)) return false;
            }
            for (AttrCond a : attrs) if (!a.matches(el)) return false;
            for (Pseudo p : pseudos) if (!p.matches(el)) return false;
            return true;
        }
    }

    private static final class AttrCond {
        String name;
        char op;          // 0 = 存在性；= ^ = $ = * = ~ = | =
        String value;
        java.util.regex.Pattern regex;

        boolean matches(HtmlElement el) {
            String v = el.attr(name);
            if (op == 0) return el.hasAttr(name);
            if (value == null) return false;
            switch (op) {
                case '=': return v.equals(value);
                case '^': return v.startsWith(value);
                case '$': return v.endsWith(value);
                case '*': return v.contains(value);
                case '~': {
                    // Jsoup / Legado 规则中 [attr~=regex] 为正则匹配（兼容传统空白分词词项）
                    if (regex != null) return regex.matcher(v).find();
                    for (String part : v.split("\\s+")) if (part.equals(value)) return true;
                    return false;
                }
                case '|': return v.equals(value) || v.startsWith(value + "-");
                default: return false;
            }
        }
    }

    private static final class Pseudo {
        String name;
        String arg;
        List<Selector> parsed;   // not/has 预编译的选择器组

        boolean matches(HtmlElement el) {
            switch (name) {
                case "first-child": {
                    HtmlNode p = el.parent();
                    if (p == null) return false;
                    List<HtmlElement> kids = p.childElements();
                    return !kids.isEmpty() && kids.get(0) == el;
                }
                case "last-child": {
                    HtmlNode p = el.parent();
                    if (p == null) return false;
                    List<HtmlElement> kids = p.childElements();
                    return !kids.isEmpty() && kids.get(kids.size() - 1) == el;
                }
                case "nth-child": {
                    HtmlNode p = el.parent();
                    if (p == null) return false;
                    List<HtmlElement> kids = p.childElements();
                    try {
                        int n = Integer.parseInt(arg.trim());
                        return n > 0 && kids.size() >= n && kids.get(n - 1) == el;
                    } catch (NumberFormatException bad) {
                        return false;   // An+B 形式不支持（书源罕见）
                    }
                }
                case "empty":
                    return el.childElements().isEmpty() && el.children().isEmpty()
                            && el.text().isEmpty();
                case "not": {
                    if (parsed == null) return false;
                    for (Selector s : parsed) if (s.matchesSelfChain(el)) return false;
                    return true;
                }
                case "contains": {
                    return el.text().contains(arg);
                }
                case "containsown": {
                    return el.ownText().contains(arg);
                }
                case "matches": {
                    try { return java.util.regex.Pattern.compile(arg).matcher(el.text()).find(); }
                    catch (RuntimeException bad) { return false; }
                }
                case "matchesown": {
                    try { return java.util.regex.Pattern.compile(arg).matcher(el.ownText()).find(); }
                    catch (RuntimeException bad) { return false; }
                }
                case "has": {
                    // arg 是原文，直接重编译（编译一次的成本只在求值路径上，不在每帧）。
                    // Within：el 自己也要算进候选——"这个 a 里面有没有 b"时 b 可能就是 a
                    return !selectWithin(el, arg).isEmpty();
                }
                default:
                    return false;   // 不认识的伪类一律不匹配：宁可少取，不可取错
            }
        }
    }

    /** 选择器组里的一条：复合选择器序列 + 它们之间的组合符 */
    private static final class Selector {
        final List<Compound> compounds = new ArrayList<>();
        /** combo[i] 是 compounds[i-1] 与 compounds[i] 之间的关系（i 从 1 起） */
        final List<Character> combos = new ArrayList<>();

        void add(Compound c, char combo) {
            if (!compounds.isEmpty()) combos.add(combo);
            compounds.add(c);
        }

        /** 后代/子代匹配：el 匹配整条链 */
        boolean matches(HtmlElement el, HtmlElement context) {
            int si = compounds.size() - 1;
            if (!compounds.get(si).matchesSelf(el)) return false;
            return matchBack(el, si, context);
        }

        private boolean matchBack(HtmlElement el, int si, HtmlElement context) {
            if (si == 0) return true;
            char combo = combos.get(si - 1);
            HtmlNode cur = el.parent();
            if (combo == '>') {
                if (!(cur instanceof HtmlElement p)) return false;
                if (context != null && !inSubtree(p, context)) return false;
                return compounds.get(si - 1).matchesSelf(p) && matchBack(p, si - 1, context);
            }
            // 后代：往上逐层试
            while (cur != null) {
                if (cur instanceof HtmlElement p) {
                    if (context != null && p != context && !inSubtree(p, context)) return false;
                    if (compounds.get(si - 1).matchesSelf(p) && matchBack(p, si - 1, context)) return true;
                    if (p == context) return false;
                    cur = p.parent();
                } else {
                    cur = cur.parent();
                }
            }
            return false;
        }

        /** :not 里没有上下文可言（对单元素判"是否命中"），允许走到树顶 */
        boolean matchesSelfChain(HtmlElement el) {
            return matches(el, null);
        }
    }

    /** 在 context 子树内吗（context 可为 null = 不限） */
    private static boolean inSubtree(HtmlElement el, HtmlElement context) {
        if (context == null) return true;
        HtmlNode cur = el;
        while (cur != null) {
            if (cur == context) return true;
            cur = cur.parent();
        }
        return false;
    }

    /** 编译后的选择器组（逗号分隔的每条各一份） */
    private static final class Group {
        final List<Selector> selectors = new ArrayList<>();
    }

    private static Group compile(String css) {
        Group g = new Group();
        for (String part : splitTopLevelCommas(css)) {
            String p = part.trim();
            if (!p.isEmpty()) g.selectors.add(compileOne(p));
        }
        if (g.selectors.isEmpty()) throw new IllegalArgumentException("空选择器: " + css);
        return g;
    }

    /** 按顶层逗号拆分选择器组（跳过 [...]、(...) 与引号内的逗号，避免破坏正则 {1,4} 或伪类参数）。 */
    private static List<String> splitTopLevelCommas(String css) {
        List<String> out = new ArrayList<>();
        int bracket = 0;
        int paren = 0;
        char quote = 0;
        int start = 0;
        for (int i = 0; i < css.length(); i++) {
            char c = css.charAt(i);
            if (quote != 0) {
                if (c == '\\' && i + 1 < css.length()) { i++; continue; }
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '"' || c == '\'') { quote = c; continue; }
            if (c == '[') bracket++;
            else if (c == ']' && bracket > 0) bracket--;
            else if (c == '(') paren++;
            else if (c == ')' && paren > 0) paren--;
            else if (c == ',' && bracket == 0 && paren == 0) {
                out.add(css.substring(start, i));
                start = i + 1;
            }
        }
        out.add(css.substring(start));
        return out;
    }

    /** 编译一条（不含逗号）选择器 */
    private static Selector compileOne(String sel) {
        Selector s = new Selector();
        int i = 0;
        int n = sel.length();
        char pendingCombo = ' ';

        // 开头的 > 是"相对上下文的直接子代"，等价于先垫一个通配
        i = skipSpaces(sel, i);
        if (i < n && sel.charAt(i) == '>') {
            Compound wild = new Compound();
            wild.star = true;
            s.add(wild, ' ');
            pendingCombo = '>';
            i++;
        }

        while (i < n) {
            Compound c = new Compound();
            int before = i;
            // 传真正的串与当前位置：parseCompound 靠"是否越界"判结束，不能截断它
            i = parseCompound(sel, i, c);
            if (i == before) throw new IllegalArgumentException("选择器解析不出的一段: " + sel);
            s.add(c, pendingCombo);

            // 跳过空格，看下一个是组合符还是新一段还是结束
            int sp = skipSpaces(sel, i);
            if (sp >= n) break;
            if (sel.charAt(sp) == '>') {
                pendingCombo = '>';
                i = sp + 1;
                i = skipSpaces(sel, i);
            } else {
                pendingCombo = ' ';
                i = sp;
            }
        }
        return s;
    }

    private static int skipSpaces(String s, int i) {
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) i++;
        return i;
    }

    /** 从 i 起吃一个复合选择器的各部分，返回停下的位置 */
    private static int parseCompound(String sel, int i, Compound c) {
        int n = sel.length();
        while (i < n) {
            char ch = sel.charAt(i);
            if (ch == ' ' || ch == '\t' || ch == '>') return i;

            if (ch == '*') { c.star = true; i++; continue; }
            if (ch == '#') {
                int j = i + 1;
                while (j < n && isNameChar(sel.charAt(j))) j++;
                c.id = sel.substring(i + 1, j);
                i = j;
                continue;
            }
            if (ch == '.') {
                int j = i + 1;
                while (j < n && isNameChar(sel.charAt(j))) j++;
                if (j == i + 1) throw new IllegalArgumentException("孤立的点: " + sel);
                c.classes.add(sel.substring(i + 1, j));
                i = j;
                continue;
            }
            if (ch == '[') {
                int j = parseAttr(sel, i, c);
                i = j;
                continue;
            }
            if (ch == ':') {
                int j = parsePseudo(sel, i, c);
                i = j;
                continue;
            }
            if (isNameStart(ch)) {
                int j = i;
                while (j < n && (isNameChar(sel.charAt(j)) || sel.charAt(j) == '-')) j++;
                String tag = sel.substring(i, j).toLowerCase(java.util.Locale.ROOT);
                if (tag.equals("children")) {   // legado 简写兜底（正常在 translateShorthand 已转）
                    c.star = true;
                    i = j;
                    continue;
                }
                c.tag = tag;
                i = j;
                continue;
            }
            throw new IllegalArgumentException("选择器里的意外字符 '" + ch + "'：" + sel);
        }
        return i;
    }
    private static int parseAttr(String sel, int i, Compound c) {
        int n = sel.length();
        int j = i + 1;
        j = skipSpaces(sel, j);
        int nameStart = j;
        while (j < n && isNameChar(sel.charAt(j))) j++;
        if (j == nameStart) throw new IllegalArgumentException("空属性名: " + sel);
        AttrCond a = new AttrCond();
        a.name = sel.substring(nameStart, j).toLowerCase(java.util.Locale.ROOT);

        j = skipSpaces(sel, j);
        if (j >= n) throw new IllegalArgumentException("属性选择器没闭合: " + sel);
        char op = sel.charAt(j);
        if (op == ']') { c.attrs.add(a); return j + 1; }
        if (op == '=') { a.op = '='; j++; }
        else if (j + 1 < n && opSel(sel, j)) {
            a.op = op; j += 2;
            if (j < n && sel.charAt(j) == '=') j++;   // 兼容 ^= 后面多写的 =（~= 之类）
        } else throw new IllegalArgumentException("属性选择器的意外运算符: " + sel);

        j = skipSpaces(sel, j);
        int vStart = j;
        String value;
        if (j < n && (sel.charAt(j) == '"' || sel.charAt(j) == '\'')) {
            char q = sel.charAt(j);
            int end = sel.indexOf(q, j + 1);
            if (end < 0) throw new IllegalArgumentException("属性值引号没闭合: " + sel);
            value = sel.substring(j + 1, end);
            j = end + 1;
        } else {
            // 兼容 [href~=/[^/]+/\d+.htm] 等未加引号且内含 [...] 的正则属性值
            int nestedBracket = 0;
            while (j < n) {
                char ch = sel.charAt(j);
                if (ch == '\\' && j + 1 < n) { j += 2; continue; }
                if (ch == '[') { nestedBracket++; j++; continue; }
                if (ch == ']') {
                    if (nestedBracket == 0) break;
                    nestedBracket--;
                    j++;
                    continue;
                }
                if (ch == ' ' && a.op != '~' && nestedBracket == 0) break;
                j++;
            }
            value = sel.substring(vStart, j).trim();
        }
        a.value = value;
        if (a.op == '~' && value != null && !value.isEmpty()) {
            try {
                a.regex = java.util.regex.Pattern.compile(value);
            } catch (RuntimeException ignored) {
                a.regex = null;
            }
        }
        j = skipSpaces(sel, j);
        if (j >= n || sel.charAt(j) != ']') throw new IllegalArgumentException("属性选择器没闭合: " + sel);
        c.attrs.add(a);
        return j + 1;
    }

    private static boolean opSel(String sel, int j) {
        char second = j + 1 < sel.length() ? sel.charAt(j + 1) : 0;
        return second == '=' && (sel.charAt(j) == '^' || sel.charAt(j) == '$'
                || sel.charAt(j) == '*' || sel.charAt(j) == '~' || sel.charAt(j) == '|');
    }

    private static int parsePseudo(String sel, int i, Compound c) {
        int n = sel.length();
        int j = i + 1;
        if (j < n && sel.charAt(j) == ':') return j + 1;   // ::伪元素 —— 忽略
        int nameStart = j;
        while (j < n && isNameChar(sel.charAt(j))) j++;
        Pseudo p = new Pseudo();
        p.name = sel.substring(nameStart, j).toLowerCase(java.util.Locale.ROOT);

        j = skipSpaces(sel, j);
        if (j < n && sel.charAt(j) == '(') {
            int depth = 1;
            int argStart = j + 1;
            j++;
            while (j < n && depth > 0) {
                char ch = sel.charAt(j);
                if (ch == '(') depth++;
                else if (ch == ')') depth--;
                if (depth == 0) break;
                j++;
            }
            if (depth != 0) throw new IllegalArgumentException("伪类括号没闭合: " + sel);
            p.arg = sel.substring(argStart, j);
            j++;
        }
        // not/contains/containsOwn/matches/matchesOwn/has 需要参数
        if ((p.name.equals("not") || p.name.equals("has") || p.name.equals("contains")
                || p.name.equals("containsown") || p.name.equals("matches") || p.name.equals("matchesown"))
                && p.arg == null) {
            throw new IllegalArgumentException("伪类缺参数: " + sel);
        }
        if (p.name.equals("not") || p.name.equals("has")) {
            p.parsed = compile(p.arg).selectors;
        }
        c.pseudos.add(p);
        return j;
    }

    private static boolean isNameChar(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '-';
    }

    private static boolean isNameStart(char ch) {
        return Character.isLetter(ch) || ch == '_';
    }

    // ============================================================
    //  入口
    // ============================================================

    /**
     * 在 root 的【后代】里找所有匹配 css 的元素，文档序。
     *
     * root 自己不算命中（与 jsoup 的 select 语义一致）；但它参与祖先匹配。
     * 编译失败抛 IllegalArgumentException——由调用方（RuleEngine）转成空结果与日志。
     */
    static List<HtmlElement> select(HtmlNode root, String css) {
        return runSelect(root, css, false);
    }

    /** {@link HtmlNode#selectWithin}：root 自己也算候选（条目作用域语义） */
    static List<HtmlElement> selectWithin(HtmlNode root, String css) {
        return runSelect(root, css, true);
    }

    private static List<HtmlElement> runSelect(HtmlNode root, String css, boolean includeRoot) {
        Group g = compile(css);
        List<HtmlElement> all = new ArrayList<>();
        root.collectElements(all);
        if (!includeRoot && !all.isEmpty() && all.get(0) == root) all.remove(0);   // 排除 root 自身

        List<HtmlElement> out = new ArrayList<>();
        for (HtmlElement el : all) {
            for (Selector s : g.selectors) {
                if (s.matches(el, root instanceof HtmlElement re ? re : null)) {
                    out.add(el);
                    break;
                }
            }
        }
        return out;
    }
}
