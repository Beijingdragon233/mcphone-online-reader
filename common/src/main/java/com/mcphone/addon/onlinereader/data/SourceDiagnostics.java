package com.mcphone.addon.onlinereader.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.EOFException;
import java.io.IOException;
import java.io.Reader;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ssl.SSLException;

/**
 * 书源与订阅源失败诊断中心（纯 Java，无客户端依赖）：
 * <ul>
 *   <li>将底层网络 / HTTP / JS / 规则异常归一化为可读的中文失败摘要 + 原始技术详情；</li>
 *   <li>独立写入 UTF-8 失败日志 {@code config/mcphone-online-reader/source_failures.log}（超 2 MB 自动轮转），
 *       便于离线排查每个失败渠道的具体原因；</li>
 *   <li>持久化最新失败快照至 {@code config/mcphone-online-reader/source_failures.json}，
 *       重启游戏后「书源 → 异常」依然可查看，源恢复成功后自动清除。</li>
 * </ul>
 */
public final class SourceDiagnostics {

    private static final int MAX_RECORDS = 1000;
    private static final long MAX_LOG_BYTES = 2L * 1024L * 1024L;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final DateTimeFormatter LOG_TIME_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    public enum Stage {
        SEARCH,
        DETAIL,
        CHAPTER,
        RSS_FEED,
        RSS_ARTICLE
    }

    public enum Category {
        HTTP_ERROR,
        TIMEOUT,
        DNS_ERROR,
        TLS_ERROR,
        NETWORK_ERROR,
        EMPTY_RESULT,
        PARSE_ERROR,
        JS_ERROR,
        INVALID_URL,
        OTHER
    }

    /** 携带明确 HTTP 错误状态码（>= 400）的异常。 */
    public static final class HttpStatusException extends IOException {
        private final int status;
        private final String url;

        public HttpStatusException(int status, String url) {
            super("HTTP " + status + (url == null || url.isBlank() ? "" : " (" + url + ")"));
            this.status = status;
            this.url = url == null ? "" : url;
        }

        public int status() {
            return status;
        }

        public String url() {
            return url;
        }
    }

    /** 单条源失败记录。 */
    public record Failure(String sourceKey,
                          String sourceName,
                          Stage stage,
                          Category category,
                          int httpStatus,
                          String summary,
                          String detail,
                          long timestampMs) {
        public Failure {
            sourceKey = sourceKey == null ? "" : sourceKey.trim();
            sourceName = sourceName == null ? "" : sourceName.trim();
            stage = stage == null ? Stage.SEARCH : stage;
            category = category == null ? Category.OTHER : category;
            summary = summary == null ? "" : summary.trim();
            detail = detail == null ? "" : detail.trim();
        }
    }

    private static final Map<String, Failure> LATEST = new ConcurrentHashMap<>();
    private static final Object LOG_LOCK = new Object();
    private static final Object SNAPSHOT_LOCK = new Object();

    private static volatile Path logFile = AppPaths.sourceFailuresLogFile();
    private static volatile Path snapshotFile = AppPaths.sourceFailuresJsonFile();
    private static volatile boolean snapshotLoaded;

    private SourceDiagnostics() {}

    /** 指定独立日志与快照文件路径（供无头单测隔离使用；传 null 可关闭对应落盘）。 */
    public static void configureStorage(Path customLogFile, Path customSnapshotFile) {
        synchronized (SNAPSHOT_LOCK) {
            logFile = customLogFile;
            snapshotFile = customSnapshotFile;
            LATEST.clear();
            snapshotLoaded = false;
        }
    }

    /** 当前独立失败日志文件路径。 */
    public static Path logFilePath() {
        return logFile;
    }

    /** 记录一条已构造的失败诊断，并同步写入独立失败日志。 */
    public static Failure recordFailure(Failure failure) {
        if (failure == null || failure.sourceKey().isEmpty()) return failure;
        ensureLoaded();
        if (LATEST.size() >= MAX_RECORDS && !LATEST.containsKey(failure.sourceKey())) {
            evictOldest();
        }
        LATEST.put(failure.sourceKey(), failure);
        appendLogLine(formatFailureLogLine(failure));
        // 搜索批次由 OnlineSearch.run 结束时统一落盘快照，其余单次操作立即落盘
        if (failure.stage() != Stage.SEARCH) {
            flushSnapshot();
        }
        return failure;
    }

