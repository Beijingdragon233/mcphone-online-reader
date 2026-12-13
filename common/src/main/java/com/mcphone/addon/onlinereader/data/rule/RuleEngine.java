package com.mcphone.addon.onlinereader.data.rule;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.data.rule.html.HtmlElement;
import com.mcphone.addon.onlinereader.data.rule.html.HtmlNode;
import com.mcphone.addon.onlinereader.data.rule.html.HtmlParser;
import com.mcphone.addon.onlinereader.data.rule.html.HtmlXml;

import java.util.ArrayList;
import java.util.List;

/**
 * legado 规则的执行入口 —— 一条规则串进，取到的值出。
 *
 * <h2>三种取数方式</h2>
 *
 * 与 legado 一致按前缀分派：
 *
 * <ul>
 *   <li><b>无前缀 / {@code @css:}</b> —— 自研 CSS 选择器（legado 的默认语法，占现成书源的
 *       绝大多数）；实现见 {@code rule.html.HtmlCss}，可用语法的清单与限制在那边；</li>
 *   <li><b>{@code @XPath:}</b> —— JDK 自带 XPath 1.0，经 {@code rule.html.HtmlXml} 的桥对
 *       自研 DOM 求值。作用域是当前节点及其子树，与 legado 的 ownerDocument 语义差异
 *       记在 HtmlXml 的类注释里。</li>
 *   <li><b>{@code @Json:} / {@code $...} / {@code @@...}</b> —— Gson 树 + JSONPath 子集
 *       （{@code .field} {@code [n]} {@code [*]}）。API 类书源用这条。</li>
 * </ul>
 *
 * <h2>不支持的，以及为什么明说不支持</h2>
 *
 * {@code :js:} 动态计算、{@code @android:}、正则 AllInOne/OnlyOne 兜底、jsLib——这些在
 * legado 里存在，但要么需要 Rhino 沙箱重做一套宿主 API（脚本引擎那边是 App 生态的地盘，
 * 不该为书源再开一个口子），要么占比极低。碰到时整条规则返回空并记日志：症状是
 * "这本书源搜不出东西"，而不是抓错内容或崩界面。玩家换一本书源就能继续，比默默出错强。
 *
 * <h2>取值后缀</h2>
 *
 * 选择器末尾的 {@code @text} {@code @html} {@code @href} {@code @src} {@code @data-x}
 * {@code @class} {@code @id} {@code @tagname} {@code @ownText} {@code @all}（元素列表）
 * 由本类解释；没有后缀默认 {@code @text}。这是 legado CSS 默认语法的最后一环。
 */
public final class RuleEngine {

    private static final HtmlNode EMPTY_DOC = HtmlParser.parse("");

    private RuleEngine() {}

    /** 一次求值的上下文：当前页面根 + 基准 URL（相对链接要转绝对） + 可选原始文本（供 JSON/JS 规则无损读取） */
    public record Page(HtmlNode root, String baseUrl, String rawText) {

        public Page(HtmlNode root, String baseUrl) {
            this(root, baseUrl, null);
        }

        public static Page ofHtml(String html, String baseUrl) {
            String src = html == null ? "" : html;
            return new Page(HtmlParser.parse(src), baseUrl, src);
        }

        public static Page ofJson(String json, String baseUrl) {
            String src = json == null ? "" : json;
            return new Page(EMPTY_DOC, baseUrl, src);
        }

        public String rawOrText() {
            if (rawText != null) return rawText;
            return root == null ? "" : root.text();
        }

        /**
         * 作用域是不是【脱离文档的片段】（目录/搜索条目那种）。
         *
         * 整页的 root 是文档节点——jsoup 语义"root 不算命中"对它没有实际差别；片段的
         * root 是元素——兜底规则 {@code tag.a@text} 作用在 {@code <a>} 上时必须命中它自己。
         */
        boolean isScopeElement() {
            return root instanceof HtmlElement;
        }
    }

    /**
     * 执行一条规则，返回文本结果（多个元素按 legado 规矩用换行拼接）。
     *
     * 永不抛异常：任何一步失败都回空串并记日志——一个坏书源应该是"搜不出东西"，
     * 不是把阅读 App 带崩（{@code BookSources} 接口注释第 3 条）。
     */
    public static String eval(Page page, String rule) {
        return eval(page, rule, null);
    }

    /**
     * 执行一条规则（带可选 {@link LegadoJsRuntime.EvalContext}：非空时启用 {@code <js>...</js>}、
     * {@code @js:}、{@code @put/@get} 与 {@code {{...}}} 模板）。
     */
    public static String eval(Page page, String rule, LegadoJsRuntime.EvalContext jsCtx) {
        if (page == null || rule == null || rule.isBlank()) return "";
        if (jsCtx != null && hasDynamicSyntax(rule)) {
            Object val = evalDynamic(page, rule, jsCtx, false);
            return LegadoJsRuntime.stringify(val);
        }
        StringBuilder sb = new StringBuilder();
        for (Object o : evalRaw(page, rule, false)) {
            if (o instanceof String s && !s.isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(s);
            }
        }
        return sb.toString();
    }

    /** 执行一条规则，返回字符串列表。 */
    public static List<String> evalStrings(Page page, String rule, LegadoJsRuntime.EvalContext jsCtx) {
        if (page == null || rule == null || rule.isBlank()) return List.of();
        if (jsCtx != null && hasDynamicSyntax(rule)) {
            Object val = evalDynamic(page, rule, jsCtx, false);
            return toStringList(val);
        }
        List<String> out = new ArrayList<>();
        for (Object o : evalRaw(page, rule, false)) {
            if (o instanceof String s && !s.isEmpty()) out.add(s);
        }
        return out;
    }

    /** 执行一条规则，返回元素列表（目录页要用它逐章取标题+链接） */
    public static List<HtmlElement> evalElements(Page page, String rule) {
        return evalElements(page, rule, null);
    }

    public static List<HtmlElement> evalElements(Page page, String rule, LegadoJsRuntime.EvalContext jsCtx) {
        if (page == null || rule == null || rule.isBlank()) return List.of();
        if (jsCtx != null && hasDynamicSyntax(rule)) {
            Object val = evalDynamic(page, rule, jsCtx, true);
            List<HtmlElement> out = new ArrayList<>();
            if (val instanceof HtmlElement el) {
                out.add(el);
            } else if (val instanceof List<?> list) {
                for (Object item : list) if (item instanceof HtmlElement el) out.add(el);
            }
            return out;
        }
        List<HtmlElement> out = new ArrayList<>();
        for (Object v : evalRaw(page, rule, true)) {
            if (v instanceof HtmlElement e) out.add(e);
        }
        return out;
    }

    /**
     * 执行条目列表规则（订阅源 {@code ruleArticles} 专用）：
     * 可返回 {@link HtmlElement}、{@link JsonElement}、{@code Map} 或 {@code String} 列表。
     */
    public static List<Object> evalList(Page page, String rule, LegadoJsRuntime.EvalContext jsCtx) {
        if (page == null || rule == null || rule.isBlank()) return List.of();
        if (jsCtx != null && hasDynamicSyntax(rule)) {
            Object val = evalDynamic(page, rule, jsCtx, true);
            return normalizeItemsList(val);
        }
        String trimmed = rule.trim();
        if (isJsonSelector(page, trimmed)) {
            return jsonPathRaw(page, trimmed);
        }
        return evalRaw(page, rule, true);
    }

