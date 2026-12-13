package com.mcphone.addon.onlinereader.data.rule;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.data.OnlineHttpClient;
import com.mcphone.addon.onlinereader.data.SourceAuthStore;
import com.mcphone.addon.onlinereader.data.rule.html.HtmlElement;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Legado 规则轻量 JS 沙箱引擎（零硬依赖，纯反射双前缀桥接 Rhino）：
 * <ol>
 *   <li>游戏运行时优先复用 MCphone jarJar 内置私有 Rhino（{@code com.november.mcphone.internal.rhino.javascript}）；</li>
 *   <li>无头单测环境回退标准 Rhino（{@code org.mozilla.javascript}）。</li>
 * </ol>
 *
 * <p>安全边界：通过动态代理 {@code ClassShutter} 严禁脚本访问 {@code java.io}、{@code java.nio}、
 * {@code java.lang.Runtime}/{@code ProcessBuilder}/{@code System} 及任意反射类，仅放行本类受控宿主桥
 * 与基础值类型；强制采用解释模式（{@code optimizationLevel = -1}），避免动态生成字节码。</p>
 */
public final class LegadoJsRuntime {

    private static final String[] RHINO_PREFIXES = {
            "com.november.mcphone.internal.rhino.javascript",
            "org.mozilla.javascript"
    };

    private static final Gson GSON = new Gson();
    private static final Map<String, String> MEMORY_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, String> SCRIPT_CACHE = new ConcurrentHashMap<>();
    /** 按 sourceKey 持久保存 source.put/get 键值（如 lyc.json 缓存的 yinghua.js 与版本号），避免重复下载。 */
    private static final Map<String, Map<String, String>> SOURCE_KV_STORE = new ConcurrentHashMap<>();
    /** 编译后的 Rhino Script 缓存（shim / jsLib / 常用规则），避免每次 eval 重复词法解析。 */
    private static final Map<String, Object> COMPILED_SCRIPT_CACHE = new ConcurrentHashMap<>();
    private static final int MAX_COMPILED_SCRIPTS = 128;
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private static final String SHIM_SOURCE = """
            var book = {};
            var rssArticle = { title: java._articleTitle(), sort: java._articleSort(), link: baseUrl };
            var com = {
              jayway: {
                jsonpath: {
                  JsonPath: {
                    read: function(doc, path) {
                      var raw = java._jsonPathJson(doc, path);
                      return raw ? JSON.parse(raw) : [];
                    },
                    parse: function(doc) {
                      return {
                        read: function(path) {
                          var raw = java._jsonPathJson(doc, path);
                          return raw ? JSON.parse(raw) : [];
                        }
                      };
                    }
                  }
                }
              }
            };
            var org = {
              jsoup: {
                Jsoup: {
                  parse: function(html) { return java._jsoupParse(html); }
                }
              }
            };
            var Packages = {
              java: {
                lang: {
                  Thread: { sleep: function(ms) { java._sleep(ms); } },
                  String: function(val, cs) {
                    var str = (typeof val === 'string') ? val : java.bytesToStr(val, cs || 'UTF-8');
                    return {
                      getBytes: function(enc) { return java.strToBytes(str, enc || 'UTF-8'); },
                      toString: function() { return str; },
                      valueOf: function() { return str; }
                    };
                  }
                },
                util: {
                  Base64: {
                    getDecoder: function() {
                      return { decode: function(s) { return java.base64DecodeToByteArray(String(s)); } };
                    },
                    getEncoder: function() {
                      return { encodeToString: function(b) { return java._base64EncodeBytes(b); } };
                    },
                    getUrlDecoder: function() {
                      return { decode: function(s) { return java._base64UrlDecodeToBytes(String(s)); } };
                    },
                    getUrlEncoder: function() {
                      return { encodeToString: function(b) { return java._base64UrlEncodeBytes(b); } };
                    }
                  }
                },
                security: {
                  MessageDigest: {
                    getInstance: function(algo) {
                      return {
                        digest: function(data) { return java._digestBytes(data, String(algo)); }
                      };
                    }
                  }
                }
              },
              javax: {
                crypto: {
                  Cipher: {
                    ENCRYPT_MODE: 1,
                    DECRYPT_MODE: 2,
                    getInstance: function(trans) { return java._createCipher(String(trans)); }
                  },
                  spec: {
                    SecretKeySpec: function(keyBytes, algo) {
                      return { __kind: 'SecretKeySpec', key: keyBytes, algorithm: String(algo) };
                    },
                    GCMParameterSpec: function(tLen, ivBytes) {
                      return { __kind: 'GCMParameterSpec', tLen: Number(tLen), iv: ivBytes };
                    },
                    IvParameterSpec: function(ivBytes) {
                      return { __kind: 'IvParameterSpec', iv: ivBytes };
                    }
                  }
                }
              },
              android: {
                util: {
                  Base64: {
                    DEFAULT: 0,
                    NO_WRAP: 2,
                    URL_SAFE: 8,
                    decode: function(s, flags) { return java._androidBase64Decode(String(s), flags || 0); },
                    encodeToString: function(b, flags) { return java._androidBase64Encode(b, flags || 0); }
                  }
                },
                text: {
                  TextUtils: {
                    isEmpty: function(s) { return s === null || s === undefined || String(s).length === 0; }
                  }
                }
              },
              org: org
            };
            function JavaImporter() {
              var out = {};
              for (var i = 0; i < arguments.length; i++) {
                var pkg = arguments[i];
                if (pkg && typeof pkg === 'object') {
                  for (var k in pkg) {
                    if (Object.prototype.hasOwnProperty.call(pkg, k)) out[k] = pkg[k];
                  }
                }
              }
              return out;
            }
            """;

    private static volatile EngineHandles engine;
    private static volatile boolean engineProbed;
    private static volatile Object sharedSealedScope;
    private static volatile boolean sharedScopeAttempted;
    private static volatile Object compiledShim;

    private LegadoJsRuntime() {}

    /** 脚本求值上下文（由订阅源或书源调用方提供）。 */
    public static final class EvalContext {
        public final String sourceKey;
        /** 原始源地址（保留 http(s):// 与可选 # 注释，供 Legado 脚本的 source.getKey() / source.getSourceUrl() 使用）。 */
        public final String sourceUrl;
        public final String sourceName;
        public final String baseUrl;
        public final String headerRaw;
        public final String jsLib;
        public final String sortUrl;
        public final String articleTitle;
        public final String articleSort;
        public final Map<String, String> variables;
        public final VariableStore variableStore;
        public final Consumer<String> toastSink;
        public final BiConsumer<String, String> browserOpener;

        public EvalContext(String sourceKey, String sourceName, String baseUrl,
                           String headerRaw, String jsLib,
                           Map<String, String> variables,
                           VariableStore variableStore,
                           Consumer<String> toastSink) {
            this(sourceKey, "", sourceName, baseUrl, headerRaw, jsLib, "", "", "",
                    variables, variableStore, toastSink, null);
        }

        public EvalContext(String sourceKey, String sourceName, String baseUrl,
                           String headerRaw, String jsLib, String sortUrl,
                           String articleTitle, String articleSort,
                           Map<String, String> variables,
                           VariableStore variableStore,
                           Consumer<String> toastSink) {
            this(sourceKey, "", sourceName, baseUrl, headerRaw, jsLib, sortUrl, articleTitle, articleSort,
                    variables, variableStore, toastSink, null);
        }

        public EvalContext(String sourceKey, String sourceUrl, String sourceName, String baseUrl,
                           String headerRaw, String jsLib, String sortUrl,
                           String articleTitle, String articleSort,
                           Map<String, String> variables,
                           VariableStore variableStore,
                           Consumer<String> toastSink) {
            this(sourceKey, sourceUrl, sourceName, baseUrl, headerRaw, jsLib, sortUrl, articleTitle, articleSort,
                    variables, variableStore, toastSink, null);
        }

        public EvalContext(String sourceKey, String sourceUrl, String sourceName, String baseUrl,
                           String headerRaw, String jsLib, String sortUrl,
                           String articleTitle, String articleSort,
                           Map<String, String> variables,
                           VariableStore variableStore,
                           Consumer<String> toastSink,
                           BiConsumer<String, String> browserOpener) {
            this.sourceKey = sourceKey == null ? "" : sourceKey;
            String rawUrl = sourceUrl == null ? "" : sourceUrl.trim();
            if (rawUrl.isEmpty()) {
                rawUrl = !this.sourceKey.isEmpty() ? this.sourceKey : (baseUrl == null ? "" : baseUrl.trim());
            }
            this.sourceUrl = rawUrl;
            this.sourceName = sourceName == null ? "" : sourceName;
            this.baseUrl = baseUrl == null ? "" : baseUrl;
            this.headerRaw = headerRaw == null ? "" : headerRaw;
            this.jsLib = jsLib == null ? "" : jsLib;
            this.sortUrl = sortUrl == null ? "" : sortUrl;
            this.articleTitle = articleTitle == null ? "" : articleTitle;
            this.articleSort = articleSort == null ? "" : articleSort;
            this.variables = variables != null ? variables : new LinkedHashMap<>();
            this.variableStore = variableStore;
            this.toastSink = toastSink;
            this.browserOpener = browserOpener;
        }

        public static EvalContext simple(String baseUrl) {
            return new EvalContext("", "", baseUrl, "", "", new LinkedHashMap<>(), null, null);
        }
    }

    /** 源变量持久化钩子（对应 Legado 的 {@code source.getVariable()} / {@code source.setVariable()}）。 */
    public interface VariableStore {
        String get(String sourceKey);
        void set(String sourceKey, String value);
    }

    /** 检查当前运行时是否存在可用的 Rhino JS 引擎。 */
    public static boolean isAvailable() {
        return resolveEngine() != null;
    }

    /** 返回当前加载的 Rhino 包前缀（用于日志/自测确认）。 */
    public static String enginePackage() {
        EngineHandles h = resolveEngine();
        return h == null ? "" : h.pkg;
    }