    /** 从异常自动归类并记录失败诊断。 */
    public static Failure recordFailure(String sourceKey, String sourceName, Stage stage, Throwable error) {
        Failure f = classify(sourceKey, sourceName, stage, error);
        return recordFailure(f);
    }

    /** 直接按指定分类与摘要记录失败诊断。 */
    public static Failure recordFailure(String sourceKey, String sourceName, Stage stage,
                                        Category category, int httpStatus, String summary, String detail) {
        Failure f = new Failure(sourceKey, sourceName, stage, category, httpStatus,
                summary, detail, System.currentTimeMillis());
        return recordFailure(f);
    }

    /** 写入一轮批量任务汇总行到独立失败日志，并刷新 JSON 快照。 */
    public static void logRunSummary(String label, int totalSources, int hitSources, int failedSources) {
        ensureLoaded();
        if (failedSources > 0) {
            String ts = LOG_TIME_FMT.format(Instant.now());
            String cleanLabel = sanitizeLogText(label);
            String line = String.format("[%s] === %s 完成：总源 %d | 命中 %d | 失败 %d ===",
                    ts, cleanLabel, totalSources, hitSources, failedSources);
            appendLogLine(line);
        }
        flushSnapshot();
    }

    /** 源恢复正常时清除历史失败状态。 */
    public static void recordSuccess(String sourceKey) {
        if (sourceKey == null || sourceKey.isBlank()) return;
        ensureLoaded();
        LATEST.remove(sourceKey.trim());
    }

    /** 查询指定源最近一次失败；无失败返回 null。 */
    public static Failure latestOf(String sourceKey) {
        if (sourceKey == null || sourceKey.isBlank()) return null;
        ensureLoaded();
        return LATEST.get(sourceKey.trim());
    }

    public static boolean hasFailure(String sourceKey) {
        return latestOf(sourceKey) != null;
    }

    public static int failedCount() {
        ensureLoaded();
        return LATEST.size();
    }

    /** 返回全部当前记录失败的源（按最新时间倒序）。 */
    public static List<Failure> allFailed() {
        ensureLoaded();
        List<Failure> list = new ArrayList<>(LATEST.values());
        list.sort(Comparator.comparingLong(Failure::timestampMs).reversed());
        return List.copyOf(list);
    }

    public static void clear(String sourceKey) {
        if (sourceKey == null || sourceKey.isBlank()) return;
        ensureLoaded();
        if (LATEST.remove(sourceKey.trim()) != null) {
            flushSnapshot();
        }
    }

    public static void clearAll() {
        synchronized (SNAPSHOT_LOCK) {
            LATEST.clear();
            snapshotLoaded = true;
            writeSnapshotLocked();
        }
    }

    /** 将当前内存中的失败快照原子落盘到 {@code source_failures.json}。 */
    public static void flushSnapshot() {
        synchronized (SNAPSHOT_LOCK) {
            ensureLoadedLocked();
            writeSnapshotLocked();
        }
    }

    /** 快速将任意异常转成精炼可读原因（适用于 Toast 或内联错误提示）。 */
    public static String shortReason(Throwable error) {
        return classify("", "", Stage.SEARCH, error).summary();
    }

