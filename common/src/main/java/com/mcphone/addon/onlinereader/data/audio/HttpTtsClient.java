package com.mcphone.addon.onlinereader.data.audio;

import com.google.gson.JsonObject;
import com.mcphone.addon.onlinereader.api.ModTtsEngine;
import com.mcphone.addon.onlinereader.data.OnlineHttpClient;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * HTTP TTS 语音合成客户端：
 * <ul>
 *   <li><b>OpenAI 兼容接口</b>（{@code POST /v1/audio/speech}）：兼容本地 Kokoro-FastAPI、CosyVoice、
 *       GPT-SoVITS、Fish-Speech、ChatTTS、Edge-TTS-OpenAI 以及主流云端 TTS API；</li>
 *   <li><b>自定义 HTTP / Legado 模板</b>：支持 {@code GET / POST} 与占位符
 *       {@code {{text}}}、{@code {{speakText}}}、{@code {{speed}}}、{@code {{speakSpeed}}}、
 *       {@code {{voice}}}、{@code {{format}}}。</li>
 * </ul>
 */
public final class HttpTtsClient {

    private static final int TTS_TIMEOUT_MS = 20_000;

    private HttpTtsClient() {}

    /** 按当前 {@link TtsPrefs} 执行 OpenAI 兼容接口语音合成。 */
    public static ModTtsEngine.AudioClip synthesizeOpenAi(String text, float speed) throws IOException {
        return synthesizeOpenAi(
                TtsPrefs.httpEndpoint(),
                TtsPrefs.httpApiKey(),
                TtsPrefs.httpModel(),
                TtsPrefs.httpVoice(),
                TtsPrefs.httpFormat(),
                text,
                speed
        );
    }

    public static ModTtsEngine.AudioClip synthesizeOpenAi(String endpoint, String apiKey, String model,
                                                        String voice, String format,
                                                        String text, float speed) throws IOException {
        if (endpoint == null || endpoint.isBlank()) {
            throw new IOException("请先在语音设置中填写 HTTP TTS 接口地址");
        }
        String fmt = TtsPrefs.normalizeFormat(format);
        JsonObject payload = new JsonObject();
        payload.addProperty("model", (model == null || model.isBlank()) ? "tts-1" : model.trim());
        payload.addProperty("input", text == null ? "" : text);
        payload.addProperty("voice", (voice == null || voice.isBlank()) ? "alloy" : voice.trim());
        payload.addProperty("response_format", fmt);
        payload.addProperty("speed", TtsPrefs.clampSpeed(speed));

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json; charset=UTF-8");
        if (apiKey != null && !apiKey.isBlank()) {
            String key = apiKey.trim();
            headers.put("Authorization", key.regionMatches(true, 0, "Bearer ", 0, 7) ? key : ("Bearer " + key));
        }

        OnlineHttpClient.BinaryResponse resp = OnlineHttpClient.fetchBinary(
                endpoint.trim(), "POST", payload.toString(), headers, TTS_TIMEOUT_MS, OnlineHttpClient.MAX_AUDIO_BYTES);
        if (resp.bytes().length == 0) {
            throw new IOException("HTTP TTS 返回空音频");
        }
        String resolvedFmt = resolveFormatHint(fmt, resp.contentType(), resp.url());
        return new ModTtsEngine.AudioClip(resp.bytes(), resolvedFmt, 0, 0, 16);
    }

    /** 按当前 {@link TtsPrefs} 执行自定义 HTTP / Legado 模板语音合成。 */
    public static ModTtsEngine.AudioClip synthesizeTemplate(String text, float speed) throws IOException {
        return synthesizeTemplate(
                TtsPrefs.httpEndpoint(),
                TtsPrefs.httpMethod(),
                TtsPrefs.httpTemplateBody(),
                TtsPrefs.httpApiKey(),
                TtsPrefs.httpVoice(),
                TtsPrefs.httpFormat(),
                text,
                speed
        );
    }

