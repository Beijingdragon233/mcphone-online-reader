package com.mcphone.addon.onlinereader.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mcphone.addon.onlinereader.OnlineReaderAddon;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 阅读器外观与排版偏好持久化（参考 Legado MD3 护眼纸张配色与排版配置）。
 */
public final class ReaderPrefs {

    public enum PaperTheme {
        FOLLOW_THEME("follow", "mcphoneonlinereader.paper.follow", "跟随主题", 0, 0, 0, false),
        PARCHMENT("parchment", "mcphoneonlinereader.paper.parchment", "羊皮纸", 0xF5F3EAD8, 0xFF3A2E1F, 0xFF7B6952, false),
        EYE_CARE("eyecare", "mcphoneonlinereader.paper.eyecare", "护眼绿", 0xF5CCE8CF, 0xFF1E3524, 0xFF4D6E55, false),
        E_INK("eink", "mcphoneonlinereader.paper.eink", "墨水屏", 0xF8F7F8FA, 0xFF16181D, 0xFF5D6572, false),
        NIGHT("night", "mcphoneonlinereader.paper.night", "深夜暗", 0xF412151B, 0xFFC9D0DC, 0xFF7E8899, true);

        public final String id;
        public final String i18nKey;
        public final String fallbackName;
        public final int backgroundArgb;
        public final int textArgb;
        public final int subtleArgb;
        public final boolean dark;

        PaperTheme(String id, String i18nKey, String fallbackName,
                   int backgroundArgb, int textArgb, int subtleArgb, boolean dark) {
            this.id = id;
            this.i18nKey = i18nKey;
            this.fallbackName = fallbackName;
            this.backgroundArgb = backgroundArgb;
            this.textArgb = textArgb;
            this.subtleArgb = subtleArgb;
            this.dark = dark;
        }

        public static PaperTheme fromId(String id) {
            if (id == null) return FOLLOW_THEME;
            for (PaperTheme t : values()) {
                if (t.id.equalsIgnoreCase(id)) return t;
            }
            return FOLLOW_THEME;
        }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static Path customPrefsFile;
    private static State state;

    private ReaderPrefs() {}

    /** 供单元测试隔离配置路径。 */
    public static void configureStorage(Path file) {
        customPrefsFile = file;
        state = null;
    }

    private static Path prefsFile() {
        return customPrefsFile != null ? customPrefsFile : AppPaths.root().resolve("reader-prefs.json");
    }

    private static State load() {
        if (state != null) return state;
        State s = new State();
        Path file = prefsFile();
        if (Files.isRegularFile(file)) {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                State parsed = GSON.fromJson(reader, State.class);
                if (parsed != null) s = parsed;
            } catch (Exception e) {
                OnlineReaderAddon.warn("读取阅读器偏好失败: {}", e.toString());
            }
        }
        s.sanitize();
        state = s;
        return s;
    }

    private static void save() {
        State s = load();
        try {
            AtomicWrite.replace(prefsFile(), w -> GSON.toJson(s, w));
        } catch (IOException e) {
            OnlineReaderAddon.warn("写入阅读器偏好失败: {}", e.toString());
        }
    }

    public static boolean isShelfGrid() {
        return load().shelfGrid;
    }

    public static void setShelfGrid(boolean grid) {
        State s = load();
        if (s.shelfGrid == grid) return;
        s.shelfGrid = grid;
        save();
    }

    public static PaperTheme paperTheme() {
        return PaperTheme.fromId(load().paperTheme);
    }

    public static void setPaperTheme(PaperTheme theme) {
        if (theme == null) return;
        State s = load();
        if (!theme.dark) {
            s.lastDayTheme = theme.id;
        }
        s.paperTheme = theme.id;
        save();
    }

    /** 一键日/夜护眼纸张切换，返回切换后的主题。 */
    public static PaperTheme toggleDayNight() {
        State s = load();
        PaperTheme cur = PaperTheme.fromId(s.paperTheme);
        if (cur.dark) {
            PaperTheme day = PaperTheme.fromId(s.lastDayTheme);
            if (day.dark) day = PaperTheme.PARCHMENT;
            s.paperTheme = day.id;
            save();
            return day;
        } else {
            s.lastDayTheme = cur.id;
            s.paperTheme = PaperTheme.NIGHT.id;
            save();
            return PaperTheme.NIGHT;
        }
    }

    /** 行距档位：0=紧凑(1px), 1=适中(2px), 2=舒展(4px)。 */
    public static int lineSpacingTier() {
        return load().lineSpacingTier;
    }

    public static int lineSpacingPixels() {
        return switch (lineSpacingTier()) {
            case 0 -> 1;
            case 2 -> 4;
            default -> 2;
        };
    }

    public static void setLineSpacingTier(int tier) {
        int clamped = Math.max(0, Math.min(2, tier));
        State s = load();
        if (s.lineSpacingTier == clamped) return;
        s.lineSpacingTier = clamped;
        save();
    }

    /** 页边距档位：0=窄(3px), 1=常规(6px), 2=宽(10px)。 */
    public static int marginTier() {
        return load().marginTier;
    }

    public static int horizontalMarginPixels() {
        return switch (marginTier()) {
            case 0 -> 3;
            case 2 -> 10;
            default -> 6;
        };
    }

    public static void setMarginTier(int tier) {
        int clamped = Math.max(0, Math.min(2, tier));
        State s = load();
        if (s.marginTier == clamped) return;
        s.marginTier = clamped;
        save();
    }

    public static boolean isFirstLineIndent() {
        return load().firstLineIndent;
    }

    public static void setFirstLineIndent(boolean indent) {
        State s = load();
        if (s.firstLineIndent == indent) return;
        s.firstLineIndent = indent;
        save();
    }

    /** 平板双页并排阅读模式（宽屏自动分左/右两栏，翻页步进 2 页；窄屏自动回退单页）。 */
    public static boolean isTwoPageSpread() {
        return load().twoPageSpread;
    }

    public static void setTwoPageSpread(boolean spread) {
        State s = load();
        if (s.twoPageSpread == spread) return;
        s.twoPageSpread = spread;
        save();
    }

    /** 宽容证书模式：开启后允许抓取过期或自签名 SSL 证书的小说站（默认关闭）。 */
    public static boolean isLenientTls() {
        return load().lenientTls;
    }

    public static void setLenientTls(boolean lenient) {
        State s = load();
        boolean changed = s.lenientTls != lenient;
        s.lenientTls = lenient;
        OnlineHttpClient.setLenientTls(lenient);
        if (changed) save();
    }

    private static final class State {
        boolean shelfGrid = false;
        String paperTheme = PaperTheme.FOLLOW_THEME.id;
        String lastDayTheme = PaperTheme.PARCHMENT.id;
        int lineSpacingTier = 1;
        int marginTier = 1;
        boolean firstLineIndent = true;
        boolean twoPageSpread = false;
        boolean lenientTls = false;

        void sanitize() {
            if (paperTheme == null || paperTheme.isBlank()) paperTheme = PaperTheme.FOLLOW_THEME.id;
            if (lastDayTheme == null || lastDayTheme.isBlank()) lastDayTheme = PaperTheme.PARCHMENT.id;
            lineSpacingTier = Math.max(0, Math.min(2, lineSpacingTier));
            marginTier = Math.max(0, Math.min(2, marginTier));
        }
    }
}
