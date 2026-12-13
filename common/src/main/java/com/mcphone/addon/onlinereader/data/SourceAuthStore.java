package com.mcphone.addon.onlinereader.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.api.ModBookSource;
import com.mcphone.addon.onlinereader.api.ModBookSourceRegistry;
import com.mcphone.addon.onlinereader.data.rule.LegadoJsRuntime;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 书源正版账号登录状态与变量持久化存储（{@code config/mcphone-online-reader/source_auth.json}）：
 * <ul>
 *   <li>{@code loginInfo}：用户在 Legado {@code loginUi} 中保存的表单 JSON（如筛选偏好、账号字段）；</li>
 *   <li>{@code loginHeader}：登录脚本写入的请求头 JSON（如 Authorization / Token，自动合并到后续请求）；</li>
 *   <li>{@code variable}：书源通过 {@code source.setVariable()} 持久化的状态变量。</li>
 * </ul>
 */
public final class SourceAuthStore {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public record AuthRecord(String loginInfo, String loginHeader, String variable) {
        public static final AuthRecord EMPTY = new AuthRecord("", "", "");

        public AuthRecord {
            loginInfo = loginInfo == null ? "" : loginInfo;
            loginHeader = loginHeader == null ? "" : loginHeader;
            variable = variable == null ? "" : variable;
        }

        public boolean isEmpty() {
            return loginInfo.isBlank() && loginHeader.isBlank() && variable.isBlank();
        }
    }

    private static Path file = AppPaths.sourceAuthFile();
    private static Map<String, AuthRecord> cache;

    private SourceAuthStore() {}

    /** 供单测重定向存储路径（传 null 恢复默认配置目录）。 */
    public static synchronized void configureStorage(Path customFile) {
        file = customFile != null ? customFile : AppPaths.sourceAuthFile();
        cache = null;
    }

