package com.mcphone.addon.onlinereader.client;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.util.Util;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 零硬依赖浏览器联动桥：
 * <ol>
 *   <li>优先检测 {@code mcphone-browser} + {@code rinku} 是否可用；若可用，将目标 URL 注入浏览器会话新标签
 *       （兼容 1.1.3 无需修改浏览器插件，若有 {@code openUrl} 直连方法则优先调用）并打开游戏内 Chromium 浏览器；</li>
 *   <li>否则平滑回退调用系统默认浏览器 {@link Util#getPlatform()} 打开。</li>
 * </ol>
 */
final class BrowserLauncher {

    enum Outcome { IN_GAME_BROWSER, SYSTEM_BROWSER, INVALID_URL, FAILED }

    private static final String BROWSER_SCREEN_CLASS = "com.mcphone.addon.browser.client.BrowserScreen";
    private static final int MAX_BROWSER_TABS = 12;
    private static final Gson GSON = new Gson();

    private BrowserLauncher() {}

    static boolean isInGameBrowserAvailable() {
        try {
            Class.forName(BROWSER_SCREEN_CLASS, false, BrowserLauncher.class.getClassLoader());
            return isModLoaded("rinku");
        } catch (Throwable ignored) {
            return false;
        }
    }

    static Outcome openUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) return Outcome.INVALID_URL;
        String url = rawUrl.trim();
        String lower = url.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return Outcome.INVALID_URL;
        }
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException bad) {
            return Outcome.INVALID_URL;
        }

        Minecraft mc = Minecraft.getInstance();
        if (mc != null && isInGameBrowserAvailable()) {
            if (tryOpenInMcphoneBrowser(mc, url)) {
                return Outcome.IN_GAME_BROWSER;
            }
        }

        try {
            if (openSystemUri(uri)) {
                return Outcome.SYSTEM_BROWSER;
            }
        } catch (Throwable t) {
            OnlineReaderAddon.warn("打开外部浏览器失败 {}: {}", url, t.toString());
        }
        return Outcome.FAILED;
    }

    private static boolean openSystemUri(URI uri) {
        try {
            Object platform = Util.getPlatform();
            try {
                platform.getClass().getMethod("openUri", URI.class).invoke(platform, uri);
                return true;
            } catch (NoSuchMethodException ignored) {
            }
            try {
                platform.getClass().getMethod("openUri", String.class).invoke(platform, uri.toString());
                return true;
            } catch (NoSuchMethodException ignored) {
            }
            try {
                platform.getClass().getMethod("openUrl", java.net.URL.class).invoke(platform, uri.toURL());
                return true;
            } catch (NoSuchMethodException ignored) {
            }
        } catch (Throwable ignored) {
        }
        try {
            if (java.awt.Desktop.isDesktopSupported()) {
                java.awt.Desktop.getDesktop().browse(uri);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean tryOpenInMcphoneBrowser(Minecraft mc, String url) {
        try {
            Class<?> screenCls = Class.forName(BROWSER_SCREEN_CLASS, true, BrowserLauncher.class.getClassLoader());
            Screen parent = mc.gui.screen();

            // 1. 前瞻兼容：若新版 mcphone-browser 提供 openUrl(Screen, String) 则直接调用
            try {
                Method openUrl = screenCls.getMethod("openUrl", Screen.class, String.class);
                openUrl.invoke(null, parent, url);
                return true;
            } catch (NoSuchMethodException ignored) {
            }

            // 2. 兼容 mcphone-browser 1.1.3：将目标 URL 写入 session.json 激活标签，再打开 BrowserScreen
            Path sessionPath = mc.gameDirectory.toPath().resolve("mcphone/browser/session.json");
            injectSessionUrl(sessionPath, url);
            Constructor<?> ctor = screenCls.getConstructor(Screen.class);
            Screen browserScreen = (Screen) ctor.newInstance(parent);
            mc.setScreenAndShow(browserScreen);
            return true;
        } catch (Throwable t) {
            OnlineReaderAddon.warn("联动 mcphone-browser 失败，将回退系统浏览器: {}", t.toString());
            return false;
        }
    }

    private static void injectSessionUrl(Path path, String url) {
        List<String> urls = new ArrayList<>();
        if (Files.isRegularFile(path)) {
            try {
                String raw = Files.readString(path, StandardCharsets.UTF_8);
                JsonElement el = JsonParser.parseString(raw);
                if (el != null && el.isJsonObject()) {
                    JsonElement arrEl = el.getAsJsonObject().get("urls");
                    if (arrEl != null && arrEl.isJsonArray()) {
                        for (JsonElement item : arrEl.getAsJsonArray()) {
                            if (item.isJsonPrimitive()) {
                                String u = item.getAsString();
                                if (u != null && !u.isBlank()) urls.add(u);
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }

        int existing = urls.indexOf(url);
        int activeTab;
        if (existing >= 0) {
            activeTab = existing;
        } else {
            while (urls.size() >= MAX_BROWSER_TABS) {
                urls.remove(0);
            }
            urls.add(url);
            activeTab = urls.size() - 1;
        }

        JsonObject root = new JsonObject();
        JsonArray arr = new JsonArray();
        for (String u : urls) arr.add(u);
        root.add("urls", arr);
        root.addProperty("activeTab", activeTab);

        try {
            Files.createDirectories(path.getParent());
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(tmp, GSON.toJson(root), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            OnlineReaderAddon.warn("写入 mcphone-browser 会话失败: {}", e.toString());
        }
    }

    private static boolean isModLoaded(String modId) {
        ClassLoader cl = BrowserLauncher.class.getClassLoader();
        try {
            Class<?> fabricLoaderCls = Class.forName("net.fabricmc.loader.api.FabricLoader", false, cl);
            Object inst = fabricLoaderCls.getMethod("getInstance").invoke(null);
            Object loaded = fabricLoaderCls.getMethod("isModLoaded", String.class).invoke(inst, modId);
            if (Boolean.TRUE.equals(loaded)) return true;
        } catch (Throwable ignored) {
        }
        try {
            Class<?> modListCls = Class.forName("net.neoforged.fml.ModList", false, cl);
            Object inst = modListCls.getMethod("get").invoke(null);
            Object loaded = modListCls.getMethod("isLoaded", String.class).invoke(inst, modId);
            return Boolean.TRUE.equals(loaded);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
