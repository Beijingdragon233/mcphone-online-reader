package com.mcphone.addon.onlinereader.data.audio;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.api.ModTtsRegistry;
import com.mcphone.addon.onlinereader.data.AppPaths;
import com.mcphone.addon.onlinereader.data.AtomicWrite;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * 听书与语音合成（TTS）偏好持久化（{@code config/mcphone-online-reader/tts.json}）。
 *
 * <p>支持四类朗读引擎：</p>
 * <ul>
 *   <li>{@link #ENGINE_NARRATOR}：系统内置朗读（复用 Minecraft 原生 Narrator，零配置离线保底）；</li>
 *   <li>{@link #ENGINE_HTTP_OPENAI}：OpenAI 兼容 {@code /v1/audio/speech} HTTP 接口（支持 Kokoro / CosyVoice / Fish-Speech / GPT-SoVITS / 云端 API）；</li>
 *   <li>{@link #ENGINE_HTTP_TEMPLATE}：自定义 HTTP / Legado 风格模板（{@code {{text}}} / {@code {{speakText}}} / {@code {{speed}}} / {@code {{voice}}}）；</li>
 *   <li>{@code mod:<id>}：任意通过 {@link ModTtsRegistry} 注册的第三方模组 TTS 引擎。</li>
 * </ul>
 */
public final class TtsPrefs {

    public static final String ENGINE_NARRATOR = "narrator";
    public static final String ENGINE_HTTP_OPENAI = "http_openai";
    public static final String ENGINE_HTTP_TEMPLATE = "http_template";

    /** 定时关闭选项：0=关闭，>0=分钟数，-1=播完本章后停止。 */
    public static final int SLEEP_OFF = 0;
    public static final int SLEEP_AFTER_CHAPTER = -1;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static Path customFile;
    private static State state;

    private TtsPrefs() {}

    /** 供单元测试隔离持久化文件路径。 */
    public static synchronized void configureStorage(Path file) {
        customFile = file;
        state = null;
    }

    private static Path prefsFile() {
        return customFile != null ? customFile : AppPaths.ttsPrefsFile();
    }

    private static synchronized State load() {
        if (state != null) return state;
        State s = new State();
        Path file = prefsFile();
        if (file != null && Files.isRegularFile(file)) {
            try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                State parsed = GSON.fromJson(r, State.class);
                if (parsed != null) s = parsed;
            } catch (Exception e) {
                OnlineReaderAddon.warn("读取听书配置失败: {}", e.toString());
            }
        }
        s.sanitize();
        state = s;
        return s;
    }

    private static synchronized void save() {
        State s = load();
        s.sanitize();
        Path file = prefsFile();
        if (file == null) return;
        try {
            AtomicWrite.replace(file, w -> GSON.toJson(s, w));
        } catch (IOException e) {
            OnlineReaderAddon.warn("保存听书配置失败: {}", e.toString());
        }
    }

    public static String engineId() { return load().engineId; }

    public static void setEngineId(String id) {
        String clean = (id == null || id.isBlank()) ? ENGINE_NARRATOR : id.trim();
        State s = load();
        if (s.engineId.equals(clean)) return;
        s.engineId = clean;
        save();
    }

    public static float speed() { return load().speed; }

    public static void setSpeed(float speed) {
        float clamped = clampSpeed(speed);
        State s = load();
        if (Math.abs(s.speed - clamped) < 0.005f) return;
        s.speed = clamped;
        save();
    }

    public static float volume() { return load().volume; }

    public static void setVolume(float volume) {
        float clamped = Math.max(0f, Math.min(1f, volume));
        State s = load();
        if (Math.abs(s.volume - clamped) < 0.005f) return;
        s.volume = clamped;
        save();
    }

    public static boolean isAutoNextChapter() { return load().autoNextChapter; }

    public static void setAutoNextChapter(boolean auto) {
        State s = load();
        if (s.autoNextChapter == auto) return;
        s.autoNextChapter = auto;
        save();
    }

    public static boolean isPreferNativeAudio() { return load().preferNativeAudio; }

    public static void setPreferNativeAudio(boolean prefer) {
        State s = load();
        if (s.preferNativeAudio == prefer) return;
        s.preferNativeAudio = prefer;
        save();
    }

    public static String httpEndpoint() { return load().httpEndpoint; }
    public static String httpApiKey() { return load().httpApiKey; }
    public static String httpModel() { return load().httpModel; }
    public static String httpVoice() { return load().httpVoice; }
    public static String httpFormat() { return load().httpFormat; }
    public static String httpMethod() { return load().httpMethod; }
    public static String httpTemplateBody() { return load().httpTemplateBody; }
    public static String modVoiceId() { return load().modVoiceId; }

    public static synchronized void updateHttpOpenAi(String endpoint, String apiKey, String model,
                                                     String voice, String format) {
        State s = load();
        s.httpEndpoint = endpoint == null ? "" : endpoint.trim();
        s.httpApiKey = apiKey == null ? "" : apiKey.trim();
        s.httpModel = (model == null || model.isBlank()) ? "tts-1" : model.trim();
        s.httpVoice = (voice == null || voice.isBlank()) ? "alloy" : voice.trim();
        s.httpFormat = normalizeFormat(format);
        save();
    }

    public static synchronized void updateHttpTemplate(String endpoint, String method, String body,
                                                       String voice, String format) {
        State s = load();
        s.httpEndpoint = endpoint == null ? "" : endpoint.trim();
        s.httpMethod = "GET".equalsIgnoreCase(method) ? "GET" : "POST";
        s.httpTemplateBody = body == null ? "" : body.trim();
        if (voice != null && !voice.isBlank()) s.httpVoice = voice.trim();
        s.httpFormat = normalizeFormat(format);
        save();
    }

    public static synchronized void setModVoiceId(String voiceId) {
        State s = load();
        String v = voiceId == null ? "" : voiceId.trim();
        if (s.modVoiceId.equals(v)) return;
        s.modVoiceId = v;
        save();
    }

    public static float clampSpeed(float speed) {
        if (Float.isNaN(speed) || Float.isInfinite(speed)) return 1.0f;
        return Math.round(Math.max(0.5f, Math.min(2.5f, speed)) * 100f) / 100f;
    }

    public static String normalizeFormat(String fmt) {
        if (fmt == null || fmt.isBlank()) return "wav";
        String lower = fmt.trim().toLowerCase(Locale.ROOT);
        if ("ogg".equals(lower) || "opus".equals(lower)) return "ogg";
        if ("mp3".equals(lower) || "mpeg".equals(lower)) return "mp3";
        return "wav";
    }

    private static final class State {
        String engineId = ENGINE_NARRATOR;
        float speed = 1.0f;
        float volume = 0.85f;
        boolean autoNextChapter = true;
        boolean preferNativeAudio = true;
        String httpEndpoint = "http://127.0.0.1:8880/v1/audio/speech";
        String httpApiKey = "";
        String httpModel = "tts-1";
        String httpVoice = "alloy";
        String httpFormat = "wav";
        String httpMethod = "POST";
        String httpTemplateBody = "{\"text\":\"{{speakText}}\",\"voice\":\"{{voice}}\",\"speed\":{{speakSpeed}},\"format\":\"{{format}}\"}";
        String modVoiceId = "";

        void sanitize() {
            if (engineId == null || engineId.isBlank()) engineId = ENGINE_NARRATOR;
            if (ModTtsRegistry.isModEngineKey(engineId)) {
                engineId = ModTtsRegistry.engineKeyOf(engineId);
            }
            speed = clampSpeed(speed);
            volume = Float.isNaN(volume) ? 0.85f : Math.max(0f, Math.min(1f, volume));
            if (httpEndpoint == null) httpEndpoint = "";
            if (httpApiKey == null) httpApiKey = "";
            if (httpModel == null || httpModel.isBlank()) httpModel = "tts-1";
            if (httpVoice == null || httpVoice.isBlank()) httpVoice = "alloy";
            httpFormat = normalizeFormat(httpFormat);
            httpMethod = "GET".equalsIgnoreCase(httpMethod) ? "GET" : "POST";
            if (httpTemplateBody == null) httpTemplateBody = "";
            if (modVoiceId == null) modVoiceId = "";
        }
    }
}
