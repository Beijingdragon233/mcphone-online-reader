package com.mcphone.addon.onlinereader.api;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.data.AppPaths;
import com.mcphone.addon.onlinereader.data.AtomicWrite;
import com.mcphone.addon.onlinereader.data.rule.LegadoSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;

/**
 * 模组书源注册表：
 * <ul>
 *   <li>支持附属模组直接调用 {@link #register(ModBookSource)} 注册，也支持通过
 *       {@link ServiceLoader}（{@code META-INF/services/com.mcphone.addon.onlinereader.api.ModBookSource}）自动发现；</li>
 *   <li>统一管理模组书源的持久化启用/停用状态（{@code config/mcphone-online-reader/mod_sources.json}）；</li>
 *   <li>自动将 {@link ModBookSource} 适配为内部 {@link LegadoSource} 视图，无缝复用全部阅读器 UI 与缓存管线。</li>
 * </ul>
 */
public final class ModBookSourceRegistry {

    public static final String SCHEME = "mod://";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Map<String, ModBookSource> SOURCES = new LinkedHashMap<>();
    private static final Map<String, LegadoSource> ADAPTERS = new LinkedHashMap<>();

    private static Path stateFile = AppPaths.modSourcesStateFile();
    private static Map<String, Boolean> enabledOverrides;
    private static boolean spiDiscovered;
    private static volatile int revision;

    private ModBookSourceRegistry() {}

    /** 供单元测试隔离持久化文件路径并重置 SPI 标志。 */
    public static synchronized void configureStorage(Path customStateFile) {
        stateFile = customStateFile != null ? customStateFile : AppPaths.modSourcesStateFile();
        enabledOverrides = null;
    }

    /** 供单元测试清空已注册的模组书源。 */
    public static synchronized void clearForTest() {
        SOURCES.clear();
        ADAPTERS.clear();
        enabledOverrides = null;
        spiDiscovered = true; // 单元测试中不主动扫描外部 classpath SPI
        revision++;
    }

    /** 依据 {@link ModBookSource#id()} 计算稳定的全局 {@code sourceKey}（形如 {@code mod://mymod:source}）。 */
    public static String sourceKeyOf(String id) {
        if (id == null) return "";
        String clean = id.trim().toLowerCase(Locale.ROOT);
        if (clean.isEmpty()) return "";
        return clean.startsWith(SCHEME) ? clean : (SCHEME + clean);
    }

    public static boolean isModSourceKey(String sourceKey) {
        return sourceKey != null && sourceKey.toLowerCase(Locale.ROOT).startsWith(SCHEME);
    }

    /**
     * 注册一个模组书源（若同 ID 已存在则覆盖更新）。线程安全，可在模组初始化或运行时调用。
     */
    public static synchronized void register(ModBookSource source) {
        if (source == null) throw new IllegalArgumentException("ModBookSource cannot be null");
        String key = sourceKeyOf(source.id());
        if (key.isEmpty()) throw new IllegalArgumentException("ModBookSource.id() cannot be blank");
        String displayName = source.name() == null || source.name().isBlank() ? source.id().trim() : source.name().trim();
        SOURCES.put(key, source);
        ADAPTERS.put(key, buildAdapter(key, displayName, source));
        revision++;
        OnlineReaderAddon.info("已注册模组书源: {} ({})", displayName, key);
    }

    /** 注销已注册的模组书源（按 {@link ModBookSource#id()} 或完整 {@code sourceKey}）。 */
    public static synchronized boolean unregister(String idOrKey) {
        String key = sourceKeyOf(idOrKey);
        if (key.isEmpty()) return false;
        boolean removed = SOURCES.remove(key) != null;
        ADAPTERS.remove(key);
        if (removed) revision++;
        return removed;
    }

    /** 按 ID 查找已注册模组书源。 */
    public static synchronized ModBookSource getById(String id) {
        ensureSpiDiscovered();
        return SOURCES.get(sourceKeyOf(id));
    }

    /** 按 {@code sourceKey} 查找已注册模组书源。 */
    public static synchronized ModBookSource getByKey(String sourceKey) {
        if (!isModSourceKey(sourceKey)) return null;
        ensureSpiDiscovered();
        return SOURCES.get(sourceKey.trim().toLowerCase(Locale.ROOT));
    }

    /** 返回全部已注册模组书源（保序快照）。 */
    public static synchronized List<ModBookSource> all() {
        ensureSpiDiscovered();
        return List.copyOf(SOURCES.values());
    }

