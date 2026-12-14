package com.mcphone.addon.onlinereader.compat;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.util.FormattedCharSequence;

import java.net.URI;

/**
 * 阅读器与 Minecraft 版本相关 API 的唯一接缝。
 *
 * <p>具体实现由各平台构建壳的 {@code compat/mcXXXX} 源目录提供，类名固定为
 * {@code com.mcphone.addon.onlinereader.compat.ReaderPlatformImpl}。{@code common} 只面向本接口编程，
 * 不直接引用 {@code Identifier} / {@code ResourceLocation}、{@code GuiGraphics} /
 * {@code PhoneGraphics} / {@code GuiGraphicsExtractor} 或 {@code Util} 的版本相关签名，
 * 因此同一份业务代码可以原样编译到 1.20.1 ~ 26.4。</p>
 */
public interface ReaderPlatform {

    /** 构造资源 ID（1.20.1 / 1.21.1 为 {@code ResourceLocation}，其余为 {@code Identifier}）。 */
    Object id(String namespace, String path);

    /** 从资源包读取 PNG 为 {@code NativeImage}；资源不存在或读取失败时返回 {@code null}。 */
    NativeImage loadResourceImage(Minecraft mc, String namespace, String path);

    /** 以线性过滤注册动态纹理；旧版走 {@code DynamicTexture#setFilter}，新版走各版本管线。 */
    void registerLinearTexture(Minecraft mc, Object id, NativeImage image);

    /** 释放已注册的动态纹理，供 LRU 淘汰时回收显存。 */
    void releaseTexture(Minecraft mc, Object id);

    /**
     * 绘制 {@code FormattedCharSequence}：26.3+ 的 {@code GuiGraphicsExtractor} 用 {@code text(...)}，
     * 1.20.1 ~ 26.2 的 {@code GuiGraphics} / {@code PhoneGraphics} 用 {@code drawString(...)}。
     */
    void drawFormatted(Font font, Object rawGraphics, FormattedCharSequence seq, int x, int y, int color);

    /** 带颜色/透明度绘制已注册的纹理（参数与 {@code ModernUiPlatform.blitTinted} 对齐）。 */
    void blitTinted(Object rawGraphics, Object textureId, int x, int y, float u, float v,
                    int w, int h, int regionW, int regionH, int texW, int texH, int argb);

    /** 切换当前界面：1.20.1 ~ 1.21.11 为 {@code mc.setScreen}，26.x 为 {@code mc.setScreenAndShow}。 */
    void setScreen(Minecraft mc, Screen screen);

    /**
     * 当前键盘修饰键位掩码：1 = Shift，2 = Ctrl，4 = Alt。
     * 1.20.1 / 1.21.1 的 {@code Minecraft} 没有 {@code hasShiftDown()}，需走 {@code Screen} 静态方法。
     */
    int wheelModifiers();

    /** 用系统默认浏览器打开外部链接，成功返回 {@code true}。 */
    boolean openUri(URI uri);

    static ReaderPlatform get() {
        return Holder.INSTANCE;
    }

    final class Holder {
        private static final ReaderPlatform INSTANCE = create();

        private Holder() {}

        private static ReaderPlatform create() {
            try {
                Class<?> cls = Class.forName(
                        "com.mcphone.addon.onlinereader.compat.ReaderPlatformImpl",
                        true,
                        ReaderPlatform.class.getClassLoader());
                return (ReaderPlatform) cls.getDeclaredConstructor().newInstance();
            } catch (Throwable err) {
                throw new IllegalStateException(
                        "MCphone Online Reader: missing compat/mcXXXX ReaderPlatformImpl on the classpath", err);
            }
        }
    }
}