    private static boolean hasDynamicSyntax(String rule) {
        return rule.contains("<js>") || rule.contains("@js:") || rule.contains(":js:")
                || rule.contains("@put:") || rule.contains("@get:") || rule.contains("{{");
    }

    private static Object evalDynamic(Page page, String rule, LegadoJsRuntime.EvalContext ctx, boolean keepElements) {
        String work = rule.trim();
        // 1. 提取并执行所有 @put:{k:r} 片段
        work = processPutDirectives(page, work, ctx);
        // 2. 替换 @get:{k}
        work = replaceGetDirectives(work, ctx);
        if (work.isBlank()) return keepElements ? List.of() : "";

        // 3. 处理 <js>...</js>（支持：前置规则/模板 + <js>script</js> + 后续规则/链式 <js>/后置 ##）
        int jsStart = work.indexOf("<js>");
        if (jsStart >= 0) {
            int jsEnd = work.indexOf("</js>", jsStart + 4);
            String before = work.substring(0, jsStart).trim();
            String script = jsEnd >= 0 ? work.substring(jsStart + 4, jsEnd) : work.substring(jsStart + 4);
            String after = jsEnd >= 0 ? work.substring(jsEnd + 5).trim() : "";

            Object seed = before.isEmpty()
                    ? page.rawOrText()
                    : evalBeforeJs(page, before, ctx, keepElements);
            Object jsOut = LegadoJsRuntime.eval(script, seed, ctx);
            if (after.isEmpty()) return jsOut;
            if (!keepElements && after.startsWith("##")) {
                RuleParts.Substituted subbed = RuleParts.stripSubstitutions("x" + after);
                return RuleParts.applySubstitutions(LegadoJsRuntime.stringify(jsOut), subbed.subs());
            }
            Page nextPage = toPageFromResult(jsOut, page.baseUrl());
            return evalDynamic(nextPage, after, ctx, keepElements);
        }

        // 4. 处理 @js: 后缀/前缀（支持前置 {{...}} 模板以及脚本末行顶格 ##regex##replacement 后置替换）
        int atJs = work.indexOf("@js:");
        if (atJs >= 0) {
            String before = work.substring(0, atJs).trim();
            String rawScript = work.substring(atJs + 4);
            String[] splitSub = splitTrailingJsSubstitution(rawScript);
            String script = splitSub[0];
            String trailingSub = splitSub[1];

            Object seed = before.isEmpty()
                    ? page.rawOrText()
                    : evalBeforeJs(page, before, ctx, keepElements);
            Object jsOut = LegadoJsRuntime.eval(script, seed, ctx);
            if (!keepElements && !trailingSub.isEmpty()) {
                RuleParts.Substituted subbed = RuleParts.stripSubstitutions("x" + trailingSub);
                return RuleParts.applySubstitutions(LegadoJsRuntime.stringify(jsOut), subbed.subs());
            }
            return jsOut;
        }

        // 5. 处理 {{...}} 模板插值（保留当前 Page DOM 作用域，并支持模板尾部 ## 替换）
        if (work.contains("{{")) {
            String expanded = evalPageTemplate(page, work, ctx);
            if (expanded.isBlank()) return keepElements ? List.of() : "";
            // 展开后的结果如果像纯 URL/文本直接返回，否则当规则再求值
            if (expanded.startsWith("http://") || expanded.startsWith("https://")
                    || expanded.startsWith("legado://") || isLiteral(expanded)) {
                return keepElements ? List.of(expanded) : expanded;
            }
            return evalNonJsSeed(page, expanded, ctx, keepElements);
        }

        return evalNonJsSeed(page, work, ctx, keepElements);
    }

    private static Object evalBeforeJs(Page page, String before, LegadoJsRuntime.EvalContext ctx, boolean keepElements) {
        if (before.contains("{{")) {
            return evalPageTemplate(page, before, ctx);
        }
        return evalNonJsSeed(page, before, ctx, keepElements);
    }

    /**
     * 展开包含 {@code {{...}}} 的模板，优先保留当前 {@link Page} 的 DOM 元素作用域，
     * 并在模板外层的尾部 {@code ##regex##replacement}（位于最后一个 {@code }}} 之后）执行正则替换。
     */
    private static String evalPageTemplate(Page page, String template, LegadoJsRuntime.EvalContext ctx) {
        if (template == null || !template.contains("{{")) return template == null ? "" : template;
        String work = template;
        RuleParts.Substituted trailingSub = null;
        int lastClose = work.lastIndexOf("}}");
        if (lastClose >= 0) {
            int subIdx = work.indexOf("##", lastClose + 2);
            if (subIdx >= 0) {
                trailingSub = RuleParts.stripSubstitutions("x" + work.substring(subIdx));
                work = work.substring(0, subIdx);
            }
        }

        StringBuilder out = new StringBuilder(work.length());
        int pos = 0;
        while (pos < work.length()) {
            int start = work.indexOf("{{", pos);
            if (start < 0) {
                out.append(work, pos, work.length());
                break;
            }
            int end = work.indexOf("}}", start + 2);
            if (end < 0) {
                out.append(work, pos, work.length());
                break;
            }
            out.append(work, pos, start);
            String expr = work.substring(start + 2, end).trim();
            if (!expr.isEmpty()) {
                if (expr.startsWith("@@") || expr.startsWith("@") || expr.startsWith("$.")
                        || expr.startsWith("$[") || expr.startsWith("//")) {
                    out.append(eval(page, expr, ctx));
                } else {
                    out.append(LegadoJsRuntime.evalToString(expr, page.rawOrText(), ctx));
                }
            }
            pos = end + 2;
        }
        String result = out.toString();
        if (trailingSub != null && !trailingSub.subs().isEmpty()) {
            result = RuleParts.applySubstitutions(result, trailingSub.subs());
        }
        return result;
    }

    /**
     * 剥离 {@code @js:} 脚本末行顶格的 Legado 正则替换后缀（例如 {@code \n##(章)([^\s]+)##$1 $2}），
     * 避免 Rhino 把独立行的 {@code ##...} 当作 JS 语法报错。
     */
    private static String[] splitTrailingJsSubstitution(String script) {
        if (script == null || script.isEmpty()) return new String[]{"", ""};
        int idx = -1;
        int pos = 0;
        while (pos < script.length()) {
            int nl = script.indexOf('\n', pos);
            int lineStart = pos;
            int lineEnd = nl < 0 ? script.length() : nl;
            String line = script.substring(lineStart, lineEnd).trim();
            if (line.startsWith("##")) {
                idx = lineStart;
                break;
            }
            if (nl < 0) break;
            pos = nl + 1;
        }
        if (idx >= 0) {
            return new String[]{script.substring(0, idx).trim(), script.substring(idx).trim()};
        }
        return new String[]{script, ""};
    }