    /**
     * 在受控 Rhino 沙箱中执行一段 JS 表达式/脚本，返回 Java 值（String / Number / Boolean / List / Map / null）。
     * 永不向外抛受检或脚本异常：失败记日志并返回 null。
     */
    public static Object eval(String script, Object result, EvalContext ctx) {
        if (script == null || script.isBlank()) return result;
        EngineHandles h = resolveEngine();
        if (h == null) {
            OnlineReaderAddon.warn("当前运行时未找到 Rhino 引擎，跳过 JS 规则执行");
            return null;
        }
        EvalContext c = ctx != null ? ctx : EvalContext.simple("");
        Object cx = null;
        try {
            cx = h.contextEnter.invoke(null);
            if (h.setOptimizationLevel != null) {
                h.setOptimizationLevel.invoke(cx, -1);
            }
            if (h.setLanguageVersion != null) {
                // 200 = VERSION_ES6 (supported by Rhino 1.7.14+ / 1.9.x)
                try {
                    h.setLanguageVersion.invoke(cx, 200);
                } catch (Throwable ignored) {
                }
            }
            if (h.setClassShutter != null && h.classShutterProxy != null) {
                h.setClassShutter.invoke(cx, h.classShutterProxy);
            }
            ensureRegExpProxy(h, cx);

            Object scope = createEvalScope(h, cx);

            JavaBridge javaBridge = new JavaBridge(c, result, h, cx, scope);
            SourceBridge sourceBridge = new SourceBridge(c);
            CookieBridge cookieBridge = new CookieBridge();
            CacheBridge cacheBridge = new CacheBridge();

            Object resultVal = result == null ? "" : result;
            putProp(h, scope, "result", resultVal);
            putProp(h, scope, "src", resultVal);
            putProp(h, scope, "baseUrl", c.baseUrl);
            putProp(h, scope, "java", javaBridge);
            putProp(h, scope, "source", sourceBridge);
            putProp(h, scope, "cookie", cookieBridge);
            putProp(h, scope, "cache", cacheBridge);
            putProp(h, scope, "key", c.variables.getOrDefault("key", ""));
            String pageStr = c.variables.getOrDefault("page", "1");
            Object pageVal = pageStr;
            try {
                pageVal = Integer.parseInt(pageStr.trim());
            } catch (NumberFormatException ignored) {
            }
            putProp(h, scope, "page", pageVal);

            // 预注入安全垫片（编译一次缓存复用）：com.jayway.jsonpath.JsonPath、Thread.sleep、rssArticle
            execShim(h, cx, scope);

            // 预加载源的 jsLib（支持内联 JS 或 JSON 映射 / URL 列表，编译缓存复用）
            if (!c.jsLib.isBlank()) {
                preloadJsLib(h, cx, scope, javaBridge, c.jsLib);
            }

            Object rawOut = execCachedOrEval(h, cx, scope, script, "legado-rule.js");
            return unwrapJsValue(h, rawOut);
        } catch (Throwable t) {
            Throwable root = (t instanceof InvocationTargetException ite && ite.getCause() != null)
                    ? ite.getCause() : t;
            OnlineReaderAddon.warn("Legado JS 执行失败 ({}): {}", c.sourceName, root.toString());
            return null;
        } finally {
            if (cx != null) {
                try {
                    h.contextExit.invoke(null);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 执行 JS 并转成字符串（null / undefined 返空串）。 */
    public static String evalToString(String script, Object result, EvalContext ctx) {
        Object val = eval(script, result, ctx);
        return stringify(val);
    }

    /** 展开字符串里的 {@code {{...}}} JS 模板表达式（Legado URL 与规则常用语法）。 */
    public static String evalTemplate(String text, Object result, EvalContext ctx) {
        if (text == null || !text.contains("{{")) return text == null ? "" : text;
        StringBuilder out = new StringBuilder(text.length());
        int pos = 0;
        while (pos < text.length()) {
            int start = text.indexOf("{{", pos);
            if (start < 0) {
                out.append(text, pos, text.length());
                break;
            }
            int end = text.indexOf("}}", start + 2);
            if (end < 0) {
                out.append(text, pos, text.length());
                break;
            }
            out.append(text, pos, start);
            String expr = text.substring(start + 2, end).trim();
            if (!expr.isEmpty()) {
                if (expr.startsWith("@") || expr.startsWith("$.") || expr.startsWith("$[") || expr.startsWith("//")) {
                    // 非 JS 的规则插值直接通过 RuleEngine 求值
                    String rawStr = stringify(result);
                    String base = ctx != null ? ctx.baseUrl : "";
                    RuleEngine.Page p = (expr.startsWith("$.") || expr.startsWith("$["))
                            ? RuleEngine.Page.ofJson(rawStr, base)
                            : RuleEngine.Page.ofHtml(rawStr, base);
                    out.append(RuleEngine.eval(p, expr, ctx));
                } else {
                    out.append(evalToString(expr, result, ctx));
                }
            }
            pos = end + 2;
        }
        return out.toString();
    }

    public static String stringify(Object val) {
        if (val == null) return "";
        if (val instanceof String s) return s;
        if (val instanceof Double d) {
            if (d == Math.rint(d) && !Double.isInfinite(d) && !Double.isNaN(d)) {
                return Long.toString(d.longValue());
            }
            return d.toString();
        }
        if (val instanceof List<?> || val instanceof Map<?, ?>) {
            return GSON.toJson(val);
        }
        return String.valueOf(val);
    }

    // =========================================================================
    //  jsLib 预加载
    // =========================================================================

    private static void preloadJsLib(EngineHandles h, Object cx, Object scope,
                                     JavaBridge javaBridge, String jsLib) {
        String trimmed = jsLib.trim();
        if (trimmed.isEmpty()) return;
        // 情形 1：jsLib 是 JSON 对象（如 {"lib":"https://..."}），逐条导入远程脚本
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            try {
                JsonElement el = JsonParser.parseString(trimmed);
                if (el.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                        if (e.getValue().isJsonPrimitive()) {
                            String v = e.getValue().getAsString().trim();
                            if (v.startsWith("http://") || v.startsWith("https://")) {
                                javaBridge.importScript(v);
                            }
                        }
                    }
                    return;
                }
            } catch (RuntimeException ignored) {
                // 不是 JSON，当普通 JS 代码继续执行
            }
        }
        // 情形 2：纯 URL
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            javaBridge.importScript(trimmed);
            return;
        }
        // 情形 3：内联 JS 代码库（编译缓存复用）
        try {
            execCachedOrEval(h, cx, scope, trimmed, "jsLib.js");
        } catch (Throwable t) {
            Throwable root = (t instanceof InvocationTargetException ite && ite.getCause() != null)
                    ? ite.getCause() : t;
            OnlineReaderAddon.warn("jsLib 预加载失败: {}", root.toString());
        }
    }

    private static Object createEvalScope(EngineHandles h, Object cx) throws Exception {
        if (h.newObject != null && h.setPrototype != null && h.setParentScope != null && h.sealObject != null) {
            Object proto = ensureSharedSealedScope(h, cx);
            if (proto != null) {
                Object child = h.newObject.invoke(cx, proto);
                h.setPrototype.invoke(child, proto);
                h.setParentScope.invoke(child, new Object[]{null});
                return child;
            }
        }
        Object fallback = h.initSafeStandardObjects != null
                ? h.initSafeStandardObjects.invoke(cx)
                : h.initStandardObjects.invoke(cx);
        ensureRegExpRegistered(h, fallback);
        return fallback;
    }

    private static Object ensureSharedSealedScope(EngineHandles h, Object cx) {
        if (sharedScopeAttempted) return sharedSealedScope;
        synchronized (LegadoJsRuntime.class) {
            if (sharedScopeAttempted) return sharedSealedScope;
            try {
                Object base = h.initSafeStandardObjects != null
                        ? h.initSafeStandardObjects.invoke(cx)
                        : h.initStandardObjects.invoke(cx);
                ensureRegExpRegistered(h, base);
                h.sealObject.invoke(base);
                sharedSealedScope = base;
            } catch (Throwable ignored) {
                sharedSealedScope = null;
            }
            sharedScopeAttempted = true;
            return sharedSealedScope;
        }
    }

    /**
     * MCphone 私有重定位 Rhino 1.9.1 在 Fabric/NeoForge 模块类加载器下，ServiceLoader 可能加载不到
     * {@code RegExpLoader}，导致 {@code Context.getRegExpProxy()} 为 null 并抛出“正则表达式不可用”。
     * 此处在每次 Context.enter() 后按需直接注入 {@code RegExpImpl}。
     */
    private static void ensureRegExpProxy(EngineHandles h, Object cx) {
        if (h.getRegExpProxy == null || h.setRegExpProxy == null || h.regExpImplCtor == null) return;
        try {
            if (h.getRegExpProxy.invoke(null, cx) == null) {
                Object proxy = h.regExpImplCtor.newInstance();
                h.setRegExpProxy.invoke(null, cx, proxy);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void ensureRegExpRegistered(EngineHandles h, Object scope) {
        if (h.regExpImplCtor == null || h.regExpRegister == null || h.getProperty == null || h.notFoundSentinel == null) return;
        try {
            Object existing = h.getProperty.invoke(null, scope, "RegExp");
            if (existing == null || existing == h.notFoundSentinel) {
                Object proxy = h.regExpImplCtor.newInstance();
                h.regExpRegister.invoke(proxy, scope, Boolean.TRUE);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void execShim(EngineHandles h, Object cx, Object scope) throws Exception {
        if (h.compileString != null && h.scriptExec != null) {
            Object compiled = compiledShim;
            if (compiled == null) {
                synchronized (LegadoJsRuntime.class) {
                    compiled = compiledShim;
                    if (compiled == null) {
                        compiled = h.compileString.invoke(cx, SHIM_SOURCE, "legado-shim.js", 1, null);
                        compiledShim = compiled;
                    }
                }
            }
            h.scriptExec.invoke(compiled, cx, scope);
            return;
        }
        h.evaluateString.invoke(cx, scope, SHIM_SOURCE, "legado-shim.js", 1, null);
    }

    private static Object execCachedOrEval(EngineHandles h, Object cx, Object scope,
                                           String source, String sourceName) throws Exception {
        try {
            return execDirectOrCached(h, cx, scope, source, sourceName);
        } catch (InvocationTargetException ite) {
            Throwable cause = ite.getCause();
            String msg = cause == null || cause.getMessage() == null ? "" : cause.getMessage();
            // Legado 规则脚本常在顶层直接写 `return ...;`（Rhino 顶层不合法，包一层 IIFE 即可兼容）
            if (msg.contains("返回的值无效") || msg.toLowerCase(Locale.ROOT).contains("invalid return")) {
                String wrapped = "(function(){\n" + source + "\n})()";
                return execDirectOrCached(h, cx, scope, wrapped, sourceName);
            }
            throw ite;
        }
    }

    private static Object execDirectOrCached(EngineHandles h, Object cx, Object scope,
                                             String source, String sourceName) throws Exception {
        if (h.compileString != null && h.scriptExec != null && source.length() <= 65_536) {
            Object cached = COMPILED_SCRIPT_CACHE.get(source);
            if (cached == null) {
                cached = h.compileString.invoke(cx, source, sourceName, 1, null);
                if (COMPILED_SCRIPT_CACHE.size() >= MAX_COMPILED_SCRIPTS) {
                    COMPILED_SCRIPT_CACHE.clear();
                }
                COMPILED_SCRIPT_CACHE.put(source, cached);
            }
            return h.scriptExec.invoke(cached, cx, scope);
        }
        return h.evaluateString.invoke(cx, scope, source, sourceName, 1, null);
    }

    // =========================================================================
    //  受控宿主桥（供 Legado JS 规则调用）
    // =========================================================================

    public static final class HttpRequestBridge {
        private final String url;
        private final String method;
        private final Map<String, List<String>> headers;

        HttpRequestBridge(String url, String method, Map<String, List<String>> headers) {
            this.url = url == null ? "" : url;
            this.method = method == null ? "GET" : method;
            this.headers = headers == null ? Map.of() : headers;
        }

        public String url() { return url; }
        public String method() { return method; }
        public Map<String, List<String>> headers() { return new LinkedHashMap<>(headers); }
        public String header(String name) {
            if (name == null || name.isBlank()) return "";
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey().equalsIgnoreCase(name) && e.getValue() != null && !e.getValue().isEmpty()) {
                    return e.getValue().get(0);
                }
            }
            return "";
        }
        @Override public String toString() { return url; }
    }

    public static final class HttpResponseBridge {
        private final int status;
        private final String url;
        private final String body;
        private final Map<String, List<String>> rawHeaders;

        HttpResponseBridge(int status, String url, String body) {
            this(status, url, body, null);
        }

        HttpResponseBridge(int status, String url, String body, Map<String, List<String>> headers) {
            this.status = status;
            this.url = url == null ? "" : url;
            this.body = body == null ? "" : body;
            this.rawHeaders = new LinkedHashMap<>();
            if (headers != null) {
                for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        this.rawHeaders.put(e.getKey(), new ArrayList<>(e.getValue()));
                    }
                }
            }
        }

        public String body() { return body; }
        public String url() { return url; }
        public int code() { return status; }
        public int statusCode() { return status; }
        public boolean isRedirect() { return status >= 300 && status < 400; }
        public HttpResponseBridge raw() { return this; }
        public HttpRequestBridge request() { return new HttpRequestBridge(url, "GET", rawHeaders); }

        public Map<String, List<String>> headers() {
            return new LinkedHashMap<>(rawHeaders);
        }

        public List<String> headers(String name) {
            if (name == null || name.isBlank()) return new ArrayList<>();
            for (Map.Entry<String, List<String>> e : rawHeaders.entrySet()) {
                if (e.getKey().equalsIgnoreCase(name)) {
                    return new ArrayList<>(e.getValue());
                }
            }
            return new ArrayList<>();
        }

        public String header(String name) {
            List<String> list = headers(name);
            return list.isEmpty() ? "" : list.get(0);
        }

        public Map<String, String> cookies() {
            Map<String, String> out = new LinkedHashMap<>();
            for (String sc : headers("Set-Cookie")) {
                if (sc == null || sc.isBlank()) continue;
                String pair = sc.split(";", 2)[0].trim();
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    out.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
                }
            }
            return out;
        }

        @Override public String toString() { return body; }
    }

    public static final class JavaBridge {
        private final EvalContext ctx;
        private final EngineHandles handles;
        private final Object cx;
        private final Object scope;
        private Object content;

        JavaBridge(EvalContext ctx, Object initialContent, EngineHandles handles, Object cx, Object scope) {
            this.ctx = ctx;
            this.content = initialContent;
            this.handles = handles;
            this.cx = cx;
            this.scope = scope;
        }

        public void setContent(Object c) {
            this.content = c;
        }

        public Object getContent() {
            return content;
        }

        public String ajax(String url) {
            if (url == null || url.isBlank()) return "";
            try {
                OnlineHttpClient.Response resp = fetchLegadoUrl(url, ctx.headerRaw);
                return resp.body() == null ? "" : resp.body();
            } catch (Exception e) {
                OnlineReaderAddon.warn("JS java.ajax({}) 失败: {}", url, e.toString());
                return "";
            }
        }

        public List<String> ajaxAll(Object urlsObj) {
            List<String> urls = new ArrayList<>();
            if (urlsObj instanceof Collection<?> col) {
                for (Object item : col) {
                    if (item != null) urls.add(String.valueOf(item));
                }
            } else if (urlsObj instanceof Object[] arr) {
                for (Object item : arr) {
                    if (item != null) urls.add(String.valueOf(item));
                }
            }
            if (urls.isEmpty()) return List.of();
            if (urls.size() == 1) return List.of(ajax(urls.get(0)));

            // 并发抓取多个 URL，保持与输入数组完全一致的结果顺序
            List<CompletableFuture<String>> futures = new ArrayList<>(urls.size());
            for (String u : urls) {
                futures.add(CompletableFuture.supplyAsync(() -> ajax(u), OnlineHttpClient.ioExecutor()));
            }
            List<String> out = new ArrayList<>(urls.size());
            for (CompletableFuture<String> f : futures) {
                try {
                    out.add(f.join());
                } catch (Throwable ignored) {
                    out.add("");
                }
            }
            return out;
        }

        public HttpResponseBridge connect(String url) {
            return connect(url, ctx.headerRaw);
        }

        public HttpResponseBridge connect(String url, Object headerObj) {
            if (url == null || url.isBlank()) return new HttpResponseBridge(0, "", "");
            try {
                String hdr = headerObj == null ? ctx.headerRaw : stringify(headerObj);
                OnlineHttpClient.Response resp = fetchLegadoUrl(url, hdr);
                return new HttpResponseBridge(resp.status(), resp.url(), resp.body(), resp.headers());
            } catch (Exception e) {
                OnlineReaderAddon.warn("JS java.connect({}) 失败: {}", url, e.toString());
                return new HttpResponseBridge(0, url, "");
            }
        }

        public HttpResponseBridge get(String url, Object headers) {
            return connect(url, headers);
        }

        public HttpResponseBridge post(String url, String body, Object headers) {
            if (url == null || url.isBlank()) return new HttpResponseBridge(0, "", "");
            try {
                Map<String, String> hdrMap = parseHeaderMap(headers == null ? ctx.headerRaw : stringify(headers));
                OnlineHttpClient.HttpOptions opts = new OnlineHttpClient.HttpOptions(
                        "POST", body == null ? "" : body, hdrMap, hdrMap.get("Cookie"), null);
                OnlineHttpClient.Response resp = OnlineHttpClient.fetch(url, opts);
                return new HttpResponseBridge(resp.status(), resp.url(), resp.body(), resp.headers());
            } catch (Exception e) {
                OnlineReaderAddon.warn("JS java.post({}) 失败: {}", url, e.toString());
                return new HttpResponseBridge(0, url, "");
            }
        }

        public HttpResponseBridge head(String url, Object headers) {
            if (url == null || url.isBlank()) return new HttpResponseBridge(0, "", "");
            try {
                Map<String, String> hdrMap = parseHeaderMap(headers == null ? ctx.headerRaw : stringify(headers));
                OnlineHttpClient.HttpOptions opts = new OnlineHttpClient.HttpOptions(
                        "HEAD", null, hdrMap, hdrMap.get("Cookie"), null);
                OnlineHttpClient.Response resp = OnlineHttpClient.fetch(url, opts);
                return new HttpResponseBridge(resp.status(), resp.url(), resp.body(), resp.headers());
            } catch (Exception e) {
                OnlineReaderAddon.warn("JS java.head({}) 失败: {}", url, e.toString());
                return new HttpResponseBridge(0, url, "");
            }
        }

        public String getString(String rule) {
            return getString(rule, false);
        }

        public String getString(String rule, boolean isUrl) {
            if (rule == null || rule.isBlank()) return "";
            RuleEngine.Page page = toPage(content, ctx.baseUrl);
            String val = RuleEngine.eval(page, rule, ctx);
            if (isUrl && !val.isBlank()) {
                return OnlineUrl.abs(ctx.baseUrl, val);
            }
            return val;
        }

        public List<String> getStringList(String rule) {
            return getStringList(rule, false);
        }

        public List<String> getStringList(String rule, boolean isUrl) {
            if (rule == null || rule.isBlank()) return List.of();
            RuleEngine.Page page = toPage(content, ctx.baseUrl);
            List<String> raw = RuleEngine.evalStrings(page, rule, ctx);
            if (!isUrl) return raw;
            List<String> out = new ArrayList<>(raw.size());
            for (String s : raw) out.add(OnlineUrl.abs(ctx.baseUrl, s));
            return out;
        }

        public List<HtmlElement> getElements(String rule) {
            if (rule == null || rule.isBlank()) return List.of();
            RuleEngine.Page page = toPage(content, ctx.baseUrl);
            return RuleEngine.evalElements(page, rule, ctx);
        }

        /** Legado 常用单数别名：JSONPath 时直接返回原生 JS 数组/对象，HTML 时返回元素列表。 */
        public Object getElement(String rule) {
            if (rule == null || rule.isBlank()) return List.of();
            String t = rule.trim();
            if (t.startsWith("$.") || t.startsWith("$[") || t.startsWith("$..")
                    || t.regionMatches(true, 0, "@json:", 0, 6)) {
                String json = _jsonPathJson(content, t);
                try {
                    return handles.evaluateString.invoke(cx, scope, "(" + (json.isEmpty() ? "[]" : json) + ")",
                            "jsonpath-el.js", 1, null);
                } catch (Throwable ignored) {
                    return List.of();
                }
            }
            return getElements(rule);
        }

        public String getWebViewUA() {
            return "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36";
        }

        public String htmlFormat(String html) {
            if (html == null || html.isBlank()) return "";
            return com.mcphone.addon.onlinereader.data.rule.html.HtmlParser.parse(html).text();
        }

        public void startBrowser(String url, String title) {
            OnlineReaderAddon.info("[LegadoJS] startBrowser({}): {}", title, url);
            if (ctx.browserOpener != null && url != null && !url.isBlank()) {
                ctx.browserOpener.accept(url.trim(), title == null ? "" : title.trim());
            }
        }

        public String startBrowserAwait(String url, String title) {
            startBrowser(url, title);
            return "";
        }

        public String startBrowserAwait(String url, String title, boolean refetchAfterSuccess) {
            startBrowser(url, title);
            return "";
        }

        public String randomUUID() {
            return java.util.UUID.randomUUID().toString();
        }

        public String androidId() {
            return "mcphone0000000001";
        }

        public byte[] base64DecodeToByteArray(String str) {
            if (str == null || str.isBlank()) return new byte[0];
            try {
                return Base64.getDecoder().decode(str.replaceAll("\\s+", ""));
            } catch (Exception e) {
                return new byte[0];
            }
        }

        public byte[] hexDecodeToByteArray(String hex) {
            if (hex == null || hex.length() < 2) return new byte[0];
            String clean = hex.replaceAll("\\s+", "");
            int len = clean.length() / 2;
            byte[] data = new byte[len];
            for (int i = 0; i < len; i++) {
                try {
                    data[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
                } catch (NumberFormatException ignored) {
                }
            }
            return data;
        }

        public byte[] strToBytes(String str) {
            return strToBytes(str, "UTF-8");
        }

        public byte[] strToBytes(String str, String charset) {
            if (str == null) return new byte[0];
            try {
                Charset cs = Charset.forName(charset == null || charset.isBlank() ? "UTF-8" : charset.trim());
                return str.getBytes(cs);
            } catch (Exception e) {
                return str.getBytes(StandardCharsets.UTF_8);
            }
        }

        public String bytesToStr(Object bytesObj) {
            return bytesToStr(bytesObj, "UTF-8");
        }

        public String bytesToStr(Object bytesObj, String charset) {
            byte[] data = toByteArray(bytesObj);
            if (data.length == 0) return "";
            try {
                Charset cs = Charset.forName(charset == null || charset.isBlank() ? "UTF-8" : charset.trim());
                return new String(data, cs);
            } catch (Exception e) {
                return new String(data, StandardCharsets.UTF_8);
            }
        }

        public String digestHex(String data, String algorithm) {
            if (data == null) return "";
            String algo = (algorithm == null || algorithm.isBlank()) ? "SHA-256" : algorithm.trim();
            try {
                MessageDigest md = MessageDigest.getInstance(algo);
                byte[] digest = md.digest(data.getBytes(StandardCharsets.UTF_8));
                return toHex(digest);
            } catch (Exception e) {
                return "";
            }
        }

        public String sha256Encode(String data) {
            return digestHex(data, "SHA-256");
        }

        public SymmetricCryptoBridge createSymmetricCrypto(String transformation, Object key) {
            return new SymmetricCryptoBridge(transformation, toByteArray(key), null);
        }

        public SymmetricCryptoBridge createSymmetricCrypto(String transformation, Object key, Object iv) {
            return new SymmetricCryptoBridge(transformation, toByteArray(key), iv == null ? null : toByteArray(iv));
        }

        public String desEncodeToBase64String(Object data, Object key) {
            return desEncodeToBase64String(data, key, "DES/ECB/PKCS5Padding", null);
        }

        public String desEncodeToBase64String(Object data, Object key, String transformation) {
            return desEncodeToBase64String(data, key, transformation, null);
        }

        public String desEncodeToBase64String(Object data, Object key, String transformation, Object iv) {
            String t = (transformation == null || transformation.isBlank()) ? "DES/ECB/PKCS5Padding" : transformation;
            return new SymmetricCryptoBridge(t, toByteArray(key), iv == null ? null : toByteArray(iv)).encryptBase64(data);
        }

        public String desEncodeToBase64String(Object data, Object key, String mode, String padding, Object iv) {
            return desEncodeToBase64String(data, key, buildTransformation("DES", mode, padding), iv);
        }

        public String desDecodeToString(Object data, Object key, String transformation, Object iv) {
            String t = (transformation == null || transformation.isBlank()) ? "DES/ECB/PKCS5Padding" : transformation;
            return new SymmetricCryptoBridge(t, toByteArray(key), iv == null ? null : toByteArray(iv)).decryptStr(data);
        }

        public String desDecodeToString(Object data, Object key, String mode, String padding, Object iv) {
            return desDecodeToString(data, key, buildTransformation("DES", mode, padding), iv);
        }

        public String tripleDESEncodeBase64Str(Object data, Object key) {
            return tripleDESEncodeBase64Str(data, key, "DESede/ECB/PKCS5Padding", null);
        }

        public String tripleDESEncodeBase64Str(Object data, Object key, String transformation) {
            return tripleDESEncodeBase64Str(data, key, transformation, null);
        }

        public String tripleDESEncodeBase64Str(Object data, Object key, String transformation, Object iv) {
            String t = (transformation == null || transformation.isBlank()) ? "DESede/ECB/PKCS5Padding" : transformation;
            return new SymmetricCryptoBridge(t, toByteArray(key), iv == null ? null : toByteArray(iv)).encryptBase64(data);
        }

        public String tripleDESEncodeBase64Str(Object data, Object key, String mode, String padding, Object iv) {
            return tripleDESEncodeBase64Str(data, key, buildTransformation("DESede", mode, padding), iv);
        }

        public String tripleDESDecodeStr(Object data, Object key, String transformation, Object iv) {
            String t = (transformation == null || transformation.isBlank()) ? "DESede/ECB/PKCS5Padding" : transformation;
            return new SymmetricCryptoBridge(t, toByteArray(key), iv == null ? null : toByteArray(iv)).decryptStr(data);
        }

        public String tripleDESDecodeStr(Object data, Object key, String mode, String padding, Object iv) {
            return tripleDESDecodeStr(data, key, buildTransformation("DESede", mode, padding), iv);
        }

        public String aesEncodeToBase64String(Object data, Object key) {
            return aesEncodeToBase64String(data, key, "AES/ECB/PKCS5Padding", null);
        }

        public String aesEncodeToBase64String(Object data, Object key, String transformation, Object iv) {
            String t = (transformation == null || transformation.isBlank()) ? "AES/ECB/PKCS5Padding" : transformation;
            return new SymmetricCryptoBridge(t, toByteArray(key), iv == null ? null : toByteArray(iv)).encryptBase64(data);
        }

        public String aesEncodeToBase64String(Object data, Object key, String mode, String padding, Object iv) {
            return aesEncodeToBase64String(data, key, buildTransformation("AES", mode, padding), iv);
        }

        public String aesBase64DecodeToString(Object data, Object key) {
            return aesBase64DecodeToString(data, key, "AES/ECB/PKCS5Padding", null);
        }

        public String aesBase64DecodeToString(Object data, Object key, String transformation, Object iv) {
            String t = (transformation == null || transformation.isBlank()) ? "AES/ECB/PKCS5Padding" : transformation;
            return new SymmetricCryptoBridge(t, toByteArray(key), iv == null ? null : toByteArray(iv)).decryptStr(data);
        }

        public String aesBase64DecodeToString(Object data, Object key, String mode, String padding, Object iv) {
            return aesBase64DecodeToString(data, key, buildTransformation("AES", mode, padding), iv);
        }

        private static String buildTransformation(String algo, String mode, String padding) {
            String m = (mode == null || mode.isBlank()) ? "ECB" : mode.trim();
            String p = (padding == null || padding.isBlank()) ? "PKCS5Padding" : padding.trim();
            return algo + "/" + m + "/" + p;
        }

        public JsoupBridge _jsoupParse(Object htmlObj) {
            String html = stringify(htmlObj);
            com.mcphone.addon.onlinereader.data.rule.html.HtmlDocument doc =
                    com.mcphone.addon.onlinereader.data.rule.html.HtmlParser.parse(html);
            return new JsoupBridge(doc, null);
        }

        public String HMacHex(String data, String algorithm, String key) {
            return hMacHex(data, algorithm, key);
        }

        public String hMacHex(String data, String algorithm, String key) {
            if (data == null || key == null) return "";
            String algo = (algorithm == null || algorithm.isBlank()) ? "HmacSHA256" : algorithm.trim();
            try {
                javax.crypto.Mac mac = javax.crypto.Mac.getInstance(algo);
                mac.init(new javax.crypto.spec.SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), algo));
                byte[] out = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder(out.length * 2);
                for (byte b : out) sb.append(String.format("%02x", b & 0xff));
                return sb.toString();
            } catch (Exception e) {
                return "";
            }
        }

        public String _articleTitle() { return ctx.articleTitle; }
        public String _articleSort() { return ctx.articleSort; }

        public void _sleep(long ms) {
            long capped = Math.max(0L, Math.min(ms, 25L));
            if (capped > 0) {
                try { Thread.sleep(capped); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            }
        }

        /** 供内置 com.jayway.jsonpath.JsonPath 垫片使用的轻量 JSONPath 求值器（支持 $..k、[*]、[a:b] 切片）。 */
        public String _jsonPathJson(Object docObj, String path) {
            if (docObj == null || path == null || path.isBlank()) return "[]";
            String src = stringify(docObj).trim();
            if (src.isEmpty()) return "[]";
            try {
                JsonElement root = JsonParser.parseString(src);
                List<JsonElement> hits = evalSimpleJsonPath(root, path.trim());
                return GSON.toJson(hits);
            } catch (Exception e) {
                return "[]";
            }
        }

        public String put(String key, String value) {
            if (key != null) ctx.variables.put(key, value == null ? "" : value);
            return value == null ? "" : value;
        }

        public String get(String key) {
            return key == null ? "" : ctx.variables.getOrDefault(key, "");
        }

        public String base64Encode(String str) {
            if (str == null) return "";
            return Base64.getEncoder().encodeToString(str.getBytes(StandardCharsets.UTF_8));
        }

        public String base64Decode(String str) {
            return base64Decode(str, "UTF-8");
        }

        public String base64Decode(String str, String charset) {
            if (str == null || str.isBlank()) return "";
            try {
                Charset cs = Charset.forName(charset == null || charset.isBlank() ? "UTF-8" : charset);
                String cleaned = str.replaceAll("\\s+", "");
                return new String(Base64.getDecoder().decode(cleaned), cs);
            } catch (Exception e) {
                return "";
            }
        }

        public String md5Encode(String str) {
            if (str == null) return "";
            try {
                MessageDigest md = MessageDigest.getInstance("MD5");
                byte[] digest = md.digest(str.getBytes(StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder(32);
                for (byte b : digest) sb.append(String.format("%02x", b & 0xff));
                return sb.toString();
            } catch (Exception e) {
                return "";
            }
        }

        public String md5Encode16(String str) {
            String full = md5Encode(str);
            return full.length() >= 24 ? full.substring(8, 24) : full;
        }

        public String encodeURI(String str) {
            return encodeURI(str, "UTF-8");
        }

        public String encodeURI(String str, String enc) {
            if (str == null) return "";
            try {
                return URLEncoder.encode(str, enc == null || enc.isBlank() ? "UTF-8" : enc);
            } catch (Exception e) {
                return str;
            }
        }

        public String hexDecodeToString(String hex) {
            if (hex == null || hex.length() < 2) return "";
            String clean = hex.replaceAll("\\s+", "");
            int len = clean.length() / 2;
            byte[] data = new byte[len];
            for (int i = 0; i < len; i++) {
                try {
                    data[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
                } catch (NumberFormatException ignored) {
                }
            }
            return new String(data, StandardCharsets.UTF_8);
        }

        public String timeFormat(Object tsObj) {
            long ms = toEpochMillis(tsObj);
            return TIME_FMT.format(Instant.ofEpochMilli(ms));
        }

        public String timeFormatUTC(Object tsObj, String pattern, long offsetMs) {
            long ms = toEpochMillis(tsObj) + offsetMs;
            try {
                DateTimeFormatter fmt = DateTimeFormatter.ofPattern(pattern).withZone(java.time.ZoneOffset.UTC);
                return fmt.format(Instant.ofEpochMilli(ms));
            } catch (Exception e) {
                return TIME_FMT.format(Instant.ofEpochMilli(ms));
            }
        }

        private long toEpochMillis(Object tsObj) {
            if (tsObj == null) return System.currentTimeMillis();
            if (tsObj instanceof Number n) {
                long v = n.longValue();
                return v < 1_000_000_000_000L ? v * 1000L : v;
            }
            if (tsObj instanceof java.util.Date d) {
                return d.getTime();
            }
            try {
                Method getTime = tsObj.getClass().getMethod("getTime");
                Object t = getTime.invoke(tsObj);
                if (t instanceof Number n) return n.longValue();
            } catch (Throwable ignored) {
            }
            String s = stringify(tsObj).trim();
            try {
                long v = Long.parseLong(s);
                return v < 1_000_000_000_000L ? v * 1000L : v;
            } catch (NumberFormatException ignored) {
            }
            try {
                return Instant.parse(s).toEpochMilli();
            } catch (Exception ignored) {
                return System.currentTimeMillis();
            }
        }

        public String t2s(String s) { return s == null ? "" : s; }
        public String s2t(String s) { return s == null ? "" : s; }

        /** 将中文数字章节号（如“第一百二十三章”）转换为阿拉伯数字（“第123章”），兼容 Legado java.toNumChapter。 */
        public String toNumChapter(String s) {
            if (s == null || s.isEmpty()) return "";
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("第([零〇一二两三四五六七八九十百千万亿]+)([章节回卷集部篇])")
                    .matcher(s);
            StringBuilder sb = new StringBuilder(s.length());
            while (m.find()) {
                long num = parseChineseNum(m.group(1));
                String rep = num > 0 ? ("第" + num + m.group(2)) : m.group(0);
                m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(rep));
            }
            m.appendTail(sb);
            return sb.toString();
        }

        public String _base64EncodeBytes(Object bytesObj) {
            return Base64.getEncoder().encodeToString(toByteArray(bytesObj));
        }

        public byte[] _base64UrlDecodeToBytes(String str) {
            if (str == null || str.isBlank()) return new byte[0];
            try {
                return Base64.getUrlDecoder().decode(str.replaceAll("\\s+", ""));
            } catch (Exception e) {
                return base64DecodeToByteArray(str);
            }
        }

        public String _base64UrlEncodeBytes(Object bytesObj) {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(toByteArray(bytesObj));
        }

        public byte[] _androidBase64Decode(String str, int flags) {
            if (str == null || str.isBlank()) return new byte[0];
            String cleaned = str.replaceAll("\\s+", "");
            try {
                if ((flags & 8) != 0) return Base64.getUrlDecoder().decode(cleaned);
                return Base64.getDecoder().decode(cleaned);
            } catch (Exception e) {
                return new byte[0];
            }
        }

        public String _androidBase64Encode(Object bytesObj, int flags) {
            byte[] data = toByteArray(bytesObj);
            Base64.Encoder enc = (flags & 8) != 0 ? Base64.getUrlEncoder() : Base64.getEncoder();
            if ((flags & 1) != 0) enc = enc.withoutPadding();
            return enc.encodeToString(data);
        }

        public byte[] _digestBytes(Object dataObj, String algorithm) {
            byte[] data = toByteArray(dataObj);
            String algo = (algorithm == null || algorithm.isBlank()) ? "SHA-256" : algorithm.trim();
            try {
                return MessageDigest.getInstance(algo).digest(data);
            } catch (Exception e) {
                return new byte[0];
            }
        }

        public CipherBridge _createCipher(String transformation) {
            return new CipherBridge(transformation);
        }

        public String log(Object msg) {
            String text = stringify(msg);
            OnlineReaderAddon.info("[LegadoJS] {}", text);
            return text;
        }

        public void toast(Object msg) {
            String text = stringify(msg);
            if (ctx.toastSink != null && !text.isBlank()) ctx.toastSink.accept(text);
        }

        public void longToast(Object msg) {
            toast(msg);
        }

        public String webView(String html, String url, String js) {
            if (html != null && !html.isBlank()) return html;
            if (url != null && !url.isBlank()) return ajax(url);
            return "";
        }

        public String importScript(String urlOrCode) {
            if (urlOrCode == null || urlOrCode.isBlank()) return "";
            String trimmed = urlOrCode.trim();
            String code;
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                code = SCRIPT_CACHE.computeIfAbsent(trimmed, this::ajax);
            } else {
                code = trimmed;
            }
            if (code == null || code.isBlank()) return "";
            try {
                execCachedOrEval(handles, cx, scope, code, "importScript.js");
                return code;
            } catch (Throwable t) {
                OnlineReaderAddon.warn("java.importScript 失败: {}", t.toString());
                return "";
            }
        }
    }

    public static final class SourceBridge {
        private final EvalContext ctx;
        public final String sortUrl;

        SourceBridge(EvalContext ctx) {
            this.ctx = ctx;
            this.sortUrl = ctx.sortUrl;
        }

        public String getKey() { return ctx.sourceUrl; }
        public String getTag() { return ctx.sourceName; }
        public String getSourceName() { return ctx.sourceName; }
        public String getBookSourceName() { return ctx.sourceName; }
        public String getSourceUrl() { return ctx.sourceUrl; }
        public String getBookSourceUrl() { return ctx.sourceUrl; }
        public String getSortUrl() { return ctx.sortUrl; }

        public String get(String key) {
            if (key == null || key.isBlank()) return "";
            String v = ctx.variables.get("src:" + key);
            if (v != null) return v;
            if (!ctx.sourceKey.isBlank()) {
                Map<String, String> persisted = SOURCE_KV_STORE.get(ctx.sourceKey);
                if (persisted != null) {
                    String pv = persisted.get(key);
                    if (pv != null) return pv;
                }
            }
            return ctx.variables.getOrDefault(key, "");
        }

        public String put(String key, Object value) {
            String v = stringify(value);
            if (key != null && !key.isBlank()) {
                ctx.variables.put("src:" + key, v);
                ctx.variables.put(key, v);
                if (!ctx.sourceKey.isBlank()) {
                    SOURCE_KV_STORE.computeIfAbsent(ctx.sourceKey, k -> new ConcurrentHashMap<>()).put(key, v);
                }
            }
            return v;
        }

        public String getVariable() {
            if (ctx.variableStore != null) {
                String v = ctx.variableStore.get(ctx.sourceKey);
                return v == null ? "" : v;
            }
            if (!ctx.sourceKey.isBlank()) {
                String persisted = SourceAuthStore.getVariable(ctx.sourceKey);
                if (!persisted.isEmpty()) return persisted;
            }
            return ctx.variables.getOrDefault("__source_var__", "");
        }

        public void setVariable(String variable) {
            String v = variable == null ? "" : variable;
            ctx.variables.put("__source_var__", v);
            if (ctx.variableStore != null) {
                ctx.variableStore.set(ctx.sourceKey, v);
            } else if (!ctx.sourceKey.isBlank()) {
                SourceAuthStore.setVariable(ctx.sourceKey, v);
            }
        }

        public String getLoginInfo() {
            String local = ctx.variables.get("__login_info__");
            if (local != null && !local.isEmpty()) return local;
            return ctx.sourceKey.isBlank() ? "" : SourceAuthStore.getLoginInfo(ctx.sourceKey);
        }

        public Map<String, String> getLoginInfoMap() {
            return parseHeaderMap(getLoginInfo());
        }

        public void putLoginInfo(String info) {
            String v = info == null ? "" : info;
            ctx.variables.put("__login_info__", v);
            if (!ctx.sourceKey.isBlank()) {
                SourceAuthStore.putLoginInfo(ctx.sourceKey, v);
            }
        }

        public String getLoginHeader() {
            String local = ctx.variables.get("__login_header__");
            if (local != null && !local.isEmpty()) return local;
            return ctx.sourceKey.isBlank() ? "" : SourceAuthStore.getLoginHeader(ctx.sourceKey);
        }

        public Map<String, String> getLoginHeaderMap() {
            return parseHeaderMap(getLoginHeader());
        }

        public void putLoginHeader(String hdr) {
            String v = hdr == null ? "" : hdr;
            ctx.variables.put("__login_header__", v);
            if (!ctx.sourceKey.isBlank()) {
                SourceAuthStore.putLoginHeader(ctx.sourceKey, v);
            }
        }

        public void removeLoginHeader() {
            ctx.variables.remove("__login_header__");
            if (!ctx.sourceKey.isBlank()) {
                SourceAuthStore.putLoginHeader(ctx.sourceKey, "");
            }
        }

        public Map<String, String> getHeaderMap() {
            Map<String, String> out = parseHeaderMap(ctx.headerRaw);
            out.putAll(getLoginHeaderMap());
            return out;
        }
    }

    public static final class CookieBridge {
        public String getCookie(String url) { return OnlineHttpClient.getCookie(url); }
        public String getCookie(String url, String key) {
            String all = OnlineHttpClient.getCookie(url);
            if (key == null || key.isBlank() || all.isBlank()) return all;
            for (String part : all.split(";")) {
                String p = part.trim();
                int eq = p.indexOf('=');
                if (eq > 0 && p.substring(0, eq).trim().equals(key)) {
                    return p.substring(eq + 1).trim();
                }
            }
            return "";
        }
        public void setCookie(String url, String cookie) { OnlineHttpClient.setCookie(url, cookie); }
        public void removeCookie(String url) { OnlineHttpClient.removeCookie(url); }
    }

    public static final class CacheBridge {
        public String get(String key) { return key == null ? null : MEMORY_CACHE.get(key); }
        public String getFromMemory(String key) { return get(key); }
        public void put(String key, String value) {
            if (key != null) {
                if (value == null) MEMORY_CACHE.remove(key);
                else MEMORY_CACHE.put(key, value);
            }
        }
        public void put(String key, String value, int saveTimeSeconds) { put(key, value); }
        public void putMemory(String key, Object value) {
            if (key != null) {
                if (value == null) MEMORY_CACHE.remove(key);
                else MEMORY_CACHE.put(key, stringify(value));
            }
        }
        public void delete(String key) { if (key != null) MEMORY_CACHE.remove(key); }
        public void deleteMemory(String key) { delete(key); }
    }

    /** 轻量 org.jsoup.Jsoup.parse(html) 兼容桥（基于内置 HtmlParser / HtmlCss，零外部依赖）。 */
    public static final class JsoupBridge {
        private final com.mcphone.addon.onlinereader.data.rule.html.HtmlNode singleNode;
        private final List<HtmlElement> elements;

        JsoupBridge(com.mcphone.addon.onlinereader.data.rule.html.HtmlNode singleNode, List<HtmlElement> elements) {
            this.singleNode = singleNode;
            this.elements = elements != null ? elements : List.of();
        }

        private HtmlElement firstElement() {
            if (singleNode instanceof HtmlElement e) return e;
            return elements.isEmpty() ? null : elements.get(0);
        }

        public JsoupBridge select(String css) {
            if (css == null || css.isBlank()) return new JsoupBridge(null, List.of());
            List<HtmlElement> out = new ArrayList<>();
            try {
                if (singleNode != null) {
                    out.addAll(singleNode.select(css));
                } else {
                    for (HtmlElement el : elements) {
                        out.addAll(el.selectWithin(css));
                    }
                }
            } catch (RuntimeException ignored) {
            }
            return new JsoupBridge(null, out);
        }

        public JsoupBridge selectFirst(String css) {
            JsoupBridge res = select(css);
            HtmlElement first = res.firstElement();
            return first == null ? new JsoupBridge(null, List.of()) : new JsoupBridge(first, List.of(first));
        }

        public JsoupBridge getElementById(String id) {
            if (id == null || id.isBlank()) return new JsoupBridge(null, List.of());
            return selectFirst("#" + id.trim());
        }

        public JsoupBridge getElementsByTag(String tag) {
            return tag == null || tag.isBlank() ? new JsoupBridge(null, List.of()) : select(tag.trim());
        }

        public JsoupBridge getElementsByClass(String cls) {
            return cls == null || cls.isBlank() ? new JsoupBridge(null, List.of()) : select("." + cls.trim());
        }

        public JsoupBridge first() {
            HtmlElement el = firstElement();
            return el == null ? new JsoupBridge(null, List.of()) : new JsoupBridge(el, List.of(el));
        }

        public JsoupBridge last() {
            if (singleNode instanceof HtmlElement e) return this;
            if (elements.isEmpty()) return new JsoupBridge(null, List.of());
            HtmlElement el = elements.get(elements.size() - 1);
            return new JsoupBridge(el, List.of(el));
        }

        public JsoupBridge get(int index) {
            return eq(index);
        }

        public JsoupBridge eq(int index) {
            if (singleNode instanceof HtmlElement e) {
                return index == 0 ? this : new JsoupBridge(null, List.of());
            }
            if (index >= 0 && index < elements.size()) {
                HtmlElement el = elements.get(index);
                return new JsoupBridge(el, List.of(el));
            }
            return new JsoupBridge(null, List.of());
        }

        public int size() {
            return singleNode != null ? (singleNode instanceof HtmlElement ? 1 : 0) : elements.size();
        }

        public boolean isEmpty() {
            return singleNode == null && elements.isEmpty();
        }

        public String attr(String key) {
            if (key == null || key.isBlank()) return "";
            if (singleNode instanceof HtmlElement e) return e.attr(key);
            for (HtmlElement el : elements) {
                if (el.hasAttr(key)) return el.attr(key);
            }
            return "";
        }

        public String val() {
            return attr("value");
        }

        public String text() {
            if (singleNode != null) return singleNode.text();
            StringBuilder sb = new StringBuilder();
            for (HtmlElement el : elements) {
                String t = el.text();
                if (!t.isEmpty()) {
                    if (sb.length() > 0) sb.append(' ');
                    sb.append(t);
                }
            }
            return sb.toString();
        }

        public String ownText() {
            HtmlElement el = firstElement();
            return el == null ? "" : el.ownText();
        }

        public String html() {
            if (singleNode != null) return singleNode.html();
            StringBuilder sb = new StringBuilder();
            for (HtmlElement el : elements) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(el.html());
            }
            return sb.toString();
        }

        public String outerHtml() {
            if (singleNode != null) return singleNode.outerHtml();
            StringBuilder sb = new StringBuilder();
            for (HtmlElement el : elements) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(el.outerHtml());
            }
            return sb.toString();
        }

        public List<String> eachAttr(String key) {
            List<String> out = new ArrayList<>();
            if (key == null || key.isBlank()) return out;
            if (singleNode instanceof HtmlElement e) {
                String v = e.attr(key);
                if (!v.isEmpty()) out.add(v);
                return out;
            }
            for (HtmlElement el : elements) {
                String v = el.attr(key);
                if (!v.isEmpty()) out.add(v);
            }
            return out;
        }

        public List<String> eachText() {
            List<String> out = new ArrayList<>();
            if (singleNode != null) {
                String t = singleNode.text();
                if (!t.isEmpty()) out.add(t);
                return out;
            }
            for (HtmlElement el : elements) {
                String t = el.text();
                if (!t.isEmpty()) out.add(t);
            }
            return out;
        }

        @Override public String toString() { return outerHtml(); }
    }

    /** 轻量对称加解密桥（对应 Legado/Hutool java.createSymmetricCrypto，支持 AES / DES / DESede）。 */
    public static final class SymmetricCryptoBridge {
        private final String transformation;
        private final String algorithm;
        private final boolean zeroPadding;
        private final byte[] key;
        private final byte[] iv;

        SymmetricCryptoBridge(String transformation, byte[] key, byte[] iv) {
            String raw = (transformation == null || transformation.isBlank()) ? "AES/ECB/PKCS5Padding" : transformation.trim();
            String[] parts = raw.split("/");
            String algRaw = parts[0].trim();
            if (algRaw.equalsIgnoreCase("aes")) this.algorithm = "AES";
            else if (algRaw.equalsIgnoreCase("des")) this.algorithm = "DES";
            else if (algRaw.equalsIgnoreCase("desede") || algRaw.equalsIgnoreCase("3des")) this.algorithm = "DESede";
            else this.algorithm = algRaw.toUpperCase(Locale.ROOT);

            String mode = parts.length > 1 ? parts[1].trim().toUpperCase(Locale.ROOT) : "ECB";
            String padRaw = parts.length > 2 ? parts[2].trim() : "PKCS5Padding";
            this.zeroPadding = padRaw.equalsIgnoreCase("ZeroPadding");
            String jcePad;
            if (padRaw.equalsIgnoreCase("PKCS7Padding") || padRaw.equalsIgnoreCase("PKCS5Padding")) {
                jcePad = "PKCS5Padding";
            } else if (this.zeroPadding || padRaw.equalsIgnoreCase("NoPadding")) {
                jcePad = "NoPadding";
            } else {
                jcePad = padRaw;
            }
            this.transformation = this.algorithm + "/" + mode + "/" + jcePad;
            this.key = key == null ? new byte[0] : key;
            this.iv = iv;
        }

        public byte[] encrypt(Object dataObj) {
            try {
                byte[] plain = toByteArray(dataObj);
                javax.crypto.Cipher cipher = initCipher(javax.crypto.Cipher.ENCRYPT_MODE);
                if (zeroPadding) {
                    int bs = cipher.getBlockSize();
                    if (bs > 0 && (plain.length % bs != 0 || plain.length == 0)) {
                        int paddedLen = ((plain.length / bs) + 1) * bs;
                        byte[] padded = new byte[paddedLen];
                        System.arraycopy(plain, 0, padded, 0, plain.length);
                        plain = padded;
                    }
                }
                return cipher.doFinal(plain);
            } catch (Exception e) {
                OnlineReaderAddon.warn("对称加密失败 ({}): {}", transformation, e.toString());
                return new byte[0];
            }
        }

        public String encryptBase64(Object dataObj) {
            byte[] out = encrypt(dataObj);
            return out.length == 0 ? "" : Base64.getEncoder().encodeToString(out);
        }

        public String encryptHex(Object dataObj) {
            return toHex(encrypt(dataObj));
        }

        public byte[] decrypt(Object dataObj) {
            try {
                byte[] input = decodeCipherInput(dataObj);
                if (input.length == 0) return new byte[0];
                javax.crypto.Cipher cipher = initCipher(javax.crypto.Cipher.DECRYPT_MODE);
                byte[] out = cipher.doFinal(input);
                if (zeroPadding) {
                    int end = out.length;
                    while (end > 0 && out[end - 1] == 0) end--;
                    if (end < out.length) {
                        byte[] trimmed = new byte[end];
                        System.arraycopy(out, 0, trimmed, 0, end);
                        return trimmed;
                    }
                }
                return out;
            } catch (Exception e) {
                OnlineReaderAddon.warn("对称解密失败 ({}): {}", transformation, e.toString());
                return new byte[0];
            }
        }

        public String decryptStr(Object dataObj) {
            byte[] out = decrypt(dataObj);
            return out.length == 0 ? "" : new String(out, StandardCharsets.UTF_8);
        }

        private javax.crypto.Cipher initCipher(int mode) throws Exception {
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance(transformation);
            javax.crypto.spec.SecretKeySpec keySpec = new javax.crypto.spec.SecretKeySpec(key, algorithm);
            if (iv != null && iv.length > 0 && !transformation.contains("/ECB/")) {
                cipher.init(mode, keySpec, new javax.crypto.spec.IvParameterSpec(iv));
            } else {
                cipher.init(mode, keySpec);
            }
            return cipher;
        }

        private byte[] decodeCipherInput(Object dataObj) {
            if (dataObj == null) return new byte[0];
            if (dataObj instanceof byte[] b) return b;
            String s = stringify(dataObj).trim();
            if (s.isEmpty()) return new byte[0];
            String clean = s.replaceAll("\\s+", "");
            int blockChars = ("DES".equals(algorithm) || "DESede".equals(algorithm)) ? 16 : 32;
            if (clean.length() >= blockChars && clean.length() % blockChars == 0 && isAllHex(clean)) {
                byte[] hex = new byte[clean.length() / 2];
                for (int i = 0; i < hex.length; i++) {
                    hex[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
                }
                return hex;
            }
            try {
                return Base64.getDecoder().decode(clean);
            } catch (IllegalArgumentException notB64) {
                return s.getBytes(StandardCharsets.UTF_8);
            }
        }
    }

    private static byte[] toByteArray(Object obj) {
        if (obj == null) return new byte[0];
        if (obj instanceof byte[] b) return b;
        if (obj instanceof List<?> list) {
            byte[] out = new byte[list.size()];
            for (int i = 0; i < list.size(); i++) {
                Object item = list.get(i);
                if (item instanceof Number n) out[i] = n.byteValue();
            }
            return out;
        }
        return stringify(obj).getBytes(StandardCharsets.UTF_8);
    }

    private static String toHex(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    private static boolean isAllHex(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!ok) return false;
        }
        return true;
    }

    // =========================================================================
    //  URL + Header 解析工具
    // =========================================================================

    /**
     * 查找 Legado URL 附加 JSON 选项前的逗号位置（兼容 {@code ",{"}、{@code ", {"}、{@code ",\n{"}）。
     * 找不到合法的尾随 JSON 对象时返回 -1。
     */
    public static int findUrlOptionComma(String spec) {
        if (spec == null || spec.isEmpty()) return -1;
        String trimmed = spec.trim();
        if (!trimmed.endsWith("}")) return -1;
        int idx = spec.indexOf(',');
        while (idx > 0 && idx < spec.length()) {
            int j = idx + 1;
            while (j < spec.length() && Character.isWhitespace(spec.charAt(j))) j++;
            if (j < spec.length() && spec.charAt(j) == '{') {
                return idx;
            }
            idx = spec.indexOf(',', idx + 1);
        }
        return -1;
    }

    public static OnlineHttpClient.Response fetchLegadoUrl(String urlSpec, String fallbackHeaderRaw) throws IOException {
        String raw = urlSpec == null ? "" : urlSpec.trim();
        String url = raw;
        String method = "GET";
        String body = null;
        Charset charset = null;
        Map<String, String> headers = parseHeaderMap(fallbackHeaderRaw);

        // 支持 Legado UrlOption: 兼容 ",{" / ", {" / ",\n{" 以及单引号/宽松 JSON 写法
        int comma = findUrlOptionComma(raw);
        if (comma > 0) {
            url = raw.substring(0, comma).trim();
            String optStr = raw.substring(comma + 1).trim();
            JsonObject obj = parseLenientJsonObject(optStr);
            if (obj != null) {
                if (obj.has("method") && obj.get("method").isJsonPrimitive()) {
                    method = obj.get("method").getAsString().toUpperCase(Locale.ROOT);
                }
                if (obj.has("body") && !obj.get("body").isJsonNull()) {
                    JsonElement b = obj.get("body");
                    body = b.isJsonPrimitive() ? b.getAsString() : b.toString();
                }
                if (obj.has("charset") && obj.get("charset").isJsonPrimitive()) {
                    try { charset = Charset.forName(obj.get("charset").getAsString()); } catch (Exception ignored) {}
                }
                if (obj.has("headers")) {
                    JsonElement hEl = obj.get("headers");
                    if (hEl.isJsonObject()) {
                        for (Map.Entry<String, JsonElement> e : hEl.getAsJsonObject().entrySet()) {
                            if (e.getValue().isJsonPrimitive()) {
                                headers.put(e.getKey(), e.getValue().getAsString());
                            }
                        }
                    } else if (hEl.isJsonPrimitive()) {
                        headers.putAll(parseHeaderMap(hEl.getAsString()));
                    }
                }
            }
        }

        String cookies = headers.remove("Cookie");
        if (cookies == null) cookies = headers.remove("cookie");
        OnlineHttpClient.HttpOptions opts = new OnlineHttpClient.HttpOptions(
                method, body, headers.isEmpty() ? null : headers, cookies, charset);
        return OnlineHttpClient.fetch(url, opts);
    }

    /** 宽松解析 JSON 对象（兼容 Legado 书源常见的单引号键值、未加引号键名与尾随逗号）。 */
    @SuppressWarnings("deprecation")
    public static JsonObject parseLenientJsonObject(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            com.google.gson.stream.JsonReader reader =
                    new com.google.gson.stream.JsonReader(new java.io.StringReader(json.trim()));
            reader.setLenient(true);
            JsonElement el = JsonParser.parseReader(reader);
            return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Map<String, String> parseHeaderMap(String headerRaw) {
        Map<String, String> map = new LinkedHashMap<>();
        if (headerRaw == null || headerRaw.isBlank()) return map;
        String s = headerRaw.trim();
        if (s.startsWith("{") && s.endsWith("}")) {
            JsonObject obj = parseLenientJsonObject(s);
            if (obj != null) {
                for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                    if (e.getValue().isJsonPrimitive()) {
                        map.put(e.getKey(), e.getValue().getAsString());
                    }
                }
            }
        }
        return map;
    }

    private static RuleEngine.Page toPage(Object content, String baseUrl) {
        if (content instanceof HtmlElement el) {
            return new RuleEngine.Page(el, baseUrl);
        }
        if (content instanceof RuleEngine.Page p) {
            return p;
        }
        return RuleEngine.Page.ofHtml(stringify(content), baseUrl);
    }

    /** 支持常见 Jayway JSONPath 子集：$.a.b、$..key、[*]、[n]、[start:end]。 */
    static List<JsonElement> evalSimpleJsonPath(JsonElement root, String expr) {
        if (root == null || expr == null || expr.isBlank()) return List.of();
        String p = expr.trim();
        if (p.regionMatches(true, 0, "@json:", 0, 6)) p = p.substring(6).trim();
        if (p.startsWith("$")) p = p.substring(1);

        List<String> steps = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c == '.') {
                if (i + 1 < p.length() && p.charAt(i + 1) == '.') {
                    if (cur.length() > 0) { steps.add(cur.toString()); cur.setLength(0); }
                    steps.add("**");
                    i++;
                } else {
                    if (cur.length() > 0) { steps.add(cur.toString()); cur.setLength(0); }
                }
            } else if (c == '[') {
                if (cur.length() > 0) { steps.add(cur.toString()); cur.setLength(0); }
                int close = p.indexOf(']', i + 1);
                if (close < 0) break;
                steps.add("[" + p.substring(i + 1, close).trim() + "]");
                i = close;
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) steps.add(cur.toString());

        List<JsonElement> current = new ArrayList<>();
        current.add(root);
        for (int s = 0; s < steps.size(); s++) {
            String step = steps.get(s);
            List<JsonElement> next = new ArrayList<>();
            if ("**".equals(step)) {
                if (s + 1 < steps.size()) {
                    String targetKey = steps.get(++s);
                    for (JsonElement node : current) collectKeyDeep(node, targetKey, next);
                }
            } else if (step.startsWith("[") && step.endsWith("]")) {
                String inner = step.substring(1, step.length() - 1).trim();
                for (JsonElement node : current) {
                    if ("*".equals(inner)) {
                        if (node.isJsonArray()) {
                            for (JsonElement item : node.getAsJsonArray()) next.add(item);
                        } else if (node.isJsonObject()) {
                            for (var e : node.getAsJsonObject().entrySet()) next.add(e.getValue());
                        }
                    } else if (inner.contains(":")) {
                        if (node.isJsonArray()) {
                            var arr = node.getAsJsonArray();
                            String[] parts = inner.split(":", -1);
                            int from = parts[0].isBlank() ? 0 : parseIntOr(parts[0], 0);
                            int to = (parts.length < 2 || parts[1].isBlank()) ? arr.size() : parseIntOr(parts[1], arr.size());
                            from = Math.max(0, Math.min(arr.size(), from));
                            to = Math.max(from, Math.min(arr.size(), to));
                            for (int i = from; i < to; i++) next.add(arr.get(i));
                        }
                    } else {
                        int idx = parseIntOr(inner, -1);
                        if (idx >= 0 && node.isJsonArray()) {
                            var arr = node.getAsJsonArray();
                            if (idx < arr.size()) next.add(arr.get(idx));
                        } else if (node.isJsonObject()) {
                            String key = inner.replace("\"", "").replace("'", "");
                            if (node.getAsJsonObject().has(key)) next.add(node.getAsJsonObject().get(key));
                        }
                    }
                }
            } else {
                for (JsonElement node : current) {
                    if (node.isJsonObject() && node.getAsJsonObject().has(step)) {
                        next.add(node.getAsJsonObject().get(step));
                    } else if (node.isJsonArray()) {
                        for (JsonElement item : node.getAsJsonArray()) {
                            if (item.isJsonObject() && item.getAsJsonObject().has(step)) {
                                next.add(item.getAsJsonObject().get(step));
                            }
                        }
                    }
                }
            }
            current = next;
            if (current.isEmpty()) break;
        }
        return current;
    }

