package com.mcphone.addon.onlinereader.api;

import java.io.IOException;
import java.util.List;

/**
 * 第三方 / 附属 Minecraft 模组语音合成（TTS）扩展接口（loader-agnostic，Fabric / NeoForge 通用）。
 *
 * <h2>注册方式（二选一）</h2>
 * <ol>
 *   <li><b>代码显式注册</b>：在客户端或通用初始化阶段调用 {@link ModTtsRegistry#register(ModTtsEngine)}；</li>
 *   <li><b>Java SPI 自动发现</b>：在附属模组资源目录放置
 *       {@code META-INF/services/com.mcphone.addon.onlinereader.api.ModTtsEngine}，
 *       每行写一个具备无参构造函数的实现类全限定名，阅读器首次加载听书引擎列表时自动发现。</li>
 * </ol>
 *
 * <p>{@link #synthesize(String, Request)} 始终在后台工作线程调用，允许安全执行网络或本地推理操作，
 * 切勿在其中直接访问 Minecraft 渲染线程对象。</p>
 */
public interface ModTtsEngine {

    /** 全球唯一稳定引擎 ID（建议采用 {@code "modid:engine_name"}，如 {@code "myaddon:kokoro"}）。 */
    String id();

    /** 显示在听书设置里的引擎名称。 */
    String name();

    /** 引擎说明或副标题（可选）。 */
    default String description() {
        return "";
    }

    /** 可选音色列表；返回空列表表示使用默认单一音色。 */
    default List<Voice> voices() {
        return List.of();
    }

    /** 引擎是否原生支持 {@link Request#speed()} 倍速调节；若为 {@code false}，播放器将自动对 PCM 做倍速重采样。 */
    default boolean supportsSpeed() {
        return true;
    }

    /**
     * 将一段纯文本合成为可播放音频（后台线程调用）。
     *
     * @param text    待朗读纯文本段落（已去空白并按句切分）
     * @param request 合成参数（音色、语速、音量提示）
     * @return 合成结果（支持 WAV / OGG / MP3 / 16-bit LE PCM）
     */
    AudioClip synthesize(String text, Request request) throws IOException;

    /** 可选音色定义。 */
    record Voice(String id, String name) {
        public Voice {
            id = id == null ? "" : id.trim();
            name = (name == null || name.isBlank()) ? id : name.trim();
        }
    }

    /** 单次合成请求参数。 */
    record Request(String voiceId, float speed, float volume) {
        public Request {
            voiceId = voiceId == null ? "" : voiceId.trim();
            speed = Math.max(0.5f, Math.min(2.5f, speed <= 0f ? 1.0f : speed));
            volume = Math.max(0f, Math.min(1f, volume));
        }
    }

    /**
     * 合成返回的音频载荷。
     * <ul>
     *   <li>{@code format = "wav" / "ogg" / "mp3"}：{@code data} 为完整编码音频字节；</li>
     *   <li>{@code format = "pcm"}：{@code data} 为 16-bit signed little-endian PCM 字节，需填写 {@code sampleRate} 与 {@code channels}。</li>
     * </ul>
     */
    record AudioClip(byte[] data, String format, int sampleRate, int channels, int bitsPerSample) {
        public AudioClip {
            data = data == null ? new byte[0] : data;
            format = format == null ? "" : format.trim().toLowerCase(java.util.Locale.ROOT);
            sampleRate = sampleRate <= 0 ? 24000 : sampleRate;
            channels = channels <= 0 ? 1 : channels;
            bitsPerSample = bitsPerSample <= 0 ? 16 : bitsPerSample;
        }

        public static AudioClip wav(byte[] wavBytes) {
            return new AudioClip(wavBytes, "wav", 0, 0, 16);
        }

        public static AudioClip ogg(byte[] oggBytes) {
            return new AudioClip(oggBytes, "ogg", 0, 0, 16);
        }

        public static AudioClip mp3(byte[] mp3Bytes) {
            return new AudioClip(mp3Bytes, "mp3", 0, 0, 16);
        }

        public static AudioClip pcm16Le(byte[] pcmBytes, int sampleRate, int channels) {
            return new AudioClip(pcmBytes, "pcm", sampleRate, channels, 16);
        }
    }
}
