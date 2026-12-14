package com.mcphone.addon.onlinereader.data.audio;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.LongConsumer;

/**
 * 基于 JDK {@link SourceDataLine} 的独立后台 PCM 音频播放器：
 * <ul>
 *   <li>独立于 Minecraft OpenAL 音频上下文与屏幕生命周期，关闭手机界面后可持续在后台播放；</li>
 *   <li>支持即时暂停/恢复、零延迟停止、实时音量滑动与进度条拖拽定位（Seek）；</li>
 *   <li>播放结束自动释放声卡线路，不长期占用系统音频句柄。</li>
 * </ul>
 */
public final class PcmAudioPlayer {

    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicBoolean paused = new AtomicBoolean(false);
    private final AtomicInteger pendingSeekByte = new AtomicInteger(-1);
    private final AtomicLong positionMs = new AtomicLong(0L);
    private final AtomicLong durationMs = new AtomicLong(0L);
    private volatile SourceDataLine activeLine;

    public void reset() {
        cancelled.set(false);
        paused.set(false);
        pendingSeekByte.set(-1);
        positionMs.set(0L);
        durationMs.set(0L);
    }

    public void setPaused(boolean p) {
        paused.set(p);
        SourceDataLine line = activeLine;
        if (line != null) {
            try {
                if (p) {
                    line.stop();
                } else {
                    line.start();
                }
            } catch (Exception ignored) {}
        }
    }

    public boolean isPaused() {
        return paused.get();
    }

    public void cancel() {
        cancelled.set(true);
        paused.set(false);
        SourceDataLine line = activeLine;
        if (line != null) {
            try {
                line.stop();
                line.flush();
            } catch (Exception ignored) {}
        }
    }

    public void seekFraction(float fraction, int totalBytes, int frameSize) {
        if (totalBytes <= 0) return;
        float f = Math.max(0f, Math.min(0.999f, fraction));
        int align = Math.max(2, frameSize);
        int target = (Math.round(totalBytes * f) / align) * align;
        pendingSeekByte.set(Math.max(0, Math.min(totalBytes - align, target)));
        SourceDataLine line = activeLine;
        if (line != null) {
            try { line.flush(); } catch (Exception ignored) {}
        }
    }

    public long positionMs() { return positionMs.get(); }
    public long durationMs() { return durationMs.get(); }

    /**
     * 阻塞播放一段解码后的 16-bit LE PCM 音频。
     *
     * @return {@code true} 表示完整播完，{@code false} 表示被主动取消/切段
     */
    public boolean playBlocking(AudioDecoder.DecodedPcm decoded,
                                DoubleSupplier volumeSupplier,
                                BooleanSupplier extraStopCheck) throws IOException {
        return playBlocking(decoded, 0L, volumeSupplier, extraStopCheck, null);
    }

    /**
     * 阻塞播放一段解码后的 16-bit LE PCM 音频（支持指定起始毫秒偏移与位置回调）。
     *
     * @param startPositionMs 起始播放位置（毫秒，{@code <= 0} 从头播）
     * @param onPositionTick  可选位置回调（每写完一个切片回调当前播放毫秒）
     * @return {@code true} 表示完整播完，{@code false} 表示被主动取消/切段
     */
    public boolean playBlocking(AudioDecoder.DecodedPcm decoded,
                                long startPositionMs,
                                DoubleSupplier volumeSupplier,
                                BooleanSupplier extraStopCheck,
                                LongConsumer onPositionTick) throws IOException {
        if (decoded == null || decoded.pcm() == null || decoded.pcm().length == 0) {
            return true;
        }
        AudioFormat fmt = decoded.format();
        byte[] pcm = decoded.pcm();
        int frameSize = Math.max(2, fmt.getFrameSize());
        double bytesPerMs = (fmt.getSampleRate() * frameSize) / 1000.0;
        long totalMs = decoded.durationMs();
        durationMs.set(totalMs);

        int initPos = 0;
        if (startPositionMs > 0L && bytesPerMs > 0.0) {
            long rawByte = Math.round(startPositionMs * bytesPerMs);
            int maxStart = Math.max(0, pcm.length - frameSize);
            int clamped = (int) Math.max(0L, Math.min(maxStart, rawByte));
            initPos = (clamped / frameSize) * frameSize;
        }
        long initMs = bytesPerMs > 0.0 ? Math.min(totalMs, Math.round(initPos / bytesPerMs)) : 0L;
        positionMs.set(initMs);
        pendingSeekByte.set(-1);

        SourceDataLine line = openLine(fmt);
        activeLine = line;
        try {
            line.start();
            // 约 25ms 一个写入切片，确保暂停 / 音量 / 停止响应丝滑
            int chunkFrames = Math.max(128, Math.round(fmt.getSampleRate() * 0.025f));
            int chunkBytes = chunkFrames * frameSize;
            byte[] scaled = new byte[chunkBytes];

            int pos = initPos;
            while (pos < pcm.length) {
                if (cancelled.get() || Thread.currentThread().isInterrupted()
                        || (extraStopCheck != null && extraStopCheck.getAsBoolean())) {
                    line.stop();
                    line.flush();
                    return false;
                }
                int seek = pendingSeekByte.getAndSet(-1);
                if (seek >= 0) {
                    pos = Math.max(0, Math.min(pcm.length, (seek / frameSize) * frameSize));
                    long curMs = bytesPerMs > 0 ? Math.round(pos / bytesPerMs) : 0L;
                    positionMs.set(curMs);
                    if (onPositionTick != null) {
                        try { onPositionTick.accept(curMs); } catch (Throwable ignored) {}
                    }
                    continue;
                }
                if (paused.get()) {
                    try {
                        Thread.sleep(25L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                    continue;
                }

                int len = Math.min(chunkBytes, pcm.length - pos);
                len = (len / frameSize) * frameSize;
                if (len <= 0) break;

                float vol = volumeSupplier != null ? (float) volumeSupplier.getAsDouble() : 1.0f;
                AudioDecoder.scalePcm16Le(pcm, pos, len, scaled, vol);
                int written = line.write(scaled, 0, len);
                pos += Math.max(len, written);
                long curMs = bytesPerMs > 0 ? Math.min(totalMs, Math.round(pos / bytesPerMs)) : 0L;
                positionMs.set(curMs);
                if (onPositionTick != null) {
                    try { onPositionTick.accept(curMs); } catch (Throwable ignored) {}
                }
            }

            if (cancelled.get() || (extraStopCheck != null && extraStopCheck.getAsBoolean())) {
                line.stop();
                line.flush();
                return false;
            }
            line.drain();
            positionMs.set(totalMs);
            return !cancelled.get();
        } finally {
            activeLine = null;
            try { line.stop(); } catch (Exception ignored) {}
            try { line.close(); } catch (Exception ignored) {}
        }
    }

    private static SourceDataLine openLine(AudioFormat fmt) throws IOException {
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, fmt);
        try {
            SourceDataLine line = (SourceDataLine) AudioSystem.getLine(info);
            int bufBytes = Math.max(4096, Math.round(fmt.getSampleRate() * fmt.getFrameSize() * 0.12f));
            line.open(fmt, bufBytes);
            return line;
        } catch (LineUnavailableException | IllegalArgumentException e) {
            throw new IOException("无法打开系统音频输出设备 (" + fmt.getSampleRate() + "Hz): " + e.getMessage(), e);
        }
    }
}