    private static Object evalNonJsSeed(Page page, String rule, LegadoJsRuntime.EvalContext ctx, boolean keepElements) {
        if (keepElements) {
            String trimmed = rule.trim();
            if (isJsonSelector(page, trimmed)) {
                return jsonPathRaw(page, trimmed);
            }
            return evalRaw(page, rule, true);
        }
        StringBuilder sb = new StringBuilder();
        for (Object o : evalRaw(page, rule, false)) {
            if (o instanceof String s && !s.isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(s);
            }
        }
        return sb.toString();
    }

    private static Page toPageFromResult(Object val, String baseUrl) {
        if (val instanceof HtmlElement el) return new Page(el, baseUrl, el.outerHtml());
        String s = LegadoJsRuntime.stringify(val);
        String t = s.trim();
        if ((t.startsWith("{") && t.endsWith("}")) || (t.startsWith("[") && t.endsWith("]"))) {
            return Page.ofJson(s, baseUrl);
        }
        return Page.ofHtml(s, baseUrl);
    }

    private static String processPutDirectives(Page page, String rule, LegadoJsRuntime.EvalContext ctx) {
        String cur = rule;
        while (true) {
            int idx = cur.indexOf("@put:{");
            if (idx < 0) break;
            int end = cur.indexOf('}', idx + 6);
            if (end < 0) break;
            String body = cur.substring(idx + 6, end);
            try {
                JsonElement el = JsonParser.parseString("{" + body + "}");
                if (el.isJsonObject()) {
                    for (var e : el.getAsJsonObject().entrySet()) {
                        if (e.getValue().isJsonPrimitive()) {
                            String v = eval(page, e.getValue().getAsString(), ctx);
                            ctx.variables.put(e.getKey(), v);
                        }
                    }
                }
            } catch (RuntimeException ignored) {
                for (String pair : body.split(",")) {
                    int colon = pair.indexOf(':');
                    if (colon > 0) {
                        String k = pair.substring(0, colon).trim().replace("\"", "");
                        String r = pair.substring(colon + 1).trim().replace("\"", "");
                        ctx.variables.put(k, eval(page, r, ctx));
                    }
                }
            }
            cur = (cur.substring(0, idx) + cur.substring(end + 1)).trim();
        }
        return cur;
    }

    private static String replaceGetDirectives(String rule, LegadoJsRuntime.EvalContext ctx) {
        String cur = rule;
        while (true) {
            int idx = cur.indexOf("@get:{");
            if (idx < 0) break;
            int end = cur.indexOf('}', idx + 6);
            if (end < 0) break;
            String key = cur.substring(idx + 6, end).trim();
            String val = ctx.variables.getOrDefault(key, "");
            cur = cur.substring(0, idx) + val + cur.substring(end + 1);
        }
        return cur;
    }

