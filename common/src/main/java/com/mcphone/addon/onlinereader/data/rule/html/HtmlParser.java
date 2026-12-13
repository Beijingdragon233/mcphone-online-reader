package com.mcphone.addon.onlinereader.data.rule.html;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 容错 HTML 解析器 —— 把抓回来的网页变成 {@link HtmlDocument}。
 *
 * <h2>为什么不用严格解析</h2>
 *
 * 小说站点的 HTML 是十年份的祖传代码：没闭合的 {@code <p>}、裸的 {@code <li>}、
 * 拼错的标签名、正文里混进来的半个 {@code <div>}。严格的 XML 解析器碰到第一个就整页
 * 报错，而这里的要求相反——坏标签只该让那一小块取数失败，不该让一本书源整个不能用。
 * 所以这是一个 tag-soup 式的建树器：能认的认，认不了的当文本咽下去。
 *
 * <h2>它管的三件事</h2>
 *
 * <ol>
 *   <li><b>自动闭合</b>：块级元素遇到同级的下一个块级标签时自己收掉（HTML 规范里
 *       {@code <p>} 就是这种行为），{@code <li>}/{@code <td>}/{@code <option>} 各自
 *       认自己的后继。没有这条，一个忘了闭合的 {@code <p>} 会把后面整本书套进去。</li>
 *   <li><b>错配闭合</b>：遇到 {@code </div>} 而当前栈里没有 div，就地忽略那个结束标签
 *       （而不是把栈里的 p 强行关掉）——栈里那个由它的后继或文档结束自然收掉。</li>
 *   <li><b>原始文本元素</b>：{@code <script>} 与 {@code <style>} 里的内容一律当文本吃，
 *       不解析标签。网页正文里 JS 代码的尖括号（{@code a < b}）是最常见的建树翻车源，
 *       {@code <textarea>} 同理。</li>
 * </ol>
 *
 * <h2>字符实体</h2>
 *
 * 只解数字实体（{@code &#38;} {@code &#x26;}）和命名实体表里那十几个
 * （{@code &nbsp;} {@code &lt;} {@code &amp;} 等）。认不出来的原样保留 —— 正文里出现
 * 一个没转义成功的 {@code &foo;} 比把它猜成别的字符好，玩家看得见、也知道是源站的问题。
 */
public final class HtmlParser {

    private HtmlParser() {}

    /** 内部按这些决定自动闭合，外部不碰 */
    private static final List<String> P_LIKE = List.of("p");
    private static final List<String> LI_LIKE = List.of("li");
    private static final List<String> DD_LIKE = List.of("dd", "dt");
    private static final List<String> OPTION_LIKE = List.of("option", "optgroup");
    private static final List<String> CELL_LIKE = List.of("td", "th");
    private static final List<String> ROW_LIKE = List.of("tr");
    private static final List<String> TABLE_SECTION_LIKE = List.of("thead", "tbody", "tfoot");

    /** 防止畸形网页数千层未闭合标签导致 DOM 过深与遍历栈溢出（与主流浏览器/jsoup 防护对齐）。 */
    private static final int MAX_DEPTH = 256;

    /** 原始文本元素：内容不解析成 DOM */
    private static final List<String> RAW_TEXT = List.of("script", "style", "textarea", "title", "xmp");

    /**
     * 宽松解析整页。永不抛异常：任何输入都至少回一个空文档。
     *
     * @param html 抓回来的响应体。允许为 null（当作空串）
     */
    public static HtmlDocument parse(String html) {
        HtmlDocument doc = new HtmlDocument();
        if (html == null || html.isEmpty()) {
            doc.appendChild(htmlRoot());
            return doc;
        }

        HtmlElement root = htmlRoot();
        doc.appendChild(root);
        Deque<HtmlElement> stack = new ArrayDeque<>();
        stack.push(root);

        int i = 0;
        int n = html.length();
        StringBuilder textBuf = new StringBuilder();

        while (i < n) {
            char c = html.charAt(i);

            if (c == '<') {
                int gt = findTagEnd(html, i);
                if (gt < 0) {
                    // 剩下的全是残缺的 < —— 当文本咽掉
                    textBuf.append(html, i, n);
                    break;
                }
                String inner = html.substring(i + 1, gt).trim();

                if (inner.startsWith("!--")) {
                    int end = html.indexOf("-->", gt);
                    int stop = end < 0 ? n : end;
                    String comment = html.substring(Math.min(i + 4, n), Math.min(stop, n));
                    flushText(doc, stack, textBuf);
                    stack.peek().appendChild(HtmlNode.comment(comment));
                    i = end < 0 ? n : end + 3;
                    continue;
                }
                if (inner.startsWith("!") || inner.startsWith("?")) {
                    // doctype / 处理指令：忽略
                    i = gt + 1;
                    continue;
                }

                if (inner.startsWith("/")) {
                    String closeName = tagNameOf(inner.substring(1));
                    flushText(doc, stack, textBuf);
                    closeTag(stack, closeName);
                    i = gt + 1;
                    continue;
                }

                // 开标签
                flushText(doc, stack, textBuf);
                boolean selfClosing = inner.endsWith("/");
                HtmlElement el = openTag(inner);
                String name = el.tagName();
                autoClose(stack, name);
                stack.peek().appendChild(el);
                i = gt + 1;

                if (HtmlElement.VOID_TAGS.contains(name) || selfClosing) continue;

                if (RAW_TEXT.contains(name)) {
                    int close = findRawTextEnd(html, i, name);
                    int stop = close < 0 ? n : close;
                    if (stop > i) el.appendChild(HtmlNode.text(decodeEntities(html.substring(i, stop))));
                    if (close < 0) { i = n; }
                    else {
                        // </title> 之类的确实在栈里，正常收掉
                        stack.push(el);
                        popMatching(stack, name);
                        i = close + name.length() + 3;
                    }
                    continue;
                }

                if (stack.size() >= MAX_DEPTH) {
                    stack.pop();
                }
                stack.push(el);
                continue;
            }

            if (c == '&') {
                int semi = html.indexOf(';', i);
                if (semi > i && semi - i <= 12) {
                    String entity = html.substring(i + 1, semi);
                    String decoded = decodeEntity(entity);
                    if (decoded != null) {
                        textBuf.append(decoded);
                        i = semi + 1;
                        continue;
                    }
                }
                textBuf.append(c);
                i++;
                continue;
            }

            textBuf.append(c);
            i++;
        }

        flushText(doc, stack, textBuf);
        return doc;
    }

    // ============================================================
    //  标签
    // ============================================================

    private static HtmlElement htmlRoot() {
        return new HtmlElement("html");
    }

    /** 找标签结束的 {@code >}，跳过引号里的（属性值里可能有 >） */
    private static int findTagEnd(String html, int from) {
        char quote = 0;
        for (int i = from + 1; i < html.length(); i++) {
            char c = html.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '"' || c == '\'') { quote = c; continue; }
            if (c == '>') return i;
        }
        return -1;
    }

    /** 原始文本元素的结束标签（大小写不敏感），返回其 {@code <} 的位置 */
    private static int findRawTextEnd(String html, int from, String name) {
        String needle = "</" + name;
        int i = from;
        while (true) {
            int at = indexOfIgnoreCase(html, needle, i);
            if (at < 0) return -1;
            int after = at + needle.length();
            if (after >= html.length()) return -1;
            char c = html.charAt(after);
            if (c == '>' || c == ' ' || c == '\t' || c == '\n' || c == '/') return at;
            i = after;
        }
    }

    private static int indexOfIgnoreCase(String haystack, String needle, int from) {
        String h = haystack.toLowerCase(java.util.Locale.ROOT);
        return h.indexOf(needle, from);
    }

    /** 从标签内部串构造元素：名字 + 属性 */
    private static HtmlElement openTag(String inner) {
        String body = inner.endsWith("/") ? inner.substring(0, inner.length() - 1) : inner;
        int sp = -1;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '/') { sp = i; break; }
        }
        String name = (sp < 0 ? body : body.substring(0, sp)).toLowerCase(java.util.Locale.ROOT);
        if (name.isEmpty()) name = "div";   // 残缺的 < 当占位元素，别让整个文档结构塌掉
        HtmlElement el = new HtmlElement(name);
        if (sp >= 0) parseAttributes(el, body.substring(sp + 1));
        return el;
    }

    /** {@code </} 后面那段里取标签名 */
    private static String tagNameOf(String inner) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '/') break;
            sb.append(c);
        }
        return sb.toString().toLowerCase(java.util.Locale.ROOT);
    }

    /** 属性串解析：{@code name="value"} / {@code name=value} / {@code name} */
    private static void parseAttributes(HtmlElement el, String src) {
        int i = 0;
        int n = src.length();
        while (i < n) {
            while (i < n && (src.charAt(i) == ' ' || src.charAt(i) == '\t'
                    || src.charAt(i) == '\n' || src.charAt(i) == '\r' || src.charAt(i) == '/')) i++;
            if (i >= n) break;

            int nameStart = i;
            while (i < n && src.charAt(i) != '=' && src.charAt(i) != ' ' && src.charAt(i) != '\t'
                    && src.charAt(i) != '\n' && src.charAt(i) != '\r' && src.charAt(i) != '/') i++;
            String name = src.substring(nameStart, i).toLowerCase(java.util.Locale.ROOT);
            if (name.isEmpty()) { i++; continue; }

            while (i < n && (src.charAt(i) == ' ' || src.charAt(i) == '\t'
                    || src.charAt(i) == '\n' || src.charAt(i) == '\r')) i++;

            if (i < n && src.charAt(i) == '=') {
                i++;
                while (i < n && (src.charAt(i) == ' ' || src.charAt(i) == '\t')) i++;
                String value;
                if (i < n && (src.charAt(i) == '"' || src.charAt(i) == '\'')) {
                    char q = src.charAt(i);
                    int end = src.indexOf(q, i + 1);
                    if (end < 0) end = n;
                    value = decodeEntities(src.substring(i + 1, end));
                    i = end + 1;
                } else {
                    int end = i;
                    while (end < n && src.charAt(end) != ' ' && src.charAt(end) != '\t'
                            && src.charAt(end) != '\n' && src.charAt(end) != '\r') end++;
                    value = decodeEntities(src.substring(i, end));
                    i = end;
                }
                el.setAttribute(name, value);
            } else {
                el.setAttribute(name, name);   // 布尔属性（checked 等）按 HTML 惯例回自身
            }
        }
    }

    // ============================================================
    //  闭合与自动闭合
    // ============================================================

    /**
     * 遇到开标签 name 之前，把该自己收掉的祖先收掉。
     *
     * <p>只收【最近的】那一个可收祖先，且停在栈里第一个"块级容器"之下：{@code <p>} 后面
     * 跟 {@code <div>} 时，弹出 p 之后父是 div —— 新 div 应当是 div 的孩子。一路弹到底
     * （弹掉 li、ul）会把后面的内容错挂成兄弟，目录与正文整段结构就散了。
     */
    private static void autoClose(Deque<HtmlElement> stack, String name) {
        HtmlElement open = stack.peek();
        if (open == null || stack.size() <= 1) return;
        if (!closes(open.tagName(), name)) return;
        stack.pop();
    }

    /** top 是否应在 incoming 出现前自动收掉 */
    private static boolean closes(String top, String incoming) {
        if (P_LIKE.contains(top)) return HtmlElement.BLOCK_TAGS.contains(incoming);
        if (LI_LIKE.contains(top)) return LI_LIKE.contains(incoming);
        if (DD_LIKE.contains(top)) return DD_LIKE.contains(incoming);
        if (OPTION_LIKE.contains(top)) return OPTION_LIKE.contains(incoming);
        if (CELL_LIKE.contains(top)) return CELL_LIKE.contains(incoming) || ROW_LIKE.contains(incoming);
        if (ROW_LIKE.contains(top)) return ROW_LIKE.contains(incoming) || TABLE_SECTION_LIKE.contains(incoming);
        if (TABLE_SECTION_LIKE.contains(top)) return TABLE_SECTION_LIKE.contains(incoming);
        return false;
    }

    /** 遇到结束标签：栈里有同名就回收到那一层；没有就忽略这个结束标签 */
    private static void closeTag(Deque<HtmlElement> stack, String name) {
        if (name.isEmpty() || "html".equals(name) || "body".equals(name) || "head".equals(name)) {
            // 收掉能对的，但不许把文档根弹掉
            for (HtmlElement el : stack) {
                if (el.tagName().equals(name)) { popMatching(stack, name); return; }
            }
            return;
        }
        for (HtmlElement el : stack) {
            if (el.tagName().equals(name)) { popMatching(stack, name); return; }
        }
    }

    private static void popMatching(Deque<HtmlElement> stack, String name) {
        while (stack.size() > 1) {
            HtmlElement top = stack.pop();
            if (top.tagName().equals(name)) return;
        }
    }

    // ============================================================
    //  文本
    // ============================================================

    private static void flushText(HtmlDocument doc, Deque<HtmlElement> stack, StringBuilder buf) {
        if (buf.length() == 0) return;
        String raw = buf.toString();
        buf.setLength(0);
        if (raw.isBlank()) {
            // 纯空白只在元素之间留一个空格（表格缩进这类不该产生"段落"）
            HtmlElement parent = stack.peek();
            if (parent != null && !parent.children().isEmpty()) parent.appendChild(HtmlNode.text(" "));
            return;
        }
        HtmlElement parent = stack.peek();
        if (parent != null) parent.appendChild(HtmlNode.text(raw));
    }

    // ============================================================
    //  实体
    // ============================================================

    private static final java.util.Map<String, String> NAMED = java.util.Map.ofEntries(
            java.util.Map.entry("nbsp", " "), java.util.Map.entry("amp", "&"),
            java.util.Map.entry("lt", "<"), java.util.Map.entry("gt", ">"),
            java.util.Map.entry("quot", "\""), java.util.Map.entry("apos", "'"),
            java.util.Map.entry("mdash", "—"), java.util.Map.entry("ndash", "–"),
            java.util.Map.entry("hellip", "…"), java.util.Map.entry("middot", "·"),
            java.util.Map.entry("lsquo", "‘"), java.util.Map.entry("rsquo", "’"),
            java.util.Map.entry("ldquo", "“"), java.util.Map.entry("rdquo", "”"),
            java.util.Map.entry("laquo", "«"), java.util.Map.entry("raquo", "»"),
            java.util.Map.entry("copy", "©"), java.util.Map.entry("reg", "®"),
            java.util.Map.entry("deg", "°"), java.util.Map.entry("trade", "™"),
            java.util.Map.entry("ensp", " "), java.util.Map.entry("emsp", " "),
            java.util.Map.entry("thinsp", " "), java.util.Map.entry("bull", "•"),
            java.util.Map.entry("times", "×"), java.util.Map.entry("divide", "÷"));

    /** 解一个实体（不含 & 与 ;）。认不出回 null，调用处原样保留 */
    private static String decodeEntity(String body) {
        if (body.isEmpty()) return null;
        if (body.charAt(0) == '#') {
            try {
                int cp = body.length() > 2 && (body.charAt(1) == 'x' || body.charAt(1) == 'X')
                        ? Integer.parseInt(body.substring(2), 16)
                        : Integer.parseInt(body.substring(1));
                if (cp == 0 || cp > 0x10FFFF) return null;
                return new String(Character.toChars(cp));
            } catch (NumberFormatException bad) {
                return null;
            }
        }
        String v = NAMED.get(body.toLowerCase(java.util.Locale.ROOT));
        if (v != null) return v;
        // 常见错写：&nbsp 少分号已被上层当文本吞了；这里只处理带分号的
        return null;
    }

    /** 属性值与文本都要过这一遍 */
    private static String decodeEntities(String s) {
        if (s.indexOf('&') < 0) return s;
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '&') {
                int semi = s.indexOf(';', i);
                if (semi > i && semi - i <= 12) {
                    String decoded = decodeEntity(s.substring(i + 1, semi));
                    if (decoded != null) {
                        out.append(decoded);
                        i = semi + 1;
                        continue;
                    }
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    /** 给调试与测试用：文档里的元素总数 */
    public static int elementCount(HtmlDocument doc) {
        List<HtmlElement> all = new ArrayList<>();
        doc.collectElements(all);
        return all.size();
    }
}

