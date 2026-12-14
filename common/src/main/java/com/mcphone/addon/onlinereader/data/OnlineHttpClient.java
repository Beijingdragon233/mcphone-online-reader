package com.mcphone.addon.onlinereader.data;

import com.mcphone.addon.onlinereader.OnlineReaderAddon;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * 在线书源与订阅源的统一 HTTP 抓取通道 —— 基于 {@link HttpClient}（HTTP/2 多路复用 + 长连接池）。
 *
 * <h2>特性</h2>
 * <ul>
 *   <li>全局共享长连接池与独立守护 I/O 线程池，不与 Minecraft {@code Util.backgroundExecutor()} 争抢线程；</li>
 *   <li>遇到老旧站点 HTTP/2 协议异常（{@code RST_STREAM} / {@code GOAWAY}）自动降级 HTTP/1.1 重试一次；</li>
 *   <li>支持用户可选「宽容证书模式」（{@link #setLenientTls(boolean)}），默认严格校验，开启后可兼容过期/自签名证书的小说站；</li>
 *   <li>自动清洗 URL 尾部 {@code #fragment}、主机名旁多余空白与非 ASCII 路径字符，支持完整响应头与多条 {@code Set-Cookie} 回传。</li>
 * </ul>
 */
public final class OnlineHttpClient {

    private OnlineHttpClient() {}

    /** 单次响应体的上限。一章正文几十 KB，一本书缓存几 MB；16 MB 之外都是放错的东西 */
    public static final int MAX_RESPONSE_BYTES = 16 * 1024 * 1024;

    /** 封面图片等二进制资源的默认上限（2 MB） */
    public static final int MAX_IMAGE_BYTES = 2 * 1024 * 1024;

    /** 有声书单章音频或长段语音的默认上限（32 MB） */
    public static final int MAX_AUDIO_BYTES = 32 * 1024 * 1024;

    private static final int CONNECT_MS = 5_000;
    private static final int READ_MS = 8_000;
    private static final int AUDIO_READ_MS = 25_000;
    private static final int MAX_REDIRECTS = 6;

    /** 默认 UA。不少小说站对空 UA 直接回 403，这是这类站点最常见的反爬下限 */
    private static final String DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/124.0 Safari/537.36";

    /** java.net.http.HttpRequest 禁止用户手动覆盖的受限头（小写）。 */
    private static final Set<String> RESTRICTED_HEADERS = Set.of(
            "connection", "content-length", "expect", "host", "upgrade", "date", "via"
    );

    private static final AtomicInteger IO_THREAD_SEQ = new AtomicInteger(1);

    private static final ExecutorService IO_EXECUTOR = createIoExecutor();

    private static final HttpClient STRICT_CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_2)
            .connectTimeout(Duration.ofMillis(CONNECT_MS))
            .followRedirects(HttpClient.Redirect.NEVER)
            .executor(IO_EXECUTOR)
            .build();

    private static volatile boolean lenientTls;
    private static volatile HttpClient lenientClient;

    /** 按域存的 Cookie（启动时懒加载自 cookies.json，变更后异步防抖落盘）。 */
    private static final Map<String, String> COOKIE_JAR = new LinkedHashMap<>();
    private static volatile boolean cookiesLoaded;
    private static volatile boolean cookieDirty;
    private static final java.util.concurrent.atomic.AtomicBoolean COOKIE_FLUSH_SCHEDULED =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final com.google.gson.Gson COOKIE_GSON = new com.google.gson.GsonBuilder().setPrettyPrinting().create();

    /** 一次二进制资源抓取结果（音频流 / TTS 响应）。 */
    public record BinaryResponse(int status, String url, String contentType, byte[] bytes) {
        public BinaryResponse {
            url = url == null ? "" : url;
            contentType = contentType == null ? "" : contentType;
            bytes = bytes == null ? new byte[0] : bytes;
        }
    }

    /** 一次抓取的结果（携带响应头供 Legado JS 规则读取 Location / Set-Cookie 等）。 */
    public record Response(int status, String url, String body, Map<String, List<String>> headers) {
        public Response(int status, String url, String body) {
            this(status, url, body, Map.of());
        }

        public Response {
            url = url == null ? "" : url;
            body = body == null ? "" : body;
            headers = headers == null ? Map.of() : headers;
        }
    }

    /**
     * 抓取选项。null/空串都表示"没指定，用默认"。
     *
     * @param method   "GET" / "POST" / "HEAD"（大小写不限）
     * @param body     POST 的请求体（URL 编码后的表单串）
     * @param headers  额外请求头，会覆盖同名默认值
     * @param cookies  书源自带的 Cookie 串（legado 的 bookSourceHeader 里常塞这个）
     * @param charset  强制编码；null 时走自动判定
     */
    public record HttpOptions(String method, String body, Map<String, String> headers,
                              String cookies, Charset charset) {

        public static final HttpOptions NONE = new HttpOptions(null, null, null, null, null);

        public boolean isPost() {
            return method != null && method.equalsIgnoreCase("POST");
        }

        public boolean isHead() {
            return method != null && method.equalsIgnoreCase("HEAD");
        }
    }

    private static ExecutorService createIoExecutor() {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                12, 24, 45L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                r -> {
                    Thread t = new Thread(r, "mcphone-reader-io-" + IO_THREAD_SEQ.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /** 供订阅/正文/预取等异步网络任务使用的专用守护 I/O 线程池。 */
    public static ExecutorService ioExecutor() {
        return IO_EXECUTOR;
    }

    /** 当前是否开启「宽容证书模式」。 */
    public static boolean isLenientTls() {
        return lenientTls;
    }

    /** 切换「宽容证书模式」（默认 false 严格校验；开启后允许过期/自签名证书的小说站）。 */
    public static void setLenientTls(boolean enabled) {
        lenientTls = enabled;
    }

    private static HttpClient activeClient() {
        if (!lenientTls) return STRICT_CLIENT;
        HttpClient c = lenientClient;
        if (c != null) return c;
        synchronized (OnlineHttpClient.class) {
            c = lenientClient;
            if (c == null) {
                c = buildLenientClient();
                lenientClient = c;
            }
            return c;
        }
    }

    private static HttpClient buildLenientClient() {
        try {
            TrustManager tm = new X509ExtendedTrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
                @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                @Override public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) {}
                @Override public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) {}
                @Override public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {}
                @Override public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {}
            };
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{tm}, new SecureRandom());
            SSLParameters params = ctx.getDefaultSSLParameters();
            params.setEndpointIdentificationAlgorithm(null);
            return HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_2)
                    .connectTimeout(Duration.ofMillis(CONNECT_MS))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .sslContext(ctx)
                    .sslParameters(params)
                    .executor(IO_EXECUTOR)
                    .build();
        } catch (Exception e) {
            OnlineReaderAddon.warn("初始化宽容证书客户端失败，回退严格模式: {}", e.toString());
            return STRICT_CLIENT;
        }
    }

    /**
     * 抓取一个 URL，返回已解码的文本（使用默认超时）。
     * 同步阻塞，只能在后台线程上调用。
     */
    public static Response fetch(String rawUrl, HttpOptions options) throws IOException {
        return fetch(rawUrl, options, READ_MS);
    }

    /**
     * 抓取一个 URL，支持自定义单次请求总超时（毫秒）。搜索等高频并发场景可设更短超时以快速跳过死源。
     */
    public static Response fetch(String rawUrl, HttpOptions options, int timeoutMs) throws IOException {
        if (rawUrl == null || rawUrl.isBlank()) throw new IOException("空请求 URL");
        int effectiveTimeout = Math.max(1_500, timeoutMs);
        String url = rawUrl.trim();
        HttpOptions activeOpts = options;
        List<String> redirectLocations = new ArrayList<>();
        List<String> collectedCookies = new ArrayList<>();

        for (int hops = 0; ; hops++) {
            URI uri = toSafeUri(url);
            HttpResponse<InputStream> resp = sendTextWithFallback(uri, activeOpts, effectiveTimeout, url);
            int code = resp.statusCode();
            rememberCookies(uri, resp.headers());
            collectedCookies.addAll(resp.headers().allValues("set-cookie"));

            if (code >= 300 && code < 400) {
                closeQuietly(resp.body());
                String loc = resp.headers().firstValue("location").orElse(null);
                if (loc == null || loc.isEmpty()) {
                    return new Response(code, url, "", copyHeaders(resp.headers(), redirectLocations, collectedCookies));
                }
                String resolvedLoc = resolve(url, loc);
                redirectLocations.add(resolvedLoc);
                if (hops >= MAX_REDIRECTS) {
                    throw new IOException("重定向超过 " + MAX_REDIRECTS + " 跳: " + rawUrl);
                }
                url = resolvedLoc;
                // 301/302/303 按浏览器语义转为 GET，307/308 保留原方法与正文
                if (code != 307 && code != 308 && activeOpts != null && activeOpts.isPost()) {
                    activeOpts = new HttpOptions("GET", null, activeOpts.headers(),
                            activeOpts.cookies(), activeOpts.charset());
                }
                continue;
            }

            byte[] bytes = (activeOpts != null && activeOpts.isHead())
                    ? drainQuietly(resp.body())
                    : readBody(resp.body(), resp.headers(), MAX_RESPONSE_BYTES);
            if (code >= 400) {
                OnlineReaderAddon.warn("在线书源抓取 {} 返回 {}", url, code);
            }
            String contentType = resp.headers().firstValue("content-type").orElse(null);
            Charset cs = options != null && options.charset() != null
                    ? options.charset() : detectCharset(bytes, contentType);
            return new Response(code, url, decode(bytes, cs),
                    copyHeaders(resp.headers(), redirectLocations, collectedCookies));
        }
    }

    /**
     * 安全抓取二进制资源（封面图等）。后台线程专用。
     */
    public static byte[] getBytes(String rawUrl, String referer, Map<String, String> headers,
                                  int maxBytes) throws IOException {
        if (rawUrl == null || (!rawUrl.regionMatches(true, 0, "http://", 0, 7)
                && !rawUrl.regionMatches(true, 0, "https://", 0, 8))) {
            throw new IOException("非法二进制抓取 URL: " + rawUrl);
        }
        int cap = maxBytes <= 0 ? MAX_IMAGE_BYTES : Math.min(maxBytes, MAX_RESPONSE_BYTES);
        String url = rawUrl.trim();
        boolean hasExplicitReferer = headers != null && containsIgnoreCase(headers, "Referer");
        boolean sendDefaultReferer = true;

        for (int hops = 0; ; hops++) {
            URI uri = toSafeUri(url);
            boolean useDefRef = sendDefaultReferer;
            HttpRequest req = buildBinaryRequest(uri, referer, headers, READ_MS, null, useDefRef);
            HttpResponse<InputStream> resp = sendWithHttp1Fallback(req,
                    () -> buildBinaryRequest(uri, referer, headers, READ_MS, HttpClient.Version.HTTP_1_1, useDefRef), url);
            int code = resp.statusCode();
            rememberCookies(uri, resp.headers());

            if (code >= 300 && code < 400) {
                closeQuietly(resp.body());
                String loc = resp.headers().firstValue("location").orElse(null);
                if (loc == null || loc.isEmpty()) {
                    throw new IOException("图片重定向缺少 Location: " + url);
                }
                if (hops >= MAX_REDIRECTS) {
                    throw new IOException("图片重定向超过 " + MAX_REDIRECTS + " 跳: " + rawUrl);
                }
                url = resolve(url, loc);
                continue;
            }

            if (code == 403 && sendDefaultReferer && !hasExplicitReferer) {
                // 部分 CDN 拒绝跨站或自动填充的 Referer，自动剥离 Referer 重试一次
                closeQuietly(resp.body());
                sendDefaultReferer = false;
                continue;
            }

            if (code < 200 || code >= 300) {
                closeQuietly(resp.body());
                throw new IOException("图片请求失败 HTTP " + code + ": " + url);
            }
            long declared = resp.headers().firstValueAsLong("content-length").orElse(-1L);
            if (declared > cap) {
                closeQuietly(resp.body());
                throw new IOException("图片声明体积超过上限 (" + declared + " > " + cap + "): " + url);
            }
            return readBody(resp.body(), resp.headers(), cap);
        }
    }

    /**
     * 安全抓取音频二进制数据（支持 GET / POST，用于 HTTP TTS 合成与有声书音频直链下载）。后台线程专用。
     */
    public static BinaryResponse fetchBinary(String rawUrl, String method, String body,
                                             Map<String, String> headers, int timeoutMs,
                                             int maxBytes) throws IOException {
        if (rawUrl == null || (!rawUrl.regionMatches(true, 0, "http://", 0, 7)
                && !rawUrl.regionMatches(true, 0, "https://", 0, 8))) {
            throw new IOException("非法音频请求 URL: " + rawUrl);
        }
        int cap = maxBytes <= 0 ? MAX_AUDIO_BYTES : Math.min(maxBytes, MAX_AUDIO_BYTES);
        int effectiveTimeout = timeoutMs <= 0 ? AUDIO_READ_MS : Math.max(2_000, timeoutMs);
        String url = rawUrl.trim();
        String activeMethod = (method == null || method.isBlank()) ? "GET" : method.trim().toUpperCase(Locale.ROOT);
        String activeBody = body;

        for (int hops = 0; ; hops++) {
            URI uri = toSafeUri(url);
            String m = activeMethod;
            String b = activeBody;
            HttpRequest req = buildAudioRequest(uri, m, b, headers, effectiveTimeout, null);
            HttpResponse<InputStream> resp = sendWithHttp1Fallback(req,
                    () -> buildAudioRequest(uri, m, b, headers, effectiveTimeout, HttpClient.Version.HTTP_1_1), url);
            int code = resp.statusCode();
            rememberCookies(uri, resp.headers());

            if (code >= 300 && code < 400) {
                closeQuietly(resp.body());
                String loc = resp.headers().firstValue("location").orElse(null);
                if (loc == null || loc.isEmpty()) {
                    throw new IOException("音频重定向缺少 Location: " + url);
                }
                if (hops >= MAX_REDIRECTS) {
                    throw new IOException("音频重定向超过 " + MAX_REDIRECTS + " 跳: " + rawUrl);
                }
                url = resolve(url, loc);
                if (code != 307 && code != 308 && "POST".equals(activeMethod)) {
                    activeMethod = "GET";
                    activeBody = null;
                }
                continue;
            }

            String contentType = resp.headers().firstValue("content-type").orElse("");
            if (code < 200 || code >= 300) {
                byte[] errBytes = readBody(resp.body(), resp.headers(), 4096);
                String errText = new String(errBytes, StandardCharsets.UTF_8).replaceAll("\\s+", " ").trim();
                if (errText.length() > 140) errText = errText.substring(0, 140) + "…";
                throw new IOException("音频请求失败 HTTP " + code + (errText.isEmpty() ? "" : (": " + errText)));
            }
            long declared = resp.headers().firstValueAsLong("content-length").orElse(-1L);
            if (declared > cap) {
                closeQuietly(resp.body());
                throw new IOException("音频体积超过上限 (" + declared + " > " + cap + "): " + url);
            }
            byte[] data = readBody(resp.body(), resp.headers(), cap);
            return new BinaryResponse(code, url, contentType, data);
        }
    }

    /** 相对链接转绝对 */
    public static String resolve(String base, String href) {
        if (href == null || href.isEmpty()) return base;
        try {
            URL b = new URL(base);
            return new URL(b, href).toString();
        } catch (IOException e) {
            return href;
        }
    }

    // ============================================================
    //  内部：请求构造、HTTP/1.1 自动降级与安全 URI 编码
    // ============================================================

    private static HttpResponse<InputStream> sendTextWithFallback(URI uri, HttpOptions options,
                                                                  int timeoutMs, String displayUrl) throws IOException {
        HttpRequest req = buildTextRequest(uri, options, timeoutMs, null);
        return sendWithHttp1Fallback(req,
                () -> buildTextRequest(uri, options, timeoutMs, HttpClient.Version.HTTP_1_1), displayUrl);
    }

    private static HttpResponse<InputStream> sendWithHttp1Fallback(HttpRequest initial,
                                                                   java.util.function.Supplier<HttpRequest> http1Fallback,
                                                                   String displayUrl) throws IOException {
        try {
            return send(initial, displayUrl);
        } catch (IOException e) {
            if (isHttp2ProtocolError(e)) {
                return send(http1Fallback.get(), displayUrl);
            }
            throw e;
        }
    }

    private static boolean isHttp2ProtocolError(IOException e) {
        String msg = e.getMessage();
        if (msg == null) return false;
        String lower = msg.toLowerCase(Locale.ROOT);
        return lower.contains("rst_stream") || lower.contains("goaway") || lower.contains("protocol error");
    }

    private static HttpResponse<InputStream> send(HttpRequest req, String displayUrl) throws IOException {
        try {
            return activeClient().send(req, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IOException("请求已取消: " + displayUrl, ie);
        } catch (IllegalArgumentException bad) {
            throw new IOException("非法请求参数: " + displayUrl + " (" + bad.getMessage() + ")", bad);
        }
    }

    private static HttpRequest buildTextRequest(URI uri, HttpOptions options,
                                                int timeoutMs, HttpClient.Version forceVersion) {
        Map<String, String> merged = new LinkedHashMap<>();
        merged.put("User-Agent", DEFAULT_UA);
        merged.put("Accept", "text/html,application/xhtml+xml,application/json,*/*;q=0.8");
        merged.put("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
        merged.put("Accept-Encoding", "gzip, deflate");
        merged.put("Cache-Control", "no-cache");
        if (options == null || (!options.isPost() && !options.isHead())) {
            merged.put("Upgrade-Insecure-Requests", "1");
        }
        merged.put("Referer", schemeHost(uri));

        String cookie = cookieForHost(uri.getHost());
        if (options != null && options.cookies() != null && !options.cookies().isEmpty()) {
            cookie = cookie == null ? options.cookies() : cookie + "; " + options.cookies();
        }
        if (cookie != null && !cookie.isEmpty()) {
            merged.put("Cookie", cookie);
        }

        if (options != null && options.headers() != null) {
            applyCustomHeaders(merged, options.headers());
        }

        HttpRequest.Builder b = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMillis(timeoutMs));
        if (forceVersion != null) b.version(forceVersion);

        if (options != null && options.isPost()) {
            String bodyStr = options.body() == null ? "" : options.body();
            if (!containsIgnoreCase(merged, "Content-Type")) {
                String trimmedBody = bodyStr.trim();
                boolean jsonBody = (trimmedBody.startsWith("{") && trimmedBody.endsWith("}"))
                        || (trimmedBody.startsWith("[") && trimmedBody.endsWith("]"));
                merged.put("Content-Type", jsonBody
                        ? "application/json; charset=UTF-8"
                        : "application/x-www-form-urlencoded");
            }
            byte[] payload = bodyStr.getBytes(StandardCharsets.UTF_8);
            b.POST(HttpRequest.BodyPublishers.ofByteArray(payload));
        } else if (options != null && options.isHead()) {
            b.method("HEAD", HttpRequest.BodyPublishers.noBody());
        } else {
            b.GET();
        }

        for (Map.Entry<String, String> e : merged.entrySet()) {
            b.header(e.getKey(), e.getValue());
        }
        return b.build();
    }

    /** 仅保留合法的 http:// 或 https:// Referer，过滤 mod://、fanqie:// 等虚拟协议，避免触发 CDN 403。 */
    public static String normalizeHttpReferer(String referer) {
        if (referer == null) return "";
        String t = referer.trim();
        if (t.isEmpty()) return "";
        if (t.regionMatches(true, 0, "http://", 0, 7)
                || t.regionMatches(true, 0, "https://", 0, 8)) {
            return t;
        }
        return "";
    }

    private static HttpRequest buildBinaryRequest(URI uri, String referer, Map<String, String> headers,
                                                  int timeoutMs, HttpClient.Version forceVersion,
                                                  boolean includeDefaultReferer) {
        Map<String, String> merged = new LinkedHashMap<>();
        merged.put("User-Agent", DEFAULT_UA);
        merged.put("Accept", "image/png,image/jpeg,image/gif,image/bmp,image/webp;q=0.8,image/heic;q=0.7,image/avif;q=0.7,*/*;q=0.5");
        merged.put("Accept-Encoding", "gzip, deflate");
        if (includeDefaultReferer) {
            String safeRef = normalizeHttpReferer(referer);
            String effectiveRef = !safeRef.isEmpty() ? safeRef : schemeHost(uri);
            if (!effectiveRef.isEmpty()) {
                merged.put("Referer", effectiveRef);
            }
        }

        String cookie = cookieForHost(uri.getHost());
        if (cookie != null && !cookie.isEmpty()) {
            merged.put("Cookie", cookie);
        }
        if (headers != null) {
            applyCustomHeaders(merged, headers);
        }

        HttpRequest.Builder b = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMillis(timeoutMs))
                .GET();
        if (forceVersion != null) b.version(forceVersion);
        for (Map.Entry<String, String> e : merged.entrySet()) {
            b.header(e.getKey(), e.getValue());
        }
        return b.build();
    }

    private static HttpRequest buildAudioRequest(URI uri, String method, String body,
                                                 Map<String, String> headers,
                                                 int timeoutMs, HttpClient.Version forceVersion) {
        Map<String, String> merged = new LinkedHashMap<>();
        merged.put("User-Agent", DEFAULT_UA);
        merged.put("Accept", "audio/wav,audio/ogg,audio/mpeg,audio/*,*/*;q=0.5");
        merged.put("Accept-Encoding", "gzip, deflate");

        String cookie = cookieForHost(uri.getHost());
        if (cookie != null && !cookie.isEmpty()) {
            merged.put("Cookie", cookie);
        }
        if (headers != null) {
            applyCustomHeaders(merged, headers);
        }

        HttpRequest.Builder b = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMillis(timeoutMs));
        if (forceVersion != null) b.version(forceVersion);

        if ("POST".equalsIgnoreCase(method)) {
            String bodyStr = body == null ? "" : body;
            if (!containsIgnoreCase(merged, "Content-Type")) {
                String t = bodyStr.trim();
                boolean json = (t.startsWith("{") && t.endsWith("}"))
                        || (t.startsWith("[") && t.endsWith("]"));
                merged.put("Content-Type", json
                        ? "application/json; charset=UTF-8"
                        : "application/x-www-form-urlencoded; charset=UTF-8");
            }
            b.POST(HttpRequest.BodyPublishers.ofByteArray(bodyStr.getBytes(StandardCharsets.UTF_8)));
        } else {
            b.GET();
        }
        for (Map.Entry<String, String> e : merged.entrySet()) {
            b.header(e.getKey(), e.getValue());
        }
        return b.build();
    }

    private static Map<String, List<String>> copyHeaders(HttpHeaders hdrs,
                                                         List<String> redirectLocations,
                                                         List<String> collectedCookies) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (hdrs != null) {
            for (Map.Entry<String, List<String>> e : hdrs.map().entrySet()) {
                out.put(e.getKey(), new ArrayList<>(e.getValue()));
            }
        }
        if (redirectLocations != null && !redirectLocations.isEmpty() && !out.containsKey("location")) {
            out.put("location", new ArrayList<>(redirectLocations));
        }
        if (collectedCookies != null && !collectedCookies.isEmpty()) {
            out.put("set-cookie", new ArrayList<>(collectedCookies));
        }
        return out;
    }

    private static void applyCustomHeaders(Map<String, String> target, Map<String, String> custom) {
        for (Map.Entry<String, String> h : custom.entrySet()) {
            String k = h.getKey();
            String v = h.getValue();
            if (k == null || v == null) continue;
            String tk = k.trim();
            if (tk.isEmpty()) continue;
            if (RESTRICTED_HEADERS.contains(tk.toLowerCase(Locale.ROOT))) continue;
            String existingKey = findKeyIgnoreCase(target, tk);
            if (existingKey != null) target.remove(existingKey);
            target.put(tk, v);
        }
    }

    private static boolean containsIgnoreCase(Map<String, String> map, String key) {
        return findKeyIgnoreCase(map, key) != null;
    }

    private static String findKeyIgnoreCase(Map<String, String> map, String key) {
        for (String existing : map.keySet()) {
            if (existing.equalsIgnoreCase(key)) return existing;
        }
        return null;
    }

    /**
     * 将可能含中文、尾随 #fragment 或主机尾空格的 URL 规范化为合法 {@link URI}（保留已有 {@code %XX} 编码与保留分隔符）。
     */
    public static URI toSafeUri(String rawUrl) throws IOException {
        String s = rawUrl == null ? "" : rawUrl.trim();
        // HTTP 请求本身不发送 #fragment，且不少 Legado 书源在 URL 后挂 #🎃 / ## 注释，直接剥除
        int hash = s.indexOf('#');
        if (hash >= 0) {
            s = s.substring(0, hash).trim();
        }
        // 清理主机名尾部混入的空白（例如 "https://api.wanshu.com /novel"）
        s = stripWhitespaceInAuthority(s);
        try {
            return URI.create(s);
        } catch (IllegalArgumentException needsEncode) {
            String encoded = percentEncodeIllegalChars(s);
            try {
                return URI.create(encoded);
            } catch (IllegalArgumentException bad) {
                throw new IOException("非法 URL: " + rawUrl, bad);
            }
        }
    }

    private static String stripWhitespaceInAuthority(String url) {
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0) return url;
        int authStart = schemeEnd + 3;
        int pathStart = url.length();
        for (int i = authStart; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c == '/' || c == '?') {
                pathStart = i;
                break;
            }
        }
        String auth = url.substring(authStart, pathStart);
        boolean hasWs = false;
        for (int i = 0; i < auth.length(); i++) {
            if (Character.isWhitespace(auth.charAt(i))) { hasWs = true; break; }
        }
        if (!hasWs) return url;
        StringBuilder cleanAuth = new StringBuilder(auth.length());
        for (int i = 0; i < auth.length(); i++) {
            char c = auth.charAt(i);
            if (!Character.isWhitespace(c)) cleanAuth.append(c);
        }
        return url.substring(0, authStart) + cleanAuth + url.substring(pathStart);
    }

    private static String percentEncodeIllegalChars(String s) {
        int schemeEnd = s.indexOf("://");
        int pathStart = -1;
        if (schemeEnd >= 0) {
            for (int k = schemeEnd + 3; k < s.length(); k++) {
                char ch = s.charAt(k);
                if (ch == '/' || ch == '?') { pathStart = k; break; }
            }
        }
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean inPathOrQuery = pathStart >= 0 && i >= pathStart;
            if (isSafeUriAscii(c, inPathOrQuery)) {
                sb.append(c);
            } else {
                int cp = Character.codePointAt(s, i);
                if (Character.isSupplementaryCodePoint(cp)) i++;
                byte[] utf8 = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8);
                for (byte b : utf8) {
                    sb.append('%');
                    int hi = (b >> 4) & 0xF;
                    int lo = b & 0xF;
                    sb.append((char) (hi < 10 ? '0' + hi : 'A' + hi - 10));
                    sb.append((char) (lo < 10 ? '0' + lo : 'A' + lo - 10));
                }
            }
        }
        return sb.toString();
    }

    private static boolean isSafeUriAscii(char c, boolean inPathOrQuery) {
        if (c <= 0x20 || c >= 0x7F) return false;
        if (inPathOrQuery && (c == '[' || c == ']')) return false;
        return switch (c) {
            case '<', '>', '"', '{', '}', '|', '\\', '^', '`' -> false;
            default -> true;
        };
    }

    private static byte[] drainQuietly(InputStream in) {
        closeQuietly(in);
        return new byte[0];
    }

    private static byte[] readBody(InputStream rawIn, HttpHeaders headers, int maxBytes) throws IOException {
        if (rawIn == null) return new byte[0];
        InputStream in = rawIn;
        try {
            String enc = headers.firstValue("content-encoding").orElse("");
            String lower = enc.toLowerCase(Locale.ROOT);
            if (lower.contains("gzip")) in = new GZIPInputStream(rawIn);
            else if (lower.contains("deflate")) in = new InflaterInputStream(rawIn);

            long hint = headers.firstValueAsLong("content-length").orElse(-1L);
            int initCap = hint > 0 ? (int) Math.min(hint, Math.min(maxBytes, 256 * 1024)) : 8192;
            ByteArrayOutputStream buf = new ByteArrayOutputStream(Math.max(1024, initCap));
            byte[] chunk = new byte[16 * 1024];
            int n;
            int total = 0;
            while ((n = in.read(chunk)) > 0) {
                total += n;
                if (total > maxBytes) throw new IOException("响应超过 " + maxBytes + " 字节上限");
                buf.write(chunk, 0, n);
            }
            return buf.toByteArray();
        } finally {
            closeQuietly(in);
        }
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try { in.close(); } catch (IOException ignored) {}
        }
    }

    /** Content-Type → meta 声明 → UTF-8 严格试探 → GB18030 */
    public static Charset detectCharset(byte[] bytes, String contentType) {
        if (contentType != null) {
            Charset fromHeader = parseCharsetParam(contentType);
            if (fromHeader != null) return fromHeader;
        }
        String head = new String(bytes, 0, Math.min(bytes.length, 4096), StandardCharsets.ISO_8859_1);
        Charset fromMeta = parseMetaCharset(head);
        if (fromMeta != null) return fromMeta;

        try {
            StandardCharsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(bytes));
            return StandardCharsets.UTF_8;
        } catch (Exception notUtf8) {
            return charsetOr("GB18030", StandardCharsets.ISO_8859_1);
        }
    }

    private static Charset parseCharsetParam(String value) {
        for (String part : value.split(";")) {
            String p = part.trim().toLowerCase(Locale.ROOT);
            if (p.startsWith("charset=")) return charsetOrNull(p.substring(8).trim());
        }
        return null;
    }

    private static Charset parseMetaCharset(String head) {
        String lower = head.toLowerCase(Locale.ROOT);
        int i = lower.indexOf("charset=");
        if (i < 0) return null;
        int end = i + 8;
        if (end < head.length() && (head.charAt(end) == '"' || head.charAt(end) == '\'')) {
            end++;
        }
        int stop = end;
        while (stop < head.length()) {
            char c = head.charAt(stop);
            if (c == '"' || c == '\'' || c == '>' || c == ';' || Character.isWhitespace(c)) break;
            stop++;
        }
        return charsetOrNull(head.substring(end, stop));
    }

    private static Charset charsetOrNull(String name) {
        if (name == null || name.isEmpty()) return null;
        String key = name.trim().toLowerCase(Locale.ROOT);
        String canonical = switch (key) {
            case "utf8", "utf-8" -> "UTF-8";
            case "gbk", "gb2312", "gb18030" -> "GB18030";
            case "big5" -> "Big5";
            default -> name.trim();
        };
        if ("UTF-8".equals(canonical)) return StandardCharsets.UTF_8;
        try {
            return Charset.forName(canonical);
        } catch (Exception unknown) {
            return null;
        }
    }

    private static Charset charsetOr(String name, Charset fallback) {
        if (name == null || name.isEmpty()) return fallback;
        try {
            return Charset.forName(name.trim());
        } catch (Exception unknown) {
            return fallback;
        }
    }

    private static String decode(byte[] bytes, Charset charset) {
        return new String(bytes, charset != null ? charset : StandardCharsets.UTF_8);
    }

    private static String schemeHost(URI uri) {
        if (uri == null || uri.getScheme() == null || uri.getHost() == null) return "";
        return uri.getScheme() + "://" + uri.getHost();
    }

    public static synchronized String getCookie(String url) {
        ensureCookiesLoaded();
        String c = cookieFor(url);
        return c == null ? "" : c;
    }

    public static synchronized void setCookie(String url, String cookie) {
        ensureCookiesLoaded();
        if (url == null || url.isBlank()) return;
        String host = extractCookieHost(url);
        if (host == null || host.isBlank()) return;
        if (cookie == null || cookie.isBlank()) {
            COOKIE_JAR.remove(host);
            COOKIE_JAR.remove("." + host);
        } else {
            COOKIE_JAR.put(host, mergeCookieStrings(COOKIE_JAR.get(host), cookie.trim()));
        }
        markCookiesDirty();
    }

    public static synchronized void removeCookie(String url) {
        setCookie(url, "");
    }

    /** 立即同步落盘 Cookie（在退出阅读器或单测验证时调用）。 */
    public static void flushCookiesNow() {
        Map<String, String> snapshot;
        synchronized (OnlineHttpClient.class) {
            if (!cookieDirty) return;
            cookieDirty = false;
            snapshot = new LinkedHashMap<>(COOKIE_JAR);
        }
        writeCookiesFile(snapshot);
    }

    private static synchronized void ensureCookiesLoaded() {
        if (cookiesLoaded) return;
        cookiesLoaded = true;
        java.nio.file.Path file = AppPaths.cookiesFile();
        if (!java.nio.file.Files.isRegularFile(file)) return;
        try {
            String raw = java.nio.file.Files.readString(file, StandardCharsets.UTF_8);
            com.google.gson.JsonElement el = com.google.gson.JsonParser.parseString(raw);
            if (el != null && el.isJsonObject()) {
                for (Map.Entry<String, com.google.gson.JsonElement> e : el.getAsJsonObject().entrySet()) {
                    if (e.getKey() != null && !e.getKey().isBlank() && e.getValue().isJsonPrimitive()) {
                        String val = e.getValue().getAsString().trim();
                        if (!val.isEmpty()) {
                            COOKIE_JAR.put(e.getKey().trim().toLowerCase(Locale.ROOT), val);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void markCookiesDirty() {
        cookieDirty = true;
        if (COOKIE_FLUSH_SCHEDULED.compareAndSet(false, true)) {
            IO_EXECUTOR.execute(() -> {
                try {
                    Thread.sleep(1_200L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } finally {
                    COOKIE_FLUSH_SCHEDULED.set(false);
                }
                flushCookiesNow();
            });
        }
    }

    private static void writeCookiesFile(Map<String, String> snapshot) {
        try {
            java.nio.file.Path file = AppPaths.cookiesFile();
            if (file.getParent() != null && !java.nio.file.Files.isDirectory(file.getParent())) {
                // 无头单测目录不存在时不污染工作区
                if (!java.nio.file.Files.isDirectory(AppPaths.root())) return;
            }
            AtomicWrite.replace(file, w -> w.write(COOKIE_GSON.toJson(snapshot)));
        } catch (Throwable ignored) {
        }
    }

    private static String extractCookieHost(String url) {
        String s = url.trim();
        try {
            if (s.contains("://")) {
                String h = new URL(s).getHost();
                return h == null ? "" : h.toLowerCase(Locale.ROOT);
            }
        } catch (IOException ignored) {
        }
        int slash = s.indexOf('/');
        String h = slash > 0 ? s.substring(0, slash) : s;
        return h.toLowerCase(Locale.ROOT);
    }

    private static synchronized String cookieFor(String url) {
        if (url == null || url.isBlank()) return null;
        return cookieForHost(extractCookieHost(url));
    }

    /** 按精确主机与主域后缀（如 .example.com / example.com）合并匹配 Cookie，精确主机优先级更高。 */
    private static synchronized String cookieForHost(String rawHost) {
        ensureCookiesLoaded();
        if (rawHost == null || rawHost.isBlank()) return null;
        String host = rawHost.trim().toLowerCase(Locale.ROOT);
        Map<String, String> merged = new LinkedHashMap<>();

        // 先收父域（.example.com / example.com），再收精确主机覆盖同名项
        List<String> parents = parentDomainsOf(host);
        for (int i = parents.size() - 1; i >= 0; i--) {
            String p = parents.get(i);
            collectCookiePairs(COOKIE_JAR.get("." + p), merged);
            collectCookiePairs(COOKIE_JAR.get(p), merged);
        }
        collectCookiePairs(COOKIE_JAR.get("." + host), merged);
        collectCookiePairs(COOKIE_JAR.get(host), merged);

        if (merged.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : merged.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static List<String> parentDomainsOf(String host) {
        List<String> out = new ArrayList<>();
        int dot = host.indexOf('.');
        while (dot > 0 && dot < host.length() - 1) {
            String suffix = host.substring(dot + 1);
            if (suffix.indexOf('.') > 0) {
                out.add(suffix);
            }
            dot = host.indexOf('.', dot + 1);
        }
        return out;
    }

    private static void collectCookiePairs(String header, Map<String, String> target) {
        if (header == null || header.isBlank()) return;
        for (String part : header.split(";")) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq > 0) {
                String k = p.substring(0, eq).trim();
                String v = p.substring(eq + 1).trim();
                if (!k.isEmpty()) target.put(k, v);
            }
        }
    }

    private static String mergeCookieStrings(String existing, String incoming) {
        Map<String, String> map = new LinkedHashMap<>();
        collectCookiePairs(existing, map);
        collectCookiePairs(incoming, map);
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static synchronized void rememberCookies(URI uri, HttpHeaders headers) {
        ensureCookiesLoaded();
        if (uri == null || headers == null) return;
        String host = uri.getHost();
        if (host == null || host.isBlank()) return;
        host = host.toLowerCase(Locale.ROOT);
        List<String> setCookies = headers.allValues("set-cookie");
        if (setCookies.isEmpty()) return;
        boolean changed = false;
        for (String header : setCookies) {
            if (header == null || header.isEmpty()) continue;
            String[] segs = header.split(";");
            String pair = segs[0].trim();
            if (pair.isEmpty() || pair.indexOf('=') <= 0) continue;

            // 解析可选 Domain= 属性（允许子域共享，但必须为当前 host 的合法后缀，防止跨站注入）
            String targetKey = host;
            for (int i = 1; i < segs.length; i++) {
                String attr = segs[i].trim();
                if (attr.regionMatches(true, 0, "domain=", 0, 7)) {
                    String dom = attr.substring(7).trim().toLowerCase(Locale.ROOT);
                    String bare = dom.startsWith(".") ? dom.substring(1) : dom;
                    if (!bare.isEmpty() && bare.contains(".")
                            && (host.equals(bare) || host.endsWith("." + bare))) {
                        targetKey = "." + bare;
                    }
                    break;
                }
            }
            String merged = mergeCookieStrings(COOKIE_JAR.get(targetKey), pair);
            if (!merged.equals(COOKIE_JAR.get(targetKey))) {
                COOKIE_JAR.put(targetKey, merged);
                changed = true;
            }
        }
        if (changed) {
            markCookiesDirty();
        }
    }
}
