package com.mcphone.addon.onlinereader;

import java.lang.reflect.Method;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class OnlineReaderAddon {
    public static final String MODID = "mcphoneonlinereader";
    private static final Logger JUL_LOGGER = Logger.getLogger("MCphone Online Reader");

    private static final Object SLF4J_LOGGER;
    private static final Method SLF4J_INFO;
    private static final Method SLF4J_WARN;

    static {
        Object logger = null;
        Method info = null;
        Method warn = null;
        try {
            Class<?> factory = Class.forName("org.slf4j.LoggerFactory");
            Class<?> loggerCls = Class.forName("org.slf4j.Logger");
            Method getLogger = factory.getMethod("getLogger", String.class);
            logger = getLogger.invoke(null, "MCphone Online Reader");
            info = loggerCls.getMethod("info", String.class);
            warn = loggerCls.getMethod("warn", String.class);
        } catch (Throwable ignored) {
        }
        SLF4J_LOGGER = logger;
        SLF4J_INFO = info;
        SLF4J_WARN = warn;
    }

    private OnlineReaderAddon() {}

    public static void info(String message, Object... args) {
        String formatted = format(message, args);
        if (SLF4J_LOGGER != null && SLF4J_INFO != null) {
            try {
                SLF4J_INFO.invoke(SLF4J_LOGGER, formatted);
                return;
            } catch (Throwable ignored) {
            }
        }
        JUL_LOGGER.log(Level.INFO, formatted);
    }

    public static void warn(String message, Object... args) {
        String formatted = format(message, args);
        if (SLF4J_LOGGER != null && SLF4J_WARN != null) {
            try {
                SLF4J_WARN.invoke(SLF4J_LOGGER, formatted);
                return;
            } catch (Throwable ignored) {
            }
        }
        JUL_LOGGER.log(Level.WARNING, formatted);
    }

    private static String format(String template, Object... args) {
        if (template == null) return "";
        if (args == null || args.length == 0 || !template.contains("{}")) return template;
        StringBuilder sb = new StringBuilder(template.length() + 32);
        int argIdx = 0;
        int pos = 0;
        while (pos < template.length()) {
            int hit = template.indexOf("{}", pos);
            if (hit < 0 || argIdx >= args.length) {
                sb.append(template, pos, template.length());
                break;
            }
            sb.append(template, pos, hit);
            sb.append(args[argIdx++]);
            pos = hit + 2;
        }
        return sb.toString();
    }
}