    private static List<String> toStringList(Object val) {
        List<String> out = new ArrayList<>();
        if (val == null) return out;
        if (val instanceof List<?> list) {
            for (Object item : list) {
                String s = LegadoJsRuntime.stringify(item);
                if (!s.isEmpty()) out.add(s);
            }
        } else {
            String s = LegadoJsRuntime.stringify(val);
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    private static List<Object> normalizeItemsList(Object val) {
        if (val == null) return List.of();
        if (val instanceof List<?> list) {
            return new ArrayList<>(list);
        }
        if (val instanceof String s) {
            String trimmed = s.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                try {
                    JsonElement el = JsonParser.parseString(trimmed);
                    if (el.isJsonArray()) {
                        List<Object> out = new ArrayList<>();
                        for (JsonElement item : el.getAsJsonArray()) out.add(item);
                        return out;
                    }
                } catch (RuntimeException ignored) {
                }
            }
            if (!trimmed.isEmpty()) return List.of(trimmed);
            return List.of();
        }
        return List.of(val);
    }

    // ============================================================
    //  管道：|| → && → ##替换 → 选项
    // ============================================================

    /**
     * 完整执行规则管道，返回原始值列表（元素或字符串）。
     *
     * || 从左到右第一个非空即停；&& 各段全部执行后合并；## 与选项作用在最终文本上。
     *
     * @param keepElements true（evalElements 的路径）时元素原样留着，不做文本化与 ##——
     *                     目录条目要的就是元素本身，字符串化后再找链接是绕远路
     */
    private static List<Object> evalRaw(Page page, String rule, boolean keepElements) {
        if (page == null || rule == null || rule.isBlank()) return List.of();

        // A trailing space after the last ## is a meaningful replacement (for example
        // "##\\s+## "). Do not blindly trim it away before parsing substitutions.
        String source = rule.indexOf("##") >= 0 ? rule.stripLeading() : rule.strip();
        RuleParts.Substituted subbed = RuleParts.stripSubstitutions(source);
        String body = subbed.rule();

        // Legado 在条目作用域（如 ruleToc.chapterName="text" / chapterUrl="href"）常直接写裸取数后缀，
        // 必须在 isLiteral 之前优先按当前元素属性提取，避免把 "href" 当字面量拼成 404 链接。
        if (!keepElements && page.isScopeElement() && isValueSuffix(body)) {
            String v = attributeOf((HtmlElement) page.root(), body, page.baseUrl());
            return List.of(finalizeText(v, subbed, List.of()));
        }

        // Legado 单花括号 JSONPath 插值：{$.words} / http://x.test/b/{$.wapBookId}.html / {$.crazy_rating}分
        if (!keepElements && (body.contains("{$.") || body.contains("{$[")) && !body.contains("{{")) {
            String expanded = expandSingleBraceJson(page, body);
            return List.of(finalizeText(expanded, subbed, List.of()));
        }

        // 字面量直接回（legado 允许规则位置写纯文本，比如固定的"未知"作者）。
        // 裸简写（tag.a / class.x）不带 @，不能按字面量咽掉——名单见 isLiteral
        if (isLiteral(body)) {
            return List.of(applyTail(body, subbed));
        }

        for (String orSegment : RuleParts.splitOr(body)) {
            List<Object> value = evalAndChain(page, orSegment, subbed, keepElements);
            if (!isEmptyResult(value)) return value;
        }
        return List.of();
    }

    private static List<Object> evalAndChain(Page page, String segment,
                                             RuleParts.Substituted subbed, boolean keepElements) {
        List<String> andParts = RuleParts.splitAnd(segment);
        if (andParts.size() == 1) return evalSingle(page, andParts.get(0), subbed, keepElements);

        List<Object> merged = new ArrayList<>();
        boolean anyElement = false;
        for (String part : andParts) {
            List<Object> v = evalSingle(page, part, subbed, keepElements);
            if (containsElement(v)) anyElement = true;
            merged.addAll(v);
        }
        // legado：&& 的元素列表拼接、文本串接。要元素就全留着，不要就并成一条文本
        return anyElement ? merged : List.of(RuleParts.joinResults(merged));
    }

    private static boolean containsElement(List<Object> values) {
        for (Object v : values) if (v instanceof HtmlElement) return true;
        return false;
    }

    private static boolean isEmptyResult(List<Object> values) {
        if (values.isEmpty()) return true;
        for (Object v : values) {
            if (v instanceof String s && !s.isEmpty()) return false;
            if (v instanceof HtmlElement) return false;
        }
        return true;
    }

    // ============================================================
    //  单条选择器
    // ============================================================

    private static List<Object> evalSingle(Page page, String part,
                                           RuleParts.Substituted subbed, boolean keepElements) {
        List<String[]> options = RuleParts.parseOptions(part);
        String selector = RuleParts.stripOptions(part).trim();

        // @put/@set/@get 变量池不做（见类注释）；:js: / @js: / <js> 直接放弃
        if (selector.contains(":js:") || selector.startsWith("@js:") || selector.contains("@js:")
                || selector.contains("<js>") || selector.startsWith("@get:") || selector.contains("@get:")) {
            OnlineReaderAddon.warn("在线书源规则含 JS/变量计算，本版不支持: {}", trim(selector));
            return List.of();
        }

        // || 或 && 分段内的纯字面量（如 "tag.span@text||末世" 或 "🔖标签：&&.tag@text"）直接作为文本返回，
        // 不送入 CSS 解析器产生无意义的 "CSS 选择器无效" 警告。
        if (!keepElements && !selector.isEmpty() && isLiteral(selector)) {
            return List.of(finalizeText(selector, subbed, options));
        }

        // 取数后缀先定下来：分派时要用（XPath 表达式尾部的 @href 得剥掉才交给 Xalan），
        // 文本化时也要用。只认【表内】的后缀——//a/text() 这种函数尾巴不是后缀，
        // 误当 href 会把命中全吞掉；不在表里一律按默认 text
        String attr = "text";
        try {
            String[] split = splitChainAndSuffix(selector);
            if (isValueSuffix(split[1])) attr = split[1];
        } catch (RuntimeException badSel) { /* 怪串按默认 text */ }

        List<Object> raw;
        if (selector.startsWith("@XPath:") || selector.startsWith("@xpath:")) {
            raw = xpath(page, xpathExpr(selector.substring(7).trim(), attr), options, attr);
        } else if (selector.startsWith("//") || selector.startsWith("./")
                || (selector.startsWith("/") && (selector.contains("/@") || selector.indexOf('/', 1) > 0))) {
            raw = xpath(page, xpathExpr(selector, attr), options, attr);
        } else if (selector.startsWith("@CSS:") || selector.startsWith("@css:")) {
            raw = css(page, selector.substring(5).trim(), options, keepElements);
        } else if (isJsonSelector(page, selector)) {
            raw = jsonPath(page, selector, options);
        } else if (selector.startsWith("@@")) {
            // Legado 中 HTML 页面上的 @@ 为默认 CSS 规则前缀
            raw = css(page, selector.substring(2).trim(), options, keepElements);
        } else {
            raw = css(page, selector, options, keepElements);
        }

        if (keepElements) return raw;

        // 文本化收口在这里做一次：css()/xpath() 只负责取原始值（元素或字符串），
        // 不碰文本选项——否则 :trim/:before/%n 会被套两次。
        List<Object> textified = new ArrayList<>(raw.size());
        for (Object o : raw) {
            if (o instanceof HtmlElement e) {
                // 走到这里的元素只可能来自 CSS @all 或 XPath 命中元素：@all 要文本，其余按后缀
                String v = "all".equals(attr) ? e.text() : attributeOf(e, attr, page.baseUrl());
                textified.add(finalizeText(v, subbed, options));
            } else if (o instanceof String s) {
                // 字符串命中 = XPath 属性轴（//a/@href）直接取到的值：href/src 同样要转绝对，
                // 否则目录/正文下一跳拿相对链接发请求会 404
                String v = ("href".equals(attr) || "src".equals(attr) || "imageSrc".equals(attr))
                        ? OnlineUrl.abs(page.baseUrl(), s) : s;
                textified.add(finalizeText(v, subbed, options));
            }
            // JsonElement 等其余类型不会出现在这里（jsonPath 自己已转字符串）
        }
        return textified;
    }

    /** ##替换在前、文本选项在后；与 legado 的执行顺序一致 */
    private static String finalizeText(String text, RuleParts.Substituted subbed, List<String[]> options) {
        return RuleParts.applyTextOptions(RuleParts.applySubstitutions(text, subbed.subs()), options);
    }

    /** 字面量分支（选择器位写死的文本）：同样走 ## 与选项，"HelloWorld:before(World)" 才是 "Hello" */
    private static String applyTail(String literal, RuleParts.Substituted subbed) {
        return finalizeText(literal, subbed, RuleParts.parseOptions(literal));
    }

    // ============================================================
    //  CSS（legado 默认语法）
    // ============================================================

    /**
     * legado 的 CSS 段格式：{@code class.item.0@tag.a@text}——链 + 取数后缀。
     * 拆段见 {@link #splitChainAndSuffix}，选择器交给自研 {@code HtmlCss.select}。
     *
     * @param keepElements 目录/搜索条目路径：{@code @all} 之外也保持元素原样
     */
    private static List<Object> css(Page page, String selector, List<String[]> options, boolean keepElements) {
        List<String> rawSegs = splitTopLevelAt(selector);
        String attr = "text";
        if (rawSegs.size() > 1 && isValueSuffix(rawSegs.get(rawSegs.size() - 1))) {
            attr = rawSegs.remove(rawSegs.size() - 1);
        }

        List<ParsedSegment> parsedSegs = new ArrayList<>(rawSegs.size());
        boolean needsStepEval = false;
        for (String seg : rawSegs) {
            if (seg.isEmpty()) continue;
            ParsedSegment ps = parseSegment(seg);
            if (ps.textNeedle != null || ps.indices != null || ps.slice != null) needsStepEval = true;
            parsedSegs.add(ps);
        }

        List<HtmlElement> found;
        try {
            if (parsedSegs.isEmpty()) {
                found = page.isScopeElement() ? page.root().selectWithin("body") : page.root().select("body");
            } else if (!needsStepEval) {
                StringBuilder chain = new StringBuilder();
                for (ParsedSegment ps : parsedSegs) {
                    if (ps.cssExpr.isEmpty()) continue;
                    if (chain.length() > 0) chain.append(' ');
                    chain.append(ps.cssExpr);
                }
                String sel = chain.isEmpty() ? "body" : chain.toString();
                found = page.isScopeElement() ? page.root().selectWithin(sel) : page.root().select(sel);
            } else {
                found = evalSegmentsStepByStep(page, parsedSegs);
            }
        } catch (RuntimeException | StackOverflowError badSelector) {
            // HtmlCss 对认不出的语法抛 IllegalArgumentException（继承 RuntimeException）；
            // 嵌套极深的恶意选择器可能触发递归栈溢出——都按"这一条取不到"处理
            OnlineReaderAddon.warn("在线书源 CSS 选择器无效: {}", trim(selector));
            return List.of();
        }

        List<Object> list = RuleParts.applyListOptions(new ArrayList<Object>(found), options);
        if ("all".equals(attr) || keepElements) return List.copyOf(list);

        // 只取原始值：文本选项（:trim/:before/%n）由 evalSingle 的 finalizeText 统一应用一次
        List<Object> out = new ArrayList<>(list.size());
        for (Object o : list) {
            if (o instanceof HtmlElement e) out.add(attributeOf(e, attr, page.baseUrl()));
        }
        return out;
    }

    private record SliceSpec(Integer start, Integer end) {}

    private record ParsedSegment(String cssExpr, String textNeedle, int[] indices, boolean exclude, SliceSpec slice) {}

    private static List<HtmlElement> evalSegmentsStepByStep(Page page, List<ParsedSegment> segs) {
        List<HtmlNode> current = List.of(page.root());
        boolean rootIsScope = page.isScopeElement();
        List<HtmlElement> matched = List.of();

        for (int step = 0; step < segs.size(); step++) {
            ParsedSegment seg = segs.get(step);
            boolean includeSelf = (step == 0 && rootIsScope);
            java.util.LinkedHashSet<HtmlElement> stepHits = new java.util.LinkedHashSet<>();

            for (HtmlNode scope : current) {
                List<HtmlElement> sub;
                if (seg.textNeedle != null) {
                    sub = selectByText(scope, seg.textNeedle, includeSelf);
                } else {
                    String sel = seg.cssExpr.isEmpty() ? "*" : seg.cssExpr;
                    sub = includeSelf ? scope.selectWithin(sel) : scope.select(sel);
                }
                stepHits.addAll(sub);
            }

            List<HtmlElement> list = new ArrayList<>(stepHits);
            if (seg.slice != null) {
                list = applySlice(list, seg.slice);
            }
            matched = applySegmentIndex(list, seg.indices, seg.exclude);
            if (matched.isEmpty()) return List.of();
            current = new ArrayList<>(matched);
        }
        return matched;
    }

    private static List<HtmlElement> applySlice(List<HtmlElement> items, SliceSpec slice) {
        if (slice == null || items.isEmpty()) return items;
        int n = items.size();
        int from = slice.start == null ? 0 : (slice.start < 0 ? n + slice.start : slice.start);
        int to = slice.end == null ? n : (slice.end < 0 ? n + slice.end : slice.end);
        from = Math.max(0, Math.min(n, from));
        to = Math.max(from, Math.min(n, to));
        return new ArrayList<>(items.subList(from, to));
    }

    private static List<HtmlElement> applySegmentIndex(List<HtmlElement> items, int[] indices, boolean exclude) {
        if (indices == null || indices.length == 0 || items.isEmpty()) return items;
        int n = items.size();
        if (!exclude) {
            List<HtmlElement> picked = new ArrayList<>(indices.length);
            for (int raw : indices) {
                int idx = raw < 0 ? n + raw : raw;
                if (idx >= 0 && idx < n) picked.add(items.get(idx));
            }
            return picked;
        }
        boolean[] skip = new boolean[n];
        for (int raw : indices) {
            int idx = raw < 0 ? n + raw : raw;
            if (idx >= 0 && idx < n) skip[idx] = true;
        }
        List<HtmlElement> kept = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            if (!skip[i]) kept.add(items.get(i));
        }
        return kept;
    }