    /** 将异常归类为结构化 {@link Failure}（不自动入库）。 */
    public static Failure classify(String sourceKey, String sourceName, Stage stage, Throwable error) {
        long now = System.currentTimeMillis();
        if (error == null) {
            return new Failure(sourceKey, sourceName, stage, Category.OTHER, 0, "未知错误", "", now);
        }

        Throwable root = unwrapCause(error);
        String rawDetail = formatRawDetail(root, error);
        String msg = root.getMessage() == null ? "" : root.getMessage().trim();
        String lower = msg.toLowerCase(Locale.ROOT);

        // 1. 明确 HTTP 错误状态码
        HttpStatusException httpEx = findInChain(error, HttpStatusException.class);
        if (httpEx != null) {
            int st = httpEx.status();
            return new Failure(sourceKey, sourceName, stage, Category.HTTP_ERROR, st,
                    describeHttpStatus(st), rawDetail, now);
        }

        // 2. 超时
        if (findInChain(error, HttpConnectTimeoutException.class) != null) {
            return new Failure(sourceKey, sourceName, stage, Category.TIMEOUT, 0,
                    "连接超时（站点无响应）", rawDetail, now);
        }
        if (findInChain(error, HttpTimeoutException.class) != null
                || findInChain(error, SocketTimeoutException.class) != null
                || lower.contains("timed out") || lower.contains("timeout")) {
            return new Failure(sourceKey, sourceName, stage, Category.TIMEOUT, 0,
                    "请求超时", rawDetail, now);
        }

        // 3. DNS 解析失败
        if (findInChain(error, UnknownHostException.class) != null) {
            return new Failure(sourceKey, sourceName, stage, Category.DNS_ERROR, 0,
                    "域名无法解析（站点可能已失效）", rawDetail, now);
        }

        // 4. SSL / 证书异常
        if (findInChain(error, SSLException.class) != null
                || lower.contains("pkix") || lower.contains("ssl") || lower.contains("certificate")) {
            return new Failure(sourceKey, sourceName, stage, Category.TLS_ERROR, 0,
                    "SSL/证书校验失败", rawDetail, now);
        }

        // 5. 连接被拒 / 网络断开
        if (findInChain(error, ConnectException.class) != null) {
            return new Failure(sourceKey, sourceName, stage, Category.NETWORK_ERROR, 0,
                    "连接被拒绝（端口不可达）", rawDetail, now);
        }
        if (findInChain(error, NoRouteToHostException.class) != null) {
            return new Failure(sourceKey, sourceName, stage, Category.NETWORK_ERROR, 0,
                    "网络不可达", rawDetail, now);
        }
        if (findInChain(error, EOFException.class) != null || lower.contains("connection reset")
                || lower.contains("closed prematurely") || lower.contains("goaway")) {
            return new Failure(sourceKey, sourceName, stage, Category.NETWORK_ERROR, 0,
                    "连接被服务器中断", rawDetail, now);
        }
        if (findInChain(error, SocketException.class) != null) {
            return new Failure(sourceKey, sourceName, stage, Category.NETWORK_ERROR, 0,
                    "网络连接异常", rawDetail, now);
        }

        // 6. 业务语义化 IOException / 状态异常
        if (msg.contains("重定向超过")) {
            return new Failure(sourceKey, sourceName, stage, Category.NETWORK_ERROR, 0,
                    "重定向次数过多", rawDetail, now);
        }
        if (msg.contains("响应超过") || msg.contains("单章内容超过")) {
            return new Failure(sourceKey, sourceName, stage, Category.PARSE_ERROR, 0,
                    "响应体积超出上限", rawDetail, now);
        }
        if (msg.contains("非法 URL") || msg.contains("空请求 URL") || msg.contains("非法请求参数")) {
            return new Failure(sourceKey, sourceName, stage, Category.INVALID_URL, 0,
                    "请求地址格式无效", rawDetail, now);
        }
        if (msg.contains("正文规则没有取到内容")) {
            return new Failure(sourceKey, sourceName, stage, Category.EMPTY_RESULT, 0,
                    "规则未提取到正文（可能站点改版）", rawDetail, now);
        }
        if (msg.contains("目录为空") || msg.contains("未解析到目录")) {
            return new Failure(sourceKey, sourceName, stage, Category.EMPTY_RESULT, 0,
                    "规则未匹配到目录（可能站点改版）", rawDetail, now);
        }
        if (lower.contains("rhino") || lower.contains("javascript") || msg.contains("JS")) {
            return new Failure(sourceKey, sourceName, stage, Category.JS_ERROR, 0,
                    "JS 脚本执行失败", rawDetail, now);
        }
        if (lower.contains("malformed") || lower.contains("json") || lower.contains("xml")) {
            return new Failure(sourceKey, sourceName, stage, Category.PARSE_ERROR, 0,
                    "响应格式解析失败", rawDetail, now);
        }

        // 7. 通用兜底
        String concise = msg.isEmpty() ? root.getClass().getSimpleName() : truncate(msg, 48);
        return new Failure(sourceKey, sourceName, stage, Category.OTHER, 0, concise, rawDetail, now);
    }