    public static ModTtsEngine.AudioClip synthesizeTemplate(String endpointTemplate, String method,
                                                          String bodyTemplate, String apiKey,
                                                          String voice, String format,
                                                          String text, float speed) throws IOException {
        if (endpointTemplate == null || endpointTemplate.isBlank()) {
            throw new IOException("请先在语音设置中填写 HTTP TTS 模板地址");
        }
        String fmt = TtsPrefs.normalizeFormat(format);
        float clampedSpeed = TtsPrefs.clampSpeed(speed);
        String resolvedUrl = expandUrlTemplate(endpointTemplate.trim(), text, clampedSpeed, voice, fmt);
        String activeMethod = "GET".equalsIgnoreCase(method) ? "GET" : "POST";
        String resolvedBody = null;
        if ("POST".equals(activeMethod)) {
            String rawBody = (bodyTemplate == null || bodyTemplate.isBlank())
                    ? "{\"text\":\"{{speakText}}\",\"voice\":\"{{voice}}\",\"speed\":{{speakSpeed}},\"format\":\"{{format}}\"}"
                    : bodyTemplate;
            resolvedBody = expandBodyTemplate(rawBody, text, clampedSpeed, voice, fmt);
        }

        Map<String, String> headers = new LinkedHashMap<>();
        if (apiKey != null && !apiKey.isBlank()) {
            String key = apiKey.trim();
            headers.put("Authorization", key.regionMatches(true, 0, "Bearer ", 0, 7) ? key : ("Bearer " + key));
        }

        OnlineHttpClient.BinaryResponse resp = OnlineHttpClient.fetchBinary(
                resolvedUrl, activeMethod, resolvedBody, headers, TTS_TIMEOUT_MS, OnlineHttpClient.MAX_AUDIO_BYTES);
        if (resp.bytes().length == 0) {
            throw new IOException("HTTP TTS 返回空音频");
        }
        String resolvedFmt = resolveFormatHint(fmt, resp.contentType(), resp.url());
        return new ModTtsEngine.AudioClip(resp.bytes(), resolvedFmt, 0, 0, 16);
    }

    /** 展开 URL 中的占位符（文本自动 URL 编码）。 */
    public static String expandUrlTemplate(String template, String text, float speed, String voice, String format) {
        String encodedText = URLEncoder.encode(text == null ? "" : text, StandardCharsets.UTF_8);
        String encodedVoice = URLEncoder.encode(voice == null ? "" : voice, StandardCharsets.UTF_8);
        String speedStr = formatSpeed(speed);
        // Legado 常用 speakSpeed=5..50（10=1.0x）；这里保持标准浮点数，同时提供 speakSpeedInt
        String speed10 = String.valueOf(Math.max(1, Math.round(speed * 10f)));
        return template
                .replace("{{speakText}}", encodedText)
                .replace("{{text}}", encodedText)
                .replace("{{speakSpeed}}", speedStr)
                .replace("{{speed}}", speedStr)
                .replace("{{speakSpeed10}}", speed10)
                .replace("{{voice}}", encodedVoice)
                .replace("{{format}}", format == null ? "wav" : format);
    }

    /** 展开 POST 请求体中的占位符（JSON 场景自动转义引号与换行，表单场景自动 URL 编码）。 */
    public static String expandBodyTemplate(String template, String text, float speed, String voice, String format) {
        String trimmed = template == null ? "" : template.trim();
        boolean jsonLike = trimmed.startsWith("{") || trimmed.startsWith("[");
        String safeText = jsonLike
                ? escapeJsonString(text == null ? "" : text)
                : URLEncoder.encode(text == null ? "" : text, StandardCharsets.UTF_8);
        String safeVoice = jsonLike
                ? escapeJsonString(voice == null ? "" : voice)
                : URLEncoder.encode(voice == null ? "" : voice, StandardCharsets.UTF_8);
        String speedStr = formatSpeed(speed);
        String speed10 = String.valueOf(Math.max(1, Math.round(speed * 10f)));
        return trimmed
                .replace("{{speakText}}", safeText)
                .replace("{{text}}", safeText)
                .replace("{{speakSpeed}}", speedStr)
                .replace("{{speed}}", speedStr)
                .replace("{{speakSpeed10}}", speed10)
                .replace("{{voice}}", safeVoice)
                .replace("{{format}}", format == null ? "wav" : format);
    }

    static String resolveFormatHint(String requested, String contentType, String url) {
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (ct.contains("wav")) return "wav";
        if (ct.contains("ogg") || ct.contains("vorbis")) return "ogg";
        if (ct.contains("mpeg") || ct.contains("mp3")) return "mp3";
        if (ct.contains("pcm") || ct.contains("l16")) return "pcm";
        if (requested != null && !requested.isBlank()) return requested;
        return url == null ? "" : url;
    }

    private static String formatSpeed(float speed) {
        return String.format(Locale.ROOT, "%.2f", TtsPrefs.clampSpeed(speed));
    }

    private static String escapeJsonString(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.toString();
    }
}