    /** 返回全部模组书源对应的内部 {@link LegadoSource} 适配器（保序快照）。 */
    public static synchronized List<LegadoSource> allAdapters() {
        ensureSpiDiscovered();
        return List.copyOf(ADAPTERS.values());
    }

    /** 按 {@code sourceKey} 返回适配器，找不到返回 null。 */
    public static synchronized LegadoSource adapterByKey(String sourceKey) {
        if (!isModSourceKey(sourceKey)) return null;
        ensureSpiDiscovered();
        return ADAPTERS.get(sourceKey.trim().toLowerCase(Locale.ROOT));
    }

    public static synchronized boolean isEnabled(String sourceKey) {
        String key = sourceKeyOf(sourceKey);
        ModBookSource src = SOURCES.get(key);
        if (src == null) return false;
        Boolean override = ensureOverridesLoaded().get(key);
        return override != null ? override : src.defaultEnabled();
    }

    public static synchronized boolean setEnabled(String sourceKey, boolean enabled) {
        String key = sourceKeyOf(sourceKey);
        if (!SOURCES.containsKey(key)) return false;
        Map<String, Boolean> map = ensureOverridesLoaded();
        Boolean prev = map.put(key, enabled);
        if (prev == null || prev != enabled) {
            revision++;
            saveOverrides();
            return true;
        }
        return false;
    }

    public static int revision() {
        return revision;
    }

    private static void ensureSpiDiscovered() {
        if (spiDiscovered) return;
        spiDiscovered = true;
        try {
            ServiceLoader<ModBookSource> loader = ServiceLoader.load(ModBookSource.class, ModBookSource.class.getClassLoader());
            for (ModBookSource provider : loader) {
                try {
                    if (provider != null && provider.id() != null && !provider.id().isBlank()) {
                        String key = sourceKeyOf(provider.id());
                        if (!SOURCES.containsKey(key)) {
                            register(provider);
                        }
                    }
                } catch (Throwable t) {
                    OnlineReaderAddon.warn("加载 SPI 模组书源失败: {}", t.toString());
                }
            }
        } catch (Throwable t) {
            OnlineReaderAddon.warn("扫描 ModBookSource SPI 失败: {}", t.toString());
        }
    }

    private static LegadoSource buildAdapter(String key, String displayName, ModBookSource src) {
        String home = src.homeUrl() == null ? "" : src.homeUrl().trim();
        String url = (home.startsWith("http://") || home.startsWith("https://")) ? home : key;
        String group = src.group() == null || src.group().isBlank() ? "Mod" : src.group().trim();
        String loginUrl = src.supportsLogin() && src.loginUrl() != null ? src.loginUrl().trim() : "";
        String loginUi = src.supportsLogin() && src.loginUiJson() != null ? src.loginUiJson().trim() : "";
        String desc = src.description() == null ? "" : src.description().trim();
        return LegadoSource.forModSource(
                key,
                displayName,
                url,
                group,
                desc,
                src.supportsExplore(),
                src.supportsLogin(),
                loginUrl,
                loginUi,
                src.isAudioSource()
        );
    }

    private static Map<String, Boolean> ensureOverridesLoaded() {
        if (enabledOverrides != null) return enabledOverrides;
        Map<String, Boolean> map = new LinkedHashMap<>();
        if (stateFile != null && Files.isRegularFile(stateFile)) {
            try {
                String raw = Files.readString(stateFile, StandardCharsets.UTF_8);
                JsonElement root = JsonParser.parseString(raw);
                if (root != null && root.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> e : root.getAsJsonObject().entrySet()) {
                        if (e.getValue().isJsonPrimitive()) {
                            map.put(sourceKeyOf(e.getKey()), e.getValue().getAsBoolean());
                        }
                    }
                }
            } catch (Exception e) {
                OnlineReaderAddon.warn("读取模组书源开关状态失败: {}", e.toString());
            }
        }
        enabledOverrides = map;
        return enabledOverrides;
    }

    private static void saveOverrides() {
        if (stateFile == null || enabledOverrides == null) return;
        JsonObject obj = new JsonObject();
        for (Map.Entry<String, Boolean> e : enabledOverrides.entrySet()) {
            obj.addProperty(e.getKey(), e.getValue());
        }
        try {
            AtomicWrite.replace(stateFile, w -> w.write(GSON.toJson(obj)));
        } catch (IOException e) {
            OnlineReaderAddon.warn("写入模组书源开关状态失败: {}", e.toString());
        }
    }
}
