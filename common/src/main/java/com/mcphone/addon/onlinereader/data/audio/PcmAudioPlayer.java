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
        if (decoded == null || decoded.pcm() == null || decoded.pcm().length == 0) {
            return true;
        }
        AudioFormat fmt = decoded.format();
        byte[] pcm = decoded.pcm();
        int frameSize = Math.max(2, fmt.getFrameSize());
        double bytesPerMs = (fmt.getSampleRate() * frameSize) / 1000.0;
        long totalMs = decoded.durationMs();
        durationMs.set(totalMs);
        positionMs.set(0L);
        pendingSeekByte.set(-1);

        SourceDataLine line = openLine(fmt);
        activeLine = line;
        try {
            line.start();
            // 约 25ms 一个写入切片，确保暂停 / 音量 / 停止响应丝滑
            int chunkFrames = Math.max(128, Math.round(fmt.getSampleRate() * 0.025f));
            int chunkBytes = chunkFrames * frameSize;
            byte[] scaled = new byte[chunkBytes];

            int pos = 0;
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
                    positionMs.set(bytesPerMs > 0 ? Math.round(pos / bytesPerMs) : 0L);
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
                positionMs.set(bytesPerMs > 0 ? Math.min(totalMs, Math.round(pos / bytesPerMs)) : 0L);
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
