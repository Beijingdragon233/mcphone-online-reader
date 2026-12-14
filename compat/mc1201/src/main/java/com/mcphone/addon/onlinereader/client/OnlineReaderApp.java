package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.compat.ReaderPlatform;
import com.november.mcphone.api.client.app.IPhoneApp;
import com.november.mcphone.api.client.ui.IPhonePage;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/**
 * 1.20.1 ~ 1.21.1 桌面 App 壳：{@code ResourceLocation} + {@code GuiGraphics}。业务逻辑全部在 common。
 */
public final class OnlineReaderApp implements IPhoneApp {
    @Override
    public ResourceLocation getId() {
        return (ResourceLocation) ReaderPlatform.get().id(OnlineReaderAddon.MODID, "reader");
    }

    @Override
    public Component getDisplayName() {
        return Component.translatable("mcphoneonlinereader.app.reader");
    }

    @Override
    public ResourceLocation getIconTexture() {
        return (ResourceLocation) ReaderPlatform.get().id(OnlineReaderAddon.MODID, "textures/app/reader.png");
    }

    @Override
    public void renderIcon(GuiGraphics g, int x, int y, int size, float partialTick) {
        UiTextures.Tex tex = UiTextures.appIcon();
        if (tex != null) {
            ReaderPlatform.get().blitTinted(g, tex.id(),
                    x, y, 0f, 0f, size, size,
                    tex.width(), tex.height(), tex.width(), tex.height(), 0xFFFFFFFF);
            return;
        }
        IPhoneApp.super.renderIcon(g, x, y, size, partialTick);
    }

    @Override
    public void onPress() {
    }

    @Override
    public IPhonePage openPage() {
        return new OnlineReaderPage();
    }

    @Override
    public String getDescription() {
        return Component.translatable("mcphoneonlinereader.app.reader.desc").getString();
    }

    @Override
    public String getAuthor() {
        return "Beijingdragon233";
    }

    @Override
    public String getVersion() {
        return "1.0.0";
    }
}
