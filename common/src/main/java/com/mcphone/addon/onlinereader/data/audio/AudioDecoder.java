package com.mcphone.addon.onlinereader.data.audio;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.Locale;

/**
 * 纯客户端音频解码与 PCM 处理管线（输出统一的 16-bit Signed Little-Endian PCM）：
 * <ul>
 *   <li><b>WAV</b>：JDK 内置 {@link AudioSystem}，支持任意采样率（8k – 48kHz）与位深自动转换；</li>
 *   <li><b>RAW PCM</b>：直接封装 16-bit LE PCM；</li>
 *   <li><b>OGG Vorbis</b>：自动调用 Minecraft 内置 LWJGL {@code STBVorbis} 解码；</li>
 *   <li><b>MP3</b>：按需反射复用 MCphone 运行时附带的 {@code fr.delthas.javamp3.Sound}（MPEG-1）或 {@code AudioSystem} SPI；</li>
 *   <li><b>变速不变调（OLA）</b>：支持对原生音频章节或不支持语速的 TTS 输出进行 0.5x – 2.5x 平滑倍速处理。</li>
 * </ul>
 */
public final class AudioDecoder {

    private AudioDecoder() {}

    /** 解码后的标准 16-bit signed little-endian PCM 音频。 */
    public record DecodedPcm(byte[] pcm, AudioFormat format) {
        public long durationMs() {
            if (pcm == null || pcm.length == 0 || format == null) return 0L;
            int frameSize = Math.max(1, format.getFrameSize());
            float rate = format.getSampleRate();
            if (rate <= 0f) return 0L;
            long frames = pcm.length / frameSize;
            return Math.round(frames * 1000.0 / rate);
        }
    }