    /** 对应 Legado {@code text.关键词}：优先匹配自身直属文本含关键词的元素，空时回退最内层匹配元素。 */
    private static List<HtmlElement> selectByText(HtmlNode root, String needle, boolean includeRoot) {
        if (needle == null || needle.isEmpty()) return List.of();
        List<HtmlElement> all = includeRoot ? root.selectWithin("*") : root.select("*");
        List<HtmlElement> ownHits = new ArrayList<>();
        for (HtmlElement el : all) {
            if (el.ownText().contains(needle)) ownHits.add(el);
        }
        if (!ownHits.isEmpty()) return ownHits;
        List<HtmlElement> leafHits = new ArrayList<>();
        for (HtmlElement el : all) {
            if (!el.text().contains(needle)) continue;
            boolean childMatches = false;
            for (HtmlElement ch : el.children()) {
                if (ch.text().contains(needle)) { childMatches = true; break; }
            }
            if (!childMatches) leafHits.add(el);
        }
        return leafHits;
    }

    private static ParsedSegment parseSegment(String rawSeg) {
        String s = rawSeg.trim();
        if (s.isEmpty()) return new ParsedSegment("", null, null, false, null);

        // 0. 解析尾部 Legado 切片语法：[0:4] / [:-12] / [1:]
        SliceSpec slice = null;
        if (s.endsWith("]")) {
            int open = s.lastIndexOf('[');
            if (open > 0) {
                String inner = s.substring(open + 1, s.length() - 1).trim();
                SliceSpec parsed = tryParseSlice(inner);
                if (parsed != null) {
                    slice = parsed;
                    s = s.substring(0, open).trim();
                }
            }
        }

        // 1. 解析 Legado text.关键词（可选尾部 .0 / !0 索引）
        if (s.startsWith("text.")) {
            String needle = s.substring(5);
            int[] indices = null;
            boolean exclude = false;
            int bang = needle.lastIndexOf('!');
            if (bang > 0 && isIndexSpec(needle.substring(bang + 1))) {
                indices = parseIndexSpec(needle.substring(bang + 1));
                exclude = true;
                needle = needle.substring(0, bang);
            } else {
                int dot = needle.lastIndexOf('.');
                if (dot > 0 && isIndexSpec(needle.substring(dot + 1))) {
                    indices = parseIndexSpec(needle.substring(dot + 1));
                    needle = needle.substring(0, dot);
                }
            }
            return new ParsedSegment("", needle, indices, exclude, slice);
        }

        // 2. 解析尾部 !0 / !0:1:2 排除索引（跳过 [...]、(...) 与引号内的 !）
        int bang = findTrailingTopLevelChar(s, '!');
        if (bang > 0) {
            String spec = s.substring(bang + 1).trim();
            if (isIndexSpec(spec)) {
                String base = s.substring(0, bang).trim();
                return new ParsedSegment(translateShorthand(base), null, parseIndexSpec(spec), true, slice);
            }
        }

        // 3. 解析尾部 .0 / .1 / .-1 / .3:2 选中索引（跳过 [...]、(...) 与引号内的 .）
        int dot = findTrailingTopLevelChar(s, '.');
        if (dot > 0) {
            String spec = s.substring(dot + 1).trim();
            if (isIndexSpec(spec)) {
                String base = s.substring(0, dot).trim();
                if (!base.isEmpty() && !base.equals("class") && !base.equals("tag") && !base.equals("id")) {
                    return new ParsedSegment(translateShorthand(base), null, parseIndexSpec(spec), false, slice);
                }
            }
        }

        return new ParsedSegment(translateShorthand(s), null, null, false, slice);
    }

    private static SliceSpec tryParseSlice(String inner) {
        if (inner == null || !inner.contains(":")) return null;
        String[] parts = inner.split(":", -1);
        if (parts.length != 2) return null;
        try {
            Integer start = parts[0].isBlank() ? null : Integer.parseInt(parts[0].trim());
            Integer end = parts[1].isBlank() ? null : Integer.parseInt(parts[1].trim());
            return new SliceSpec(start, end);
        } catch (NumberFormatException bad) {
            return null;
        }
    }