    public static String describeHttpStatus(int status) {
        return switch (status) {
            case 400 -> "HTTP 400 请求参数错误";
            case 401 -> "HTTP 401 需要登录验证";
            case 403 -> "HTTP 403 拒绝访问（可能反爬/需登录）";
            case 404 -> "HTTP 404 页面不存在（规则或域名失效）";
            case 405 -> "HTTP 405 请求方法不支持";
            case 408 -> "HTTP 408 请求超时";
            case 429 -> "HTTP 429 请求过于频繁（触发限流）";
            case 500 -> "HTTP 500 站点内部错误";
            case 502 -> "HTTP 502 站点网关错误";
            case 503 -> "HTTP 503 站点维护或过载";
            case 504 -> "HTTP 504 站点网关超时";
            case 520, 521, 522, 523, 524, 525, 526 -> "HTTP " + status + " Cloudflare 源站异常";
            default -> status >= 500
                    ? ("HTTP " + status + " 服务器错误")
                    : ("HTTP " + status + " 请求失败");
        };
    }

    // ============================================================
    //  独立失败日志与快照落盘
    // ============================================================

    private static String formatFailureLogLine(Failure f) {
        String ts = LOG_TIME_FMT.format(Instant.ofEpochMilli(f.timestampMs()));
        String cat = f.httpStatus() > 0
                ? f.category().name() + ":" + f.httpStatus()
                : f.category().name();
        String name = f.sourceName().isBlank() ? f.sourceKey() : f.sourceName();
        StringBuilder sb = new StringBuilder(160);
        sb.append('[').append(ts).append("] ")
                .append('[').append(f.stage().name()).append("] ")
                .append('[').append(cat).append("] ")
                .append(sanitizeLogText(name))
                .append(" (").append(sanitizeLogText(f.sourceKey())).append(") | ")
                .append(sanitizeLogText(f.summary()));
        if (!f.detail().isBlank()) {
            sb.append(" | ").append(sanitizeLogText(f.detail()));
        }
        return sb.toString();
    }

    private static void appendLogLine(String line) {
        Path target = logFile;
        if (target == null || line == null) return;
        synchronized (LOG_LOCK) {
            try {
                Path parent = target.getParent();
                if (parent != null) Files.createDirectories(parent);
                if (Files.isRegularFile(target) && Files.size(target) >= MAX_LOG_BYTES) {
                    Path rotated = target.resolveSibling(target.getFileName().toString() + ".1");
                    Files.move(target, rotated, StandardCopyOption.REPLACE_EXISTING);
                }
                Files.writeString(target, line + System.lineSeparator(), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE);
            } catch (IOException ignored) {
                // 诊断日志写入失败不影响主流程
            }
        }
    }

    private static void ensureLoaded() {
        if (snapshotLoaded) return;
        synchronized (SNAPSHOT_LOCK) {
            ensureLoadedLocked();
        }
    }

