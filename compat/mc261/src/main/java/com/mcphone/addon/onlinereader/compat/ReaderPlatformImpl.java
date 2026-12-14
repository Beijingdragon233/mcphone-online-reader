package com.mcphone.addon.onlinereader.compat;

import com.mcphone.modernui.platform.ModernUiPlatform;
import com.mojang.blaze3d.platform.NativeImage;
import com.november.mcphone.platform.client.port.PhoneGraphics;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Util;

import java.io.InputStream;
import java.net.URI;
import java.util.Optional;

/**
 * Minecraft 26.1.2 适配：{@code Identifier}、主模组 {@code PhoneGraphics}（包装
 * {@code GuiGraphicsExtractor}）、{@code net.minecraft.util.Util}、{@code mc.setScreenAndShow}。
 */
public final class ReaderPlatformImpl implements ReaderPlatform {

    @Override
    public Object id(String namespace, String path) {
        return Identifier.fromNamespaceAndPath(namespace, path);
    }

    @Override
    public NativeImage loadResourceImage(Minecraft mc, String namespace, String path) {
        try {
            Identifier resId = Identifier.fromNamespaceAndPath(namespace, path);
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
        ModernUiPlatform.registerLinearTexture(mc, (Identifier) id, image);
    }

    @Override
    public void releaseTexture(Minecraft mc, Object id) {
        ModernUiPlatform.releaseTexture(mc, (Identifier) id);
    }

    @Override
    public void drawFormatted(Font font, Object rawGraphics, FormattedCharSequence seq, int x, int y, int color) {
        ((PhoneGraphics) rawGraphics).drawString(font, seq, x, y, color, false);
    }

    @Override
    public void blitTinted(Object rawGraphics, Object textureId, int x, int y, float u, float v,
                           int w, int h, int regionW, int regionH, int texW, int texH, int argb) {
        ModernUiPlatform.blitTinted((PhoneGraphics) rawGraphics, (Identifier) textureId,
                x, y, u, v, w, h, regionW, regionH, texW, texH, argb);
    }

    @Override
    public void setScreen(Minecraft mc, Screen screen) {
        mc.setScreenAndShow(screen);
    }

    @Override
    public int wheelModifiers() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return 0;
        int mods = 0;
        if (mc.hasShiftDown()) mods |= 1;
        if (mc.hasControlDown()) mods |= 2;
        if (mc.hasAltDown()) mods |= 4;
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
