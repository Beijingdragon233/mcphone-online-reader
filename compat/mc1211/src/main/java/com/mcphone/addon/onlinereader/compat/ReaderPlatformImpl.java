package com.mcphone.addon.onlinereader.compat;

import com.mcphone.modernui.platform.ModernUiPlatform;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.util.FormattedCharSequence;

import java.io.InputStream;
import java.net.URI;
import java.util.Optional;

/**
 * Minecraft 1.21.1 适配：{@code ResourceLocation.fromNamespaceAndPath}、{@code GuiGraphics}、
 * {@code net.minecraft.Util}、{@code mc.setScreen}。与 1.21.1-fabric / 1.21.1-neoforge 共用。
 */
public final class ReaderPlatformImpl implements ReaderPlatform {

    @Override
    public Object id(String namespace, String path) {
        return ResourceLocation.fromNamespaceAndPath(namespace, path);
    }

    @Override
    public NativeImage loadResourceImage(Minecraft mc, String namespace, String path) {
        try {
            ResourceLocation resId = ResourceLocation.fromNamespaceAndPath(namespace, path);
            Optional<Resource> res = mc.getResourceManager().getResource(resId);
            if (res.isPresent()) {
                try (InputStream in = res.get().open()) {
                    return NativeImage.read(in);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @Override
    public void registerLinearTexture(Minecraft mc, Object id, NativeImage image) {
        ModernUiPlatform.registerLinearTexture(mc, (ResourceLocation) id, image);
    }

    @Override
    public void releaseTexture(Minecraft mc, Object id) {
        ModernUiPlatform.releaseTexture(mc, (ResourceLocation) id);
    }

    @Override
    public void drawFormatted(Font font, Object rawGraphics, FormattedCharSequence seq, int x, int y, int color) {
        ((GuiGraphics) rawGraphics).drawString(font, seq, x, y, color, false);
    }

    @Override
    public void blitTinted(Object rawGraphics, Object textureId, int x, int y, float u, float v,
                           int w, int h, int regionW, int regionH, int texW, int texH, int argb) {
        ModernUiPlatform.blitTinted((GuiGraphics) rawGraphics, (ResourceLocation) textureId,
                x, y, u, v, w, h, regionW, regionH, texW, texH, argb);
    }

    @Override
    public void setScreen(Minecraft mc, Screen screen) {
        mc.setScreen(screen);
    }

    @Override
    public int wheelModifiers() {
        int mods = 0;
        if (Screen.hasShiftDown()) mods |= 1;
        if (Screen.hasControlDown()) mods |= 2;
        if (Screen.hasAltDown()) mods |= 4;
        return mods;
    }

    @Override
    public boolean openUri(URI uri) {
        try {
            Util.getPlatform().openUri(uri);
            return true;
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
}
