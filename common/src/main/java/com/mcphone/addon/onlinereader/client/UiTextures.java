package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.modernui.platform.ModernUiPlatform;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;

import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 集中管理在线阅读器内置高分 UI 贴图的线性过滤 GPU 上传与缓存：
 * <ul>
 *   <li>桌面 App 图标 ({@code textures/app/reader.png})</li>
 *   <li>22 枚抗锯齿圆角矢量图标图集 ({@code textures/ui/glyph_atlas.png})</li>
 *   <li>8 套精装编辑风默认封面 ({@code textures/ui/covers/cover_0..7.png})</li>
 *   <li>4 幅现代空状态插画 ({@code textures/ui/empty_*.png})</li>
 * </ul>
 * 优先从资源包 ({@code ResourceManager}) 读取以支持玩家自定义替换，缺失时自动回退至模组内置 classpath 资源。
 */
final class UiTextures {

    static final int DEFAULT_COVER_COUNT = 8;
    static final int GLYPH_ATLAS_COLS = 8;
    static final int GLYPH_CELL = 64;

    record Tex(Identifier id, int width, int height) {}

    private static final Map<String, Tex> CACHE = new HashMap<>();
    private static final Set<String> FAILED = new HashSet<>();

    private UiTextures() {}

    static Tex appIcon() {
        return get("app_icon", "textures/app/reader.png");
    }

    static Tex glyphAtlas() {
        return get("glyph_atlas", "textures/ui/glyph_atlas.png");
    }

    static Tex defaultCover(int variant) {
        int idx = Math.floorMod(variant, DEFAULT_COVER_COUNT);
        return get("cover_" + idx, "textures/ui/covers/cover_" + idx + ".png");
    }

    static Tex emptyArt(EmptyState.Art art) {
        if (art == null) return null;
        return switch (art) {
            case BOOKS -> get("empty_books", "textures/ui/empty_books.png");
            case SEARCH -> get("empty_search", "textures/ui/empty_search.png");
            case SOURCES -> get("empty_sources", "textures/ui/empty_sources.png");
            case RSS -> get("empty_rss", "textures/ui/empty_rss.png");
            case LOADING -> null;
        };
    }

    private static Tex get(String key, String assetPath) {
        Tex cached = CACHE.get(key);
        if (cached != null) return cached;
        if (FAILED.contains(key)) return null;

        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getTextureManager() == null) return null;

        NativeImage img = loadImage(mc, assetPath);
        if (img == null) {
            FAILED.add(key);
            return null;
        }
        int w = img.getWidth();
        int h = img.getHeight();
        if (w <= 0 || h <= 0) {
            safeClose(img);
            FAILED.add(key);
            return null;
        }

        Identifier dynId = Identifier.fromNamespaceAndPath(OnlineReaderAddon.MODID, "ui_linear/" + key);
        try {
            ModernUiPlatform.registerLinearTexture(mc, dynId, img);
            Tex tex = new Tex(dynId, w, h);
            CACHE.put(key, tex);
            return tex;
        } catch (Throwable err) {
            OnlineReaderAddon.warn("注册高分 UI 线性纹理失败 {}: {}", assetPath, err.toString());
            safeClose(img);
            FAILED.add(key);
            return null;
        }
    }

    private static NativeImage loadImage(Minecraft mc, String assetPath) {
        // 1. 优先读取 Minecraft ResourceManager（允许资源包覆盖）
        try {
            if (mc.getResourceManager() != null) {
                Identifier resId = Identifier.fromNamespaceAndPath(OnlineReaderAddon.MODID, assetPath);
                Optional<Resource> res = mc.getResourceManager().getResource(resId);
                if (res.isPresent()) {
                    try (InputStream in = res.get().open()) {
                        return NativeImage.read(in);
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 2. 回退读取模组 JAR classpath 内置 PNG
        String cpPath = "/assets/" + OnlineReaderAddon.MODID + "/" + assetPath;
        try (InputStream in = UiTextures.class.getResourceAsStream(cpPath)) {
            if (in != null) {
                return NativeImage.read(in);
            }
        } catch (Throwable err) {
            OnlineReaderAddon.warn("加载内置贴图失败 {}: {}", cpPath, err.toString());
        }
        return null;
    }

    private static void safeClose(NativeImage img) {
        try {
            if (img != null) img.close();
        } catch (Throwable ignored) {
        }
    }
}
