package com.mcphone.addon.onlinereader.api;

import com.mcphone.addon.onlinereader.OnlineReaderAddon;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;

/**
 * 模组语音合成（TTS）引擎注册表：
 * 支持显式 {@link #register(ModTtsEngine)} 注册与
 * {@code META-INF/services/com.mcphone.addon.onlinereader.api.ModTtsEngine} Java SPI 自动发现。
 */
public final class ModTtsRegistry {

    public static final String PREFIX = "mod:";

    private static final Map<String, ModTtsEngine> ENGINES = new LinkedHashMap<>();
    private static boolean spiDiscovered;

    private ModTtsRegistry() {}

    /** 将裸 ID 或 {@code mod:<id>} 规范化为稳定的 {@code mod:<id>} 键。 */
    public static String engineKeyOf(String id) {
        if (id == null) return "";
        String clean = id.trim().toLowerCase(Locale.ROOT);
        if (clean.isEmpty()) return "";
        return clean.startsWith(PREFIX) ? clean : (PREFIX + clean);
    }

    public static boolean isModEngineKey(String engineKey) {
        return engineKey != null && engineKey.toLowerCase(Locale.ROOT).startsWith(PREFIX);
    }

    /** 供单元测试隔离清空注册表。 */
    public static synchronized void clearForTest() {
        ENGINES.clear();
        spiDiscovered = true;
    }

    /** 注册一个模组 TTS 引擎（同 ID 覆盖更新）。线程安全。 */
    public static synchronized void register(ModTtsEngine engine) {
        if (engine == null) throw new IllegalArgumentException("ModTtsEngine cannot be null");
        String key = engineKeyOf(engine.id());
        if (key.isEmpty()) throw new IllegalArgumentException("ModTtsEngine.id() cannot be blank");
        ENGINES.put(key, engine);
        String name = engine.name() == null || engine.name().isBlank() ? engine.id().trim() : engine.name().trim();
        OnlineReaderAddon.info("已注册模组 TTS 引擎: {} ({})", name, key);
    }

    /** 注销一个模组 TTS 引擎。 */
    public static synchronized boolean unregister(String idOrKey) {
        String key = engineKeyOf(idOrKey);
        if (key.isEmpty()) return false;
        return ENGINES.remove(key) != null;
    }

    /** 按 ID 或 {@code mod:<id>} 查找引擎。 */
    public static synchronized ModTtsEngine get(String idOrKey) {
        ensureSpiDiscovered();
        String key = engineKeyOf(idOrKey);
        return key.isEmpty() ? null : ENGINES.get(key);
    }

    /** 返回全部已注册模组 TTS 引擎（保序快照）。 */
    public static synchronized List<ModTtsEngine> all() {
        ensureSpiDiscovered();
        return List.copyOf(ENGINES.values());
    }

    private static void ensureSpiDiscovered() {
        if (spiDiscovered) return;
        spiDiscovered = true;
        try {
            ServiceLoader<ModTtsEngine> loader = ServiceLoader.load(ModTtsEngine.class, ModTtsEngine.class.getClassLoader());
            for (ModTtsEngine provider : loader) {
                try {
                    if (provider != null && provider.id() != null && !provider.id().isBlank()) {
                        String key = engineKeyOf(provider.id());
                        if (!ENGINES.containsKey(key)) {
                            register(provider);
                        }
                    }
                } catch (Throwable t) {
                    OnlineReaderAddon.warn("加载 SPI 模组 TTS 引擎失败: {}", t.toString());
                }
            }
        } catch (Throwable t) {
            OnlineReaderAddon.warn("扫描 ModTtsEngine SPI 失败: {}", t.toString());
        }
    }
}
