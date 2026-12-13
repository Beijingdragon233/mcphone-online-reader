package com.mcphone.addon.onlinereader.data.audio;

import com.mcphone.addon.onlinereader.OnlineReaderAddon;

import java.lang.reflect.Method;

/**
 * 系统内置离线朗读后端 —— 反射复用 Minecraft 自带的 {@code com.mojang.text2speech.Narrator}：
 * <ul>
 *   <li>零外部进程、零原生二进制打包、不触发 CurseForge 审核风险；</li>
 *   <li>自动兼容 MC 26.x 的 {@code say(String, boolean, float)} 与旧版 {@code say(String, boolean)} 签名；</li>
 *   <li>支持即时打断（{@link #clear()}）与状态检测（{@link #isAvailable()}）。</li>
 * </ul>
 */
public final class SystemNarratorBackend {

    private static volatile boolean initialized;
    private static volatile Object narrator;
    private static volatile Method say3;
    private static volatile Method say2;
    private static volatile Method clearMethod;
    private static volatile Method activeMethod;

    private SystemNarratorBackend() {}

    private static void ensureInit() {
        if (initialized) return;
        synchronized (SystemNarratorBackend.class) {
            if (initialized) return;
            try {
                Class<?> cls = Class.forName("com.mojang.text2speech.Narrator");
                Method getter = cls.getMethod("getNarrator");
                Object instance = getter.invoke(null);
                if (instance != null) {
                    narrator = instance;
                    try {
                        say3 = cls.getMethod("say", String.class, boolean.class, float.class);
                    } catch (NoSuchMethodException ignored) {
                        try {
                            say2 = cls.getMethod("say", String.class, boolean.class);
                        } catch (NoSuchMethodException ignored2) {}
                    }
                    try { clearMethod = cls.getMethod("clear"); } catch (NoSuchMethodException ignored) {}
                    try { activeMethod = cls.getMethod("active"); } catch (NoSuchMethodException ignored) {}
                }
            } catch (Throwable t) {
                OnlineReaderAddon.warn("初始化系统 Narrator 失败: {}", t.toString());
            } finally {
                initialized = true;
            }
        }
    }

    public static boolean isAvailable() {
        ensureInit();
        if (narrator == null || (say3 == null && say2 == null)) return false;
        if (activeMethod != null) {
            try {
                Object res = activeMethod.invoke(narrator);
                if (res instanceof Boolean b) return b;
            } catch (Throwable ignored) {}
        }
        return true;
    }

    public static boolean say(String text, boolean interrupt, float volume) {
        if (text == null || text.isBlank()) return false;
        ensureInit();
        Object inst = narrator;
        if (inst == null) return false;
        float clampedVol = Math.max(0f, Math.min(1f, volume));
        try {
            if (say3 != null) {
                say3.invoke(inst, text, interrupt, clampedVol);
                return true;
            }
            if (say2 != null) {
                say2.invoke(inst, text, interrupt);
                return true;
            }
        } catch (Throwable t) {
            OnlineReaderAddon.warn("系统朗读调用失败: {}", t.toString());
        }
        return false;
    }

    public static void clear() {
        Object inst = narrator;
        Method cm = clearMethod;
        if (inst != null && cm != null) {
            try {
                cm.invoke(inst);
            } catch (Throwable ignored) {}
        }
    }
}
