package com.mcphone.addon.onlinereader.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 复用 MCphone 主模组内置阅读器的全局翻页按键绑定（{@code PhoneKeys.READER_PREV} / {@code READER_NEXT}）：
 * <ul>
 *   <li>玩家在原版「选项 → 按键设置 → MCphone」中修改「上一页 / 下一页」键位后，
 *       在线阅读器在<b>全屏界面</b>与<b>副手 HUD 边走边看</b>两种状态下均可直接复用；</li>
 *   <li>挂在副手 HUD 上（{@code mc.screen == null}）时使用 {@link KeyMapping#isDown()} 边沿上升沿检测，
 *       既不会被主模组 {@code ReaderKeyHandler.consumeClick()} 消费冲突，又原生支持键盘键与鼠标侧键。</li>
 * </ul>
 */
final class HostReaderKeys {

    private static volatile boolean probed;
    private static volatile Object prevHostKey;
    private static volatile Object nextHostKey;
    private static volatile Method mappingMethod;
    private static volatile Method screensCurrentMethod;
    private static volatile Field mcScreenField;

    private static boolean prevWasDown;
    private static boolean nextWasDown;

    private HostReaderKeys() {}

    /**
     * 副手 HUD 挂机阅读时每帧轮询翻页按键：返回 {@code -1}（上一页）、{@code 1}（下一页）或 {@code 0}（无操作）。
     * 有任何界面打开时自动复位状态并返回 {@code 0}。
     */
    static int pollHudDirection() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || currentScreen(mc) != null) {
            prevWasDown = false;
            nextWasDown = false;
            return 0;
        }
        KeyMapping prev = resolveMapping(true);
        KeyMapping next = resolveMapping(false);
        boolean prevDown = prev != null && prev.isDown();
        boolean nextDown = next != null && next.isDown();
        boolean prevPressed = prevDown && !prevWasDown;
        boolean nextPressed = nextDown && !nextWasDown;
        prevWasDown = prevDown;
        nextWasDown = nextDown;
        if (prevPressed == nextPressed) return 0;
        return nextPressed ? 1 : -1;
    }

    /** 离开阅读页时复位边沿状态，避免重新打开瞬间误触发。 */
    static void resetHudEdge() {
        prevWasDown = false;
        nextWasDown = false;
    }

    /** 判断按键事件是否命中主模组绑定（含玩家自定义改键）的「上一页」按键。 */
    static boolean matchesPrev(int keyCode, int scanCode) {
        return matches(resolveMapping(true), keyCode, scanCode);
    }

    /** 判断按键事件是否命中主模组绑定（含玩家自定义改键）的「下一页」按键。 */
    static boolean matchesNext(int keyCode, int scanCode) {
        return matches(resolveMapping(false), keyCode, scanCode);
    }

    private static boolean matches(KeyMapping mapping, int keyCode, int scanCode) {
        if (mapping == null) return false;
        try {
            // 优先比对物理绑定键值（同时兼容 1.21 GLFW keyCode 与 26.3+ SDL scancode）
            InputConstants.Key bound = extractBoundKey(mapping);
            if (bound != null && bound.getType() != InputConstants.Type.MOUSE) {
                int v = bound.getValue();
                if (v >= 0 && (v == keyCode || v == scanCode)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Method m = KeyMapping.class.getMethod("matches", int.class, int.class);
            Object res = m.invoke(mapping, keyCode, scanCode);
            return res instanceof Boolean b && b;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static InputConstants.Key extractBoundKey(KeyMapping mapping) {
        try {
            Method getKey = mapping.getClass().getMethod("getKey");
            Object res = getKey.invoke(mapping);
            if (res instanceof InputConstants.Key k) return k;
        } catch (Throwable ignored) {
        }
        try {
            for (Field f : KeyMapping.class.getDeclaredFields()) {
                if (f.getType() == InputConstants.Key.class && !java.lang.reflect.Modifier.isFinal(f.getModifiers())) {
                    f.setAccessible(true);
                    Object v = f.get(mapping);
                    if (v instanceof InputConstants.Key k) return k;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static KeyMapping resolveMapping(boolean prev) {
        ensureProbed();
        Object holder = prev ? prevHostKey : nextHostKey;
        Method getter = mappingMethod;
        if (holder == null || getter == null) return null;
        try {
            Object res = getter.invoke(holder);
            return res instanceof KeyMapping km ? km : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object currentScreen(Minecraft mc) {
        ensureProbed();
        Method cur = screensCurrentMethod;
        if (cur != null) {
            try {
                return cur.invoke(null, mc);
            } catch (Throwable ignored) {
            }
        }
        Field f = mcScreenField;
        if (f != null) {
            try {
                return f.get(mc);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void ensureProbed() {
        if (probed) return;
        synchronized (HostReaderKeys.class) {
            if (probed) return;
            try {
                Class<?> screensCls = Class.forName("com.november.mcphone.platform.client.Screens");
                screensCurrentMethod = screensCls.getMethod("current", Minecraft.class);
            } catch (Throwable ignored) {
                try {
                    mcScreenField = Minecraft.class.getField("screen");
                } catch (Throwable ignored2) {
                }
            }
            try {
                Class<?> keysCls = Class.forName("com.november.mcphone.core.client.PhoneKeys");
                Object prev = keysCls.getField("READER_PREV").get(null);
                Object next = keysCls.getField("READER_NEXT").get(null);
                if (prev != null && next != null) {
                    mappingMethod = prev.getClass().getMethod("mapping");
                    prevHostKey = prev;
                    nextHostKey = next;
                }
            } catch (Throwable ignored) {
                // 无主模组或无头测试环境：静默降级为内置快捷键
            } finally {
                probed = true;
            }
        }
    }
}