    /** 自动按格式提示与文件头魔数解码为 16-bit LE PCM（若已安装 mcphone-audio 则优先复用其全格式解码器）。 */
    public static DecodedPcm decode(byte[] data, String formatHint, int pcmSampleRate, int pcmChannels) throws IOException {
        if (data == null || data.length == 0) {
            throw new IOException("空的音频数据");
        }
        String fmt = detectFormat(data, formatHint);
        if (!"pcm".equals(fmt)) {
            DecodedPcm viaSharedLib = tryDecodeViaMcphoneAudio(data, formatHint);
            if (viaSharedLib != null) {
                return viaSharedLib;
            }
        }
        return switch (fmt) {
            case "pcm" -> {
                int rate = pcmSampleRate > 0 ? pcmSampleRate : 24000;
                int ch = pcmChannels > 0 ? pcmChannels : 1;
                AudioFormat af = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, rate, 16, ch, ch * 2, rate, false);
                yield new DecodedPcm(data, af);
            }
            case "wav" -> decodeWav(data);
            case "ogg" -> decodeOgg(data);
            case "mp3" -> decodeMp3(data);
            default -> {
                // 尝试 AudioSystem 兜底
                try {
                    yield decodeWav(data);
                } catch (IOException e) {
                    throw new IOException("不支持的音频格式（" + (fmt.isEmpty() ? "未知" : fmt)
                            + "），安装 mcphone-audio 可支持 FLAC / M4A / AAC / Opus / OGG / WAV / MP3", e);
                }
            }
        };
    }

    /** 软探测并调用独立音频库 {@code mcphone-audio}（若未安装则静默返回 null 回退内置解码器）。 */
    private static DecodedPcm tryDecodeViaMcphoneAudio(byte[] data, String formatHint) throws IOException {
        try {
            Class<?> apiCls = Class.forName("com.mcphone.audio.api.McphoneAudioApi");
            Method decodeMethod = apiCls.getMethod("decode", byte[].class, String.class);
            Object decoded = decodeMethod.invoke(null, data, formatHint == null ? "" : formatHint);
            if (decoded == null) return null;
            Class<?> decCls = decoded.getClass();
            byte[] pcm = (byte[]) decCls.getMethod("pcm16Le").invoke(decoded);
            AudioFormat af = (AudioFormat) decCls.getMethod("toJavaAudioFormat").invoke(decoded);
            if (pcm != null && pcm.length > 0 && af != null) {
                return new DecodedPcm(pcm, af);
            }
            return null;
        } catch (ClassNotFoundException | NoSuchMethodException ignored) {
            return null;
        } catch (java.lang.reflect.InvocationTargetException ite) {
            Throwable cause = ite.getCause();
            if (cause instanceof IOException ioe) {
                // 仅当格式确实不在内置 WAV/OGG/MP3 范围内时透传 mcphone-audio 的明确报错
                String fmt = detectFormat(data, formatHint);
                if (!"wav".equals(fmt) && !"ogg".equals(fmt) && !"mp3".equals(fmt)) {
                    throw ioe;
                }
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 嗅探音频格式（优先魔数，再看 formatHint / Content-Type / URL 后缀）。 */
    public static String detectFormat(byte[] data, String hint) {
        String h = hint == null ? "" : hint.trim().toLowerCase(Locale.ROOT);
        if ("pcm".equals(h) || h.contains("audio/l16") || h.contains("audio/pcm")) {
            return "pcm";
        }
        if (data != null && data.length >= 12) {
            // RIFF....WAVE
            if (data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                    && data[8] == 'W' && data[9] == 'A' && data[10] == 'V' && data[11] == 'E') {
                return "wav";
            }
            // OggS
            if (data[0] == 'O' && data[1] == 'g' && data[2] == 'g' && data[3] == 'S') {
                return "ogg";
            }
            // ID3 tag or MPEG sync frame (0xFF 0xE0)
            if ((data[0] == 'I' && data[1] == 'D' && data[2] == '3')
                    || ((data[0] & 0xFF) == 0xFF && (data[1] & 0xE0) == 0xE0)) {
                return "mp3";
            }
        }
        if (h.contains("wav") || h.endsWith(".wav")) return "wav";
        if (h.contains("ogg") || h.contains("vorbis") || h.endsWith(".ogg")) return "ogg";
        if (h.contains("mp3") || h.contains("mpeg") || h.endsWith(".mp3")) return "mp3";
        return h;
    }

    private static DecodedPcm decodeWav(byte[] data) throws IOException {
        try (AudioInputStream raw = AudioSystem.getAudioInputStream(new BufferedInputStream(new ByteArrayInputStream(data)))) {
            AudioFormat srcFmt = raw.getFormat();
            int ch = Math.max(1, srcFmt.getChannels());
            float rate = srcFmt.getSampleRate() > 0 ? srcFmt.getSampleRate() : 24000f;
            AudioFormat targetFmt = new AudioFormat(
                    AudioFormat.Encoding.PCM_SIGNED,
                    rate,
                    16,
                    ch,
                    ch * 2,
                    rate,
                    false
            );
            try (AudioInputStream converted = isSamePcm16Le(srcFmt)
                    ? raw
                    : AudioSystem.getAudioInputStream(targetFmt, raw)) {
                byte[] pcm = converted.readAllBytes();
                return new DecodedPcm(pcm, targetFmt);
            }
        } catch (UnsupportedAudioFileException e) {
            throw new IOException("无法解码 WAV 音频: " + e.getMessage(), e);
        }
    }

    private static boolean isSamePcm16Le(AudioFormat f) {
        return AudioFormat.Encoding.PCM_SIGNED.equals(f.getEncoding())
                && f.getSampleSizeInBits() == 16
                && !f.isBigEndian()
                && f.getChannels() > 0;
    }

    /** 使用 Minecraft 客户端内置的 LWJGL STBVorbis 解码 OGG Vorbis。 */
    private static DecodedPcm decodeOgg(byte[] data) throws IOException {
        try {
            Class<?> memUtilCls = Class.forName("org.lwjgl.system.MemoryUtil");
            Class<?> stbCls = Class.forName("org.lwjgl.stb.STBVorbis");
            Method memAlloc = memUtilCls.getMethod("memAlloc", int.class);
            Method memAllocInt = memUtilCls.getMethod("memAllocInt", int.class);
            Method memFreeBuf = memUtilCls.getMethod("memFree", java.nio.Buffer.class);
            Method decodeMem = stbCls.getMethod("stb_vorbis_decode_memory",
                    ByteBuffer.class, IntBuffer.class, IntBuffer.class);

            ByteBuffer nativeBuf = (ByteBuffer) memAlloc.invoke(null, data.length);
            IntBuffer channelsBuf = (IntBuffer) memAllocInt.invoke(null, 1);
            IntBuffer rateBuf = (IntBuffer) memAllocInt.invoke(null, 1);
            ShortBuffer pcmShorts = null;
            try {
                nativeBuf.put(data).flip();
                pcmShorts = (ShortBuffer) decodeMem.invoke(null, nativeBuf, channelsBuf, rateBuf);
                if (pcmShorts == null) {
                    throw new IOException("OGG Vorbis 解码失败（可能为 Opus 编码或损坏流）");
                }
                int channels = Math.max(1, channelsBuf.get(0));
                int rate = Math.max(8000, rateBuf.get(0));
                int count = pcmShorts.remaining();
                byte[] bytes = new byte[count * 2];
                ByteBuffer bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < count; i++) {
                    bb.putShort(pcmShorts.get(i));
                }
                AudioFormat af = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, rate, 16, channels, channels * 2, rate, false);
                return new DecodedPcm(bytes, af);
            } finally {
                if (pcmShorts != null) {
                    try { Class.forName("org.lwjgl.system.libc.LibCStdlib").getMethod("free", java.nio.Buffer.class).invoke(null, pcmShorts); }
                    catch (Throwable ignored) { try { memFreeBuf.invoke(null, pcmShorts); } catch (Throwable ignored2) {} }
                }
                try { memFreeBuf.invoke(null, nativeBuf); } catch (Throwable ignored) {}
                try { memFreeBuf.invoke(null, channelsBuf); } catch (Throwable ignored) {}
                try { memFreeBuf.invoke(null, rateBuf); } catch (Throwable ignored) {}
            }
        } catch (IOException e) {
            throw e;
        } catch (ClassNotFoundException e) {
            throw new IOException("当前环境缺少 OGG 解码器（LWJGL STBVorbis），请改用 WAV 格式", e);
        } catch (Throwable t) {
            throw new IOException("OGG 解码异常: " + t.getMessage(), t);
        }
    }

    /** 尝试解码 MP3（优先反射使用 MCphone 附带的 JavaMP3 解码 MPEG-1，再回退 AudioSystem SPI）。 */
    private static DecodedPcm decodeMp3(byte[] data) throws IOException {
        int offset = skipId3v2(data);
        int mpegVersion = detectMpegVersion(data, offset);
        if (mpegVersion == 3) {
            // MPEG-1：可直接使用 MCphone 运行时附带的 fr.delthas.javamp3.Sound
            try {
                Class<?> soundCls = Class.forName("fr.delthas.javamp3.Sound");
                Constructor<?> ctor = soundCls.getConstructor(InputStream.class);
                byte[] sliced = offset > 0 ? java.util.Arrays.copyOfRange(data, offset, data.length) : data;
                Object sound = ctor.newInstance(new BufferedInputStream(new ByteArrayInputStream(sliced)));
                try {
                    AudioFormat fmt = (AudioFormat) soundCls.getMethod("getAudioFormat").invoke(sound);
                    ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(4096, data.length * 4));
                    byte[] buf = new byte[8192];
                    InputStream is = (InputStream) sound;
                    int n;
                    while ((n = is.read(buf)) >= 0) {
                        if (n > 0) out.write(buf, 0, n);
                    }
                    int ch = Math.max(1, fmt.getChannels());
                    float rate = fmt.getSampleRate() > 0 ? fmt.getSampleRate() : 44100f;
                    AudioFormat pcmFmt = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, rate, 16, ch, ch * 2, rate, false);
                    return new DecodedPcm(out.toByteArray(), pcmFmt);
                } finally {
                    try { ((AutoCloseable) sound).close(); } catch (Exception ignored) {}
                }
            } catch (ClassNotFoundException ignored) {
                // 单元测试或无 MCphone MP3 解码器环境，继续尝试 AudioSystem
            } catch (Throwable t) {
                // 回退 AudioSystem，否则给明确提示
            }
        }

        // 回退 JDK AudioSystem（若玩家装了第三方 MP3 SPI）
        try {
            return decodeWav(data);
        } catch (IOException ignored) {
            if (mpegVersion == 2 || mpegVersion == 0) {
                throw new IOException("该 MP3 为 MPEG-2/2.5（常见于 24kHz 低码率 TTS/有声书），内置解码器仅支持 MPEG-1；请在设置中改用 WAV 或 OGG 格式");
            }
            throw new IOException("无法解码该 MP3 音频，请在设置中改用 WAV 或 OGG 格式");
        }
    }

    /** 跳过开头 ID3v2 标签，返回首帧偏移。 */
    static int skipId3v2(byte[] data) {
        if (data == null || data.length < 10) return 0;
        if (data[0] != 'I' || data[1] != 'D' || data[2] != '3') return 0;
        int size = ((data[6] & 0x7F) << 21)
                | ((data[7] & 0x7F) << 14)
                | ((data[8] & 0x7F) << 7)
                | (data[9] & 0x7F);
        int total = 10 + size;
        return (total >= 0 && total < data.length) ? total : 0;
    }

    /** 读取首个 MPEG 音频帧的版本位：3=MPEG-1, 2=MPEG-2, 0=MPEG-2.5, -1=未找到。 */
    static int detectMpegVersion(byte[] data, int startOffset) {
        int limit = Math.min(data.length - 3, startOffset + 4096);
        for (int i = Math.max(0, startOffset); i < limit; i++) {
            if ((data[i] & 0xFF) == 0xFF && (data[i + 1] & 0xE0) == 0xE0) {
                int ver = (data[i + 1] >> 3) & 0x03;
                int layer = (data[i + 1] >> 1) & 0x03;
                if (ver != 1 && layer != 0) {
                    return ver;
                }
            }
        }
        return -1;
    }

    /**
     * 对 16-bit LE PCM 执行 Hann 窗重叠相加（OLA）变速不变调处理（适合 0.5x – 2.5x 有声书倍速）。
     */
    public static DecodedPcm timeStretch(DecodedPcm input, float speed) {
        if (input == null || input.pcm() == null || input.pcm().length == 0) return input;
        float rate = Math.max(0.5f, Math.min(2.5f, speed));
        if (Math.abs(rate - 1.0f) < 0.03f) return input;

        AudioFormat fmt = input.format();
        int channels = Math.max(1, fmt.getChannels());
        int frameBytes = channels * 2;
        int inFrames = input.pcm().length / frameBytes;
        int winFrames = Math.max(256, Math.min(2048, Math.round(fmt.getSampleRate() * 0.030f))); // ~30ms 窗
        if (inFrames < winFrames * 2) return input;

        int hopOut = winFrames / 2;
        int hopIn = Math.max(1, Math.round(hopOut * rate));
        int numWindows = Math.max(1, (inFrames - winFrames) / hopIn + 1);
        int outFrames = (numWindows - 1) * hopOut + winFrames;

        // 预先构建 Hann 窗
        float[] window = new float[winFrames];
        for (int i = 0; i < winFrames; i++) {
            window[i] = (float) (0.5 * (1.0 - Math.cos(2.0 * Math.PI * i / (winFrames - 1))));
        }

        short[] inSamples = new short[inFrames * channels];
        ByteBuffer.wrap(input.pcm()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(inSamples);

        float[] accum = new float[outFrames * channels];
        float[] norm = new float[outFrames];

        for (int w = 0; w < numWindows; w++) {
            int inPos = w * hopIn;
            int outPos = w * hopOut;
            if (inPos + winFrames > inFrames) break;
            for (int f = 0; f < winFrames; f++) {
                float winVal = window[f];
                int dstF = outPos + f;
                norm[dstF] += winVal;
                int srcBase = (inPos + f) * channels;
                int dstBase = dstF * channels;
                for (int c = 0; c < channels; c++) {
                    accum[dstBase + c] += inSamples[srcBase + c] * winVal;
                }
            }
        }

        byte[] outBytes = new byte[outFrames * frameBytes];
        ByteBuffer outBuf = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int f = 0; f < outFrames; f++) {
            float inv = norm[f] > 1e-4f ? (1f / norm[f]) : 1f;
            int base = f * channels;
            for (int c = 0; c < channels; c++) {
                int v = Math.round(accum[base + c] * inv);
                if (v > Short.MAX_VALUE) v = Short.MAX_VALUE;
                else if (v < Short.MIN_VALUE) v = Short.MIN_VALUE;
                outBuf.putShort((short) v);
            }
        }
        return new DecodedPcm(outBytes, fmt);
    }

    /** 将软件音量系数 [0, 1] 应用到一段 16-bit LE PCM 切片并写入目标缓冲区。 */
    public static void scalePcm16Le(byte[] src, int offset, int length, byte[] dst, float volume) {
        float gain = Math.max(0f, Math.min(1f, volume));
        if (gain >= 0.995f) {
            System.arraycopy(src, offset, dst, 0, length);
            return;
        }
        if (gain <= 0.001f) {
            java.util.Arrays.fill(dst, 0, length, (byte) 0);
            return;
        }
        int pairs = length & ~1;
        for (int i = 0; i < pairs; i += 2) {
            int lo = src[offset + i] & 0xFF;
            int hi = src[offset + i + 1];
            short sample = (short) ((hi << 8) | lo);
            int scaled = Math.round(sample * gain);
            if (scaled > Short.MAX_VALUE) scaled = Short.MAX_VALUE;
            else if (scaled < Short.MIN_VALUE) scaled = Short.MIN_VALUE;
            dst[i] = (byte) (scaled & 0xFF);
            dst[i + 1] = (byte) ((scaled >> 8) & 0xFF);
        }
    }
}