    private static Map<String, AuthRecord> store() {
        if (cache != null) return cache;
        Map<String, AuthRecord> map = new LinkedHashMap<>();
        if (file != null && Files.isRegularFile(file)) {
            try {
                String raw = Files.readString(file, StandardCharsets.UTF_8);
                JsonElement root = JsonParser.parseString(raw);
                if (root != null && root.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> e : root.getAsJsonObject().entrySet()) {
                        if (!e.getValue().isJsonObject()) continue;
                        JsonObject o = e.getValue().getAsJsonObject();
                        AuthRecord rec = new AuthRecord(
                                str(o, "loginInfo"),
                                str(o, "loginHeader"),
                                str(o, "variable"));
                        if (!rec.isEmpty()) map.put(e.getKey(), rec);
                    }
                }
            } catch (Exception err) {
                OnlineReaderAddon.warn("读取 source_auth.json 失败: {}", err.toString());
            }
        }
        cache = map;
        return cache;
    }

    private static void saveLocked() {
        if (file == null || cache == null) return;
        try {
            JsonObject root = new JsonObject();
            for (Map.Entry<String, AuthRecord> e : cache.entrySet()) {
                AuthRecord rec = e.getValue();
                if (rec == null || rec.isEmpty()) continue;
                JsonObject o = new JsonObject();
                if (!rec.loginInfo().isEmpty()) o.addProperty("loginInfo", rec.loginInfo());
                if (!rec.loginHeader().isEmpty()) o.addProperty("loginHeader", rec.loginHeader());
                if (!rec.variable().isEmpty()) o.addProperty("variable", rec.variable());
                root.add(e.getKey(), o);
            }
            AtomicWrite.replace(file, w -> w.write(GSON.toJson(root)));
        } catch (Exception err) {
            OnlineReaderAddon.warn("写入 source_auth.json 失败: {}", err.toString());
        }
    }

    private static String normKey(String sourceKey) {
        return sourceKey == null ? "" : sourceKey.trim();
    }

    public static synchronized AuthRecord get(String sourceKey) {
        String k = normKey(sourceKey);
        if (k.isEmpty()) return AuthRecord.EMPTY;
        return store().getOrDefault(k, AuthRecord.EMPTY);
    }

    public static synchronized String getLoginInfo(String sourceKey) {
        return get(sourceKey).loginInfo();
    }

    public static synchronized Map<String, String> getLoginInfoMap(String sourceKey) {
        return LegadoJsRuntime.parseHeaderMap(getLoginInfo(sourceKey));
    }

    public static synchronized void putLoginInfo(String sourceKey, String loginInfo) {
        String k = normKey(sourceKey);
        if (k.isEmpty()) return;
        AuthRecord cur = get(k);
        AuthRecord next = new AuthRecord(loginInfo, cur.loginHeader(), cur.variable());
        updateLocked(k, next);
        notifyModSourceAuthChanged(k);
    }

    public static synchronized String getLoginHeader(String sourceKey) {
        return get(sourceKey).loginHeader();
    }

    public static synchronized Map<String, String> getLoginHeaderMap(String sourceKey) {
        return LegadoJsRuntime.parseHeaderMap(getLoginHeader(sourceKey));
    }

    public static synchronized void putLoginHeader(String sourceKey, String loginHeader) {
        String k = normKey(sourceKey);
        if (k.isEmpty()) return;
        AuthRecord cur = get(k);
        AuthRecord next = new AuthRecord(cur.loginInfo(), loginHeader, cur.variable());
        updateLocked(k, next);
        notifyModSourceAuthChanged(k);
    }

    public static synchronized String getVariable(String sourceKey) {
        return get(sourceKey).variable();
    }

    public static synchronized void setVariable(String sourceKey, String variable) {
        String k = normKey(sourceKey);
        if (k.isEmpty()) return;
        AuthRecord cur = get(k);
        AuthRecord next = new AuthRecord(cur.loginInfo(), cur.loginHeader(), variable);
        updateLocked(k, next);
    }

    public static synchronized void clearAuth(String sourceKey) {
        String k = normKey(sourceKey);
        if (k.isEmpty()) return;
        AuthRecord cur = get(k);
        AuthRecord next = new AuthRecord("", "", cur.variable());
        updateLocked(k, next);
        notifyModSourceAuthChanged(k);
    }

    /** 判断某书源当前是否已存在有效登录态（模组源状态、已同步 Cookie、或已保存 loginHeader）。 */
    public static boolean hasSession(String sourceKey, String sourceUrl) {
        if (ModBookSourceRegistry.isModSourceKey(sourceKey)) {
            ModBookSource mod = ModBookSourceRegistry.getByKey(sourceKey);
            if (mod != null && mod.isLoggedIn()) return true;
        }
        if (sourceUrl != null && !sourceUrl.isBlank()) {
            String ck = OnlineHttpClient.getCookie(sourceUrl);
            if (ck != null && !ck.isBlank()) return true;
        }
        AuthRecord rec = get(sourceKey);
        return !rec.loginHeader().isBlank();
    }

    private static void notifyModSourceAuthChanged(String sourceKey) {
        if (!ModBookSourceRegistry.isModSourceKey(sourceKey)) return;
        ModBookSource mod = ModBookSourceRegistry.getByKey(sourceKey);
        if (mod == null) return;
        try {
            mod.onLoginUpdated(getLoginInfoMap(sourceKey), getLoginHeaderMap(sourceKey));
        } catch (Throwable t) {
            OnlineReaderAddon.warn("通知模组书源登录变更失败 {}: {}", sourceKey, t.toString());
        }
    }

    /** 供 LegadoJsRuntime 使用的持久化 VariableStore 适配器。 */
    public static final LegadoJsRuntime.VariableStore VARIABLE_STORE = new LegadoJsRuntime.VariableStore() {
        @Override public String get(String sourceKey) { return getVariable(sourceKey); }
        @Override public void set(String sourceKey, String value) { setVariable(sourceKey, value); }
    };

    private static void updateLocked(String key, AuthRecord next) {
        Map<String, AuthRecord> map = store();
        if (next.isEmpty()) {
            if (map.remove(key) != null) saveLocked();
        } else {
            map.put(key, next);
            saveLocked();
        }
    }

    private static String str(JsonObject o, String key) {
        JsonElement el = o.get(key);
        if (el == null || el.isJsonNull()) return "";
        try {
            return el.isJsonPrimitive() ? el.getAsString() : el.toString();
        } catch (RuntimeException ignored) {
            return "";
        }
    }
}
