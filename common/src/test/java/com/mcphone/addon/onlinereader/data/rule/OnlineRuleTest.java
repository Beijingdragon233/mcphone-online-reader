package com.mcphone.addon.onlinereader.data.rule;

import com.mcphone.addon.onlinereader.data.AggregatedHit;
import com.mcphone.addon.onlinereader.data.BookAggregator;
import com.mcphone.addon.onlinereader.data.BookIdentity;
import com.mcphone.addon.onlinereader.data.BookOrigin;
import com.mcphone.addon.onlinereader.data.BookStore;
import com.mcphone.addon.onlinereader.data.CoverStore;
import com.mcphone.addon.onlinereader.data.OnlineBook;
import com.mcphone.addon.onlinereader.data.OnlineHttpClient;
import com.mcphone.addon.onlinereader.data.OnlineSearch;
import com.mcphone.addon.onlinereader.data.SourceDiagnostics;
import com.mcphone.addon.onlinereader.data.rss.LegadoImportLink;
import com.mcphone.addon.onlinereader.data.rss.RssArticle;
import com.mcphone.addon.onlinereader.data.rss.RssFeedCache;
import com.mcphone.addon.onlinereader.data.rss.RssFeedFetcher;
import com.mcphone.addon.onlinereader.data.rss.RssSource;
import com.mcphone.addon.onlinereader.data.rule.html.HtmlElement;
import com.mcphone.addon.onlinereader.data.rule.html.HtmlParser;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * legado 规则引擎 + 自研 HTML 层的断言测试，用 javac 单独编，不需要 Minecraft、不联网。
 *
 * <h2>它守的是什么</h2>
 *
 * 在线书源的全部正确性都压在这条纯逻辑链上：HTML 建树 → CSS/XPath/JSON 取数 → 管道
 * （|| / && / ##净化 / 选项）。它的两种错法在游戏里都很难归因：
 *
 *   漏取 —— 某条规则取空，症状是"这本书源搜不出东西"，玩家只会换源，不会想到是解析器
 *   错取 —— 目录条目多收一层、书名取成整段文本，书照样能点开，只是每一章都不对
 *
 * 后者尤其阴。所以这里每条断言钉的都是<b>具体形状</b>（几行、哪一段、哪个链接），
 * 而不是"非空"。被真实小说站坑出来的行为——块级边界换行、&nbsp;、坏标签咽下、
 * class.x.0@tag.a 的链式简写、$..key 递归——删掉任何一条对应实现，这里就得红。
 *
 * <h2>为什么放在 rule 包</h2>
 *
 * splitChainAndSuffix / translateShorthand / attributeOf 与 RuleParts 的一整套都是包级
 * 方法（只给引擎自己与测试用，不该升成公开 API）。同包才测得到它们。
 *
 * <h2>几条期望值的语义出处</h2>
 *
 * <ul>
 *   <li><b>ownText</b>：jsoup 的语义是"直接文本子节点用空格相连"，{@code <a>剑来<span>·</span>烽火</a>}
 *       的两段直接文本因此是 "剑来 烽火"，不是 "剑来"；</li>
 *   <li><b>text()</b>（XPath 的函数）：回的是【每个文本节点一条】，嵌套 span 会把一段书名
 *       拆成三条——这是 XPath 数据模型的规矩，不是解析器 bug；</li>
 *   <li><b>href</b>：{@link RuleEngine#attributeOf} 一律转绝对（下一跳要拿它发请求），
 *       期望值写相对路径是错的；</li>
 *   <li><b>同一文本节点内的换行</b>：归一成单空格。段落分隔来自块级标签，不来自源文件的
 *       裸换行——{@code ##\s+## } 那类"压缩空白"规则因此基本是空转，别指望它断行。</li>
 * </ul>
 */
public class OnlineRuleTest {

    static int checks = 0;
    static final List<String> failures = new ArrayList<>();

    static void eq(Object actual, Object expected, String what) {
        checks++;
        if (!java.util.Objects.equals(actual, expected)) {
            failures.add(ascii(what) + "  expected [" + ascii(expected) + "], actual [" + ascii(actual) + "]");
        }
    }

    static void check(boolean cond, String what) {
        checks++;
        if (!cond) failures.add(ascii(what));
    }

    static String ascii(Object value) {
        String text = String.valueOf(value);
        StringBuilder out = new StringBuilder(text.length() + 16);
        text.codePoints().forEach(cp -> {
            if (cp >= 0x20 && cp <= 0x7e) out.append((char) cp);
            else if (cp <= 0xffff) out.append(String.format("\\u%04X", cp));
            else out.append(String.format("\\u{%X}", cp));
        });
        return out.toString();
    }

    // ============================================================
    //  固定夹具：一个典型小说站的三张页面
    // ============================================================

    /** 搜索结果页：两条命中，第一条的作者挂在 p 上、书名里嵌一个 span */
    private static final String SEARCH_HTML = """
            <html><head><title>搜索 - 测试书库</title></head>
            <body>
              <div id="main">
                <ul class="result-list">
                  <li class="item"><a href="/book/1">剑来<span class="dot">·</span>烽火</a><p class="author">烽火戏诸侯</p></li>
                  <li class="item"><a href="/book/2.html">间客</a></li>
                </ul>
              </div>
            </body></html>
            """;

    /** 详情页：容器用 id（biquge 系站点的真实形状），目录条目是 dd>a；有未闭合的 p */
    private static final String DETAIL_HTML = """
            <html><body>
            <div class="info"><h1>间客</h1><p>作者：猫腻<p>状态：连载</div>
            <div id="listmain">
              <dl><dd><a href="/read/2/100.html">第一章 出发</a></dd>
              <dd><a href="/read/2/101.html">第二章 抵达</a></dd>
              <dd><a href="./102.html">第三章 归途</a></dd></dl>
            </div>
            </body></html>
            """;

    private static final String CONTENT_HTML = """
            <html><body><script>var x = a < b;</script>
            <div id="content">　　第一段文字。<br/>
            <p>第二段&nbsp;&nbsp;带不间断空格。</p>
            <p>第三段。请收藏本站：test-site.example.com</p></div>
            <!-- 广告注释 -->
            </body></html>
            """;

    // ============================================================

    public static void main(String[] args) {
        parserBasics();
        cssSelectors();
        legadoShorthand();
        pipeline();
        xpathBridge();
        jsonPathRules();
        urlTools();
        sourceParsing();
        chapterNormalize();
        coverExtractionAndMeta();
        coverNormalization();
        bookIdentityAndAggregation();
        multiOriginStoreAndConsolidation();
        chapterAlignmentAndSourceCacheIsolation();
        jsSandboxAndDynamicRules();
        rssSourceParsingAndSorts();
        rssFeedAndJsArticleParsing();
        legadoImportLinkParsing();
        legadoSearchUpgrade();
        performanceAndCaching();
        sourceDiagnosticsTest();
        realLogBugfixesAndLenientTls();
        deepLogBugfixesAndBookDetail();
        cookiesAndRateLimiterTest();
        rhinoRegExpAndRuleTemplateFixes();
        exploreCacheBookmarksAndSpreadTest();
        modBookSourceApiTest();
        audiobookAndTtsTest();

        System.out.println();
        if (failures.isEmpty()) {
            System.out.println("全部通过：" + checks + " 条断言");
        } else {
            System.out.println("失败 " + failures.size() + " / " + checks + " 条：");
            for (String f : failures) System.out.println("  ✗ " + f);
            System.exit(1);
        }
    }

    // ============================================================
    //  1. 建树：容错、实体、块级换行
    // ============================================================

    static void parserBasics() {
        RuleEngine.Page page = RuleEngine.Page.ofHtml(CONTENT_HTML, "https://x.test/ch/1.html");

        // script 里的 JS 代码不许污染 text()（那是正文规则最常见的救火现场）
        String content = RuleEngine.eval(page, "id.content@text");
        check(!content.contains("var x"), "script 内容混进了正文：" + content);
        check(content.contains("第一段文字"), "第一段丢了");
        check(content.contains("第二段"), "第二段丢了");

        // 块级边界必须是换行：一整章挤成一行会毁掉排版分段
        String[] lines = content.split("\n");
        eq(lines.length, 3, "正文按块级应切成 3 段，实际行：" + java.util.Arrays.toString(lines));
        check(lines[0].startsWith("第一段"), "第一段开头不对：" + lines[0]);

        // &nbsp; 解码并按空白归一（连着的两个塌成一个普通空格）
        check(content.contains("第二段 带不间断空格"), "&nbsp; 处理不对：" + content);

        // ##净化在正文规则末尾生效（legado 语法：##正则##替换，尾段没有配对 ## 即删除）
        String cleaned = RuleEngine.eval(page, "id.content@text##请收藏本站.*$");
        check(!cleaned.contains("收藏本站"), "##替换没生效：" + cleaned);

        // 注释节点不进可见文本
        check(!content.contains("广告注释"), "注释混进了正文");

        // 坏标签咽下不崩：未闭合的 p 自动收，错配的 </div> 忽略
        RuleEngine.Page d = RuleEngine.Page.ofHtml(DETAIL_HTML, "https://x.test/book/2.html");
        eq(RuleEngine.eval(d, "class.info.0@tag.h1@text"), "间客", "h1 取值");
        eq(RuleEngine.eval(d, "tag.p:eq(0)@text"), "作者：猫腻", "未闭合 p 的自动收束");

        // 空输入与 null 输入回空文档而不是抛
        eq(RuleEngine.eval(RuleEngine.Page.ofHtml("", "https://x.test/"), "body@text"), "", "空页取 body");
        check(HtmlParser.parse(null).documentElement() != null, "null 输入没有兜出 html 根");
    }

    // ============================================================
    //  2. CSS 选择器子集
    // ============================================================

    static void cssSelectors() {
        RuleEngine.Page page = RuleEngine.Page.ofHtml(SEARCH_HTML, "https://x.test/search?q=1");

        eq(RuleEngine.evalElements(page, "#main .result-list .item").size(), 2, "后代+类组合命中数");
        eq(RuleEngine.evalElements(page, "li.item:first-child").size(), 1, ":first-child");
        eq(RuleEngine.evalElements(page, "li:last-child@all").size(), 1, ":last-child");
        eq(RuleEngine.evalElements(page, "a[href^=\"/book\"]@all").size(), 2, "属性前缀匹配");
        eq(RuleEngine.evalElements(page, "li:not(.nope)").size(), 2, ":not 全命中");
        eq(RuleEngine.evalElements(page, "li:has(p.author)").size(), 1, ":has 只中第一条");
        eq(RuleEngine.evalElements(page, "li:contains(间客)").size(), 1, ":contains 不误当字面量");
        eq(RuleEngine.evalElements(page, "li.item, li.other").size(), 2, "逗号分组并集");
        eq(RuleEngine.evalElements(page, "ul.result-list > li").size(), 2, "直接子代");
        eq(RuleEngine.evalElements(page, "div#main a[href]").size(), 2, "id+属性链");

        // 条目作用域（片段根）含自身：兜底规则 tag.a 作用在 <a> 上时也必须命中
        List<HtmlElement> items = page.root().select("li.item");
        eq(items.size(), 2, "夹具里应有两条 li.item");
        RuleEngine.Page scope = new RuleEngine.Page(items.get(0), "https://x.test/");
        eq(RuleEngine.evalElements(scope, "a").size(), 1, "条目内取链接");
        eq(RuleEngine.eval(scope, "tag.a@text"), "剑来·烽火", "整段 text（子元素文本连着走）");
        eq(RuleEngine.eval(scope, "tag.a@ownText"), "剑来 烽火", "ownText＝直接文本空格相连");
        eq(RuleEngine.evalElements(scope, "tag.a@all").size(), 1, "@all 交回元素本身");
        RuleEngine.Page aScope = new RuleEngine.Page(RuleEngine.evalElements(scope, "a").get(0), "https://x.test/");
        eq(RuleEngine.eval(aScope, "text"), "剑来·烽火", "条目作用域裸 text 提取元素文本");
        eq(RuleEngine.eval(aScope, "href"), "https://x.test/book/1", "条目作用域裸 href 提取绝对链接");

        // 非法选择器：回空而不是抛
        eq(RuleEngine.evalElements(page, "class.[bad!").size(), 0, "坏选择器应回空");
    }

    // ============================================================
    //  3. legado 简写与链式段
    // ============================================================

    static void legadoShorthand() {
        RuleEngine.Page page = RuleEngine.Page.ofHtml(SEARCH_HTML, "https://x.test/");
        RuleEngine.Page d = RuleEngine.Page.ofHtml(DETAIL_HTML, "https://x.test/book/2.html");

        // 兜底目录规则的形状：id.listmain.0@tag.a —— 末段 tag.a 是选择器，不是取数后缀。
        // 这条判错的代价不对称：把它当后缀会丢掉一层选择，整本目录直接取空
        eq(RuleEngine.evalElements(d, "id.listmain.0@tag.a").size(), 3, "链式简写必须保住两层选择");
        eq(RuleEngine.eval(d, "id.listmain.0@tag.a:eq(1)@text"), "第二章 抵达", "链式+序号选项");
        eq(RuleEngine.eval(d, "id.listmain.0@tag.a:eq(0)@href"), "https://x.test/read/2/100.html",
                "链式取 href 转绝对");

        String[] sa = RuleEngine.splitChainAndSuffix("class.item.0@tag.a@text");
        eq(sa[0], ".item a", "拆出的选择器链");
        eq(sa[1], "text", "拆出的取数后缀");
        eq(RuleEngine.splitChainAndSuffix("id.content")[0], "#content", "单段 id 简写");
        eq(RuleEngine.splitChainAndSuffix("id.content")[1], "text", "无后缀默认 text");
        eq(RuleEngine.splitChainAndSuffix("tag.a@href")[1], "href", "属性后缀");
        eq(RuleEngine.splitChainAndSuffix("class.box@data-url")[1], "data-url", "data- 后缀");
        // 属性值里的 @ 不算分隔符
        eq(RuleEngine.splitChainAndSuffix("a[href=\"x@y\"]@text")[0], "a[href=\"x@y\"]", "属性值内的 @");

        eq(RuleEngine.translateShorthand("children"), ">*", "children 简写");
        eq(RuleEngine.translateShorthand("class.item.2"), ".item", "剥掉尾部序号");

        eq(RuleEngine.evalElements(page, "class.item@all").size(), 2, "@all 交回元素");
        eq(RuleEngine.evalElements(page, "class.item.0@all").size(), 1, "class.item.0 按 Legado 语义仅取第 0 个元素");
    }

    // ============================================================
    //  4. 管道：|| && ## 选项
    // ============================================================

    static void pipeline() {
        RuleEngine.Page page = RuleEngine.Page.ofHtml(SEARCH_HTML, "https://x.test/");

        // || 第一个非空即停；第一段取不到走第二段（eval 把多条命中按换行拼接）
        eq(RuleEngine.eval(page, "id.not-exist@text || class.item@tag.a@text"), "剑来·烽火\n间客",
                "|| 兜底段");
        eq(RuleEngine.eval(page, "id.not-exist@text || class.item.0@tag.a@text"), "剑来·烽火",
                "|| 兜底段（带 .0 序号仅取首项）");
        eq(RuleEngine.eval(page, "id.nope || tag.zzz"), "", "|| 全空回空串");

        // && 各段全部执行后拼接；某段取空不影响其余段
        eq(RuleEngine.eval(page, "class.author@text && id.nothere@text"), "烽火戏诸侯",
                "&& 缺项不阻断另一段");
        eq(RuleEngine.eval(page, "class.author@text && class.item:eq(0)@tag.a@text"),
                "烽火戏诸侯剑来·烽火", "&& 合并两段文本");

        // 选项写在整条规则尾部：:before :after（截断），:trim（去空）
        eq(RuleEngine.eval(page, "tag.title@text:before( - )"), "搜索", ":before 截断");
        // :after 截掉的是"到分隔符为止"，前导空格留着——顺带验证同一规则串两个选项
        eq(RuleEngine.eval(page, "tag.title@text:after( - ):trim"), "测试书库", ":after 截断 + :trim");

        // 选项夹在选择器中间也要生效，且不能把后面的选择器段截丢
        eq(RuleEngine.eval(page, "class.item:eq(0)@tag.a@text"), "剑来·烽火", "中段选项不截断选择器");

        // 字面量也走选项与 ##
        eq(RuleEngine.eval(page, "HelloWorld:before(World)"), "Hello", "字面量+选项");
        eq(RuleEngine.eval(page, "abc123##\\d+##X"), "abcX", "字面量+##");

        RuleEngine.Page c = RuleEngine.Page.ofHtml(
                "<div id=\"c\">看 http://ad.test 买正版！ 第二行</div>", "https://x.test/");
        eq(RuleEngine.eval(c, "id.c@text##https?://\\S+##"), "看  买正版！ 第二行", "##删除网址");
        eq(RuleEngine.eval(c, "id.c@text##https?://\\S+####\\s+## "), "看 买正版！ 第二行",
                "##连缀多条：删网址再压空白");

        // 坏正则跳过该条继续（别为一处笔误放弃整页正文）
        eq(RuleEngine.eval(c, "id.c@text##(unclosed##ok"), "看 http://ad.test 买正版！ 第二行",
                "坏 ## 应被跳过而非清空");
    }

    // ============================================================
    //  5. XPath 桥
    // ============================================================

    static void xpathBridge() {
        RuleEngine.Page page = RuleEngine.Page.ofHtml(SEARCH_HTML, "https://x.test/");
        // text() 回的是每个文本节点一条：嵌套的 span 会把书名拆成三段（XPath 数据模型的规矩）
        // 注意 a/text() 只取 a 的直接文本子节点，span 里的点要写 a//text()。
        eq(RuleEngine.eval(page, "@XPath://li[@class='item']/a/text()"), "剑来\n烽火\n间客",
                "XPath text() 逐直接文本节点");
        eq(RuleEngine.eval(page, "@XPath://li[@class='item']/a//text()"), "剑来\n·\n烽火\n间客",
                "XPath //text() 取子树文本节点");
        // 元素命中经管道时认表内后缀：@XPath://a@href → 剥掉尾部 @href 再求值 → 转绝对
        eq(RuleEngine.eval(page, "@XPath://a@href"),
                "https://x.test/book/1\nhttps://x.test/book/2.html", "XPath+后缀 href 转绝对");
        // XPath 自己的属性轴写法（/@href）不剥尾巴，命中属性节点同样转绝对
        eq(RuleEngine.eval(page, "@XPath://a/@href"),
                "https://x.test/book/1\nhttps://x.test/book/2.html", "XPath 属性轴 href 转绝对");

        // 命中元素必须映射回活节点：目录条目要继续在它身上取属性
        List<HtmlElement> els = RuleEngine.evalElements(page, "@XPath://a");
        eq(els.size(), 2, "XPath 命中元素数");
        eq(RuleEngine.attributeOf(els.get(0), "href", "https://x.test/s"), "https://x.test/book/1",
                "attributeOf 的 href 一律转绝对");

        // 作用域＝当前子树：片段根里没有 <a> 子孙时，//a 只命中它自己那一条
        RuleEngine.Page scope2 = new RuleEngine.Page(els.get(1), "https://x.test/");
        eq(RuleEngine.evalElements(scope2, "@XPath://a").size(), 1, "XPath 作用域限子树");

        // 标量函数与坏表达式：count() 退到字符串求值；非法表达式回空不抛
        eq(RuleEngine.eval(page, "@XPath:count(//li)"), "2", "XPath 标量函数");
        eq(RuleEngine.eval(page, "@XPath://a["), "", "坏 XPath 回空");
    }

    // ============================================================
    //  6. JSONPath 子集
    // ============================================================

    static void jsonPathRules() {
        String api = """
                {"code":0,"data":{"list":[
                  {"title":"第一本","author":"甲","chapters":[{"name":"序"},{"name":"正文"}]},
                  {"title":"第二本","author":"乙"}
                ]}}""";
        RuleEngine.Page page = RuleEngine.Page.ofHtml("<pre>" + api.replace("&", "&amp;") + "</pre>",
                "https://api.test/books");

        eq(RuleEngine.eval(page, "$.data.list[0].title"), "第一本", "数组下标路径");
        eq(RuleEngine.eval(page, "$.data.list[*].title"), "第一本\n第二本", "[*] 通配");
        eq(RuleEngine.eval(page, "@@data.list[1].author"), "乙", "@@ 前缀");
        // $..key 递归找同名 key（拆步修过的缺陷：拆成两个空段会退化成 $.key，深层树里找不到）
        eq(RuleEngine.eval(page, "$..name"), "序\n正文", "$..key 递归");
        eq(RuleEngine.eval(page, "$.data.list[9].title"), "", "越界回空");
    }

    // ============================================================
    //  7. URL 模板与相对链接
    // ============================================================

    static void urlTools() {
        // 斗=E69697 破=E7A0B4 苍=E88B8D 穹=E7A9B9，空格按 legado 转 %20（不是表单式的 +）
        eq(OnlineUrl.expand("/search?q={{key}}", new OnlineUrl.Ctx("斗破 苍穹", null, null, null)),
                "/search?q=%E6%96%97%E7%A0%B4%20%E8%8B%8D%E7%A9%B9", "{{key}} 编码");
        eq(OnlineUrl.expand("{base}{page}", new OnlineUrl.Ctx(null, null, null, 3)), "{base}3",
                "旧式 {page} 与未知变量保留");

        eq(OnlineUrl.abs("https://x.test/book/2.html", "./102.html"), "https://x.test/book/102.html",
                "./ 相对");
        eq(OnlineUrl.abs("https://x.test/a/b/c.html", "../up.html"), "https://x.test/a/up.html",
                "../ 折叠");
        eq(OnlineUrl.abs("https://x.test/a/b.html", "/abs/path"), "https://x.test/abs/path",
                "根相对");
        eq(OnlineUrl.abs("http://x.test/a/b.html", "//cdn.x.test/i.png"), "http://cdn.x.test/i.png",
                "协议相对沿用 base 的 scheme");
        // 锚点按 RFC 3986：换掉 base 的 fragment，query 留着
        eq(OnlineUrl.abs("https://x.test/p?a=1#frag", "#top"), "https://x.test/p?a=1#top",
                "锚点回本页保留 query");
        // d/.. 在 base 目录【内】互抵，不该多弹一层：结果仍是 /a/b/ 下
        eq(OnlineUrl.abs("https://x.test/a/b/c.html", "d/../e.html"), "https://x.test/a/b/e.html",
                "路径中段的 .. 折叠");
        eq(OnlineUrl.abs("https://x.test#tag123", "/book/9.html"), "https://x.test/book/9.html",
                "含 #tag 标识的 bookSourceUrl 根相对解析");
    }

    // ============================================================
    //  8. 书源 JSON 解析
    // ============================================================

    static void sourceParsing() {
        String one = """
                {"bookSourceName":"测试库","bookSourceUrl":"https://x.test","bookSourceType":0,
                 "searchUrl":"/search?q={{key}}",
                 "ruleSearch":{"bookList":"class.item","name":"tag.a@text"},
                 "ruleToc":{"chapterList":"id.listmain@tag.a"}}""";
        LegadoSource.Parse p = LegadoSource.parse(one);
        check(p.ok(), "合法书源应通过：" + p.reject());
        eq(p.source().name(), "测试库", "名字");
        eq(p.source().toc().chapterList(), "id.listmain@tag.a", "目录规则");
        eq(p.source().enabled(), true, "缺省 enabled=true");

        check(LegadoSource.parse("{\"bookSourceName\":\"a\"}").reject() == LegadoSource.Reject.BAD_URL,
                "缺 URL 应拒 BAD_URL");
        check(LegadoSource.parse("{}").reject() == LegadoSource.Reject.NO_NAME, "空对象应拒 NO_NAME");
        check(LegadoSource.parse("not json").reject() == LegadoSource.Reject.NOT_JSON, "坏 JSON 应拒 NOT_JSON");
        check(LegadoSource.parse("{\"bookSourceName\":\"a\",\"bookSourceUrl\":\"https://a.test\"}")
                .reject() == LegadoSource.Reject.NO_SEARCH_RULE, "无搜索规则应拒");

        // 数组批量：坏的跳过、好的收下
        eq(LegadoSource.parseArray("[" + one + ",{\"junk\":1}]").size(), 1, "数组导入跳过坏条目");

        // sourceKey 归一化：协议差异（含大写 HTTPS）与尾斜杠不影响身份
        eq(LegadoSource.normalizeUrl("HTTPS://X.Test/"), "x.test", "URL 归一化");
    }

    // ============================================================
    //  9. 正文段落规范化（进缓存前的最后一道）
    // ============================================================

    static void chapterNormalize() {
        String raw = "第一行   \n\n\n\n第二行\r\n第三行﻿​";
        eq(OnlineBook.normalizeParagraphs(raw), "第一行\n第二行\n第三行", "压空行+CRLF+零宽字符");
        eq(OnlineBook.normalizeParagraphs(""), "", "空进空出");
    }

    // ============================================================
    //  10. 封面规则解析、提取与 BookMeta 持久化兼容
    // ============================================================

    static void coverExtractionAndMeta() {
        String srcJson = """
                {"bookSourceName":"封面测试源","bookSourceUrl":"https://cover.test","bookSourceType":0,
                 "searchUrl":"/search?q={{key}}",
                 "ruleSearch":{"bookList":"li.item","name":"a@text","intro":".intro@text","coverUrl":"img@data-original||img@src"},
                 "ruleBookInfo":{"name":"h1@text","coverUrl":"[property=\\"og:image\\"]@content||img.0@src"},
                 "ruleToc":{"chapterList":"#list a"}}""";
        LegadoSource.Parse parsed = LegadoSource.parse(srcJson);
        check(parsed.ok(), "含 coverUrl 的书源应正常解析");
        LegadoSource src = parsed.source();
        eq(src.search().coverUrl(), "img@data-original||img@src", "解析 ruleSearch.coverUrl");
        eq(src.search().intro(), ".intro@text", "解析 ruleSearch.intro");
        eq(src.bookInfo().coverUrl(), "[property=\"og:image\"]@content||img.0@src", "解析 ruleBookInfo.coverUrl");
        eq(src.bookInfo().name(), "h1@text", "解析 ruleBookInfo.name");

        // 搜索页封面提取：懒加载 data-original、data-src、普通 src 与相对路径解析
        String searchHtml = """
                <html><body><ul>
                  <li class="item"><img src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7" data-original="/img/lazy1.jpg"/><a href="/b/1">书一</a></li>
                  <li class="item"><img data-src="//cdn.cover.test/lazy2.png"/><a href="/b/2">书二</a></li>
                  <li class="item"><img src="covers/3.jpg"/><a href="/b/3">书三</a></li>
                  <li class="item"><img _src="/img/u4.jpg"/><a href="/b/4">书四</a></li>
                </ul></body></html>""";
        RuleEngine.Page sp = RuleEngine.Page.ofHtml(searchHtml, "https://cover.test/search/index.html");
        List<HtmlElement> items = RuleEngine.evalElements(sp, "li.item");
        eq(items.size(), 4, "封面搜索夹具应有 4 条");

        eq(OnlineBook.extractCoverUrl(new RuleEngine.Page(items.get(0), sp.baseUrl()), src.search().coverUrl(), sp.baseUrl()),
                "https://cover.test/img/lazy1.jpg", "data-original 懒加载转绝对");
        eq(OnlineBook.extractCoverUrl(new RuleEngine.Page(items.get(0), sp.baseUrl()), "img@src", sp.baseUrl()),
                "https://cover.test/img/lazy1.jpg", "img@src 自动避开 data: 占位并回退懒加载属性");
        eq(OnlineBook.extractCoverUrl(new RuleEngine.Page(items.get(1), sp.baseUrl()), "img@src", sp.baseUrl()),
                "https://cdn.cover.test/lazy2.png", "无 src 时 img@src 回退 data-src 且补协议");
        eq(OnlineBook.extractCoverUrl(new RuleEngine.Page(items.get(2), sp.baseUrl()), "img@src", sp.baseUrl()),
                "https://cover.test/search/covers/3.jpg", "相对路径封面按搜索页 URL 解析");
        eq(OnlineBook.extractCoverUrl(new RuleEngine.Page(items.get(3), sp.baseUrl()), "img@_src", sp.baseUrl()),
                "https://cover.test/img/u4.jpg", "img@_src 取数后缀");

        // 详情页封面提取：og:image、img.0@src、保留搜索页 fallbackCoverUrl
        String detailWithOg = """
                <html><head><meta property="og:image" content="/og/book1.jpg"/></head>
                <body><h1>剑来</h1><img src="/fallback/pic.jpg"/></body></html>""";
        RuleEngine.Page dp1 = RuleEngine.Page.ofHtml(detailWithOg, "https://cover.test/book/1.html");
        eq(OnlineBook.extractBookInfoCoverUrl(dp1, src, dp1.baseUrl(), "https://cover.test/old.jpg"),
                "https://cover.test/og/book1.jpg", "ruleBookInfo.coverUrl 优先于搜索页封面");

        String detailImgOnly = "<html><body><h1>间客</h1><img src=\"/pic/b2.jpg\"/><img src=\"/pic/ad.jpg\"/></body></html>";
        RuleEngine.Page dp2 = RuleEngine.Page.ofHtml(detailImgOnly, "https://cover.test/book/2.html");
        eq(OnlineBook.extractBookInfoCoverUrl(dp2, src, dp2.baseUrl(), ""),
                "https://cover.test/pic/b2.jpg", "img.0@src 剥序号并取第一条合法封面");

        String noCoverRuleSource = """
                {"bookSourceName":"无封面规则源","bookSourceUrl":"https://nocover.test","bookSourceType":0,
                 "searchUrl":"/s?q={{key}}","ruleSearch":{"bookList":"li","name":"a@text"}}""";
        LegadoSource noCoverSrc = LegadoSource.parse(noCoverRuleSource).source();
        eq(OnlineBook.extractBookInfoCoverUrl(dp2, noCoverSrc, dp2.baseUrl(), "https://nocover.test/from-search.jpg"),
                "https://nocover.test/from-search.jpg", "ruleBookInfo.coverUrl 缺失时保留搜索页封面");
        eq(OnlineBook.extractBookInfoCoverUrl(dp1, noCoverSrc, dp1.baseUrl(), ""),
                "https://cover.test/og/book1.jpg", "两者皆空时兜底提取 og:image");

        // JS 封面规则不返回坏串
        eq(OnlineBook.extractCoverUrl(dp1, ".bookname a@href@js:return '/x.jpg'", dp1.baseUrl()),
                "", "含 @js: 的封面规则安全回空");

        // OnlineSearch.Hit 6 参旧构造器与 7 参新构造器兼容
        OnlineSearch.Hit legacyHit = new OnlineSearch.Hit("k", "s", "t", "a", "i", "https://cover.test/b/1");
        eq(legacyHit.coverUrl(), "", "Hit 旧 6 参构造器 coverUrl 缺省为空串");
        OnlineSearch.Hit coverHit = new OnlineSearch.Hit("k", "s", "t", "a", "i", "https://cover.test/b/1", "https://cover.test/c.jpg");
        eq(coverHit.coverUrl(), "https://cover.test/c.jpg", "Hit 新 7 参构造器保留 coverUrl");

        // BookStore.BookMeta 持久化与旧格式兼容
        try {
            Path tmp = Files.createTempDirectory("mcphone-bookmeta-test");
            try {
                // 1) 旧版 meta.txt（仅 2 行，无 coverUrl）
                Path legacyTxtDir = tmp.resolve("legacy-txt");
                Files.createDirectories(legacyTxtDir);
                Files.writeString(legacyTxtDir.resolve("meta.txt"), "https://cover.test/b/old\n旧书名", StandardCharsets.UTF_8);
                BookStore.BookMeta m1 = BookStore.loadMeta(legacyTxtDir);
                eq(m1.detailUrl(), "https://cover.test/b/old", "兼容旧 meta.txt detailUrl");
                eq(m1.title(), "旧书名", "兼容旧 meta.txt title");
                eq(m1.coverUrl(), "", "兼容旧 meta.txt 缺省 coverUrl");

                // 2) 旧版 meta.json（不含 coverUrl 字段）
                Path legacyJsonDir = tmp.resolve("legacy-json");
                Files.createDirectories(legacyJsonDir);
                Files.writeString(legacyJsonDir.resolve("meta.json"),
                        "{\"detailUrl\":\"https://cover.test/b/j\",\"title\":\"JSON旧书\"}", StandardCharsets.UTF_8);
                BookStore.BookMeta m2 = BookStore.loadMeta(legacyJsonDir);
                eq(m2.detailUrl(), "https://cover.test/b/j", "兼容旧 meta.json detailUrl");
                eq(m2.title(), "JSON旧书", "兼容旧 meta.json title");
                eq(m2.coverUrl(), "", "兼容旧 meta.json 无 coverUrl 字段");

                // 3) 写入 meta.json，刷新时 3 参 saveMeta 保留已有 coverUrl，updateCoverUrl 可更新
                Path freshDir = tmp.resolve("fresh");
                BookStore.saveMeta(freshDir, "https://cover.test/b/new", "新书", "https://cover.test/c1.jpg");
                check(Files.isRegularFile(freshDir.resolve("meta.json")), "saveMeta 应写出 meta.json");
                eq(BookStore.loadMeta(freshDir).coverUrl(), "https://cover.test/c1.jpg", "saveMeta 持久化 coverUrl");

                BookStore.saveMeta(freshDir, "https://cover.test/b/new", "新书改名");
                BookStore.BookMeta after3Arg = BookStore.loadMeta(freshDir);
                eq(after3Arg.title(), "新书改名", "3 参 saveMeta 更新标题");
                eq(after3Arg.coverUrl(), "https://cover.test/c1.jpg", "3 参 saveMeta 保留已有 coverUrl");

                BookStore.updateCoverUrl(freshDir, "https://cover.test/c2.jpg");
                eq(BookStore.loadMeta(freshDir).coverUrl(), "https://cover.test/c2.jpg", "updateCoverUrl 更新已有书封面");
            } finally {
                BookStore.deleteBook(tmp);
            }
        } catch (Exception e) {
            check(false, "BookMeta 持久化测试异常: " + e);
        }
    }

    // ============================================================
    //  11. CoverStore 图片归一化与容错
    // ============================================================

    static void coverNormalization() {
        try {
            // 横图 400x200 JPEG -> 居中裁切 3:4 并缩放到 96x128 32-bit ARGB PNG
            BufferedImage wide = new BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = wide.createGraphics();
            g.setColor(new Color(40, 90, 160));
            g.fillRect(0, 0, 400, 200);
            g.setColor(new Color(230, 180, 70));
            g.fillRect(150, 20, 100, 160);
            g.dispose();

            ByteArrayOutputStream jpgOut = new ByteArrayOutputStream();
            check(ImageIO.write(wide, "jpg", jpgOut), "测试夹具编码 JPG");
            byte[] png = CoverStore.normalizeToPng(jpgOut.toByteArray(), 96, 128);
            check(png != null && png.length > 8, "JPG 应成功归一化为 PNG");
            if (png != null && png.length > 8) {
                // PNG 文件头魔数校验
                check((png[0] & 0xFF) == 0x89 && png[1] == 'P' && png[2] == 'N' && png[3] == 'G',
                        "输出应带标准 PNG 文件头");
                BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(png));
                check(decoded != null, "输出 PNG 应可被 ImageIO 重新读取");
                if (decoded != null) {
                    eq(decoded.getWidth(), 96, "横图裁切缩放后宽度应为 96");
                    eq(decoded.getHeight(), 128, "横图裁切缩放后高度应为 128");
                    check(decoded.getColorModel().hasAlpha(), "输出 PNG 应包含 Alpha 通道（32-bit ARGB）");
                }
            }

            // 小尺寸 3:4 竖图 60x80 PNG -> 不放大，保持 60x80
            BufferedImage small = new BufferedImage(60, 80, BufferedImage.TYPE_INT_ARGB);
            ByteArrayOutputStream smallOut = new ByteArrayOutputStream();
            ImageIO.write(small, "png", smallOut);
            byte[] smallPng = CoverStore.normalizeToPng(smallOut.toByteArray(), 96, 128);
            check(smallPng != null, "小图 PNG 归一化成功");
            if (smallPng != null) {
                BufferedImage d2 = ImageIO.read(new ByteArrayInputStream(smallPng));
                eq(d2.getWidth(), 60, "小图不强行放大宽度");
                eq(d2.getHeight(), 80, "小图不强行放大高度");
            }

            // 损坏字节、HTML 页、空数组、null、假 WebP -> 静默返回 null 不抛异常
            eq(CoverStore.normalizeToPng(null, 96, 128), null, "null 字节返回 null");
            eq(CoverStore.normalizeToPng(new byte[0], 96, 128), null, "空字节返回 null");
            eq(CoverStore.normalizeToPng("<html>403 Forbidden</html>".getBytes(StandardCharsets.UTF_8), 96, 128),
                    null, "HTML 错页返回 null");
            eq(CoverStore.normalizeToPng(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}, 96, 128),
                    null, "随机坏字节返回 null");
            eq(CoverStore.normalizeToPng("RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.ISO_8859_1), 96, 128),
                    null, "未支持/损坏 WebP 返回 null");

            // URL 归一化与路径键
            eq(CoverStore.normalizeUrl("  https://img.test/a.jpg "), "https://img.test/a.jpg", "normalizeUrl 去空白");
            eq(CoverStore.normalizeUrl("javascript:void(0)"), "", "非法协议返回空串");
            check(CoverStore.cachePath("https://img.test/a.jpg") != null
                    && CoverStore.cachePath("https://img.test/a.jpg").getFileName().toString().endsWith(".png"),
                    "cachePath 生成 .png 文件路径");
            check(CoverStore.isFailed("not-a-url"), "非法 URL 视为失败状态");
        } catch (Exception e) {
            check(false, "CoverStore 归一化测试异常: " + e);
        }
    }

    // ============================================================
    //  12. 跨书源书籍同一性与流式搜索聚合
    // ============================================================

    static void bookIdentityAndAggregation() {
        eq(BookIdentity.normalizeTitle("《剑来》"), "剑来", "去书名号");
        eq(BookIdentity.normalizeTitle("【剑·来】 "), "剑来", "去括号标点空白");
        eq(BookIdentity.normalizeTitle("Ｊｉａｎ　Ｌａｉ！"), "jianlai", "全角转半角并小写");
        eq(BookIdentity.normalizeAuthor("作者：烽火戏诸侯 著"), "烽火戏诸侯", "去作者前缀与著后缀");
        eq(BookIdentity.normalizeAuthor("by Cat 作品"), "cat", "去英文 by 与作品后缀");
        eq(BookIdentity.canonicalKey("《剑来》", "作者：烽火戏诸侯"), "剑来|烽火戏诸侯", "确定性规范键");

        check(BookIdentity.sameBook("《剑来》", "烽火戏诸侯", "剑来", "作者：烽火戏诸侯 著"),
                "同书同作者应判为同一本");
        check(BookIdentity.sameBook("《剑来》", "", "剑来", "烽火戏诸侯"),
                "同书名且一方作者为空应判为同一本");
        check(!BookIdentity.sameBook("剑来", "烽火戏诸侯", "剑来", "另一位作者"),
                "同书名但不同非空作者必须保持独立");
        check(!BookIdentity.sameBook("剑来", "烽火戏诸侯", "雪中悍刀行", "烽火戏诸侯"),
                "不同书名不应合并");

        // 3 个书源流式命中同一本书 + 1 条重复来源 + 1 条同名不同作者
        BookAggregator agg = new BookAggregator();
        agg.addAll(List.of(
                new OnlineSearch.Hit("s1.test", "源一", "《剑来》", "", "短简介", "https://s1.test/b/1", ""),
                new OnlineSearch.Hit("s2.test", "源二", "剑来", "作者：烽火戏诸侯", "这是一段更完整的长简介内容", "https://s2.test/b/9", "https://s2.test/c.jpg")
        ));
        agg.addAll(List.of(
                new OnlineSearch.Hit("s1.test", "源一", "剑来", "", "短简介", "https://s1.test/b/1", "https://s1.test/c1.jpg"),
                new OnlineSearch.Hit("s3.test", "源三", "剑来", "烽火戏诸侯 著", "中简介", "https://s3.test/b/7", ""),
                new OnlineSearch.Hit("s4.test", "源四", "剑来", "别家作者", "另一本书", "https://s4.test/b/2", "")
        ));

        List<AggregatedHit> merged = agg.snapshot();
        eq(merged.size(), 2, "不同作者的同名书不合并，总计应为 2 条");

        AggregatedHit jianlai = merged.get(0);
        eq(jianlai.title(), "剑来", "聚合优先干净书名");
        eq(jianlai.author(), "烽火戏诸侯", "聚合保留非空清理后作者");
        eq(jianlai.intro(), "这是一段更完整的长简介内容", "聚合保留最长简介");
        eq(jianlai.coverUrl(), "https://s2.test/c.jpg", "聚合保留最佳封面");
        eq(jianlai.originCount(), 3, "3 个不同书源去重合并为 3 个 origin");
        eq(jianlai.primaryOrigin().sourceKey(), "s2.test", "主来源优先排信息与封面最全的源二");
        eq(jianlai.origins().get(1).sourceKey(), "s1.test", "重复命中升级封面后源一排第二");
        eq(jianlai.origins().get(1).coverUrl(), "https://s1.test/c1.jpg", "重复 origin 补全缺失封面");
        eq(jianlai.origins().get(2).sourceKey(), "s3.test", "无封面的源三排第三");

        AggregatedHit other = merged.get(1);
        eq(other.author(), "别家作者", "同名不同作者独立成条");
        eq(other.originCount(), 1, "独立条目只有 1 个 origin");
    }

    // ============================================================
    //  13. BookStore 多源元数据往返与重复目录合并
    // ============================================================

    static void multiOriginStoreAndConsolidation() {
        try {
            Path tmpRoot = Files.createTempDirectory("mcphone-multiorigin-test");
            try {
                // 1) 多源 meta.json 读写往返与向后兼容
                Path roundTripDir = tmpRoot.resolve("roundtrip");
                List<BookOrigin> origins = List.of(
                        new BookOrigin("a.test", "源A", "https://a.test/book/1", "https://a.test/c.jpg"),
                        new BookOrigin("b.test", "源B", "https://b.test/book/2", ""));
                BookStore.saveMeta(roundTripDir, "https://a.test/book/1", "间客", "https://a.test/c.jpg",
                        "作者：猫腻 著", "a.test", origins);
                BookStore.BookMeta loaded = BookStore.loadMeta(roundTripDir);
                eq(loaded.title(), "间客", "多源 meta title");
                eq(loaded.author(), "猫腻", "多源 meta 清理后 author");
                eq(loaded.activeSourceKey(), "a.test", "多源 meta activeSourceKey");
                eq(loaded.origins().size(), 2, "多源 meta origins 数量");

                // mergeOrigins 追加新源并保留已有 author/cover
                BookStore.BookMeta mergedMeta = BookStore.mergeOrigins(roundTripDir, "其他作者",
                        List.of(new BookOrigin("c.test", "源C", "https://c.test/book/3", "https://c.test/c3.jpg")),
                        "https://c.test/c3.jpg");
                eq(mergedMeta.author(), "猫腻", "mergeOrigins 保留既有非空 author");
                eq(mergedMeta.coverUrl(), "https://a.test/c.jpg", "mergeOrigins 保留既有非空 coverUrl");
                eq(mergedMeta.origins().size(), 3, "mergeOrigins 去重合并至 3 个来源");

                // 2) BookStore.list(booksRoot) 自动合并两个重复缓存目录
                Path booksRoot = tmpRoot.resolve("books");
                String srcAKey = "alpha.test";
                String srcBKey = "beta.test";
                Path dirA = booksRoot.resolve(OnlineBook.hash8(srcAKey)).resolve(OnlineBook.hash8("https://alpha.test/b/1"));
                Path dirB = booksRoot.resolve(OnlineBook.hash8(srcBKey)).resolve(OnlineBook.hash8("https://beta.test/b/2"));

                // dirA: 2 章，无作者无封面，有旧版平铺章节 00000.txt
                OnlineBook.saveToc(dirA, List.of(
                        new OnlineBook.Chapter("第一章", "https://alpha.test/c/1"),
                        new OnlineBook.Chapter("第二章", "https://alpha.test/c/2")));
                BookStore.saveMeta(dirA, "https://alpha.test/b/1", "《剑来》", "", "", srcAKey,
                        List.of(new BookOrigin(srcAKey, "甲源", "https://alpha.test/b/1", "")));
                Path legacyCh = dirA.resolve(OnlineBook.chapterFileName(0));
                Files.createDirectories(legacyCh.getParent());
                Files.writeString(legacyCh, "甲源第一章缓存正文", StandardCharsets.UTF_8);

                // dirB: 5 章，有作者有封面 -> 应成为主目录，合并甲源 origin 与甲源缓存章节
                OnlineBook.saveToc(dirB, List.of(
                        new OnlineBook.Chapter("第一章", "https://beta.test/c/1"),
                        new OnlineBook.Chapter("第二章", "https://beta.test/c/2"),
                        new OnlineBook.Chapter("第三章", "https://beta.test/c/3"),
                        new OnlineBook.Chapter("第四章", "https://beta.test/c/4"),
                        new OnlineBook.Chapter("第五章", "https://beta.test/c/5")));
                BookStore.saveMeta(dirB, "https://beta.test/b/2", "剑来", "https://beta.test/cover.jpg",
                        "烽火戏诸侯", srcBKey,
                        List.of(new BookOrigin(srcBKey, "乙源", "https://beta.test/b/2", "https://beta.test/cover.jpg")));

                List<BookStore.CachedBook> shelf = BookStore.list(booksRoot);
                eq(shelf.size(), 1, "重复书目目录应自动合并为 1 条书架记录");
                BookStore.CachedBook unified = shelf.get(0);
                eq(unified.dir(), dirB, "章节更多的主目录应保留");
                eq(unified.author(), "烽火戏诸侯", "合并后保留非空作者");
                eq(unified.coverUrl(), "https://beta.test/cover.jpg", "合并后保留非空封面");
                eq(unified.origins().size(), 2, "合并后包含甲源与乙源共 2 个来源");
                check(!Files.exists(dirA), "重复副目录合并后应被清理避免删书复活");
                eq(OnlineBook.loadChapter(dirB, srcAKey, 0), "甲源第一章缓存正文",
                        "重复目录的旧章节已迁移到主目录对应源隔离目录");

                BookStore.CachedBook found = BookStore.findMatchingBook(booksRoot, "《剑来》", "");
                check(found != null && found.dir().equals(dirB), "findMatchingBook 跨书名号命中已缓存书籍");
            } finally {
                BookStore.deleteBook(tmpRoot);
            }
        } catch (Exception e) {
            check(false, "多源 BookStore 合并测试异常: " + e);
        }
    }

    // ============================================================
    //  14. 换源智能章节对齐与按书源章节缓存隔离
    // ============================================================

    static void chapterAlignmentAndSourceCacheIsolation() {
        List<OnlineBook.Chapter> toc = List.of(
                new OnlineBook.Chapter("序章 初见", "https://b.test/0"),
                new OnlineBook.Chapter("第1章 出发", "https://b.test/1"),
                new OnlineBook.Chapter("12. 风起青萍", "https://b.test/12"),
                new OnlineBook.Chapter("第一百零五章 终局之战", "https://b.test/105"),
                new OnlineBook.Chapter("番外 新的开始", "https://b.test/106"));

        eq(OnlineBook.matchChapterIndex(toc, "序章：初见", 3), 0, "精确规范化标题对齐");
        eq(OnlineBook.matchChapterIndex(toc, "第12章 风起青萍", 0), 2, "第12章 对齐 12. 标题");
        eq(OnlineBook.matchChapterIndex(toc, "第十二章 风起", 0), 2, "中文数字 第十二章 对齐 12.");
        eq(OnlineBook.matchChapterIndex(toc, "Chapter 105", 1), 3, "英文 Chapter 105 对齐 第一百零五章");
        eq(OnlineBook.matchChapterIndex(toc, "尾声 新的开始", 0), 4, "核心副标题模糊匹配");
        eq(OnlineBook.matchChapterIndex(toc, "完全无关标题", 99), 4, "未匹配时安全裁剪到末章");
        eq(OnlineBook.matchChapterIndex(toc, "完全无关标题", -5), 0, "负索引安全裁剪到首章");

        // 同号多卷场景：优先匹配副标题 / 最近章节
        List<OnlineBook.Chapter> multiVol = List.of(
                new OnlineBook.Chapter("第一卷 第1章 山村", "https://b.test/v1_1"),
                new OnlineBook.Chapter("第一卷 第2章 离家", "https://b.test/v1_2"),
                new OnlineBook.Chapter("第二卷 第1章 京城", "https://b.test/v2_1"));
        eq(OnlineBook.matchChapterIndex(multiVol, "第1章 京城", 2), 2, "同章号优先匹配副标题与接近索引");

        // 按源隔离章节缓存 + 旧版平铺回退不串源
        try {
            Path tmp = Files.createTempDirectory("mcphone-chapter-iso-test");
            try {
                String srcA = "origin-a.test";
                String srcB = "origin-b.test";
                Path bookDir = tmp.resolve(OnlineBook.hash8(srcA)).resolve(OnlineBook.hash8("https://origin-a.test/b/1"));
                Files.createDirectories(bookDir);

                // 旧版平铺章节属于原始源 srcA
                Path legacyFile = bookDir.resolve(OnlineBook.chapterFileName(0));
                Files.createDirectories(legacyFile.getParent());
                Files.writeString(legacyFile, "旧版源A第0章", StandardCharsets.UTF_8);

                eq(OnlineBook.loadChapter(bookDir, srcA, 0), "旧版源A第0章", "原始源可兼容读取旧版平铺章节");
                eq(OnlineBook.loadChapter(bookDir, srcB, 0), null, "切换到源B不得误读源A的旧版平铺章节");

                // 分别写入源A与源B的第1章：互不覆盖、各自独立
                OnlineBook.saveChapter(bookDir, srcA, 1, "源A正文");
                OnlineBook.saveChapter(bookDir, srcB, 1, "源B正文");
                eq(OnlineBook.loadChapter(bookDir, srcA, 1), "源A正文", "源A读取各自隔离章节");
                eq(OnlineBook.loadChapter(bookDir, srcB, 1), "源B正文", "源B读取各自隔离章节");

                OnlineBook.deleteChapter(bookDir, srcA, 1);
                eq(OnlineBook.loadChapter(bookDir, srcA, 1), null, "删除源A章节生效");
                eq(OnlineBook.loadChapter(bookDir, srcB, 1), "源B正文", "删除源A章节不影响源B缓存");

                // 2 参旧重载自动按 meta.json 的 activeSourceKey 路由
                BookStore.saveMeta(bookDir, "https://origin-b.test/b/1", "测试", "", "", srcB, List.of());
                eq(OnlineBook.loadChapter(bookDir, 1), "源B正文", "2 参 loadChapter 自动按 activeSourceKey 隔离");
            } finally {
                BookStore.deleteBook(tmp);
            }
        } catch (Exception e) {
            check(false, "章节按源隔离测试异常: " + e);
        }
    }

    // ============================================================
    //  14. 轻量 JS 沙箱引擎与动态规则
    // ============================================================

    static void jsSandboxAndDynamicRules() {
        check(LegadoJsRuntime.isAvailable(), "单测环境应探测到 Rhino 引擎: " + LegadoJsRuntime.enginePackage());

        java.util.Map<String, String> memVar = new java.util.LinkedHashMap<>();
        LegadoJsRuntime.VariableStore store = new LegadoJsRuntime.VariableStore() {
            @Override public String get(String key) { return memVar.getOrDefault(key, ""); }
            @Override public void set(String key, String value) { memVar.put(key, value); }
        };
        LegadoJsRuntime.EvalContext ctx = new LegadoJsRuntime.EvalContext(
                "https://feed.test", "测试订阅", "https://feed.test/list",
                "", "function helper(x) { return 'LIB:' + x; }",
                new java.util.LinkedHashMap<>(), store, null);

        eq(LegadoJsRuntime.evalToString("helper(result) + '|' + java.base64Decode(java.base64Encode('中文'))", "ok", ctx),
                "LIB:ok|中文", "jsLib 预加载 + base64 往返");
        eq(LegadoJsRuntime.evalToString("java.md5Encode('abc')", "", ctx),
                "900150983cd24fb0d6963f7d28e17f72", "java.md5Encode 准确");

        // source.setVariable / getVariable 持久化
        LegadoJsRuntime.eval("source.setVariable('v2')", "", ctx);
        eq(LegadoJsRuntime.evalToString("source.getVariable()", "", ctx), "v2", "source 变量存取");

        // 沙箱安全边界：严禁访问 Runtime / File
        Object blockedRuntime = LegadoJsRuntime.eval("java.lang.Runtime.getRuntime()", "", ctx);
        check(blockedRuntime == null, "ClassShutter 应阻断 java.lang.Runtime");
        Object blockedFile = LegadoJsRuntime.eval("new java.io.File('.')", "", ctx);
        check(blockedFile == null, "ClassShutter 应阻断 java.io.File");

        // RuleEngine 3 参动态规则：<js> / @js: / @put / @get / {{...}}
        RuleEngine.Page page = RuleEngine.Page.ofHtml("<div class='t'>剑来</div>", "https://feed.test/");
        eq(RuleEngine.eval(page, "class.t@text@js:result + '·完本'", ctx), "剑来·完本", "规则后置 @js:");
        eq(RuleEngine.eval(page, "@put:{book:class.t@text}@get:{book}", ctx), "剑来", "@put + @get 变量池");
        eq(RuleEngine.eval(page, "https://feed.test/{{java.encodeURI('测试')}}", ctx),
                "https://feed.test/%E6%B5%8B%E8%AF%95", "{{...}} URL 模板插值");
    }

    // ============================================================
    //  15. RssSource 解析与分类
    // ============================================================

    static void rssSourceParsingAndSorts() {
        String lycLike = """
                {
                  "sourceName": "洛娅橙的订阅",
                  "sourceUrl": "https://www.luoyacheng.ip-ddns.com",
                  "sourceGroup": "源仓库",
                  "singleUrl": false,
                  "enableJs": true,
                  "sortUrl": "书源::https://www.luoyacheng.ip-ddns.com/books\\n订阅::https://www.luoyacheng.ip-ddns.com/rss",
                  "ruleArticles": "<js>JSON.stringify([{title:'精选书源',link:'legado://import/bookSource?src=https://a.test/s.json'}])</js>",
                  "ruleTitle": "$.title",
                  "ruleLink": "$.link"
                }
                """;
        RssSource.Parse p = RssSource.parse(lycLike);
        check(p.ok(), "合法 RssSource 应通过: " + p.reject());
        eq(p.source().name(), "洛娅橙的订阅", "订阅源名称");
        check(!p.source().singleUrl(), "singleUrl=false");
        check(p.source().usesJs(), "应识别出含 JS 规则");

        List<RssSource.SortEntry> sorts = p.source().resolveSorts(LegadoJsRuntime.EvalContext.simple(p.source().url()));
        eq(sorts.size(), 2, "解析两个分类");
        eq(sorts.get(0).name(), "书源", "首分类名");
        eq(sorts.get(1).url(), "https://www.luoyacheng.ip-ddns.com/rss", "次分类链接");

        // 动态 @js: sortUrl
        String dynSortJson = """
                {
                  "sourceName": "动态分类",
                  "sourceUrl": "https://dyn.test",
                  "sortUrl": "@js:'热榜::https://dyn.test/hot&&最新::https://dyn.test/new'"
                }
                """;
        RssSource dyn = RssSource.parse(dynSortJson).source();
        List<RssSource.SortEntry> dynSorts = dyn.resolveSorts(LegadoJsRuntime.EvalContext.simple(dyn.url()));
        eq(dynSorts.size(), 2, "动态 @js: sortUrl 解析");
        eq(dynSorts.get(0).name(), "热榜", "动态分类首项");

        // 书源 JSON 必须被 RssSource 拒收，避免混导
        String bookOnly = "{\"bookSourceName\":\"书源A\",\"bookSourceUrl\":\"https://b.test\",\"searchUrl\":\"/s\"}";
        check(RssSource.parse(bookOnly).reject() == RssSource.Reject.IS_BOOK_SOURCE, "书源 JSON 应被 RssSource 拒收");

        // 标准 RSS 快捷包装
        RssSource std = RssSource.fromFeedUrl("https://blog.test/rss.xml", "技术博客", "RSS");
        check(std.isStandardFeed(), "fromFeedUrl 应识别为标准 RSS");
        eq(std.name(), "技术博客", "标准 RSS 标题");
    }

    // ============================================================
    //  16. 标准 RSS / Atom 与 JS 动态列表解析
    // ============================================================

    static void rssFeedAndJsArticleParsing() {
        String rssXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0"><channel>
                  <title>方块日报</title>
                  <item>
                    <title>MC 26.3 新特性</title>
                    <link>https://news.test/p/1</link>
                    <pubDate>2026-12-01T08:30:00Z</pubDate>
                    <description><![CDATA[<p>第一段正文。</p><p>导入：<a href="legado://import/bookSource?src=https://news.test/bs.json">点此导入</a></p>]]></description>
                  </item>
                </channel></rss>
                """;
        check(RssFeedFetcher.looksLikeStandardFeed(rssXml), "应识别标准 RSS XML");
        eq(RssFeedFetcher.extractFeedTitle(rssXml), "方块日报", "提取 RSS 频道标题");

        RssSource stdRss = RssSource.fromFeedUrl("https://news.test/rss.xml", "方块日报", "RSS");
        List<RssArticle> rssArts = RssFeedFetcher.parseArticles(stdRss, rssXml, "https://news.test/rss.xml", null);
        eq(rssArts.size(), 1, "RSS 解析出 1 篇文章");
        eq(rssArts.get(0).title(), "MC 26.3 新特性", "RSS 文章标题");
        eq(rssArts.get(0).pubDate(), "2026-12-01 08:30", "ISO 时间清洗");

        RssFeedFetcher.ArticleBody body = RssFeedFetcher.parseContent(null, "", "https://news.test/p/1",
                rssArts.get(0).content(), null);
        check(body.text().contains("第一段正文"), "RSS 正文去 HTML 标签保留文本");
        eq(body.importLinks().size(), 1, "应从文章正文提取出 1 条 legado:// 导入链接");
        eq(body.importLinks().get(0).kind(), LegadoImportLink.Kind.BOOK_SOURCE, "提取类型为书源");

        // Atom 1.0
        String atomXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <feed xmlns="http://www.w3.org/2005/Atom">
                  <title>Atom 博客</title>
                  <entry>
                    <title>红石指南</title>
                    <link rel="alternate" href="/posts/redstone"/>
                    <updated>2026-11-30T12:00:00Z</updated>
                    <summary>入门教程</summary>
                  </entry>
                </feed>
                """;
        RssSource stdAtom = RssSource.fromFeedUrl("https://atom.test/feed.xml", "Atom 博客", "RSS");
        List<RssArticle> atomArts = RssFeedFetcher.parseArticles(stdAtom, atomXml, "https://atom.test/feed.xml", null);
        eq(atomArts.size(), 1, "Atom 解析出 1 篇");
        eq(atomArts.get(0).link(), "https://atom.test/posts/redstone", "Atom 相对链接转绝对");

        // 模拟 lyc.json 风格：<js> 动态产出列表 + legado:// 导入条目
        String jsFeedJson = """
                {
                  "sourceName": "模拟洛娅橙",
                  "sourceUrl": "https://lyc.test",
                  "enableJs": true,
                  "ruleArticles": "<js>JSON.stringify([{title:'精选书源合集',link:'legado://import/bookSource?src=https://lyc.test/all.json',pubDate:'2026-12-01'},{title:'使用说明',link:'https://lyc.test/guide',pubDate:'2026-11-29'}])</js>",
                  "ruleTitle": "$.title",
                  "ruleLink": "$.link",
                  "rulePubDate": "$.pubDate"
                }
                """;
        RssSource jsSrc = RssSource.parse(jsFeedJson).source();
        List<RssArticle> jsArts = RssFeedFetcher.parseArticles(jsSrc, "", "https://lyc.test", null);
        eq(jsArts.size(), 2, "JS 订阅源动态产出 2 条文章");
        eq(jsArts.get(0).title(), "精选书源合集", "JS 条目标题");
        check(jsArts.get(0).isLegadoImport(), "首条识别为 legado:// 一键导入链接");
        eq(jsArts.get(1).link(), "https://lyc.test/guide", "次条普通链接");

        // 模拟真实 lyc.json：com.jayway.jsonpath.JsonPath + java.getElement + 裸字段名 n/u/t + source.put/get
        String realLycStyle = """
                {
                  "sourceName": "真机洛娅橙",
                  "sourceUrl": "https://lyc.real.test",
                  "enableJs": true,
                  "ruleArticles": "<js>source.put('bb','2.3.1'); let trs = com.jayway.jsonpath.JsonPath.read(result, '$..tree[*]'); Array.from(trs).map(x => ({n: x.path, t: source.get('bb'), u: x.url}));</js>",
                  "ruleTitle": "n",
                  "ruleLink": "u",
                  "rulePubDate": "t"
                }
                """;
        RssSource realLyc = RssSource.parse(realLycStyle).source();
        String giteeTree = "{\"tree\":[{\"path\":\"pixiv小说\",\"url\":\"https://gitee.com/api/v5/trees/1\"},{\"path\":\"书源合集\",\"url\":\"https://gitee.com/api/v5/trees/2\"}]}";
        List<RssArticle> lycArts = RssFeedFetcher.parseArticles(realLyc, giteeTree, "https://gitee.com/api/v5/trees/main", null);
        eq(lycArts.size(), 2, "真机 lyc 风格解析出 2 个目录条目");
        eq(lycArts.get(0).title(), "pixiv小说", "裸字段名 n 正确取到标题（不被当成字面量）");
        eq(lycArts.get(0).pubDate(), "2.3.1", "source.put / source.get 生效");
        eq(lycArts.get(0).link(), "https://gitee.com/api/v5/trees/1", "裸字段名 u 正确取到链接");
    }

    // ============================================================
    //  17. legado:// 一键导入链接解析与提取
    // ============================================================

    static void legadoImportLinkParsing() {
        LegadoImportLink.Parsed p1 = LegadoImportLink.parse(
                "legado://import/bookSource?src=https%3A%2F%2Fexample.com%2Fbooks.json");
        check(p1.ok(), "解析编码后的 legado bookSource 链接");
        eq(p1.kind(), LegadoImportLink.Kind.BOOK_SOURCE, "类型为 BOOK_SOURCE");
        eq(p1.targetUrl(), "https://example.com/books.json", "解码后真实 URL");

        LegadoImportLink.Parsed p2 = LegadoImportLink.parse(
                "legado://import/rssSource?src=https://raw.githubusercontent.com/Luoyacheng/yuedu/main/%E8%AE%A2%E9%98%85/%E6%B4%9B%E5%A8%85%E6%A9%99/lyc.json");
        check(p2.ok(), "解析未二次编码的 legado rssSource 链接");
        eq(p2.kind(), LegadoImportLink.Kind.RSS_SOURCE, "类型为 RSS_SOURCE");

        List<LegadoImportLink.Parsed> found = LegadoImportLink.extractFromText(
                "点此导入 legado://import/bookSource?src=https://a.test/1.json 或直链 https://b.test/2.json 与 data-url=\"https://gitee.com/lyc486/yuedu2/commits/main/书源/pixiv/pixiv.json\"。");
        eq(found.size(), 3, "从文本中提取并去重 3 条导入链接（含 Gitee commits 自动转 raw）");
        eq(found.get(2).targetUrl(), "https://gitee.com/lyc486/yuedu2/raw/main/书源/pixiv/pixiv.json", "Gitee commits 链接转 raw");
    }

    // ============================================================
    //  18. Legado MD3 搜书升级（分组、bookUrl、JSON/JS 书源、相关性与精确排序）
    // ============================================================

    static void legadoSearchUpgrade() {
        // 1. bookSourceGroup 与 ruleSearch.bookUrl 解析
        String htmlSrcJson = """
                {
                  "bookSourceName": "精选玄幻站",
                  "bookSourceUrl": "https://xuanhuan.test",
                  "bookSourceGroup": "精选, 玄幻; 完本",
                  "searchUrl": "/search?q={{key}}&p={{page}}",
                  "ruleSearch": {
                    "bookList": "class.book-card",
                    "name": "class.title@text",
                    "author": "class.author@text",
                    "kind": "class.kind@text",
                    "wordCount": "class.words@text",
                    "lastChapter": "class.latest@text",
                    "bookUrl": "class.detail-btn@href"
                  }
                }
                """;
        LegadoSource htmlSrc = LegadoSource.parse(htmlSrcJson).source();
        eq(htmlSrc.groups(), List.of("精选", "玄幻", "完本"), "bookSourceGroup 拆分去重");
        check(htmlSrc.inGroup("玄幻"), "inGroup 命中分组");
        eq(htmlSrc.searchBookUrl(), "class.detail-btn@href", "解析 ruleSearch.bookUrl");

        String htmlResp = """
                <html><body>
                  <div class="book-card">
                    <a href="/author/1">作者主页</a>
                    <span class="title">诡秘之主</span>
                    <span class="author">爱潜水的乌贼</span>
                    <span class="kind">玄幻</span>
                    <span class="words">446万字</span>
                    <span class="latest">第八卷 愚者</span>
                    <a class="detail-btn" href="/book/9988">立即阅读</a>
                  </div>
                </body></html>
                """;
        List<OnlineSearch.Hit> htmlHits = OnlineSearch.parseSearchResponse(
                htmlSrc, htmlResp, "https://xuanhuan.test/search?q=诡秘", "诡秘", 1);
        eq(htmlHits.size(), 1, "HTML 书源解析出 1 条");
        eq(htmlHits.get(0).detailUrl(), "https://xuanhuan.test/book/9988", "优先采用 ruleSearch.bookUrl 而非首个链接");
        eq(htmlHits.get(0).kind(), "玄幻", "提取分类");
        eq(htmlHits.get(0).wordCount(), "446万字", "提取字数");
        eq(htmlHits.get(0).lastChapter(), "第八卷 愚者", "提取最新章节");

        // 2. JSON API 书源解析（$.data.list[*] + 裸字段 + {{$.id}} 模板 bookUrl）
        String jsonSrcJson = """
                {
                  "bookSourceName": "接口书城",
                  "bookSourceUrl": "https://api.books.test",
                  "bookSourceType": 0,
                  "searchUrl": "https://api.books.test/v1/search?q={{key}}&page={{page}}",
                  "ruleSearch": {
                    "bookList": "$.data.list[*]",
                    "name": "bookName",
                    "author": "authorName",
                    "kind": "category",
                    "wordCount": "words",
                    "lastChapter": "latest",
                    "bookUrl": "https://api.books.test/book/{{$.id}}"
                  }
                }
                """;
        LegadoSource jsonSrc = LegadoSource.parse(jsonSrcJson).source();
        String apiResp = """
                {"code":0,"data":{"list":[
                  {"id":42,"bookName":"道诡异仙","authorName":"狐尾的笔","category":"仙侠","words":"320万字","latest":"番外"}
                ]}}
                """;
        List<OnlineSearch.Hit> jsonHits = OnlineSearch.parseSearchResponse(
                jsonSrc, apiResp, "https://api.books.test/v1/search", "道诡", 1);
        eq(jsonHits.size(), 1, "JSON API 书源解析出 1 条");
        eq(jsonHits.get(0).title(), "道诡异仙", "JSON 书名");
        eq(jsonHits.get(0).detailUrl(), "https://api.books.test/book/42", "JSON 模板 bookUrl 展开");
        eq(jsonHits.get(0).lastChapter(), "番外", "JSON 最新章节");

        // 3. JS 沙箱 bookList 书源解析
        String jsSrcJson = """
                {
                  "bookSourceName": "JS脚本源",
                  "bookSourceUrl": "https://js.books.test",
                  "searchUrl": "@js:'https://js.books.test/s?k=' + key + '&p=' + page",
                  "ruleSearch": {
                    "bookList": "<js>JSON.stringify([{name: key + '传', author:'测试作者', bookUrl:'/b/7', lastChapter:'第100章'}])</js>",
                    "name": "name",
                    "author": "author",
                    "bookUrl": "bookUrl",
                    "lastChapter": "lastChapter"
                  }
                }
                """;
        LegadoSource jsSrc = LegadoSource.parse(jsSrcJson).source();
        List<OnlineSearch.Hit> jsHits = OnlineSearch.parseSearchResponse(
                jsSrc, "{}", "https://js.books.test/s", "凡人", 1);
        eq(jsHits.size(), 1, "JS 书源动态产出 1 条");
        eq(jsHits.get(0).title(), "凡人传", "JS 书源拿到 key 全局变量");
        eq(jsHits.get(0).detailUrl(), "https://js.books.test/b/7", "JS 书源相对 bookUrl 转绝对");

        // 4. Legado 相关性 + 多源数排序 & 精确搜索过滤
        BookAggregator agg = new BookAggregator();
        // 先到达：完全不相关的推荐书
        agg.add(new OnlineSearch.Hit("s1", "源1", "随机推荐热书", "路人甲", "", "https://s1.test/1"));
        // 其次到达：包含关键词的书（单源）
        agg.add(new OnlineSearch.Hit("s1", "源1", "重生之诡秘纪元", "作者乙", "", "https://s1.test/2"));
        // 再次到达：前缀匹配（双源）
        agg.add(new OnlineSearch.Hit("s1", "源1", "诡秘之主同人", "作者丙", "", "https://s1.test/3"));
        agg.add(new OnlineSearch.Hit("s2", "源2", "诡秘之主同人", "作者丙", "", "https://s2.test/3"));
        // 最后到达：完全精确匹配（单源）
        agg.add(new OnlineSearch.Hit("s3", "源3", "诡秘之主", "爱潜水的乌贼", "克苏鲁蒸汽朋克",
                "https://s3.test/4", "", "玄幻", "446万字", "大结局"));

        List<AggregatedHit> ranked = agg.snapshot("诡秘之主", false);
        eq(ranked.size(), 4, "非精确模式保留 4 条");
        eq(ranked.get(0).title(), "诡秘之主", "精确匹配书名必须排第 1（即使最后到达）");
        eq(ranked.get(1).title(), "诡秘之主同人", "前缀匹配排第 2");
        eq(ranked.get(0).lastChapter(), "大结局", "AggregatedHit 透传最新章节");

        List<AggregatedHit> precise = agg.snapshot("诡秘之主", true);
        eq(precise.size(), 2, "精确搜索过滤掉不包含完整关键词的杂音条目");
        eq(precise.get(0).title(), "诡秘之主", "精确搜索首位仍是精确匹配");
        eq(precise.get(1).title(), "诡秘之主同人", "精确搜索次位为包含完整关键词条目");
    }

    // ============================================================
    //  19. 性能优化验证（URI 中文编码、RSS 缓存/失效、JS 共享作用域隔离与跨调用 source KV）
    // ============================================================

    static void performanceAndCaching() {
        // 1. OnlineHttpClient.toSafeUri 中文路径编码与已编码保留
        try {
            var u1 = OnlineHttpClient.toSafeUri(
                    "https://gitee.com/lyc486/yuedu2/commits/main/订阅/洛娅橙/lyc.json?browser_history=0&page=1");
            check(u1.toASCIIString().contains("%E8%AE%A2%E9%98%85/%E6%B4%9B%E5%A8%85%E6%A9%99/lyc.json"),
                    "中文路径应按 UTF-8 正确百分号编码: " + u1);
            check(u1.getQuery().equals("browser_history=0&page=1"), "查询参数原样保留");

            var u2 = OnlineHttpClient.toSafeUri(
                    "https://raw.githubusercontent.com/Luoyacheng/yuedu/main/%E8%AE%A2%E9%98%85/lyc.json");
            eq(u2.toASCIIString(),
                    "https://raw.githubusercontent.com/Luoyacheng/yuedu/main/%E8%AE%A2%E9%98%85/lyc.json",
                    "已编码 URL 不应二次转义");
        } catch (Exception e) {
            check(false, "toSafeUri 不应抛异常: " + e);
        }

        // 2. RssFeedCache 分类/文章/正文缓存、预取去重与刷新失效
        RssFeedCache.clearAll();
        String sk = "https://cache.test";
        List<RssSource.SortEntry> sorts = List.of(
                new RssSource.SortEntry("首页", "https://cache.test/home"),
                new RssSource.SortEntry("书源", "https://cache.test/books"));
        RssFeedCache.putSorts(sk, sorts);
        eq(RssFeedCache.getSorts(sk).size(), 2, "分类缓存命中");

        check(RssFeedCache.tryBeginPrefetch(sk, "https://cache.test/books"), "首次获取预取权成功");
        check(!RssFeedCache.tryBeginPrefetch(sk, "https://cache.test/books"), "并发重复预取被去重");
        RssFeedCache.endPrefetch(sk, "https://cache.test/books");

        List<RssArticle> arts = List.of(new RssArticle(sk, "测试源", "文章一", "https://cache.test/a/1", "", "", "", ""));
        RssFeedCache.putArticles(sk, "https://cache.test/books", arts);
        eq(RssFeedCache.getArticles(sk, "https://cache.test/books").size(), 1, "文章列表缓存命中");
        check(!RssFeedCache.tryBeginPrefetch(sk, "https://cache.test/books"), "已有缓存时不再重复预取");

        RssFeedFetcher.ArticleBody body = new RssFeedFetcher.ArticleBody("正文", "<p>正文</p>", List.of());
        RssFeedCache.putBody(sk, "https://cache.test/a/1", "书源", body);
        eq(RssFeedCache.getBody(sk, "https://cache.test/a/1", "书源").text(), "正文", "正文缓存命中");

        RssFeedCache.invalidateBody(sk, "https://cache.test/a/1", "书源");
        eq(RssFeedCache.getBody(sk, "https://cache.test/a/1", "书源"), null, "单篇正文失效");

        RssFeedCache.invalidateSource(sk);
        eq(RssFeedCache.getSorts(sk), null, "整源失效清分类");
        eq(RssFeedCache.getArticles(sk, "https://cache.test/books"), null, "整源失效清文章列表");

        // 3. LegadoJsRuntime 共享密封作用域隔离 + source.put/get 跨调用持久（如 yinghua.js 缓存）
        if (LegadoJsRuntime.isAvailable()) {
            LegadoJsRuntime.EvalContext ctx1 = new LegadoJsRuntime.EvalContext(
                    "https://lyc-kv.test", "KV测试", "https://lyc-kv.test", "", "",
                    new java.util.LinkedHashMap<>(), null, null);
            String r1 = LegadoJsRuntime.evalToString(
                    "var localLeak = 'secret'; source.put('yhxyapi', 'cached-sakura-script'); localLeak;", "", ctx1);
            eq(r1, "secret", "首次 JS 执行返回局部变量");

            LegadoJsRuntime.EvalContext ctx2 = new LegadoJsRuntime.EvalContext(
                    "https://lyc-kv.test", "KV测试", "https://lyc-kv.test", "", "",
                    new java.util.LinkedHashMap<>(), null, null);
            String r2 = LegadoJsRuntime.evalToString(
                    "(typeof localLeak) + '|' + source.get('yhxyapi')", "", ctx2);
            eq(r2, "undefined|cached-sakura-script", "共享密封作用域严格隔离局部变量，同时 source.put/get 跨调用命中缓存");
        }
    }

    // ============================================================
    //  20. 失败源诊断归类与状态记录
    // ============================================================

    static void sourceDiagnosticsTest() {
        Path tmpDir = null;
        try {
            tmpDir = Files.createTempDirectory("mcphone-diag-test");
            Path logFile = tmpDir.resolve("source_failures.log");
            Path snapFile = tmpDir.resolve("source_failures.json");
            SourceDiagnostics.configureStorage(logFile, snapFile);

            var f403 = SourceDiagnostics.recordFailure("https://anti-bot.test", "防爬书源",
                    SourceDiagnostics.Stage.SEARCH,
                    new SourceDiagnostics.HttpStatusException(403, "https://anti-bot.test/s"));
            eq(f403.category(), SourceDiagnostics.Category.HTTP_ERROR, "HTTP 403 归类为 HTTP_ERROR");
            eq(f403.httpStatus(), 403, "保留 HTTP 状态码 403");
            check(f403.summary().contains("403"), "摘要包含 403 提示");

            var fTimeout = SourceDiagnostics.recordFailure("https://slow.test", "超时书源",
                    SourceDiagnostics.Stage.SEARCH,
                    new java.net.http.HttpTimeoutException("request timed out"));
            eq(fTimeout.category(), SourceDiagnostics.Category.TIMEOUT, "HttpTimeoutException 归类为 TIMEOUT");
            eq(fTimeout.summary(), "请求超时", "超时摘要准确");

            var fDns = SourceDiagnostics.recordFailure("https://dead.invalid", "死域名书源",
                    SourceDiagnostics.Stage.DETAIL,
                    new java.net.UnknownHostException("dead.invalid"));
            eq(fDns.category(), SourceDiagnostics.Category.DNS_ERROR, "UnknownHostException 归类为 DNS_ERROR");
            check(fDns.summary().contains("域名无法解析"), "DNS 错误摘要准确");

            var fSsl = SourceDiagnostics.classify("https://badcert.test", "证书异常源",
                    SourceDiagnostics.Stage.CHAPTER,
                    new javax.net.ssl.SSLHandshakeException("PKIX path building failed"));
            eq(fSsl.category(), SourceDiagnostics.Category.TLS_ERROR, "SSLHandshakeException 归类为 TLS_ERROR");

            SourceDiagnostics.logRunSummary("搜索 \"诡秘\"", 10, 2, 3);

            check(Files.isRegularFile(logFile), "独立失败日志 source_failures.log 应已创建");
            String logText = Files.readString(logFile, StandardCharsets.UTF_8);
            check(logText.contains("[SEARCH] [HTTP_ERROR:403] 防爬书源"), "日志含 403 书源记录");
            check(logText.contains("[TIMEOUT] 超时书源"), "日志含超时书源记录");
            check(logText.contains("=== 搜索 \"诡秘\" 完成"), "日志含搜索汇总行");

            eq(SourceDiagnostics.failedCount(), 3, "当前记录 3 个失败源");
            check(SourceDiagnostics.hasFailure("https://anti-bot.test"), "anti-bot.test 存在失败记录");

            // 验证 JSON 快照重新加载（模拟重启游戏）
            SourceDiagnostics.configureStorage(logFile, snapFile);
            eq(SourceDiagnostics.failedCount(), 3, "重启重加载后保留 3 个失败源快照");
            eq(SourceDiagnostics.latestOf("https://anti-bot.test").httpStatus(), 403, "快照保留 HTTP 403 状态码");

            SourceDiagnostics.recordSuccess("https://anti-bot.test");
            check(!SourceDiagnostics.hasFailure("https://anti-bot.test"), "成功后自动清除失败状态");
            eq(SourceDiagnostics.failedCount(), 2, "清除后剩余 2 个失败源");
            SourceDiagnostics.clearAll();
        } catch (Exception e) {
            check(false, "sourceDiagnosticsTest 不应抛异常: " + e);
        } finally {
            SourceDiagnostics.configureStorage(null, null);
            if (tmpDir != null) {
                try (var s = Files.list(tmpDir)) {
                    for (Path p : s.toList()) Files.deleteIfExists(p);
                } catch (Exception ignored) {}
                try { Files.deleteIfExists(tmpDir); } catch (Exception ignored) {}
            }
        }
    }

    // ============================================================
    //  21. 真实日志 6 项 Bug 修复与宽容证书模式回归测试
    // ============================================================

    static void realLogBugfixesAndLenientTls() {
        // 1. 深层未闭合畸形 HTML（4000 层）绝不触发 StackOverflowError
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 4000; i++) deep.append("<span class=\"n\">");
        deep.append("<a href=\"/book/1\">深层书名</a>");
        var deepDoc = HtmlParser.parse(deep.toString());
        List<HtmlElement> links = deepDoc.select("a");
        eq(links.size(), 1, "4000 层未闭合标签不栈溢出且能选出链接");
        eq(links.get(0).text(), "深层书名", "深层书名文本完整");

        // 2. toSafeUri 清理主机尾空格与尾部 ## fragment
        try {
            var uSpace = OnlineHttpClient.toSafeUri("https://api.wanshu.com /novel/search?kw=测试");
            eq(uSpace.getHost(), "api.wanshu.com", "主机尾空格被正确清理");
            check(uSpace.toASCIIString().startsWith("https://api.wanshu.com/novel/search"), "路径完整保留");

            var uFrag = OnlineHttpClient.toSafeUri("https://www.bz4444444.net////##s.php");
            eq(uFrag.toASCIIString(), "https://www.bz4444444.net////", "尾部 ## fragment 被安全剥离");
        } catch (Exception e) {
            check(false, "toSafeUri 清洗畸形源 URL 不应抛异常: " + e);
        }

        // 3. UrlOption 逗号后带空格/换行识别
        check(LegadoJsRuntime.findUrlOptionComma("/search.html, {\"method\": \"POST\"}") == 12,
                "兼容 ', {' 空格分隔的 UrlOption");
        check(LegadoJsRuntime.findUrlOptionComma("/search/,\n{\n  \"body\": \"k=1\"\n}") == 8,
                "兼容 ',\\n{' 换行分隔的 UrlOption");

        // 4. Legado JS 顶层 return、source.getKey() 带协议、cache.putMemory、randomUUID、HMacHex、src 别名
        if (LegadoJsRuntime.isAvailable()) {
            LegadoJsRuntime.EvalContext ctx = new LegadoJsRuntime.EvalContext(
                    "www.imaxreader.info#", "http://www.imaxreader.info#", "文墨中文",
                    "http://www.imaxreader.info#", "", "", "", "", "",
                    new java.util.LinkedHashMap<>(), null, null);
            String keyOut = LegadoJsRuntime.evalToString(
                    "return source.getKey().match(/([^\\#]+)\\#/)[1] + '/s?k=' + src;", "测试", ctx);
            eq(keyOut, "http://www.imaxreader.info/s?k=测试",
                    "顶层 return + source.getKey() 带协议 + src 别名全部正常");

            String memOut = LegadoJsRuntime.evalToString(
                    "cache.putMemory('px_tok', 'ok123'); cache.getFromMemory('px_tok') + '|' + String(java.randomUUID()).length + '|' + String(java.HMacHex('abc','HmacSHA256','key')).length;",
                    "", ctx);
            eq(memOut, "ok123|36|64", "cache.putMemory / randomUUID / HMacHex 桥接正常");
        }

        // 5. 宽容证书模式开关状态切换
        boolean orig = OnlineHttpClient.isLenientTls();
        try {
            OnlineHttpClient.setLenientTls(true);
            check(OnlineHttpClient.isLenientTls(), "宽容证书模式可开启");
            OnlineHttpClient.setLenientTls(false);
            check(!OnlineHttpClient.isLenientTls(), "宽容证书模式可关闭恢复严格校验");
        } finally {
            OnlineHttpClient.setLenientTls(orig);
        }
    }

    // ============================================================
    //  22. 二次真实日志修复：GBK 递归、分段索引/排除、@@、XPath、
    //      CSS 正则属性、org.jsoup、对称加解密与 JSON/JS 目录
    // ============================================================

    static void deepLogBugfixesAndBookDetail() {
        // 1. GBK / GB2312 / GB18030 / Big5 字符集探测不再 StackOverflowError
        byte[] gbkMeta = "<meta charset=\"gbk\"><body>测试</body>".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        java.nio.charset.Charset csGbk = OnlineHttpClient.detectCharset(gbkMeta, "text/html; charset=gb2312");
        check(csGbk != null && csGbk.name().equalsIgnoreCase("GB18030"),
                "GBK/GB2312 字符集探测应安全返回 GB18030 无栈溢出");
        java.nio.charset.Charset csBig5 = OnlineHttpClient.detectCharset(new byte[0], "text/html; charset=big5");
        check(csBig5 != null, "Big5 字符集探测应安全返回无栈溢出");

        // 2. toSafeUri 转义路径中的方括号 []
        try {
            java.net.URI u = OnlineHttpClient.toSafeUri("https://qushu123.com/e/search/[]");
            eq(u.toASCIIString(), "https://qushu123.com/e/search/%5B%5D", "路径中的 [] 自动转义");
        } catch (Exception e) {
            failures.add("toSafeUri [] 转义失败: " + e);
        }

        // 3. Legado 分段索引（a.0 / a.1 / span.3:2）与排除（!0 / !0:1:2）及 text.关键词
        String itemHtml = """
                <div class="grid">
                  <table>
                    <tr><th>表头</th></tr>
                    <tr>
                      <td class="odd"><a href="/book/373457">封面</a><a href="/book/373457">严阵以待</a><a href="/chapter/373457/2935526">最新章</a></td>
                      <td><span>甲</span><span>乙</span><span>丙</span><span>丁</span></td>
                    </tr>
                    <tr><td class="odd"><a href="/book/999">另一本</a></td></tr>
                  </table>
                  <div class="intro_line">简介内容</div>
                  <div class="Gap_size-4s Gap_dir">多类名文本</div>
                  <div class="listmain">
                    <a href="/book/1/100.htm">第一章</a>
                    <a href="/author/someone">作者页</a>
                    <a href="/toc/373457">查看目录</a>
                  </div>
                </div>
                """;
        RuleEngine.Page p = RuleEngine.Page.ofHtml(itemHtml, "http://www.zhaishuyuan8.com/");
        // a.0@href 绝不能把 3 个 <a> 拼成一个长 URL
        RuleEngine.Page firstRow = new RuleEngine.Page(p.root().select("tr").get(1), "http://www.zhaishuyuan8.com/");
        eq(RuleEngine.eval(firstRow, "a.0@href"), "http://www.zhaishuyuan8.com/book/373457",
                "a.0@href 仅返回第 0 个链接（不再拼 3 个 URL 导致 404）");
        eq(RuleEngine.eval(firstRow, "a.1@text"), "严阵以待", "a.1@text 精准命中第 1 个链接");
        eq(RuleEngine.eval(firstRow, "a.-1@text"), "最新章", "a.-1@text 精准命中最后一个链接");
        eq(RuleEngine.eval(firstRow, "span.3:1@text"), "丁\n乙", "span.3:1@text 按指定顺序选取索引");
        eq(RuleEngine.evalElements(p, "class.grid@tag.tr!0").size(), 2, "class.grid@tag.tr!0 跳过表头行");
        eq(RuleEngine.evalElements(firstRow, "tag.span!0:2").size(), 2, "tag.span!0:2 排除第 0 与第 2 项");
        eq(RuleEngine.eval(p, "text.查看目录@href"), "http://www.zhaishuyuan8.com/toc/373457",
                "text.查看目录@href 精准提取目录页链接");
        eq(RuleEngine.eval(p, "@@.intro_line@text"), "简介内容", "HTML 页上的 @@ 前缀走默认 CSS 规则");
        eq(RuleEngine.eval(p, "class.Gap_size-4s Gap_dir@text"), "多类名文本", "class.多类名简写正确转成多类选择器");
        eq(RuleEngine.eval(p, "//*[@class='intro_line']/text()"), "简介内容", "无前缀 // 自动走 XPath");
        eq(RuleEngine.evalElements(p, "@css:.listmain a[href~=/[^/]+/\\d+.htm]").size(), 1,
                "CSS [href~=regex] 支持内含 [...] 的正则匹配");

        // 4. 单花括号 {$.path} JSON 插值
        RuleEngine.Page jsonItem = RuleEngine.Page.ofJson(
                "{\"wapBookId\":12345,\"crazy_rating\":9.4,\"tag\":[\"都市\",\"爽文\"]}", "http://sma.yueyouxs.com/");
        eq(RuleEngine.eval(jsonItem, "http://sma.yueyouxs.com/b/{$.wapBookId}.html"),
                "http://sma.yueyouxs.com/b/12345.html", "单花括号 {$.wapBookId} 模板插值");
        eq(RuleEngine.eval(jsonItem, "{$.crazy_rating}分"), "9.4分", "单花括号 {$.crazy_rating} 混合字面量");

        // 5. 宽松 JSON（单引号键值）解析
        java.util.Map<String, String> opt = LegadoJsRuntime.parseHeaderMap(
                "{ 'body': '{\"bookId\":\"644021\"}', 'method': 'POST' }");
        check("POST".equals(opt.get("method"))
                && "{\"bookId\":\"644021\"}".equals(opt.get("body")),
                "宽松 JSON 解析器兼容单引号 UrlOption / Header");

        // 6. JS 沙箱：org.jsoup.Jsoup.parse、HttpResponseBridge.raw().request().url()、对称加解密
        if (LegadoJsRuntime.isAvailable()) {
            LegadoJsRuntime.EvalContext ctx = new LegadoJsRuntime.EvalContext(
                    "www.dxtxt.cc", "http://www.dxtxt.cc", "独行TXT", "http://www.dxtxt.cc",
                    "", "", "", "", "", new java.util.LinkedHashMap<>(), null, null);

            String token = LegadoJsRuntime.evalToString(
                    "org.jsoup.Jsoup.parse('<form><input name=\"_token\" value=\"tk_9981\"/></form>').select('input[name=_token]').attr('value')",
                    "", ctx);
            eq(token, "tk_9981", "org.jsoup.Jsoup.parse().select().attr() 桥接正常");

            String cryptoOut = LegadoJsRuntime.evalToString("""
                    var k = '0123456789abcdef';
                    var iv = 'fedcba9876543210';
                    var c = java.createSymmetricCrypto('AES/CBC/PKCS7Padding', k, iv);
                    var enc = c.encryptBase64('你好世界');
                    var dec = c.decryptStr(enc);
                    var desEnc = java.desEncodeToBase64String('hello', '12345678');
                    var desDec = java.desDecodeToString(desEnc, '12345678', 'DES/ECB/PKCS5Padding', null);
                    var t3Enc = java.tripleDESEncodeBase64Str('world', '123456789012345678901234');
                    var t3Dec = java.tripleDESDecodeStr(t3Enc, '123456789012345678901234', 'DESede/ECB/PKCS5Padding', null);
                    var t3Cbc = java.tripleDESEncodeBase64Str('qidian', '123456789012345678901234', 'CBC', 'PKCS5Padding', '12345678');
                    var t3CbcDec = java.tripleDESDecodeStr(t3Cbc, '123456789012345678901234', 'CBC', 'PKCS5Padding', '12345678');
                    var shaLen = String(java.digestHex('abc', 'SHA-256')).length;
                    dec + '|' + desDec + '|' + t3Dec + '|' + t3CbcDec + '|' + shaLen;
                    """, "", ctx);
            eq(cryptoOut, "你好世界|hello|world|qidian|64", "AES(PKCS7)/DES/3DES(含5参CBC)/SHA256 对称加解密桥接正常");

            // HttpResponseBridge.raw().request().url()
            LegadoJsRuntime.HttpResponseBridge respBridge = new LegadoJsRuntime.HttpResponseBridge(
                    200, "https://m.bqg9.xyz/", "<html></html>");
            eq(respBridge.raw().request().url(), "https://m.bqg9.xyz/",
                    "HttpResponseBridge.raw().request().url() 返回最终重定向地址");
        }

        // 7. JSON 目录解析（爱下电子 POST chapterUrl 风格）与脏 URL 清洗
        String apiSourceJson = """
                {
                  "bookSourceName": "爱下测试",
                  "bookSourceUrl": "https://apiv2hans.aixdzs.com",
                  "searchUrl": "https://apiv2hans.aixdzs.com/search?k={{key}}",
                  "ruleToc": {
                    "chapterList": "$.data.chapterList[*]",
                    "chapterName": "$.title",
                    "chapterUrl": "{{source.getKey()}}/chapter/content,{\\"body\\":'{\\"chapterId\\":{{$.chapterId}}}',\\"method\\":\\"POST\\"}"
                  },
                  "ruleContent": {
                    "content": "$.data.content"
                  }
                }
                """;
        LegadoSource apiSrc = LegadoSource.parse(apiSourceJson).source();
        check(apiSrc != null, "爱下测试书源应成功解析");
        RuleEngine.Page tocJson = RuleEngine.Page.ofJson(
                "{\"data\":{\"chapterList\":[{\"chapterId\":101,\"title\":\"第一章 开端\"},{\"chapterId\":102,\"title\":\"第二章 转折\"}]}}",
                "https://apiv2hans.aixdzs.com/catalog");
        LegadoJsRuntime.EvalContext tocCtx = LegadoJsRuntime.isAvailable()
                ? new LegadoJsRuntime.EvalContext(apiSrc.sourceKey(), apiSrc.url(), apiSrc.name(),
                        "https://apiv2hans.aixdzs.com/catalog", "", "", "", "", "",
                        new java.util.LinkedHashMap<>(), null, null)
                : null;
        List<OnlineBook.Chapter> jsonChapters = OnlineBook.parseChapters(apiSrc, tocJson,
                "https://apiv2hans.aixdzs.com/catalog", tocCtx);
        eq(jsonChapters.size(), 2, "JSON 目录规则正确解析章节列表");
        if (jsonChapters.size() == 2) {
            eq(jsonChapters.get(0).title(), "第一章 开端", "JSON 目录章节名提取正确");
            check(jsonChapters.get(0).url().startsWith("https://apiv2hans.aixdzs.com/chapter/content,{")
                    && jsonChapters.get(0).url().contains("101"),
                    "JSON 目录章节地址保留 POST UrlOption 且插值正确");
        }
        // 8. ruleBookInfo.init、CSS 切片 [0:2]/[:-1] 与无 $ 前缀 JSONPath (data.list[*])
        RuleEngine.Page detailJson = RuleEngine.Page.ofJson(
                "{\"data\":{\"book\":{\"bookId\":\"644021\",\"title\":\"严阵以待\"}}}",
                "https://apiv2hans.aixdzs.com/book/detail");
        RuleEngine.Page initPage = OnlineBook.applyBookInfoInit(detailJson, "$.data.book", tocCtx,
                "https://apiv2hans.aixdzs.com/book/detail");
        eq(RuleEngine.eval(initPage, "$.bookId"), "644021", "ruleBookInfo.init 正确定位 $.data.book 子对象");

        eq(RuleEngine.evalElements(firstRow, "span[0:2]").size(), 2, "CSS 切片 span[0:2] 取前 2 项");
        eq(RuleEngine.evalElements(firstRow, "span[:-1]").size(), 3, "CSS 负向切片 span[:-1] 去掉末项");
        RuleEngine.Page bareJson = RuleEngine.Page.ofJson(
                "{\"data\":{\"list\":[{\"name\":\"A\"},{\"name\":\"B\"}]}}", "https://api.test/");
        eq(RuleEngine.evalList(bareJson, "data.list[*]", null).size(), 2, "JSON 页省略 $ 的 data.list[*] 正确匹配");
    }

    // ============================================================
    //  23. 子域共享 CookieJar、concurrentRate 限速与 loginUrl 解析
    // ============================================================

    static void cookiesAndRateLimiterTest() {
        // 1. 子域共享 Cookie 合并（精确主机覆盖同名键，保留父域键）
        OnlineHttpClient.removeCookie("https://cookie-demo.example");
        OnlineHttpClient.removeCookie("https://api.cookie-demo.example");
        OnlineHttpClient.setCookie("https://cookie-demo.example", "sid=parent; theme=night");
        OnlineHttpClient.setCookie("https://api.cookie-demo.example", "sid=child; tok=abc");
        String resolved = OnlineHttpClient.getCookie("https://api.cookie-demo.example/v1/search");
        check(resolved.contains("theme=night") && resolved.contains("sid=child") && resolved.contains("tok=abc"),
                "子域 Cookie 自动继承父域并允许精确主机覆盖同名项");
        OnlineHttpClient.removeCookie("https://cookie-demo.example");
        OnlineHttpClient.removeCookie("https://api.cookie-demo.example");

        // 2. concurrentRate 解析与按源节流
        com.mcphone.addon.onlinereader.data.SourceRateLimiter.clearForTest();
        var s1 = com.mcphone.addon.onlinereader.data.SourceRateLimiter.parse("1000");
        eq(s1.permits(), 1, "单数字 concurrentRate 解析为 1 次/窗口");
        eq(s1.windowMs(), 1000L, "单数字 concurrentRate 窗口为 1000ms");
        var s2 = com.mcphone.addon.onlinereader.data.SourceRateLimiter.parse("5/2000");
        eq(s2.permits(), 5, "分数 concurrentRate 解析次数");
        eq(s2.windowMs(), 2000L, "分数 concurrentRate 解析窗口");
        check(com.mcphone.addon.onlinereader.data.SourceRateLimiter.parse("").isUnlimited(), "空限速为不限制");
        check(com.mcphone.addon.onlinereader.data.SourceRateLimiter.parse("bad").isUnlimited(), "非法限速安全回退不限制");

        long w1 = com.mcphone.addon.onlinereader.data.SourceRateLimiter.acquire("rate-test.example", "40", 200L);
        long w2 = com.mcphone.addon.onlinereader.data.SourceRateLimiter.acquire("rate-test.example", "40", 200L);
        eq(w1, 0L, "同源首次请求零等待");
        check(w2 > 0L && w2 <= 45L, "同源紧邻第二次请求按 concurrentRate 限流等待");
        long capped = com.mcphone.addon.onlinereader.data.SourceRateLimiter.acquire("rate-cap.example", "60000", 20L);
        eq(capped, 0L, "大窗口首次请求零等待");
        long capped2 = com.mcphone.addon.onlinereader.data.SourceRateLimiter.acquire("rate-cap.example", "60000", 20L);
        check(capped2 <= 20L && capped2 > 0L, "超长 concurrentRate 受 maxWaitMs 上限保护不卡死");
        com.mcphone.addon.onlinereader.data.SourceRateLimiter.clearForTest();

        // 3. LegadoSource 解析 concurrentRate 与 loginUrl
        String srcJson = """
                {
                  "bookSourceName": "限速登录源",
                  "bookSourceUrl": "https://login.example.com",
                  "concurrentRate": "2/1000",
                  "loginUrl": "https://login.example.com/signin",
                  "searchUrl": "https://login.example.com/s?k={{key}}"
                }
                """;
        LegadoSource parsed = LegadoSource.parse(srcJson).source();
        check(parsed != null, "含 concurrentRate 与 loginUrl 的书源解析成功");
        if (parsed != null) {
            eq(parsed.concurrentRate(), "2/1000", "concurrentRate 解析正确");
            eq(parsed.loginUrl(), "https://login.example.com/signin", "loginUrl 解析正确");
        }

        // 4. 多源封面候选去重与顺序兜底
        List<com.mcphone.addon.onlinereader.data.BookOrigin> origins = List.of(
                new com.mcphone.addon.onlinereader.data.BookOrigin("s1", "源1", "https://s1.test/b/1", "https://img.test/a.jpg"),
                new com.mcphone.addon.onlinereader.data.BookOrigin("s2", "源2", "https://s2.test/b/2", ""),
                new com.mcphone.addon.onlinereader.data.BookOrigin("s3", "源3", "https://s3.test/b/3", "https://img.test/b.jpg"),
                new com.mcphone.addon.onlinereader.data.BookOrigin("s4", "源4", "https://s4.test/b/4", "https://img.test/c.jpg")
        );
        var cands = com.mcphone.addon.onlinereader.data.CoverStore.collectCandidates(
                "https://img.test/a.jpg", "https://s1.test/b/1", origins, 2);
        eq(cands.size(), 2, "候选封面按上限截断并去重");
        eq(cands.get(0).url(), "https://img.test/a.jpg", "首选封面排在首位");
        eq(cands.get(1).url(), "https://img.test/b.jpg", "跳过空封面并收录下一个备用源封面");
        eq(cands.get(1).referer(), "https://s3.test/b/3", "备用封面携带各自来源的 Referer");

        // 5. 虚拟协议 Referer 过滤（mod://、fanqie://）与 403 无 Referer 自动重试
        eq(OnlineHttpClient.normalizeHttpReferer("fanqie://book/7472169273415191577"), "",
                "自定义协议 fanqie:// 不得作为 HTTP Referer");
        eq(OnlineHttpClient.normalizeHttpReferer("mod://fanqie:app"), "",
                "模组源协议 mod:// 不得作为 HTTP Referer");
        eq(OnlineHttpClient.normalizeHttpReferer("https://example.com/book/1"), "https://example.com/book/1",
                "合法 https:// Referer 正常保留");
        var modCands = com.mcphone.addon.onlinereader.data.CoverStore.collectCandidates(
                "https://img.test/fq.jpg", "fanqie://book/123",
                List.of(new com.mcphone.addon.onlinereader.data.BookOrigin(
                        "mod://fanqie:app", "番茄", "fanqie://book/123", "https://img.test/fq2.jpg")),
                4);
        eq(modCands.size(), 2, "模组源封面候选正常收录");
        eq(modCands.get(0).referer(), "", "模组源首选封面的非 HTTP Referer 被清空");
        eq(modCands.get(1).referer(), "", "模组源备用封面的非 HTTP Referer 被清空");

        try {
            com.sun.net.httpserver.HttpServer srv = com.sun.net.httpserver.HttpServer.create(
                    new java.net.InetSocketAddress("127.0.0.1", 0), 0);
            try {
                java.util.List<String> seenRefs = java.util.Collections.synchronizedList(new ArrayList<>());
                srv.createContext("/strict-scheme", ex -> {
                    String ref = ex.getRequestHeaders().getFirst("Referer");
                    seenRefs.add(ref == null ? "<none>" : ref);
                    if (ref != null && !ref.startsWith("http://") && !ref.startsWith("https://")) {
                        ex.sendResponseHeaders(403, -1);
                    } else {
                        byte[] ok = new byte[]{1, 2, 3, 4};
                        ex.sendResponseHeaders(200, ok.length);
                        ex.getResponseBody().write(ok);
                    }
                    ex.close();
                });
                srv.createContext("/no-referer-only", ex -> {
                    String ref = ex.getRequestHeaders().getFirst("Referer");
                    if (ref != null && !ref.isEmpty()) {
                        ex.sendResponseHeaders(403, -1);
                    } else {
                        byte[] ok = new byte[]{9, 8, 7};
                        ex.sendResponseHeaders(200, ok.length);
                        ex.getResponseBody().write(ok);
                    }
                    ex.close();
                });
                srv.start();
                int port = srv.getAddress().getPort();
                byte[] r1 = OnlineHttpClient.getBytes(
                        "http://127.0.0.1:" + port + "/strict-scheme", "fanqie://book/999", null, 1024);
                eq(r1.length, 4, "传入 fanqie:// Referer 时自动过滤并成功获取封面");
                check(!seenRefs.isEmpty() && !seenRefs.get(0).startsWith("fanqie://"),
                        "服务端绝不收到非法的 fanqie:// Referer");

                byte[] r2 = OnlineHttpClient.getBytes(
                        "http://127.0.0.1:" + port + "/no-referer-only", "https://novel.example/1", null, 1024);
                eq(r2.length, 3, "CDN 因 Referer 返回 403 时自动无 Referer 重试成功");
            } finally {
                srv.stop(0);
            }
        } catch (Exception e) {
            check(false, "封面 Referer 回归测试不应抛异常: " + e);
        }
    }

    // ============================================================
    //  24. Rhino RegExpProxy、安全 Packages 垫片、@js 前置模板与后置 ##、
    //      @JSon 大小写/过滤谓词与分段纯字面量回归测试
    // ============================================================

    static void rhinoRegExpAndRuleTemplateFixes() {
        // 1. 书海阁子风格：{{@@...}} 前置模板 + @js: + java.toNumChapter + 末行顶格 ## 替换
        String shgHtml = "<dl><a href=\"/1\">旧章</a><a href=\"/2\">第一百二十三章归来</a><span>2026-12-13</span></dl>";
        RuleEngine.Page shgPage = new RuleEngine.Page(HtmlParser.parse(shgHtml).select("dl").get(0), "https://www.shuhaige.net");
        LegadoJsRuntime.EvalContext jsCtx = LegadoJsRuntime.EvalContext.simple("https://www.shuhaige.net");
        String shgRule = """
                {{@@a.-1@text}}･{{@@span.-1@text}}
                @js:result.replace(/第([零一二三四五六七八九十百千]+)章/g, java.toNumChapter(result))
                ##(章)([^\\s･]+)(･)##$1 $2 $3""";
        if (LegadoJsRuntime.isAvailable()) {
            String shgOut = RuleEngine.eval(shgPage, shgRule, jsCtx);
            check(shgOut.contains("第123章 归来") && shgOut.contains("2026-12-13"),
                    "书海阁子 {{@@...}} + @js: + java.toNumChapter + 末行 ## 替换完整可用，实际: " + shgOut);

            // 2. Packages.javax.crypto.Cipher AES-GCM + Base64 + java.lang.String + MessageDigest + TextUtils
            String cryptoShimOut = LegadoJsRuntime.evalToString("""
                    var keyB = Packages.java.util.Base64.getDecoder().decode('MDEyMzQ1Njc4OWFiY2RlZg==');
                    var ivB = Packages.java.util.Base64.getDecoder().decode('MTIzNDU2Nzg5MDEy');
                    var enc = Packages.javax.crypto.Cipher.getInstance('AES/GCM/NoPadding');
                    var ks = new Packages.javax.crypto.spec.SecretKeySpec(keyB, 'AES');
                    var spec = new Packages.javax.crypto.spec.GCMParameterSpec(128, ivB);
                    enc.init(1, ks, spec);
                    var ct = enc.doFinal(new Packages.java.lang.String('hello-番茄').getBytes('UTF-8'));
                    var b64 = Packages.java.util.Base64.getEncoder().encodeToString(ct);
                    var dec = Packages.javax.crypto.Cipher.getInstance('AES/GCM/NoPadding');
                    dec.init(2, ks, spec);
                    var plain = String(new Packages.java.lang.String(dec.doFinal(Packages.android.util.Base64.decode(b64, 0)), 'UTF-8'));
                    var md = Packages.java.security.MessageDigest.getInstance('MD5').digest(new Packages.java.lang.String('abc').getBytes('UTF-8'));
                    var emptyChk = Packages.android.text.TextUtils.isEmpty('') + ':' + Packages.android.text.TextUtils.isEmpty('x');
                    var rxChk = 'abc中文123'.match(/[^\\x00-\\xff]+/g).join('');
                    plain + '|' + md.length + '|' + emptyChk + '|' + rxChk;
                    """, "", jsCtx);
            eq(cryptoShimOut, "hello-番茄|16|true:false|中文",
                    "Packages AES-GCM / Base64 / String / MessageDigest / TextUtils / RegExp 全部正常");

            // 3. 多线程连续 RegExp 求值稳定
            String rx2 = LegadoJsRuntime.evalToString("new RegExp('\\\\d+').exec('id=42')[0]", "", jsCtx);
            eq(rx2, "42", "后续共享作用域 eval 中 new RegExp 稳定可用");
        }

        // 4. @JSon: 大小写不敏感 + JSONPath [?(@.novelName)] 过滤谓词
        RuleEngine.Page jPage = RuleEngine.Page.ofJson(
                "[{\"id\":1,\"novelName\":\"剑来\"},{\"id\":2,\"ad\":\"推广\"},{\"id\":3,\"novelName\":\"间客\"}]",
                "https://api.test/");
        eq(RuleEngine.evalList(jPage, "@JSon:$.*[?(@.novelName)]", null).size(), 2,
                "@JSon:$.*[?(@.novelName)] 大小写不敏感且正确过滤含 novelName 的元素");
        eq(RuleEngine.eval(jPage, "@JSon:$.*[?(@.novelName=='间客')].id"), "3",
                "JSONPath 等值过滤谓词正确命中");

        // 5. || 与 && 分段中的中文/Emoji 纯字面量不再误判为无效 CSS 选择器
        RuleEngine.Page tagPage = RuleEngine.Page.ofHtml("<div><span class=\"t\">玄幻</span></div>", "https://t.test/");
        eq(RuleEngine.eval(tagPage, ".missing@text||末世"), "末世", "|| 兜底中文字面量直接返回");
        eq(RuleEngine.eval(tagPage, "🔖标签：&&.t@text"), "🔖标签：玄幻", "&& 中的 Emoji 字面量正常拼接");

        // 6. 书架简介持久化（BookStore.saveMeta/updateIntro/loadMeta）与 HTML 换行清洗
        eq(OnlineBook.cleanIntroText("<p>第一行<br/>第二行&nbsp;测试</p><p>第三行</p>"),
                "第一行\n第二行 测试\n第三行", "简介 HTML 换行与实体清洗正确");
        Path introTmp = null;
        try {
            introTmp = Files.createTempDirectory("mcphone-intro-meta");
            BookStore.saveMeta(introTmp, "https://b.test/1", "明日方舟：剧情小说", "", "淬墨", "s1", List.of(), "行走于泰拉大地上的故事");
            BookStore.BookMeta loaded = BookStore.loadMeta(introTmp);
            eq(loaded.intro(), "行走于泰拉大地上的故事", "saveMeta/loadMeta 正确持久化书籍简介");
            BookStore.saveMeta(introTmp, "https://b.test/1", "明日方舟：剧情小说", "https://img.test/c.jpg", "淬墨", "s1", List.of());
            eq(BookStore.loadMeta(introTmp).intro(), "行走于泰拉大地上的故事", "后续空简介 saveMeta 自动保留已有简介");
            BookStore.updateIntro(introTmp, "更新后的完整简介");
            eq(BookStore.loadMeta(introTmp).intro(), "更新后的完整简介", "updateIntro 正确刷新简介");
        } catch (Exception e) {
            check(false, "书架简介持久化测试不应抛异常: " + e);
        } finally {
            if (introTmp != null) BookStore.deleteBook(introTmp);
        }

        // 7. 正版登录型书源：LegadoSource.loginUi / SourceAuthStore 持久化 / java.startBrowserAwait 回调
        String fanqieLike = """
                {
                  "bookSourceName": "番茄测试",
                  "bookSourceUrl": "https://fanqienovel.com",
                  "searchUrl": "https://fanqienovel.com/s?q={{key}}",
                  "loginUrl": "function login(){java.toast('ok');} function webLogin(){java.startBrowserAwait('https://fanqienovel.com/main/writer/login','登录番茄');}",
                  "loginUi": "[{\\"name\\":\\"状态\\",\\"type\\":\\"select\\",\\"chars\\":[\\"全部\\",\\"已完结\\"],\\"default\\":\\"全部\\"},{\\"name\\":\\"网页登录\\",\\"type\\":\\"button\\",\\"action\\":\\"webLogin()\\"}]"
                }
                """;
        LegadoSource fqSrc = LegadoSource.parse(fanqieLike).source();
        check(fqSrc != null && fqSrc.hasLoginSupport() && !fqSrc.hasLoginUrlHttp() && fqSrc.loginUi().contains("webLogin"),
                "LegadoSource 正确解析 loginUi 与 JS 型 loginUrl");

        Path authTmp = null;
        try {
            authTmp = Files.createTempDirectory("mcphone-auth-test");
            Path authFile = authTmp.resolve("source_auth.json");
            com.mcphone.addon.onlinereader.data.SourceAuthStore.configureStorage(authFile);
            com.mcphone.addon.onlinereader.data.SourceAuthStore.putLoginInfo("fanqienovel.com", "{\"状态\":\"已完结\"}");
            com.mcphone.addon.onlinereader.data.SourceAuthStore.putLoginHeader("fanqienovel.com", "{\"Authorization\":\"Bearer test-tok\"}");
            com.mcphone.addon.onlinereader.data.SourceAuthStore.setVariable("fanqienovel.com", "v1");

            // 重新从磁盘加载验证持久化
            com.mcphone.addon.onlinereader.data.SourceAuthStore.configureStorage(authFile);
            eq(com.mcphone.addon.onlinereader.data.SourceAuthStore.getLoginInfoMap("fanqienovel.com").get("状态"), "已完结",
                    "SourceAuthStore 持久化 loginInfo 并支持 Map 读取");
            eq(com.mcphone.addon.onlinereader.data.SourceAuthStore.getLoginHeaderMap("fanqienovel.com").get("Authorization"),
                    "Bearer test-tok", "SourceAuthStore 持久化 loginHeader");
            eq(com.mcphone.addon.onlinereader.data.SourceAuthStore.getVariable("fanqienovel.com"), "v1",
                    "SourceAuthStore 持久化 variable");

            if (LegadoJsRuntime.isAvailable() && fqSrc != null) {
                String[] opened = new String[2];
                LegadoJsRuntime.EvalContext loginCtx = new LegadoJsRuntime.EvalContext(
                        fqSrc.sourceKey(), fqSrc.url(), fqSrc.name(), fqSrc.url(),
                        "", "", "", "", "", new java.util.LinkedHashMap<>(),
                        com.mcphone.addon.onlinereader.data.SourceAuthStore.VARIABLE_STORE,
                        null,
                        (u, t) -> { opened[0] = u; opened[1] = t; });
                LegadoJsRuntime.eval(fqSrc.loginUrl() + "\nwebLogin();", "", loginCtx);
                eq(opened[0], "https://fanqienovel.com/main/writer/login",
                        "番茄 webLogin() 通过 java.startBrowserAwait 触发内置登录浏览器");
                eq(opened[1], "登录番茄", "java.startBrowserAwait 透传自定义登录标题");

                String authFromJs = LegadoJsRuntime.evalToString(
                        "source.getLoginInfoMap().get('状态') + '|' + source.getLoginHeaderMap().get('Authorization')",
                        "", loginCtx);
                eq(authFromJs, "已完结|Bearer test-tok", "JS source.getLoginInfoMap/getLoginHeaderMap 读取持久化登录数据");
            }
        } catch (Exception e) {
            check(false, "正版登录持久化测试不应抛异常: " + e);
        } finally {
            com.mcphone.addon.onlinereader.data.SourceAuthStore.configureStorage(null);
            if (authTmp != null) BookStore.deleteBook(authTmp);
        }
    }

    // ============================================================
    //  25. 发现书城、离线缓存统计、书签持久化与双页偏好测试
    // ============================================================

    static void exploreCacheBookmarksAndSpreadTest() {
        // 1. LegadoSource 解析 exploreUrl / ruleExplore / enabledExplore
        String exploreTextSrcJson = """
                {
                  "bookSourceName": "书城测试站",
                  "bookSourceUrl": "https://store.test",
                  "searchUrl": "https://store.test/s?q={{key}}",
                  "exploreUrl": "—— 热门榜单 ——::\\n玄幻榜::/rank/xh?p={{page}}&&都市榜::/rank/ds?p={{page}}\\n完本精选::/rank/end?p={{page}}",
                  "ruleSearch": {
                    "bookList": "class.item",
                    "name": "class.t@text",
                    "author": "class.a@text",
                    "bookUrl": "tag.a@href"
                  },
                  "ruleExplore": {
                    "bookList": "class.rank-item"
                  }
                }
                """;
        LegadoSource exSrc = LegadoSource.parse(exploreTextSrcJson).source();
        check(exSrc != null && exSrc.hasExplore(), "应识别含 exploreUrl 的启用书源");
        var textCats = com.mcphone.addon.onlinereader.data.OnlineExplore.parseCategories(exSrc);
        eq(textCats.size(), 4, "文本格式 exploreUrl 应解析出 1 个分组标题 + 3 个可抓取分类");
        check(textCats.get(0).header(), "空 URL 条目应标记为分组标题 header");
        eq(textCats.get(1).title(), "玄幻榜", "&& 同行拆分第 1 项标题正确");
        eq(textCats.get(1).url(), "/rank/xh?p={{page}}", "&& 同行拆分第 1 项 URL 保留参数");
        eq(textCats.get(2).title(), "都市榜", "&& 同行拆分第 2 项标题正确");
        eq(com.mcphone.addon.onlinereader.data.OnlineExplore.firstFetchable(textCats).title(), "玄幻榜",
                "firstFetchable 自动跳过纯标题分组");

        // 2. ruleExplore 留空字段回退 ruleSearch
        String rankHtml = "<div class=\"rank-item\"><a href=\"/b/101\"><span class=\"t\">剑来</span></a><span class=\"a\">烽火戏诸侯</span></div>";
        var exHits = com.mcphone.addon.onlinereader.data.OnlineExplore.parseResponse(
                exSrc, rankHtml, "https://store.test/rank/xh?p=1", 1);
        eq(exHits.size(), 1, "发现响应使用 ruleExplore.bookList 解析出 1 本书");
        eq(exHits.get(0).title(), "剑来", "ruleExplore.name 留空时自动回退 ruleSearch.name");
        eq(exHits.get(0).detailUrl(), "https://store.test/b/101", "ruleExplore.bookUrl 留空时自动回退 ruleSearch.bookUrl");

        // 3. JSON 数组与 @js: 动态 exploreUrl
        String exploreJsonSrc = """
                {
                  "bookSourceName": "JSON书城",
                  "bookSourceUrl": "https://jstore.test",
                  "exploreUrl": "[{\\"title\\":\\"男生榜\\",\\"url\\":\\"\\"},{\\"title\\":\\"热读榜\\",\\"url\\":\\"https://jstore.test/hot?page={{page}}\\"}]"
                }
                """;
        LegadoSource jEx = LegadoSource.parse(exploreJsonSrc).source();
        var jCats = com.mcphone.addon.onlinereader.data.OnlineExplore.parseCategories(jEx);
        eq(jCats.size(), 2, "JSON 数组 exploreUrl 解析出 2 项");
        check(jCats.get(0).header() && !jCats.get(1).header(), "JSON 数组正确区分标题与可抓分类");

        if (LegadoJsRuntime.isAvailable()) {
            String exploreJsSrc = """
                    {
                      "bookSourceName": "JS书城",
                      "bookSourceUrl": "https://jsstore.test",
                      "exploreUrl": "@js:JSON.stringify([{title:'巅峰榜',url:'https://jsstore.test/top/{{page}}'},{title:'新书榜',url:'https://jsstore.test/new/{{page}}'}])"
                    }
                    """;
            LegadoSource jsEx = LegadoSource.parse(exploreJsSrc).source();
            var jsCats = com.mcphone.addon.onlinereader.data.OnlineExplore.parseCategories(jsEx);
            eq(jsCats.size(), 2, "@js: 动态 exploreUrl 正确生成 2 个榜单");
            eq(jsCats.get(0).title(), "巅峰榜", "@js: 动态榜单首项标题正确");
        }

        // 4. BookmarkStore 持久化、切换、范围查询与删除
        Path tmp = null;
        try {
            tmp = Files.createTempDirectory("mcphone-upgrade-test");
            Path bmFile = tmp.resolve("bookmarks.json");
            com.mcphone.addon.onlinereader.data.BookmarkStore.configureStorage(bmFile);

            check(com.mcphone.addon.onlinereader.data.BookmarkStore.toggle("bk1", 3, 2, "第四章 风起", "夜色深沉，山雨欲来。"),
                    "首次 toggle 添加书签返回 true");
            check(com.mcphone.addon.onlinereader.data.BookmarkStore.hasBookmark("bk1", 3, 2), "精确页码命中书签");
            check(com.mcphone.addon.onlinereader.data.BookmarkStore.hasBookmarkInRange("bk1", 3, 2, 3), "双页范围命中书签");
            check(!com.mcphone.addon.onlinereader.data.BookmarkStore.hasBookmarkInRange("bk1", 3, 4, 5), "其他双页范围不误命中");

            // 重新加载磁盘验证持久化
            com.mcphone.addon.onlinereader.data.BookmarkStore.configureStorage(bmFile);
            var bms = com.mcphone.addon.onlinereader.data.BookmarkStore.list("bk1");
            eq(bms.size(), 1, "重启重载后保留 1 条书签");
            eq(bms.get(0).chapterTitle(), "第四章 风起", "书签章节标题持久化正确");
            check(!com.mcphone.addon.onlinereader.data.BookmarkStore.toggle("bk1", 3, 2, "第四章 风起", ""),
                    "同位置再次 toggle 应移除并返回 false");
            eq(com.mcphone.addon.onlinereader.data.BookmarkStore.list("bk1").size(), 0, "移除后书签列表为空");

            // 5. OfflineCacheManager 已缓存章节计数（按源隔离目录）
            Path bookDir = tmp.resolve("srcHash").resolve("bookHash");
            OnlineBook.saveChapter(bookDir, "srcA", 0, "第一章正文");
            OnlineBook.saveChapter(bookDir, "srcA", 2, "第三章正文");
            OnlineBook.saveChapter(bookDir, "srcB", 1, "另一源正文");
            eq(com.mcphone.addon.onlinereader.data.OfflineCacheManager.countCachedChapters(bookDir, "srcA", 10), 2,
                    "按书源精确统计已缓存章节数（不串其他源）");
            eq(com.mcphone.addon.onlinereader.data.OfflineCacheManager.countCachedChapters(bookDir, "srcB", 10), 1,
                    "另一书源独立统计为 1 章");

            // 6. ReaderPrefs twoPageSpread 持久化
            Path prefsFile = tmp.resolve("reader-prefs.json");
            com.mcphone.addon.onlinereader.data.ReaderPrefs.configureStorage(prefsFile);
            check(!com.mcphone.addon.onlinereader.data.ReaderPrefs.isTwoPageSpread(), "双页模式默认关闭");
            com.mcphone.addon.onlinereader.data.ReaderPrefs.setTwoPageSpread(true);
            com.mcphone.addon.onlinereader.data.ReaderPrefs.configureStorage(prefsFile);
            check(com.mcphone.addon.onlinereader.data.ReaderPrefs.isTwoPageSpread(), "双页模式重启重载保持开启");
        } catch (Exception e) {
            check(false, "升级功能测试不应抛异常: " + e);
        } finally {
            com.mcphone.addon.onlinereader.data.BookmarkStore.configureStorage(null);
            com.mcphone.addon.onlinereader.data.ReaderPrefs.configureStorage(null);
            if (tmp != null) BookStore.deleteBook(tmp);
        }
    }

    // ============================================================
    //  26. 第三方模组书源扩展 API（ModBookSource / Registry / 全管线接入）
    // ============================================================

    static void modBookSourceApiTest() {
        Path tmp = null;
        try {
            tmp = Files.createTempDirectory("mcphone-mod-api-test");
            Path stateFile = tmp.resolve("mod_sources.json");
            Path authFile = tmp.resolve("source_auth.json");
            com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.clearForTest();
            com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.configureStorage(stateFile);
            com.mcphone.addon.onlinereader.data.SourceAuthStore.configureStorage(authFile);

            String[] capturedToken = new String[1];
            com.mcphone.addon.onlinereader.api.ModBookSource demo = new com.mcphone.addon.onlinereader.api.ModBookSource() {
                @Override public String id() { return "demo_addon:library"; }
                @Override public String name() { return "示例扩展书库"; }
                @Override public String group() { return "Mod, 私有书库"; }
                @Override public String description() { return "用于单元测试的模组书源"; }
                @Override public boolean supportsExplore() { return true; }
                @Override public boolean supportsLogin() { return true; }
                @Override public boolean isLoggedIn() { return capturedToken[0] != null && !capturedToken[0].isBlank(); }

                @Override
                public List<BookEntry> search(String keyword, int pageIndex) {
                    if (pageIndex > 0) return List.of();
                    return List.of(new BookEntry("demo://book/1", keyword + "物语", "模组作者",
                            "扩展源简介", "https://img.test/m1.jpg", "奇幻", "50万字", "第10章"));
                }

                @Override
                public List<ExploreCategory> exploreCategories() {
                    return List.of(ExploreCategory.header("精选"), ExploreCategory.of("hot", "热榜"));
                }

                @Override
                public List<BookEntry> explore(ExploreCategory category, int pageIndex) {
                    if (!"hot".equals(category.id()) || pageIndex > 0) return List.of();
                    return List.of(new BookEntry("demo://book/2", "热榜小说", "榜一作者", "榜单简介", ""));
                }

                @Override
                public BookDetail fetchDetail(String bookUrl) {
                    return new BookDetail(bookUrl, "冒险物语", "模组作者", "完整扩展简介", "",
                            List.of(new ChapterEntry("第一章 启程", "demo://ch/1"),
                                    new ChapterEntry("第二章 旅途", "demo://ch/2")));
                }

                @Override
                public String fetchChapter(String chapterUrl) {
                    return "  第一段内容  \n\n  第二段内容  ";
                }

                @Override
                public void onLoginUpdated(java.util.Map<String, String> loginInfo, java.util.Map<String, String> loginHeaders) {
                    capturedToken[0] = loginHeaders.getOrDefault("Authorization", "");
                }
            };

            com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.register(demo);
            String key = com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.sourceKeyOf("demo_addon:library");
            eq(key, "mod://demo_addon:library", "模组书源键采用 mod:// 前缀归一化");

            LegadoSource adapter = com.mcphone.addon.onlinereader.data.OnlineSourceLibrary.byKey(key);
            check(adapter != null && adapter.isModSource() && adapter.hasExplore() && adapter.hasLoginSupport(),
                    "OnlineSourceLibrary.byKey 正确返回模组书源适配器");

            // 搜索管线直调
            List<OnlineSearch.Hit> hits = OnlineSearch.searchOne(adapter, "冒险", 0);
            eq(hits.size(), 1, "OnlineSearch.searchOne 正确路由至 ModBookSource.search");
            eq(hits.get(0).title(), "冒险物语", "模组搜索返回书名正确");
            eq(hits.get(0).sourceKey(), key, "模组搜索命中携带 mod:// sourceKey");

            // 发现书城管线直调
            var cats = com.mcphone.addon.onlinereader.data.OnlineExplore.parseCategories(adapter);
            eq(cats.size(), 2, "OnlineExplore.parseCategories 读取模组书源分类");
            var exHits = com.mcphone.addon.onlinereader.data.OnlineExplore.fetchPage(adapter, cats.get(1), 0);
            eq(exHits.size(), 1, "OnlineExplore.fetchPage 正确路由至 ModBookSource.explore");
            eq(exHits.get(0).title(), "热榜小说", "模组发现页返回书籍正确");

            // 详情与正文管线直调
            Path bookDir = tmp.resolve("books").resolve("b1");
            OnlineBook.Opened opened = OnlineBook.openDetail(adapter, "demo://book/1", null, "", "", List.of(), bookDir);
            eq(opened.chapterCount(), 2, "OnlineBook.openDetail 正确拉取模组目录");
            eq(opened.intro(), "完整扩展简介", "模组详情简介正确保留");
            String chapterText = OnlineBook.fetchChapter(adapter, opened.chapter(0));
            eq(chapterText, "第一段内容\n第二段内容", "OnlineBook.fetchChapter 正确拉取并规范化段落");

            // 启用/停用持久化与不可删除保护
            check(com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.isEnabled(key), "模组书源默认启用");
            check(com.mcphone.addon.onlinereader.data.OnlineSourceLibrary.setEnabled(key, false), "可通过书源库停用模组书源");
            com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.configureStorage(stateFile);
            check(!com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.isEnabled(key), "重启重加载后保持停用状态");
            check(!com.mcphone.addon.onlinereader.data.OnlineSourceLibrary.remove(key), "模组书源不可被删除");

            // 登录态回调与状态检测
            com.mcphone.addon.onlinereader.data.SourceAuthStore.putLoginHeader(key, "{\"Authorization\":\"Bearer demo123\"}");
            eq(capturedToken[0], "Bearer demo123", "SourceAuthStore 变更时自动通知 ModBookSource.onLoginUpdated");
            check(com.mcphone.addon.onlinereader.data.SourceAuthStore.hasSession(key, adapter.url()),
                    "ModBookSource.isLoggedIn() 正确反映至登录状态");
        } catch (Exception e) {
            check(false, "modBookSourceApiTest 不应抛异常: " + e);
        } finally {
            com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.clearForTest();
            com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.configureStorage(null);
            com.mcphone.addon.onlinereader.data.SourceAuthStore.configureStorage(null);
            if (tmp != null) BookStore.deleteBook(tmp);
        }
    }

    // ============================================================
    //  27. 听书 / TTS 引擎、音频解码与有声书源测试
    // ============================================================

    static void audiobookAndTtsTest() {
        // 1. TextSegmenter 分段：保留段落索引、过滤装饰线、长段落按句末标点切分
        String longPara = "第一句话很长用来测试切分能力，".repeat(8) + "这里是句号收尾。" + "第二句紧接着出现，测试后半段切分。";
        String body = "第一段短文本。\n***\n\n" + longPara + "\n第三段结尾！";
        var segs = com.mcphone.addon.onlinereader.data.audio.TextSegmenter.segment("第一章 听书测试", body);
        check(segs.size() >= 4, "TextSegmenter 应切出标题 + 多个正文片段");
        eq(segs.get(0).text(), "第一章 听书测试", "首段为章节标题");
        eq(segs.get(0).paragraphIndex(), -1, "章节标题段落索引为 -1");
        eq(segs.get(1).text(), "第一段短文本。", "第 1 正文段保持完整");
        eq(segs.get(1).paragraphIndex(), 0, "第 1 正文段索引为 0");
        boolean hasSymbolOnly = segs.stream().anyMatch(s -> s.text().contains("***"));
        check(!hasSymbolOnly, "纯符号装饰线不应进入朗读队列");
        long dur1x = com.mcphone.addon.onlinereader.data.audio.TextSegmenter.estimateDurationMs("测试二十个汉字长度的估算时间。", 1.0f);
        long dur2x = com.mcphone.addon.onlinereader.data.audio.TextSegmenter.estimateDurationMs("测试二十个汉字长度的估算时间。", 2.0f);
        check(dur1x > dur2x && dur2x >= 600L, "语速翻倍时估算朗读时长应缩短且保持合理下限");

        // 2. AudioDecoder：WAV 构建与解码、格式魔数嗅探、PCM 音量缩放、OLA 变速不变调
        try {
            byte[] wav = buildTestWav(16000, 1, 16000); // 1 秒 16kHz 单声道 WAV
            eq(com.mcphone.addon.onlinereader.data.audio.AudioDecoder.detectFormat(wav, ""), "wav",
                    "WAV RIFF/WAVE 魔数识别正确");
            eq(com.mcphone.addon.onlinereader.data.audio.AudioDecoder.detectFormat(
                    new byte[]{'O', 'g', 'g', 'S', 0, 0, 0, 0, 0, 0, 0, 0}, ""), "ogg", "OGG 魔数识别正确");
            eq(com.mcphone.addon.onlinereader.data.audio.AudioDecoder.detectFormat(
                    new byte[]{'I', 'D', '3', 3, 0, 0, 0, 0, 0, 0, 0, 0}, ""), "mp3", "MP3 ID3 魔数识别正确");

            var decoded = com.mcphone.addon.onlinereader.data.audio.AudioDecoder.decode(wav, "wav", 0, 0);
            eq(decoded.format().getSampleRate(), 16000f, "WAV 解码采样率正确");
            eq(decoded.format().getChannels(), 1, "WAV 解码声道数正确");
            check(Math.abs(decoded.durationMs() - 1000L) <= 20L, "1 秒 WAV 解码时长接近 1000ms: " + decoded.durationMs());

            var faster = com.mcphone.addon.onlinereader.data.audio.AudioDecoder.timeStretch(decoded, 1.5f);
            check(faster.durationMs() > 550L && faster.durationMs() < 780L,
                    "1.5x OLA 变速后时长约 667ms: " + faster.durationMs());

            byte[] srcPcm = new byte[]{(byte) 0xE8, 0x03, (byte) 0x18, (byte) 0xFC}; // +1000, -1000
            byte[] dstPcm = new byte[4];
            com.mcphone.addon.onlinereader.data.audio.AudioDecoder.scalePcm16Le(srcPcm, 0, 4, dstPcm, 0.5f);
            short s0 = (short) ((dstPcm[1] << 8) | (dstPcm[0] & 0xFF));
            short s1 = (short) ((dstPcm[3] << 8) | (dstPcm[2] & 0xFF));
            eq((int) s0, 500, "PCM 软件音量 0.5x 正样点缩放正确");
            eq((int) s1, -500, "PCM 软件音量 0.5x 负样点缩放正确");
        } catch (Exception e) {
            check(false, "AudioDecoder 测试不应抛异常: " + e);
        }

        // 3. HttpTtsClient 模板展开（URL 编码 + JSON 字符串转义）
        String expandedUrl = com.mcphone.addon.onlinereader.data.audio.HttpTtsClient.expandUrlTemplate(
                "http://127.0.0.1:8080/tts?text={{speakText}}&speed={{speed}}&v={{voice}}",
                "你好 世界", 1.25f, "zh-CN", "wav");
        check(expandedUrl.contains("speed=1.25") && expandedUrl.contains("v=zh-CN") && !expandedUrl.contains(" "),
                "URL 模板正确展开并对文本进行 URL 编码");
        String expandedJson = com.mcphone.addon.onlinereader.data.audio.HttpTtsClient.expandBodyTemplate(
                "{\"text\":\"{{speakText}}\",\"speed\":{{speakSpeed}}}",
                "他说\"你好\"\n再见", 1.5f, "v1", "wav");
        check(expandedJson.contains("\\\"你好\\\"") && expandedJson.contains("\\n再见") && expandedJson.contains("1.50"),
                "JSON 模板自动转义双引号与换行");

        // 4. TtsPrefs 持久化、ModTtsRegistry 与原生有声 ModBookSource / Legado type==1 集成
        Path tmp = null;
        try {
            tmp = Files.createTempDirectory("mcphone-audio-test");
            Path ttsFile = tmp.resolve("tts.json");
            com.mcphone.addon.onlinereader.data.audio.TtsPrefs.configureStorage(ttsFile);
            com.mcphone.addon.onlinereader.data.audio.TtsPrefs.setEngineId(
                    com.mcphone.addon.onlinereader.data.audio.TtsPrefs.ENGINE_HTTP_OPENAI);
            com.mcphone.addon.onlinereader.data.audio.TtsPrefs.setSpeed(1.5f);
            com.mcphone.addon.onlinereader.data.audio.TtsPrefs.setVolume(0.7f);
            com.mcphone.addon.onlinereader.data.audio.TtsPrefs.updateHttpOpenAi(
                    "http://127.0.0.1:8880/v1/audio/speech", "sk-demo", "kokoro", "zf_xiaoxiao", "wav");

            // 重载验证持久化
            com.mcphone.addon.onlinereader.data.audio.TtsPrefs.configureStorage(ttsFile);
            eq(com.mcphone.addon.onlinereader.data.audio.TtsPrefs.engineId(), "http_openai", "TtsPrefs 持久化引擎 ID");
            eq(com.mcphone.addon.onlinereader.data.audio.TtsPrefs.httpVoice(), "zf_xiaoxiao", "TtsPrefs 持久化音色");
            check(Math.abs(com.mcphone.addon.onlinereader.data.audio.TtsPrefs.speed() - 1.5f) < 0.01f, "TtsPrefs 持久化语速");

            // ModTtsRegistry 注册与合成调用
            com.mcphone.addon.onlinereader.api.ModTtsRegistry.clearForTest();
            byte[] stubWav = buildTestWav(16000, 1, 3200);
            com.mcphone.addon.onlinereader.api.ModTtsRegistry.register(new com.mcphone.addon.onlinereader.api.ModTtsEngine() {
                @Override public String id() { return "demo:voice"; }
                @Override public String name() { return "示例模组语音"; }
                @Override public List<Voice> voices() { return List.of(new Voice("v1", "清脆女声")); }
                @Override public AudioClip synthesize(String text, Request request) {
                    return AudioClip.wav(stubWav);
                }
            });
            var regEngine = com.mcphone.addon.onlinereader.api.ModTtsRegistry.get("demo:voice");
            check(regEngine != null && regEngine.voices().size() == 1, "ModTtsRegistry 正确注册与查找模组 TTS 引擎");
            var clip = regEngine.synthesize("测试", new com.mcphone.addon.onlinereader.api.ModTtsEngine.Request("v1", 1.0f, 1.0f));
            eq(clip.format(), "wav", "ModTtsEngine 返回 AudioClip 格式正确");

            // 原生有声 ModBookSource（isAudioSource + fetchChapterAudio）
            com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.clearForTest();
            com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.configureStorage(tmp.resolve("mod_sources.json"));
            com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.register(new com.mcphone.addon.onlinereader.api.ModBookSource() {
                @Override public String id() { return "demo:audiobook"; }
                @Override public String name() { return "示例有声电台"; }
                @Override public boolean isAudioSource() { return true; }
                @Override public List<BookEntry> search(String keyword, int pageIndex) { return List.of(); }
                @Override public BookDetail fetchDetail(String bookUrl) {
                    return new BookDetail(bookUrl, "有声测试", "播音员", "", "",
                            List.of(new ChapterEntry("第1集", "audio://ep/1")));
                }
                @Override public String fetchChapter(String chapterUrl) { return ""; }
                @Override public AudioResource fetchChapterAudio(String chapterUrl) {
                    return AudioResource.ofBytes(stubWav, "wav").withTranscript("第1集同步台词");
                }
            });
            LegadoSource audioAdapter = com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.adapterByKey("mod://demo:audiobook");
            check(audioAdapter != null && audioAdapter.isAudioSource(), "有声模组书源适配器 isAudioSource() == true");
            OnlineBook.ChapterAudio fetchedAudio = OnlineBook.fetchChapterAudio(audioAdapter, new OnlineBook.Chapter("第1集", "audio://ep/1"));
            check(fetchedAudio != null && fetchedAudio.hasContent(), "OnlineBook.fetchChapterAudio 正确路由至 ModBookSource");
            eq(fetchedAudio.transcript(), "第1集同步台词", "有声章节可选同步文本透传正确");

            // Legado 有声书源 JSON（bookSourceType == 1）
            String legadoAudioJson = """
                    {
                      "bookSourceName": "测试有声站",
                      "bookSourceUrl": "https://audio.test",
                      "bookSourceType": 1,
                      "searchUrl": "https://audio.test/s?q={{key}}",
                      "exploreUrl": "热播::/hot"
                    }
                    """;
            LegadoSource legadoAudio = LegadoSource.parse(legadoAudioJson).source();
            check(legadoAudio != null && legadoAudio.isAudioSource() && legadoAudio.hasExplore(),
                    "Legado bookSourceType == 1 识别为有声书源并支持发现页");
            eq(com.mcphone.addon.onlinereader.data.audio.AudiobookPlayer.formatDuration(125_000L), "02:05",
                    "AudiobookPlayer.formatDuration 格式化 mm:ss 正确");

            // 分卷：ModBookSource.ChapterEntry 透传 + toc.txt 持久化 + Legado ruleToc.isVolume
            com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.register(new com.mcphone.addon.onlinereader.api.ModBookSource() {
                @Override public String id() { return "demo:volumes"; }
                @Override public String name() { return "示例分卷书源"; }
                @Override public List<BookEntry> search(String keyword, int pageIndex) { return List.of(); }
                @Override public BookDetail fetchDetail(String bookUrl) {
                    return new BookDetail(bookUrl, "明日方舟分卷测试", "测试作者", "", "",
                            List.of(
                                    new ChapterEntry("第1章 序章", "vol://1/1", "第一卷：《黑暗时代》"),
                                    new ChapterEntry("第2章 觉醒", "vol://1/2", "第一卷：《黑暗时代》"),
                                    new ChapterEntry("第1章 马不停蹄", "vol://2/1", "第二卷：\t含制表符%卷")
                            ));
                }
                @Override public String fetchChapter(String chapterUrl) { return "正文内容"; }
            });
            LegadoSource volAdapter = com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.adapterByKey("mod://demo:volumes");
            check(volAdapter != null, "分卷模组书源已注册");
            if (volAdapter != null) {
                OnlineBook.Opened openedVol = OnlineBook.openDetail(volAdapter, "vol://book/1", "");
                eq(openedVol.chapterCount(), 3, "分卷书源目录章节总数不变");
                eq(openedVol.chapter(0).volume(), "第一卷：《黑暗时代》", "第 1 章保留第一卷卷名");
                eq(openedVol.chapter(2).volume(), "第二卷：\t含制表符%卷", "第 3 章保留第二卷卷名（含特殊字符）");
                Path volDir = tmp.resolve("vol_toc_test");
                java.nio.file.Files.createDirectories(volDir);
                OnlineBook.saveToc(volDir, openedVol.chapters);
                List<OnlineBook.Chapter> reloaded = OnlineBook.loadToc(volDir);
                eq(reloaded.size(), 3, "toc.txt 分卷持久化后章节数一致");
                eq(reloaded.get(0).volume(), "第一卷：《黑暗时代》", "toc.txt 正确还原第一卷卷名");
                eq(reloaded.get(2).volume(), "第二卷：\t含制表符%卷", "toc.txt 正确还原含制表符与百分号的卷名");
            }

            // Legado ruleToc.isVolume 解析（含 volume: true/false）
            String legadoVolSourceJson = """
                    {
                      "bookSourceName": "分卷测试源",
                      "bookSourceUrl": "https://vol.test",
                      "searchUrl": "https://vol.test/s?k={{key}}",
                      "ruleToc": {
                        "chapterList": "$.list[*]",
                        "chapterName": "text",
                        "chapterUrl": "href",
                        "isVolume": "volume"
                      }
                    }
                    """;
            LegadoSource legadoVolSrc = LegadoSource.parse(legadoVolSourceJson).source();
            check(legadoVolSrc != null && "volume".equals(legadoVolSrc.tocIsVolume()),
                    "Legado ruleToc.isVolume 字段解析正确");
            if (legadoVolSrc != null) {
                RuleEngine.Page volPage = RuleEngine.Page.ofJson("""
                        {"list":[
                          {"text":"第一卷 黎明","href":"","volume":true},
                          {"text":"第1章 初遇","href":"https://vol.test/c1","volume":false},
                          {"text":"第2章 启程","href":"https://vol.test/c2","volume":false},
                          {"text":"第二卷 远征","href":"https://vol.test/v2","volume":true},
                          {"text":"第1章 新篇","href":"https://vol.test/c3","volume":false}
                        ]}
                        """, "https://vol.test/toc");
                List<OnlineBook.Chapter> parsedVols = OnlineBook.parseChapters(legadoVolSrc, volPage, "https://vol.test/toc", null);
                eq(parsedVols.size(), 3, "isVolume 卷标题行不计入正文，仅保留 3 个正文切章");
                eq(parsedVols.get(0).volume(), "第一卷 黎明", "正文第 1 章归属第一卷且不被 false 污染");
                eq(parsedVols.get(1).volume(), "第一卷 黎明", "正文第 2 章延续第一卷");
                eq(parsedVols.get(2).volume(), "第二卷 远征", "正文第 3 章切换至第二卷");
            }

            // 听书断点持久化（原生音频毫秒/比例 + 倍速比例续播 + TTS 段落 + 重启重读 + 删书清理）
            Path audioProgFile = tmp.resolve("audio_progress.json");
            com.mcphone.addon.onlinereader.data.audio.AudioProgressStore.configureStorage(audioProgFile);
            com.mcphone.addon.onlinereader.data.audio.AudioProgressStore.save(
                    "book-fanqie-1", 5, 0, 120_000L, 240_000L, 0.5f);
            com.mcphone.addon.onlinereader.data.audio.AudioProgressStore.save(
                    "book-tts-2", 12, 34, 0L, 0L, 0f);
            // 模拟重启清空内存缓存后重新读盘
            com.mcphone.addon.onlinereader.data.audio.AudioProgressStore.configureStorage(audioProgFile);
            var fqSpot = com.mcphone.addon.onlinereader.data.audio.AudioProgressStore.get("book-fanqie-1");
            check(fqSpot.isPresent() && fqSpot.chapter() == 5 && fqSpot.positionMs() == 120_000L,
                    "原生音频听书进度跨重启正确持久化并还原");
            eq(fqSpot.resolveResumePositionMs(240_000L, 1_500L), 118_500L,
                    "同倍速续播按 1.5s 回退缓冲精准定位");
            eq(fqSpot.resolveResumePositionMs(192_000L, 1_500L), 94_500L,
                    "切换倍速后按比例精准定位并带回退缓冲");
            var ttsSpot = com.mcphone.addon.onlinereader.data.audio.AudioProgressStore.get("book-tts-2");
            check(ttsSpot.isPresent() && ttsSpot.chapter() == 12 && ttsSpot.segment() == 34,
                    "TTS 分段听书进度跨重启正确持久化并还原");
            com.mcphone.addon.onlinereader.data.audio.AudioProgressStore.remove("book-fanqie-1");
            check(!com.mcphone.addon.onlinereader.data.audio.AudioProgressStore.get("book-fanqie-1").isPresent(),
                    "删书时同步清除听书进度");

            // 原生有声书正文时间轴映射（加权累计比例 + O(log N) 二分定位）
            var tlSegs = com.mcphone.addon.onlinereader.data.audio.TextSegmenter.segment(
                    "第1章 启程",
                    "短句。\n这是一段很长的描写，讲述了罗德岛穿越荒原走向新黎明的漫长旅程与诸多波折。\n尾声到来。");
            double[] tl = com.mcphone.addon.onlinereader.data.audio.TextSegmenter.buildTimelineFractions(tlSegs);
            eq(tl.length, tlSegs.size(), "时间轴数组长度与朗读段数一致");
            check(tl.length == 4 && Math.abs(tl[tl.length - 1] - 1.0) < 1e-9, "时间轴末项归一化为 1.0");
            eq(com.mcphone.addon.onlinereader.data.audio.TextSegmenter.locateSegmentAtFraction(tl, 0.0), 0,
                    "进度 0.0 定位到首段");
            eq(com.mcphone.addon.onlinereader.data.audio.TextSegmenter.locateSegmentAtFraction(tl, 0.55), 2,
                    "中段进度精准落在长段上");
            eq(com.mcphone.addon.onlinereader.data.audio.TextSegmenter.locateSegmentAtFraction(tl, 0.99), 3,
                    "末尾进度精准落在末段");

            // 段内进度映射与长段跨页自动翻页定位（单段跨 2 页 / 跨 3 页 / 段中截断 / 双页模式）
            double midSeg2 = (tl[1] + tl[2]) * 0.5;
            double seg2Prog = com.mcphone.addon.onlinereader.data.audio.TextSegmenter.segmentProgressAtFraction(tl, 2, midSeg2);
            check(Math.abs(seg2Prog - 0.5) < 1e-6, "segmentProgressAtFraction 在长段中点准确返回 0.5");
            check(com.mcphone.addon.onlinereader.data.audio.TextSegmenter.segmentProgressAtFraction(tl, 2, tl[1]) == 0.0,
                    "段起点段内进度为 0.0");
            check(com.mcphone.addon.onlinereader.data.audio.TextSegmenter.segmentProgressAtFraction(tl, 2, tl[2]) == 1.0,
                    "段终点段内进度为 1.0");

            // 模拟每页 4 行：长段位于第 3..8 行（第 0 页占 1 行=10字，第 1 页占 4 行=40字，第 2 页占 1 行=10字，共 60 字）
            int[] offsets = new int[]{0, 10, 20, 30, 40, 50, 60, 70, 80, 90};
            int lStart = com.mcphone.addon.onlinereader.data.audio.TextSegmenter.resolveActiveLine(offsets, 30, 90, 3, 8, 0.0);
            int lCross1 = com.mcphone.addon.onlinereader.data.audio.TextSegmenter.resolveActiveLine(offsets, 30, 90, 3, 8, 0.18);
            int lMid = com.mcphone.addon.onlinereader.data.audio.TextSegmenter.resolveActiveLine(offsets, 30, 90, 3, 8, 0.50);
            int lCross2 = com.mcphone.addon.onlinereader.data.audio.TextSegmenter.resolveActiveLine(offsets, 30, 90, 3, 8, 0.90);
            eq(lStart, 3, "跨页长段开头位于第 3 行（第 0 页）");
            eq(com.mcphone.addon.onlinereader.data.audio.TextSegmenter.pageIndexForLine(lStart, 4, false), 0, "开头停在第 0 页");
            eq(lCross1, 4, "读完第 0 页末尾 10 字后立即推进至第 4 行");
            eq(com.mcphone.addon.onlinereader.data.audio.TextSegmenter.pageIndexForLine(lCross1, 4, false), 1,
                    "长段读到下一页内容时立即触发翻到第 1 页，无需等到下一段");
            eq(lMid, 6, "长段 50% 位于第 6 行（第 1 页内）");
            eq(lCross2, 8, "长段 90% 推进至第 8 行");
            eq(com.mcphone.addon.onlinereader.data.audio.TextSegmenter.pageIndexForLine(lCross2, 4, false), 2,
                    "超长段跨三页时继续自动翻到第 2 页");
            eq(com.mcphone.addon.onlinereader.data.audio.TextSegmenter.pageIndexForLine(lCross1, 4, true), 0,
                    "双页模式下第 0/1 页同屏显示不误翻");
            eq(com.mcphone.addon.onlinereader.data.audio.TextSegmenter.pageIndexForLine(lCross2, 4, true), 2,
                    "双页模式下跨入第 2 页对齐翻到第 2-3 页");
        } catch (Exception e) {
            check(false, "audiobookAndTtsTest 不应抛异常: " + e);
        } finally {
            com.mcphone.addon.onlinereader.data.audio.AudioProgressStore.configureStorage(null);
            com.mcphone.addon.onlinereader.data.audio.TtsPrefs.configureStorage(null);
            com.mcphone.addon.onlinereader.api.ModTtsRegistry.clearForTest();
            com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.clearForTest();
            com.mcphone.addon.onlinereader.api.ModBookSourceRegistry.configureStorage(null);
            if (tmp != null) BookStore.deleteBook(tmp);
        }
    }

    private static byte[] buildTestWav(int sampleRate, int channels, int frames) {
        int dataSize = frames * channels * 2;
        byte[] wav = new byte[44 + dataSize];
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bb.put((byte) 'R').put((byte) 'I').put((byte) 'F').put((byte) 'F');
        bb.putInt(36 + dataSize);
        bb.put((byte) 'W').put((byte) 'A').put((byte) 'V').put((byte) 'E');
        bb.put((byte) 'f').put((byte) 'm').put((byte) 't').put((byte) ' ');
        bb.putInt(16);
        bb.putShort((short) 1); // PCM
        bb.putShort((short) channels);
        bb.putInt(sampleRate);
        bb.putInt(sampleRate * channels * 2);
        bb.putShort((short) (channels * 2));
        bb.putShort((short) 16);
        bb.put((byte) 'd').put((byte) 'a').put((byte) 't').put((byte) 'a');
        bb.putInt(dataSize);
        for (int i = 0; i < frames; i++) {
            short sample = (short) Math.round(Math.sin(2.0 * Math.PI * 440.0 * i / sampleRate) * 8000.0);
            for (int c = 0; c < channels; c++) bb.putShort(sample);
        }
        return wav;
    }
}