    private static void collectKeyDeep(JsonElement node, String key, List<JsonElement> out) {
        if (node == null || node.isJsonNull()) return;
        if (node.isJsonObject()) {
            var obj = node.getAsJsonObject();
            if (obj.has(key)) out.add(obj.get(key));
            for (var e : obj.entrySet()) collectKeyDeep(e.getValue(), key, out);
        } else if (node.isJsonArray()) {
            for (JsonElement item : node.getAsJsonArray()) collectKeyDeep(item, key, out);
        }
    }

    private static int parseIntOr(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return def; }
    }

    // =========================================================================
    //  Rhino 反射探测与值拆箱
    // =========================================================================

    private static EngineHandles resolveEngine() {
        if (engineProbed) return engine;
        synchronized (LegadoJsRuntime.class) {
            if (engineProbed) return engine;
            for (String pkg : RHINO_PREFIXES) {
                EngineHandles h = tryLoad(pkg);
                if (h != null) {
                    engine = h;
                    engineProbed = true;
                    return h;
                }
            }
            engineProbed = true;
            return null;
        }
    }

    private static EngineHandles tryLoad(String pkg) {
        try {
            ClassLoader cl = LegadoJsRuntime.class.getClassLoader();
            Class<?> contextCls = Class.forName(pkg + ".Context", true, cl);
            Class<?> scriptableCls = Class.forName(pkg + ".Scriptable", true, cl);
            Class<?> scriptableObjectCls = Class.forName(pkg + ".ScriptableObject", true, cl);
            Class<?> undefinedCls = Class.forName(pkg + ".Undefined", true, cl);
            Class<?> wrapperCls = Class.forName(pkg + ".Wrapper", true, cl);
            Class<?> nativeArrayCls = Class.forName(pkg + ".NativeArray", true, cl);
            Class<?> nativeObjectCls = Class.forName(pkg + ".NativeObject", true, cl);

            Method contextEnter = contextCls.getMethod("enter");
            Method contextExit = contextCls.getMethod("exit");
            Method initStandardObjects = contextCls.getMethod("initStandardObjects");
            Method initSafeStandardObjects = findOptionalMethod(contextCls, "initSafeStandardObjects");
            Method setOptimizationLevel = findOptionalMethod(contextCls, "setOptimizationLevel", int.class);
            Method setLanguageVersion = findOptionalMethod(contextCls, "setLanguageVersion", int.class);
            Method evaluateString = contextCls.getMethod(
                    "evaluateString", scriptableCls, String.class, String.class, int.class, Object.class);
            Method compileString = findOptionalMethod(
                    contextCls, "compileString", String.class, String.class, int.class, Object.class);
            Method scriptExec = null;
            try {
                Class<?> scriptCls = Class.forName(pkg + ".Script", true, cl);
                scriptExec = findOptionalMethod(scriptCls, "exec", contextCls, scriptableCls);
            } catch (Throwable ignored) {
            }
            Method newObject = findOptionalMethod(contextCls, "newObject", scriptableCls);
            Method setPrototype = findOptionalMethod(scriptableCls, "setPrototype", scriptableCls);
            Method setParentScope = findOptionalMethod(scriptableCls, "setParentScope", scriptableCls);
            Method sealObject = findOptionalMethod(scriptableObjectCls, "sealObject");
            Method javaToJS = contextCls.getMethod("javaToJS", Object.class, scriptableCls);
            Method putProperty = scriptableObjectCls.getMethod("putProperty", scriptableCls, String.class, Object.class);
            Method unwrap = wrapperCls.getMethod("unwrap");
            Method arrayLength = nativeArrayCls.getMethod("getLength");
            Method arrayGet = scriptableCls.getMethod("get", int.class, scriptableCls);
            Method getIds = scriptableCls.getMethod("getIds");
            Method getByName = scriptableCls.getMethod("get", String.class, scriptableCls);
            Method getProperty = findOptionalMethod(scriptableObjectCls, "getProperty", scriptableCls, String.class);
            Object notFoundSentinel = null;
            try {
                notFoundSentinel = scriptableCls.getField("NOT_FOUND").get(null);
            } catch (Throwable ignored) {
            }

            Method getRegExpProxy = null;
            Method setRegExpProxy = null;
            Constructor<?> regExpImplCtor = null;
            Method regExpRegister = null;
            try {
                Class<?> scriptRuntimeCls = Class.forName(pkg + ".ScriptRuntime", true, cl);
                Class<?> regExpProxyCls = Class.forName(pkg + ".RegExpProxy", true, cl);
                Class<?> regExpImplCls = Class.forName(pkg + ".regexp.RegExpImpl", true, cl);
                getRegExpProxy = scriptRuntimeCls.getMethod("getRegExpProxy", contextCls);
                setRegExpProxy = scriptRuntimeCls.getMethod("setRegExpProxy", contextCls, regExpProxyCls);
                regExpImplCtor = regExpImplCls.getConstructor();
                regExpRegister = findOptionalMethod(regExpImplCls, "register", scriptableObjectCls, boolean.class);
            } catch (Throwable ignored) {
            }

            Method setClassShutter = null;
            Object shutterProxy = null;
            try {
                Class<?> shutterCls = Class.forName(pkg + ".ClassShutter", true, cl);
                setClassShutter = contextCls.getMethod("setClassShutter", shutterCls);
                shutterProxy = Proxy.newProxyInstance(cl, new Class<?>[]{shutterCls},
                        (proxy, method, args) -> {
                            if ("visibleToScripts".equals(method.getName()) && args != null && args.length == 1) {
                                return isAllowedClass(String.valueOf(args[0]));
                            }
                            return false;
                        });
            } catch (Throwable ignored) {
            }

            return new EngineHandles(
                    pkg, contextEnter, contextExit, initStandardObjects, initSafeStandardObjects,
                    setOptimizationLevel, setLanguageVersion, evaluateString, compileString, scriptExec,
                    newObject, setPrototype, setParentScope, sealObject,
                    javaToJS, putProperty,
                    setClassShutter, shutterProxy, undefinedCls, wrapperCls, unwrap,
                    nativeArrayCls, nativeObjectCls, arrayLength, arrayGet, getIds, getByName,
                    getProperty, notFoundSentinel, getRegExpProxy, setRegExpProxy, regExpImplCtor, regExpRegister);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method findOptionalMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            return cls.getMethod(name, params);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static boolean isAllowedClass(String className) {
        if (className == null) return false;
        if (className.startsWith("com.mcphone.addon.onlinereader.data.rule.LegadoJsRuntime$")) return true;
        if (className.startsWith("com.mcphone.addon.onlinereader.data.rule.html.")) return true;
        if (className.startsWith("java.util.ImmutableCollections$")) return true;
        if (className.startsWith("java.util.Collections$")) return true;
        if (className.equals("[B") || className.equals("[C") || className.equals("[I")
                || className.equals("[Ljava.lang.String;") || className.equals("[Ljava.lang.Object;")) return true;
        return className.equals("java.lang.String")
                || className.equals("java.lang.StringBuilder")
                || className.equals("java.lang.CharSequence")
                || className.equals("java.lang.Boolean")
                || className.equals("java.lang.Integer")
                || className.equals("java.lang.Long")
                || className.equals("java.lang.Double")
                || className.equals("java.lang.Float")
                || className.equals("java.lang.Number")
                || className.equals("java.lang.Math")
                || className.equals("java.lang.Object")
                || className.equals("java.util.List")
                || className.equals("java.util.ArrayList")
                || className.equals("java.util.LinkedList")
                || className.equals("java.util.Map")
                || className.equals("java.util.HashMap")
                || className.equals("java.util.LinkedHashMap")
                || className.equals("java.util.Collections")
                || className.equals("java.util.Arrays")
                || className.equals("java.util.regex.Pattern")
                || className.equals("java.util.regex.Matcher")
                || className.equals("java.net.URLEncoder")
                || className.equals("java.net.URLDecoder");
    }

    private static void putProp(EngineHandles h, Object scope, String name, Object value) throws Exception {
        Object jsVal = h.javaToJS.invoke(null, value, scope);
        h.putProperty.invoke(null, scope, name, jsVal);
    }

    private static Object unwrapJsValue(EngineHandles h, Object val) throws Exception {
        if (val == null) return null;
        if (h.undefinedCls.isInstance(val)) return null;
        if (h.wrapperCls.isInstance(val)) {
            return h.unwrap.invoke(val);
        }
        if (h.nativeArrayCls.isInstance(val)) {
            long len = ((Number) h.arrayLength.invoke(val)).longValue();
            int cap = (int) Math.min(len, 2000L);
            List<Object> list = new ArrayList<>(cap);
            for (int i = 0; i < cap; i++) {
                Object elem = h.arrayGet.invoke(val, i, val);
                list.add(unwrapJsValue(h, elem));
            }
            return list;
        }
        if (h.nativeObjectCls.isInstance(val)) {
            Object[] ids = (Object[]) h.getIds.invoke(val);
            Map<String, Object> map = new LinkedHashMap<>();
            if (ids != null) {
                for (Object id : ids) {
                    String k = String.valueOf(id);
                    Object v = h.getByName.invoke(val, k, val);
                    map.put(k, unwrapJsValue(h, v));
                }
            }
            return map;
        }
        return val;
    }

    private record EngineHandles(
            String pkg,
            Method contextEnter,
            Method contextExit,
            Method initStandardObjects,
            Method initSafeStandardObjects,
            Method setOptimizationLevel,
            Method setLanguageVersion,
            Method evaluateString,
            Method compileString,
            Method scriptExec,
            Method newObject,
            Method setPrototype,
            Method setParentScope,
            Method sealObject,
            Method javaToJS,
            Method putProperty,
            Method setClassShutter,
            Object classShutterProxy,
            Class<?> undefinedCls,
            Class<?> wrapperCls,
            Method unwrap,
            Class<?> nativeArrayCls,
            Class<?> nativeObjectCls,
            Method arrayLength,
            Method arrayGet,
            Method getIds,
            Method getByName,
            Method getProperty,
            Object notFoundSentinel,
            Method getRegExpProxy,
            Method setRegExpProxy,
            Constructor<?> regExpImplCtor,
            Method regExpRegister
    ) {}

    /** 纯内存受控 Cipher 桥（供 Legado 脚本通过 Packages.javax.crypto.Cipher 执行 AES-GCM/CBC/ECB 等加解密）。 */
    public static final class CipherBridge {
        private final String transformation;
        private javax.crypto.Cipher cipher;

        CipherBridge(String transformation) {
            this.transformation = (transformation == null || transformation.isBlank())
                    ? "AES/ECB/PKCS5Padding" : transformation.trim();
        }

        public void init(int opmode, Object keySpec) throws Exception {
            init(opmode, keySpec, null);
        }

        public void init(int opmode, Object keySpec, Object paramSpec) throws Exception {
            javax.crypto.Cipher c = javax.crypto.Cipher.getInstance(transformation);
            byte[] keyBytes = extractBytesField(keySpec, "key");
            String algo = extractStringField(keySpec, "algorithm");
            if (algo == null || algo.isBlank()) {
                int slash = transformation.indexOf('/');
                algo = slash > 0 ? transformation.substring(0, slash) : transformation;
            }
            javax.crypto.spec.SecretKeySpec secretKey = new javax.crypto.spec.SecretKeySpec(keyBytes, algo);
            if (paramSpec == null) {
                c.init(opmode, secretKey);
            } else {
                String kind = extractStringField(paramSpec, "__kind");
                byte[] ivBytes = extractBytesField(paramSpec, "iv");
                if ("GCMParameterSpec".equals(kind)) {
                    int tLen = extractIntField(paramSpec, "tLen", 128);
                    c.init(opmode, secretKey, new javax.crypto.spec.GCMParameterSpec(tLen, ivBytes));
                } else {
                    c.init(opmode, secretKey, new javax.crypto.spec.IvParameterSpec(ivBytes));
                }
            }
            this.cipher = c;
        }

        public byte[] doFinal(Object input) throws Exception {
            if (cipher == null) throw new IllegalStateException("Cipher not initialized");
            return cipher.doFinal(toByteArray(input));
        }

        private static Object readProp(Object obj, String name) {
            if (obj == null) return null;
            if (obj instanceof Map<?, ?> map) return map.get(name);
            EngineHandles h = resolveEngine();
            if (h != null && h.getByName != null) {
                try {
                    Object v = h.getByName.invoke(obj, name, obj);
                    if (v == null || v == h.notFoundSentinel || h.undefinedCls.isInstance(v)) return null;
                    return h.unwrap != null && h.wrapperCls.isInstance(v) ? h.unwrap.invoke(v) : v;
                } catch (Throwable ignored) {
                }
            }
            return null;
        }

        private static byte[] extractBytesField(Object obj, String name) {
            Object v = readProp(obj, name);
            return v == null ? toByteArray(obj) : toByteArray(v);
        }

        private static String extractStringField(Object obj, String name) {
            Object v = readProp(obj, name);
            return v == null ? "" : stringify(v);
        }

        private static int extractIntField(Object obj, String name, int def) {
            Object v = readProp(obj, name);
            if (v instanceof Number n) return n.intValue();
            if (v != null) {
                try { return Integer.parseInt(stringify(v).trim()); } catch (NumberFormatException ignored) {}
            }
            return def;
        }
    }

    private static long parseChineseNum(String cn) {
        if (cn == null || cn.isEmpty()) return -1;
        long total = 0;
        long section = 0;
        long num = 0;
        boolean any = false;
        for (int i = 0; i < cn.length(); i++) {
            char c = cn.charAt(i);
            int d = switch (c) {
                case '零', '〇' -> 0;
                case '一' -> 1;
                case '二', '两' -> 2;
                case '三' -> 3;
                case '四' -> 4;
                case '五' -> 5;
                case '六' -> 6;
                case '七' -> 7;
                case '八' -> 8;
                case '九' -> 9;
                default -> -1;
            };
            if (d >= 0) {
                num = d;
                any = true;
                continue;
            }
            long unit = switch (c) {
                case '十' -> 10;
                case '百' -> 100;
                case '千' -> 1000;
                case '万' -> 10_000;
                case '亿' -> 100_000_000;
                default -> -1;
            };
            if (unit < 0) return -1;
            any = true;
            if (unit >= 10_000) {
                section = (section + num) * unit;
                total += section;
                section = 0;
                num = 0;
            } else {
                long factor = (num == 0 && unit == 10 && section == 0 && total == 0) ? 1 : num;
                section += factor * unit;
                num = 0;
            }
        }
        return any ? total + section + num : -1;
    }
}