    private static int findTrailingTopLevelChar(String s, char target) {
        int bracket = 0;
        int paren = 0;
        char quote = 0;
        int last = -1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) { if (c == quote) quote = 0; continue; }
            if (c == '"' || c == '\'') { quote = c; continue; }
            if (c == '[') bracket++;
            else if (c == ']' && bracket > 0) bracket--;
            else if (c == '(') paren++;
            else if (c == ')' && paren > 0) paren--;
            else if (c == target && bracket == 0 && paren == 0) last = i;
        }
        return last;
    }

    private static boolean isIndexSpec(String spec) {
        if (spec == null || spec.isEmpty()) return false;
        String[] parts = spec.split(":", -1);
        for (String p : parts) {
            if (p.isEmpty()) return false;
            int start = (p.charAt(0) == '-') ? 1 : 0;
            if (start >= p.length()) return false;
            for (int i = start; i < p.length(); i++) {
                if (!Character.isDigit(p.charAt(i))) return false;
            }
        }
        return true;
    }

    private static int[] parseIndexSpec(String spec) {
        String[] parts = spec.split(":", -1);
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            out[i] = Integer.parseInt(parts[i]);
        }
        return out;
    }

    private static List<String> splitTopLevelAt(String selector) {
        List<String> segs = new ArrayList<>();
        int depth = 0;
        char quote = 0;
        int start = 0;
        String s = selector.trim();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) { if (c == quote) quote = 0; continue; }
            if (c == '"' || c == '\'') { quote = c; continue; }
            if (c == '[') { depth++; continue; }
            if (c == ']') { depth--; continue; }
            if (c == '@' && depth == 0) { segs.add(s.substring(start, i).trim()); start = i + 1; }
        }
        segs.add(s.substring(start).trim());
        return segs;
    }

    private static boolean isJsonSelector(Page page, String selector) {
        if (selector == null || selector.isEmpty()) return false;
        if (selector.regionMatches(true, 0, "@json:", 0, 6)
                || selector.regionMatches(true, 0, "json:$.", 0, 7)
                || selector.regionMatches(true, 0, "json:$[", 0, 7)
                || selector.startsWith("$.")
                || selector.startsWith("$[")) {
            return true;
        }
        if (selector.startsWith("@@") && looksLikeJsonPage(page)) {
            return true;
        }
        // JSON 页面上的省略 $ 前缀路径（例如 data.list[*] / .books[*] / .data[*]）
        if (looksLikeJsonPage(page) && !selector.contains("@") && !selector.contains(" ")
                && (selector.contains("[*]") || selector.startsWith("."))) {
            return true;
        }
        return false;
    }

    private static boolean looksLikeJsonPage(Page page) {
        if (page == null) return false;
        String src = preferredJsonSource(page);
        if (src == null) return false;
        String t = src.trim();
        return (t.startsWith("{") && t.endsWith("}")) || (t.startsWith("[") && t.endsWith("]"));
    }

    private static String expandSingleBraceJson(Page page, String template) {
        StringBuilder out = new StringBuilder(template.length());
        int pos = 0;
        while (pos < template.length()) {
            int start = template.indexOf("{$", pos);
            if (start < 0) {
                out.append(template, pos, template.length());
                break;
            }
            int end = template.indexOf('}', start + 2);
            if (end < 0) {
                out.append(template, pos, template.length());
                break;
            }
            out.append(template, pos, start);
            String expr = template.substring(start + 1, end).trim();
            List<Object> hits = jsonPath(page, expr, List.of());
            for (int i = 0; i < hits.size(); i++) {
                if (i > 0) out.append(',');
                out.append(hits.get(i));
            }
            pos = end + 1;
        }
        return out.toString();
    }

    /** 认得的取数后缀。不在表里、也不以 data- 开头的 @ 段一律按选择器段处理 */
    private static final java.util.Set<String> VALUE_SUFFIXES = java.util.Set.of(
            "text", "txt", "ownText", "html", "innerHtml", "outerHtml", "href", "src",
            "imageSrc", "_src", "original", "content", "alt", "title",
            "class", "id", "tagname", "all", "json");

    private static boolean isValueSuffix(String v) {
        return VALUE_SUFFIXES.contains(v) || v.startsWith("data-");
    }

    /** 常见裸标签名：首词是它，这条就是选择器链而不是字面量文本 */
    private static final java.util.Set<String> TAG_WORDS = java.util.Set.of(
            "a", "div", "p", "span", "li", "ul", "ol", "dl", "dt", "dd", "h1", "h2", "h3", "h4", "h5",
            "table", "tr", "td", "th", "tbody", "thead", "img", "meta", "body", "html", "head", "title", "pre");

    /**
     * 这条规则是不是【纯字面量】（legado 允许规则位写固定文本，如"未知"作者）。
     *
     * <p>判据反过来数：带 CSS 结构字符（. # [ &gt; *）、裸简写（class.x / tag.a / id.x）、
     * 以常见标签名开头的链、JSON 前缀 —— 都是选择器。剩下才当文本。
     * 漏判的代价不对称：选择器被当字面量＝整条取空（兜底目录直接瘫），
     * 字面量被当选择器＝取空后走 || 下一段，症状轻得多。
     */
    private static boolean isLiteral(String body) {
        if (body.contains("@") || body.startsWith("$") || body.startsWith("//")
                || body.regionMatches(true, 0, "json:", 0, 5)) return false;
        if (body.startsWith("class.") || body.startsWith("tag.") || body.startsWith("id.")) return false;
        if (body.equals("children")) return false;
        if (body.indexOf('.') >= 0 || body.indexOf('#') >= 0 || body.indexOf('[') >= 0
                || body.indexOf('>') >= 0 || body.indexOf('*') >= 0) return false;
        // 首词要剥掉尾部结构字符再比：li:contains(间客) 的选择器首词是 li
        String first = body.split("\\s+")[0];
        int cut = first.length();
        for (int i = 0; i < first.length(); i++) {
            char c = first.charAt(i);
            if (c == ':' || c == '.' || c == '#' || c == '[') { cut = i; break; }
        }
        if (TAG_WORDS.contains(first.substring(0, cut))) return false;
        return true;
    }

    /**
     * 拆分 legado 的 CSS 段：{@code class.item.0@tag.a@text} → 选择器链 {@code ".item a"}
     * 与取数后缀 {@code text}。返回 {@code [链, 后缀]}。
     *
     * <p>按【顶层】的 @ 拆（跳过 {@code [...]} 与引号里的 @）。末段是不是取数后缀由
     * {@link #isValueSuffix} 判——判错方向的代价不对称：把 {@code tag.a} 误当后缀会丢掉
     * 一层选择（兜底目录规则 {@code class.listmain.0@tag.a} 全靠这一层），把 {@code text}
     * 误当选择器段只会让这一条取空，由 {@code ||} 的下一段接住。
     *
     * <p>序号（{@code class.item.0} 的 {@code .0}）剥掉：legado 的序号是"匹配列表里第 n 个"，
     * 翻译不成纯 CSS；对小说站的容器类规则，容器通常只有一个，剥掉不改变结果，
     * 需要精确取第 n 个的书写 {@code :eq(n)} 选项。
     */
    static String[] splitChainAndSuffix(String selector) {
        List<String> segs = new ArrayList<>();
        int depth = 0;
        char quote = 0;
        int start = 0;
        String s = selector.trim();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) { if (c == quote) quote = 0; continue; }
            if (c == '"' || c == '\'') { quote = c; continue; }
            if (c == '[') { depth++; continue; }
            if (c == ']') { depth--; continue; }
            if (c == '@' && depth == 0) { segs.add(s.substring(start, i).trim()); start = i + 1; }
        }
        segs.add(s.substring(start).trim());

        String attr = "text";
        if (segs.size() > 1 && isValueSuffix(segs.get(segs.size() - 1))) {
            attr = segs.remove(segs.size() - 1);
        }

        StringBuilder chain = new StringBuilder();
        for (String seg : segs) {
            String piece = translateShorthand(seg);
            if (piece.isEmpty()) continue;
            if (chain.length() > 0) chain.append(' ');
            chain.append(piece);
        }
        return new String[]{chain.toString(), attr};
    }

    /**
     * 单段：legado 简写 → CSS。{@code class.odd}→{@code .odd}、{@code tag.a}→{@code a}、
     * {@code id.main}→{@code #main}、{@code children}→{@code > *}；已经是 CSS 的原样透传。
     */
    static String translateShorthand(String seg) {
        String s = seg.trim();
        if (s.isEmpty()) return "";
        if (s.equals("children")) return ">*";

        String cssPrefix;
        String rest;
        if (s.startsWith("class.")) {
            cssPrefix = ".";
            rest = s.substring(6).trim();
            // 多类名简写（如 class.foo bar 或 class. foo bar）转为 .foo.bar，除非后段含选择器符号或标签名
            if (rest.indexOf(' ') > 0 && isMultiClassList(rest)) {
                StringBuilder classes = new StringBuilder();
                for (String token : rest.split("\\s+")) {
                    if (token.isEmpty()) continue;
                    int dot = token.lastIndexOf('.');
                    if (dot > 0 && token.substring(dot + 1).matches("-?\\d+")) token = token.substring(0, dot);
                    classes.append('.').append(token);
                }
                return classes.toString();
            }
        }
        else if (s.startsWith("tag.")) { cssPrefix = ""; rest = s.substring(4).trim(); }
        else if (s.startsWith("id.")) { cssPrefix = "#"; rest = s.substring(3).trim(); }
        else {
            // Legado 裸标签序号简写（如 img.0 / p.1）：剥掉尾部纯数字序号，避免被 CSS 当成不存在的 .0 类名
            int dot = s.lastIndexOf('.');
            if (dot > 0 && s.substring(dot + 1).matches("-?\\d+")) {
                String tag = s.substring(0, dot);
                if (TAG_WORDS.contains(tag)) return tag;
            }
            return s;
        }

        // 简写前缀后面还能跟空格（class.item .sub 这类混写）：只管第一个词，其余原样接上
        int sp = rest.indexOf(' ');
        String head = sp < 0 ? rest : rest.substring(0, sp);
        String tail = sp < 0 ? "" : rest.substring(sp);

        int dot = head.lastIndexOf('.');
        if (dot > 0 && head.substring(dot + 1).matches("-?\\d+")) head = head.substring(0, dot);
        return cssPrefix + head + tail;
    }

    private static boolean isMultiClassList(String rest) {
        String[] parts = rest.split("\\s+");
        if (parts.length < 2) return false;
        for (int i = 1; i < parts.length; i++) {
            String p = parts[i];
            if (p.isEmpty()) continue;
            char first = p.charAt(0);
            if (first == '.' || first == '#' || first == '[' || first == '>' || first == ':' || first == '*') {
                return false;
            }
            if (TAG_WORDS.contains(p.toLowerCase(java.util.Locale.ROOT))) return false;
        }
        return true;
    }

    /** 元素的取数值。href/src 一律转绝对——后面每一跳都要用它发请求 */
    static String attributeOf(HtmlElement e, String attr, String baseUrl) {
        switch (attr) {
            case "text": case "txt": return e.text();
            case "ownText": return e.ownText();
            case "html": case "innerHtml": return e.html();
            case "outerHtml": return e.outerHtml();
            case "href": return OnlineUrl.abs(baseUrl, e.attr("href"));
            case "src": case "imageSrc": {
                String src = e.attr("src").trim();
                if (src.isEmpty() || src.regionMatches(true, 0, "data:", 0, 5)) {
                    for (String lazy : new String[]{"data-original", "data-src", "data-lazy-src", "_src", "original"}) {
                        String alt = e.attr(lazy).trim();
                        if (!alt.isEmpty() && !alt.regionMatches(true, 0, "data:", 0, 5)) {
                            src = alt;
                            break;
                        }
                    }
                }
                return OnlineUrl.abs(baseUrl, src);
            }
            case "_src": case "original": return OnlineUrl.abs(baseUrl, e.attr(attr));
            case "content": return e.attr("content");
            case "alt": return e.attr("alt");
            case "title": return e.attr("title");
            case "class": return e.className();
            case "id": return e.id();
            case "tagname": return e.tagName();
            default:
                if (attr.startsWith("data-")) return e.attr(attr);
                String v = e.attr(attr);
                return v.isEmpty() ? e.text() : v;
        }
    }

    // ============================================================
    //  XPath（JDK 内置，经自研 DOM 的 XML 桥）
    // ============================================================

    /**
     * {@code @XPath://a@href} 里尾部那个 {@code @href} 是 legado 的取数后缀，不是表达式
     * 的一部分——不剥掉 Xalan 会报 {@code //a@href} 非法。只在后缀认在 {@link #VALUE_SUFFIXES}
     * 表里时剥；{@code /a/@href}（XPath 自己的属性轴写法）不带这个尾部形态，不误伤。
     */
    static String xpathExpr(String expr, String attr) {
        if (expr.startsWith("@XPath:")) expr = expr.substring(7).trim();
        if (!"text".equals(attr) && VALUE_SUFFIXES.contains(attr)) {
            String tail = "@" + attr;
            if (expr.endsWith(tail) && !expr.endsWith("/" + tail)) {
                expr = expr.substring(0, expr.length() - tail.length()).trim();
            }
        }
        return expr;
    }

    /**
     * 命中里元素是活节点（映射回自研树）、属性/文本节点是字符串——与 {@code css()} 的
     * 输出形状一致，交给 evalSingle 按 keepElements 决定原样留还是取 text。
     */
    private static List<Object> xpath(Page page, String expr, List<String[]> options, String attr) {
        HtmlXml.Result r = HtmlXml.evaluate(expr, page.root());
        return RuleParts.applyListOptions(new ArrayList<Object>(r.hits()), options);
    }

    // ============================================================
    //  JSONPath 子集（Gson 树）
    // ============================================================

    /**
     * 认 {@code $.a.b[0].c}、{@code $..title}（递归找 key）、{@code $.a[*].b}。
     * 页面若是 JSON（{@code <pre>} 里的 API 响应，legado 的 bookSourceType=3 常见），
     * 从根元素的文本解析。
     */
    private static List<Object> jsonPath(Page page, String expr, List<String[]> options) {
        try {
            String src = preferredJsonSource(page);
            JsonElement root = JsonParser.parseString(src);
            String path = stripJsonPrefix(expr);
            List<Object> hits = new ArrayList<>();
            walk(root, splitPath(path), 0, hits);
            hits = RuleParts.applyListOptions(hits, options);
            List<Object> out = new ArrayList<>(hits.size());
            for (Object o : hits) out.add(jsonText(o));
            return out;
        } catch (Exception bad) {
            OnlineReaderAddon.warn("在线书源 JSONPath 求值失败: {} ({})", trim(expr), bad.toString());
            return List.of();
        }
    }

    private static List<Object> jsonPathRaw(Page page, String expr) {
        try {
            List<String[]> options = RuleParts.parseOptions(expr);
            String selector = RuleParts.stripOptions(expr).trim();
            String src = preferredJsonSource(page);
            JsonElement root = JsonParser.parseString(src);
            String path = stripJsonPrefix(selector);
            List<Object> hits = new ArrayList<>();
            walk(root, splitPath(path), 0, hits);
            return RuleParts.applyListOptions(hits, options);
        } catch (Exception bad) {
            OnlineReaderAddon.warn("JSON 列表规则求值失败: {} ({})", trim(expr), bad.toString());
            return List.of();
        }
    }

    private static String preferredJsonSource(Page page) {
        String raw = page.rawText();
        if (raw != null) {
            String t = raw.trim();
            if ((t.startsWith("{") && t.endsWith("}")) || (t.startsWith("[") && t.endsWith("]"))) {
                return t;
            }
        }
        return page.root().text();
    }

    private static String stripJsonPrefix(String expr) {
        if (expr.startsWith("@@")) return expr.substring(2).trim();
        if (expr.regionMatches(true, 0, "@json:", 0, 6)) return expr.substring(6).trim();
        if (expr.regionMatches(true, 0, "json:", 0, 5)) return expr.substring(5).trim();
        return expr;
    }

    private static List<String> splitPath(String path) {
        List<String> steps = new ArrayList<>();
        String p = path.startsWith("$") ? path.substring(1) : path;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c == '.') {
                // ".." 合并成一个 ** 步：$..key 是"任意深度找同名 key"。拆成两个空段
                // 会被 walk 的空段分支直接跳过，变成 $.key —— 深层对象树里就找不到了
                if (i + 1 < p.length() && p.charAt(i + 1) == '.') { flush(steps, cur); steps.add("**"); i++; }
                else flush(steps, cur);
            }
            else if (c == '[') {
                flush(steps, cur);
                int close = p.indexOf(']', i);
                if (close < 0) break;
                steps.add(p.substring(i + 1, close));
                i = close;
            }
            else cur.append(c);
        }
        flush(steps, cur);
        return steps;
    }

    private static void flush(List<String> steps, StringBuilder cur) {
        if (cur.length() > 0) { steps.add(cur.toString()); cur.setLength(0); }
    }

    private static void walk(JsonElement node, List<String> steps, int idx, List<Object> out) {
        if (node == null || node.isJsonNull()) return;
        if (idx >= steps.size()) { out.add(node); return; }
        String step = steps.get(idx);
        if (step.isEmpty()) { walk(node, steps, idx + 1, out); return; }
        if (step.equals("*")) {
            if (node.isJsonArray()) for (JsonElement c : node.getAsJsonArray()) walk(c, steps, idx + 1, out);
            else if (node.isJsonObject()) for (var ent : node.getAsJsonObject().entrySet()) walk(ent.getValue(), steps, idx + 1, out);
            return;
        }
        if (step.startsWith("?(") && step.endsWith(")")) {
            String cond = step.substring(2, step.length() - 1).trim();
            if (node.isJsonArray()) {
                for (JsonElement c : node.getAsJsonArray()) {
                    if (matchesJsonFilter(c, cond)) walk(c, steps, idx + 1, out);
                }
            } else if (node.isJsonObject()) {
                if (matchesJsonFilter(node, cond)) walk(node, steps, idx + 1, out);
            }
            return;
        }
        if (step.equals("**")) {   // $..key 的另一半：任意深度同名 key
            collectKey(node, steps.get(Math.min(idx + 1, steps.size() - 1)), out);
            if (idx + 1 < steps.size()) {
                List<Object> deeper = new ArrayList<>();
                for (Object hit : out) if (hit instanceof JsonElement je) walk(je, steps, idx + 2, deeper);
                out.clear();
                out.addAll(deeper);
            }
            return;
        }
        if (node.isJsonObject() && node.getAsJsonObject().has(step)) {
            walk(node.getAsJsonObject().get(step), steps, idx + 1, out);
        } else if (node.isJsonArray()) {
            try {
                int n = Integer.parseInt(step);
                var arr = node.getAsJsonArray();
                if (n < arr.size()) walk(arr.get(n), steps, idx + 1, out);
            } catch (NumberFormatException notIndex) {
                // $..key —— 数组里每个对象继续找同名 key
                for (JsonElement c : node.getAsJsonArray()) walk(c, steps, idx, out);
            }
        }
    }

    private static boolean matchesJsonFilter(JsonElement elem, String cond) {
        if (elem == null || !elem.isJsonObject() || cond.isEmpty()) return false;
        var obj = elem.getAsJsonObject();
        String expr = cond.startsWith("@.") ? cond.substring(2).trim() : cond;
        int eq = expr.indexOf("==");
        if (eq > 0) {
            String key = expr.substring(0, eq).trim();
            String expected = expr.substring(eq + 2).trim();
            if ((expected.startsWith("'") && expected.endsWith("'"))
                    || (expected.startsWith("\"") && expected.endsWith("\""))) {
                expected = expected.substring(1, expected.length() - 1);
            }
            if (!obj.has(key) || obj.get(key).isJsonNull()) return false;
            return expected.equals(jsonText(obj.get(key)));
        }
        int ne = expr.indexOf("!=");
        if (ne > 0) {
            String key = expr.substring(0, ne).trim();
            String expected = expr.substring(ne + 2).trim();
            if ((expected.startsWith("'") && expected.endsWith("'"))
                    || (expected.startsWith("\"") && expected.endsWith("\""))) {
                expected = expected.substring(1, expected.length() - 1);
            }
            if (!obj.has(key) || obj.get(key).isJsonNull()) return true;
            return !expected.equals(jsonText(obj.get(key)));
        }
        // 存在性过滤，例如 ?(@.novelName)
        return obj.has(expr) && !obj.get(expr).isJsonNull() && !jsonText(obj.get(expr)).isEmpty();
    }

    /** {@code **} 的收集：整棵子树里 key 匹配的节点都收下 */
    private static void collectKey(JsonElement node, String key, List<Object> out) {
        if (node == null || node.isJsonNull()) return;
        if (node.isJsonObject()) {
            var obj = node.getAsJsonObject();
            if (obj.has(key)) out.add(obj.get(key));
            for (var e : obj.entrySet()) collectKey(e.getValue(), key, out);
        } else if (node.isJsonArray()) {
            for (JsonElement c : node.getAsJsonArray()) collectKey(c, key, out);
        }
    }

    private static String jsonText(Object o) {
        if (!(o instanceof JsonElement je)) return String.valueOf(o);
        if (je.isJsonPrimitive()) return je.getAsString();
        return je.toString();
    }

    private static String trim(String s) {
        return s.length() <= 120 ? s : s.substring(0, 120) + "...";
    }
}