    private static void ensureLoadedLocked() {
        if (snapshotLoaded) return;
        snapshotLoaded = true;
        Path file = snapshotFile;
        if (file == null || !Files.isRegularFile(file)) return;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            JsonElement root = JsonParser.parseReader(r);
            if (root == null || !root.isJsonArray()) return;
            for (JsonElement el : root.getAsJsonArray()) {
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                String key = jsonStr(o, "sourceKey");
                if (key.isEmpty()) continue;
                Failure f = new Failure(
                        key,
                        jsonStr(o, "sourceName"),
                        parseEnum(Stage.class, jsonStr(o, "stage"), Stage.SEARCH),
                        parseEnum(Category.class, jsonStr(o, "category"), Category.OTHER),
                        jsonInt(o, "httpStatus", 0),
                        jsonStr(o, "summary"),
                        jsonStr(o, "detail"),
                        jsonLong(o, "timestampMs", System.currentTimeMillis())
                );
                LATEST.put(key, f);
            }
        } catch (Exception ignored) {
        }
    }

    private static void writeSnapshotLocked() {
        Path file = snapshotFile;
        if (file == null) return;
        try {
            List<Failure> ordered = new ArrayList<>(LATEST.values());
            ordered.sort(Comparator.comparingLong(Failure::timestampMs).reversed());
            JsonArray arr = new JsonArray();
            for (Failure f : ordered) {
                JsonObject o = new JsonObject();
                o.addProperty("sourceKey", f.sourceKey());
                o.addProperty("sourceName", f.sourceName());
                o.addProperty("stage", f.stage().name());
                o.addProperty("category", f.category().name());
                o.addProperty("httpStatus", f.httpStatus());
                o.addProperty("summary", f.summary());
                o.addProperty("detail", f.detail());
                o.addProperty("timestampMs", f.timestampMs());
                o.addProperty("time", LOG_TIME_FMT.format(Instant.ofEpochMilli(f.timestampMs())));
                arr.add(o);
            }
            AtomicWrite.replace(file, w -> w.write(GSON.toJson(arr)));
        } catch (IOException ignored) {
        }
    }

    private static String sanitizeLogText(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.replace('\r', ' ').replace('\n', ' ').trim();
    }

    private static String jsonStr(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return (e != null && e.isJsonPrimitive()) ? e.getAsString() : "";
    }

    private static int jsonInt(JsonObject o, String key, int def) {
        JsonElement e = o.get(key);
        try {
            return (e != null && e.isJsonPrimitive()) ? e.getAsInt() : def;
        } catch (RuntimeException bad) {
            return def;
        }
    }

    private static long jsonLong(JsonObject o, String key, long def) {
        JsonElement e = o.get(key);
        try {
            return (e != null && e.isJsonPrimitive()) ? e.getAsLong() : def;
        } catch (RuntimeException bad) {
            return def;
        }
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String name, E fallback) {
        if (name == null || name.isBlank()) return fallback;
        try {
            return Enum.valueOf(type, name.trim());
        } catch (IllegalArgumentException bad) {
            return fallback;
        }
    }

    private static Throwable unwrapCause(Throwable t) {
        Throwable cur = t;
        int guard = 0;
        while (cur.getCause() != null && cur.getCause() != cur && guard++ < 8) {
            if (cur instanceof HttpStatusException
                    || cur instanceof HttpTimeoutException
                    || cur instanceof UnknownHostException
                    || cur instanceof SSLException
                    || cur instanceof ConnectException) {
                return cur;
            }
            cur = cur.getCause();
        }
        return cur;
    }

    private static <T extends Throwable> T findInChain(Throwable start, Class<T> type) {
        Throwable cur = start;
        int guard = 0;
        while (cur != null && guard++ < 8) {
            if (type.isInstance(cur)) return type.cast(cur);
            if (cur.getCause() == cur) break;
            cur = cur.getCause();
        }
        return null;
    }

    private static String formatRawDetail(Throwable root, Throwable outer) {
        String name = root.getClass().getSimpleName();
        String m = root.getMessage();
        if ((m == null || m.isBlank()) && outer != null && outer != root) {
            m = outer.getMessage();
        }
        if (m == null || m.isBlank()) return name;
        return truncate(name + ": " + m.trim(), 160);
    }

    private static String truncate(String s, int max) {
        if (s == null || s.length() <= max) return s == null ? "" : s;
        return s.substring(0, Math.max(0, max - 1)) + "…";
    }

    private static void evictOldest() {
        String oldestKey = null;
        long oldestTs = Long.MAX_VALUE;
        for (Map.Entry<String, Failure> e : LATEST.entrySet()) {
            if (e.getValue().timestampMs() < oldestTs) {
                oldestTs = e.getValue().timestampMs();
                oldestKey = e.getKey();
            }
        }
        if (oldestKey != null) LATEST.remove(oldestKey);
    }
}
