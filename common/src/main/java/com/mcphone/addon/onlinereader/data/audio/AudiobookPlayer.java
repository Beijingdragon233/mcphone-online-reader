package com.mcphone.addon.onlinereader.data.audio;

import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.api.ModTtsEngine;
import com.mcphone.addon.onlinereader.api.ModTtsRegistry;
import com.mcphone.addon.onlinereader.data.OfflineCacheManager;
import com.mcphone.addon.onlinereader.data.OnlineBook;
import com.mcphone.addon.onlinereader.data.OnlineHttpClient;
import com.mcphone.addon.onlinereader.data.ProgressStore;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 全局后台听书播放引擎（单例）：
 * <ul>
 *   <li>支持<b>全部文字书源 TTS 朗读</b>（系统内置 Narrator 保底 / OpenAI 兼容 HTTP TTS / 自定义 HTTP 模板 / {@link ModTtsEngine} 扩展）与下一段并发预合成；</li>
 *   <li>支持<b>原生有声书源</b>（Legado {@code bookSourceType == 1} 与 {@link com.mcphone.addon.onlinereader.api.ModBookSource#fetchChapterAudio}），自动解码 WAV / OGG / MP3 / PCM 并支持变速不变调与拖拽进度；</li>
 *   <li>独立于手机 GUI 生命周期，关闭手机屏幕后仍可在游戏中后台持续播放并自动切章、记录阅读进度与执行定时关闭。</li>
 * </ul>
 */
public final class AudiobookPlayer {

    public enum State { STOPPED, LOADING, PLAYING, PAUSED, ERROR }
    public enum Mode { NONE, TTS_AUDIO, TTS_NARRATOR, NATIVE_AUDIO }

    public record Snapshot(
            State state,
            Mode mode,
            OnlineBook.Opened book,
            String bookKey,
            String bookTitle,
            int chapterIndex,
            int totalChapters,
            String chapterTitle,
            int segmentIndex,
            int totalSegments,
            double segmentProgress,
            String currentText,
            int paragraphIndex,
            long positionMs,
            long durationMs,
            String engineLabel,
            String errorMessage,
            int sleepMode,
            long sleepRemainingMs
    ) {
        public boolean isActive() {
            return state == State.LOADING || state == State.PLAYING || state == State.PAUSED;
        }

        public boolean isPlaying() {
            return state == State.PLAYING || state == State.LOADING;
        }

        public boolean isForBook(String key) {
            return key != null && !key.isEmpty() && key.equals(bookKey) && state != State.STOPPED;
        }
    }

    private static final AudiobookPlayer INSTANCE = new AudiobookPlayer();

    public static AudiobookPlayer get() {
        return INSTANCE;
    }

    private final ExecutorService playExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mcphone-audiobook-play");
        t.setDaemon(true);
        return t;
    });

    private final ExecutorService prefetchExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mcphone-audiobook-prefetch");
        t.setDaemon(true);
        return t;
    });

    private final PcmAudioPlayer pcmPlayer = new PcmAudioPlayer();
    private final AtomicLong sessionSeq = new AtomicLong(0L);
    private final AtomicBoolean paused = new AtomicBoolean(false);
    private final Map<Integer, Future<AudioDecoder.DecodedPcm>> prefetchCache = new ConcurrentHashMap<>();

    // 运行期共享状态（均由 volatile 或 session 串行保护，供渲染线程零阻塞读取 Snapshot）
    private volatile State state = State.STOPPED;
    private volatile Mode mode = Mode.NONE;
    private volatile OnlineBook.Opened currentBook;
    private volatile int currentChapter;
    private volatile String currentChapterTitle = "";
    private volatile List<TextSegmenter.Segment> currentSegments = List.of();
    private volatile int currentSegmentIndex;
    private volatile double currentSegmentProgress;
    private volatile String currentSpokenText = "";
    private volatile int currentParagraphIndex = -1;
    private volatile String activeEngineLabel = "";
    private volatile String lastError = "";
    private volatile AudioDecoder.DecodedPcm activeNativePcm;
    private volatile double[] activeNativeTimeline = new double[0];

    // 定时关闭
    private volatile int sleepMode = TtsPrefs.SLEEP_OFF;
    private volatile long sleepDeadlineMs;
    private volatile long lastProgressSavedAtMs;

    private static final long PROGRESS_SAVE_INTERVAL_MS = 3_000L;
    private static final long RESUME_REWIND_MS = 1_500L;

    private AudiobookPlayer() {
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(this::flushProgressNow, "mcphone-audiobook-save"));
        } catch (Throwable ignored) {
        }
    }

    /** 读取当前播放器只读快照（渲染线程与 tick 线程可安全频繁调用）。 */
    public Snapshot snapshot() {
        OnlineBook.Opened b = currentBook;
        String key = b != null ? b.cacheKey() : "";
        String title = b != null ? b.title : "";
        int totalCh = b != null ? b.chapterCount() : 0;
        List<TextSegmenter.Segment> segs = currentSegments;
        long pos = mode == Mode.NATIVE_AUDIO ? pcmPlayer.positionMs() : 0L;
        long dur = mode == Mode.NATIVE_AUDIO ? pcmPlayer.durationMs() : 0L;
        long remain = 0L;
        if (sleepMode > 0 && sleepDeadlineMs > 0L) {
            remain = Math.max(0L, sleepDeadlineMs - System.currentTimeMillis());
        }
        return new Snapshot(
                state,
                mode,
                b,
                key,
                title,
                currentChapter,
                totalCh,
                currentChapterTitle,
                currentSegmentIndex,
                segs.size(),
                currentSegmentProgress,
                currentSpokenText,
                currentParagraphIndex,
                pos,
                dur,
                activeEngineLabel,
                lastError,
                sleepMode,
                remain
        );
    }

    public boolean isActive() {
        State s = state;
        return s == State.LOADING || s == State.PLAYING || s == State.PAUSED;
    }

    private static final String AUDIO_FOCUS_OWNER = "mcphone-online-reader:audiobook";

    /**
     * 开始听指定书籍的指定章节，并自动从上次保存的听书断点续播（原生音频按比例续播、TTS 按段落续读）。
     */
    public void startOrResume(OnlineBook.Opened book, int chapterIndex, String cachedText) {
        if (book == null || book.chapterCount() <= 0) return;
        int chap = Math.max(0, Math.min(book.chapterCount() - 1, chapterIndex));
        AudioProgressStore.Spot saved = AudioProgressStore.get(book.cacheKey());
        boolean sameChap = saved.isPresent() && saved.chapter() == chap;
        int segHint = sameChap ? saved.segment() : 0;
        AudioProgressStore.Spot resumeAudio = sameChap ? saved : AudioProgressStore.Spot.NONE;
        startInternal(book, chap, cachedText, segHint, resumeAudio);
    }

    /** 开始（或切换）听指定书籍的指定章节（显式指定起始段号，原生音频从头起播）。 */
    public void start(OnlineBook.Opened book, int chapterIndex, String cachedText, int startSegmentHint) {
        if (book == null || book.chapterCount() <= 0) return;
        int chap = Math.max(0, Math.min(book.chapterCount() - 1, chapterIndex));
        startInternal(book, chap, cachedText, Math.max(0, startSegmentHint), AudioProgressStore.Spot.NONE);
    }

    private void startInternal(OnlineBook.Opened book, int chap, String cachedText,
                               int startSegmentHint, AudioProgressStore.Spot resumeAudio) {
        if (isActive()) {
            flushProgressNow();
        }
        requestSharedAudioFocus();
        long session = beginNewSession();
        this.currentBook = book;
        this.currentChapter = chap;
        this.currentChapterTitle = resolveChapterTitle(book, chap);
        this.currentSegments = List.of();
        this.currentSegmentIndex = Math.max(0, startSegmentHint);
        this.currentSegmentProgress = 0.0;
        this.currentSpokenText = "";
        this.currentParagraphIndex = -1;
        this.lastError = "";
        this.activeNativePcm = null;
        this.activeNativeTimeline = new double[0];
        this.state = State.LOADING;
        this.paused.set(false);
        this.activeEngineLabel = describeConfiguredEngine();
        this.lastProgressSavedAtMs = System.currentTimeMillis();

        playExecutor.submit(() -> runBookLoop(session, book, chap, cachedText, Math.max(0, startSegmentHint), resumeAudio));
    }

    /** 暂停或恢复当前播放。 */
    public void togglePause() {
        if (state == State.PLAYING || state == State.LOADING) {
            pause();
        } else if (state == State.PAUSED) {
            resume();
        } else if (currentBook != null) {
            start(currentBook, currentChapter, null, currentSegmentIndex);
        }
    }

    public void pause() {
        if (state != State.PLAYING && state != State.LOADING) return;
        paused.set(true);
        state = State.PAUSED;
        if (mode == Mode.TTS_NARRATOR) {
            SystemNarratorBackend.clear();
        } else {
            pcmPlayer.setPaused(true);
        }
        flushProgressNow();
    }

    public void resume() {
        if (state != State.PAUSED) return;
        requestSharedAudioFocus();
        paused.set(false);
        state = State.PLAYING;
        if (mode == Mode.TTS_NARRATOR) {
            // 系统 Narrator 被暂停时已打断，恢复后从当前段重新开读
            OnlineBook.Opened b = currentBook;
            if (b != null) {
                start(b, currentChapter, null, currentSegmentIndex);
            }
        } else {
            pcmPlayer.setPaused(false);
        }
    }

    /** 彻底停止播放并释放后台队列（停播前自动落盘当前听书断点以便下次续听）。 */
    public void stop() {
        flushProgressNow();
        abandonSharedAudioFocus();
        beginNewSession();
        state = State.STOPPED;
        mode = Mode.NONE;
        currentSegmentProgress = 0.0;
        currentSpokenText = "";
        currentParagraphIndex = -1;
        lastError = "";
        activeNativePcm = null;
        activeNativeTimeline = new double[0];
        sleepMode = TtsPrefs.SLEEP_OFF;
        sleepDeadlineMs = 0L;
    }

    /** 仅当正在播放指定 cacheKey 的书籍时停止并清理其听书断点（删书保护用）。 */
    public void stopIfBook(String bookKey) {
        OnlineBook.Opened b = currentBook;
        if (b != null && bookKey != null && bookKey.equals(b.cacheKey())) {
            abandonSharedAudioFocus();
            beginNewSession();
            state = State.STOPPED;
            mode = Mode.NONE;
            currentSegmentProgress = 0.0;
            currentSpokenText = "";
            currentParagraphIndex = -1;
            lastError = "";
            activeNativePcm = null;
            sleepMode = TtsPrefs.SLEEP_OFF;
            sleepDeadlineMs = 0L;
            currentBook = null;
        }
        if (bookKey != null && !bookKey.isBlank()) {
            AudioProgressStore.remove(bookKey);
        }
    }

    /** 立即把当前播放位置（章节 / 段落 / 原生音频毫秒与比例）同步写入磁盘。 */
    public void flushProgressNow() {
        OnlineBook.Opened b = currentBook;
        if (b == null) return;
        State s = state;
        if (s != State.PLAYING && s != State.PAUSED && s != State.LOADING) return;
        String key = b.cacheKey();
        if (key == null || key.isBlank()) return;
        int chap = currentChapter;
        Mode m = mode;
        if (m == Mode.NATIVE_AUDIO) {
            long pos = pcmPlayer.positionMs();
            long dur = pcmPlayer.durationMs();
            if (dur > 0L) {
                float frac = Math.max(0f, Math.min(1f, (float) ((double) pos / (double) dur)));
                AudioProgressStore.save(key, chap, 0, pos, dur, frac);
                lastProgressSavedAtMs = System.currentTimeMillis();
            }
        } else if (m == Mode.TTS_AUDIO || m == Mode.TTS_NARRATOR) {
            AudioProgressStore.save(key, chap, Math.max(0, currentSegmentIndex), 0L, 0L, 0f);
            lastProgressSavedAtMs = System.currentTimeMillis();
        }
    }

    public void prevSegment() {
        OnlineBook.Opened b = currentBook;
        if (b == null) return;
        if (mode == Mode.NATIVE_AUDIO) {
            AudioDecoder.DecodedPcm pcm = activeNativePcm;
            if (pcm != null && pcm.durationMs() > 0) {
                float cur = pcmPlayer.positionMs() / (float) pcm.durationMs();
                seekAudioFraction(Math.max(0f, cur - 15_000f / pcm.durationMs()));
            }
            return;
        }
        if (currentSegmentIndex > 0) {
            start(b, currentChapter, null, currentSegmentIndex - 1);
        } else if (currentChapter > 0) {
            start(b, currentChapter - 1, null, 0);
        }
    }

    public void nextSegment() {
        OnlineBook.Opened b = currentBook;
        if (b == null) return;
        if (mode == Mode.NATIVE_AUDIO) {
            AudioDecoder.DecodedPcm pcm = activeNativePcm;
            if (pcm != null && pcm.durationMs() > 0) {
                float cur = pcmPlayer.positionMs() / (float) pcm.durationMs();
                seekAudioFraction(Math.min(0.98f, cur + 15_000f / pcm.durationMs()));
            }
            return;
        }
        List<TextSegmenter.Segment> segs = currentSegments;
        if (currentSegmentIndex + 1 < segs.size()) {
            start(b, currentChapter, null, currentSegmentIndex + 1);
        } else if (currentChapter + 1 < b.chapterCount()) {
            start(b, currentChapter + 1, null, 0);
        }
    }

    public void prevChapter() {
        OnlineBook.Opened b = currentBook;
        if (b == null) return;
        if (currentChapter > 0) {
            int next = currentChapter - 1;
            ProgressStore.set(b.cacheKey(), next, 0);
            AudioProgressStore.save(b.cacheKey(), next, 0, 0L, 0L, 0f);
            start(b, next, null, 0);
        }
    }

    public void nextChapter() {
        OnlineBook.Opened b = currentBook;
        if (b == null) return;
        if (currentChapter + 1 < b.chapterCount()) {
            int next = currentChapter + 1;
            ProgressStore.set(b.cacheKey(), next, 0);
            AudioProgressStore.save(b.cacheKey(), next, 0, 0L, 0L, 0f);
            start(b, next, null, 0);
        }
    }

    public void jumpChapter(int chapterIndex) {
        OnlineBook.Opened b = currentBook;
        if (b == null) return;
        int next = Math.max(0, Math.min(b.chapterCount() - 1, chapterIndex));
        ProgressStore.set(b.cacheKey(), next, 0);
        AudioProgressStore.save(b.cacheKey(), next, 0, 0L, 0L, 0f);
        start(b, next, null, 0);
    }

    /** 原生有声章节进度定位（0.0 – 1.0）。 */
    public void seekAudioFraction(float fraction) {
        AudioDecoder.DecodedPcm pcm = activeNativePcm;
        if (mode != Mode.NATIVE_AUDIO || pcm == null) return;
        float clamped = Math.max(0f, Math.min(0.999f, fraction));
        pcmPlayer.seekFraction(clamped, pcm.pcm().length, pcm.format().getFrameSize());
        OnlineBook.Opened b = currentBook;
        if (b != null) {
            long dur = pcm.durationMs();
            long pos = Math.round(dur * (double) clamped);
            updateNativeSpokenSegment(clamped);
            AudioProgressStore.save(b.cacheKey(), currentChapter, 0, pos, dur, clamped);
            lastProgressSavedAtMs = System.currentTimeMillis();
        }
    }

    /** 设置定时关闭：0=关闭，-1=播完本章后停止，>0=倒计时分钟数。 */
    public void setSleepTimer(int minutesOrMode) {
        if (minutesOrMode == TtsPrefs.SLEEP_AFTER_CHAPTER) {
            sleepMode = TtsPrefs.SLEEP_AFTER_CHAPTER;
            sleepDeadlineMs = 0L;
        } else if (minutesOrMode > 0) {
            sleepMode = minutesOrMode;
            sleepDeadlineMs = System.currentTimeMillis() + minutesOrMode * 60_000L;
        } else {
            sleepMode = TtsPrefs.SLEEP_OFF;
            sleepDeadlineMs = 0L;
        }
    }

    /** 在引擎配置或倍速变化后，立刻对当前播放生效（原生音频按当前进度比例续播、TTS 续播当前段）。 */
    public void applySettingsChange() {
        if (!isActive() || currentBook == null) return;
        // 仅音量变动时 PcmAudioPlayer 会实时读取 TtsPrefs.volume()，无需重启；倍速/引擎变动时保进度重启
        flushProgressNow();
        startOrResume(currentBook, currentChapter, null);
    }

    /** 试听当前配置的 TTS 引擎（后台合成并播放一句示例，结果通过回调返回，null 表示成功）。 */
    public void testCurrentEngine(Consumer<String> onFinished) {
        long session = beginNewSession();
        String engineId = TtsPrefs.engineId();
        float speed = TtsPrefs.speed();
        float vol = TtsPrefs.volume();
        String sample = "你好，在线阅读听书功能已就绪。";
        playExecutor.submit(() -> {
            try {
                if (TtsPrefs.ENGINE_NARRATOR.equals(engineId)) {
                    if (!SystemNarratorBackend.isAvailable()) {
                        throw new IOException("当前系统未启用 Narrator 语音服务");
                    }
                    SystemNarratorBackend.say(sample, true, vol);
                    if (onFinished != null) onFinished.accept(null);
                    return;
                }
                AudioDecoder.DecodedPcm pcm = synthesizeToPcm(engineId, sample, speed, vol);
                if (session != sessionSeq.get()) return;
                pcmPlayer.reset();
                pcmPlayer.playBlocking(pcm, TtsPrefs::volume, () -> session != sessionSeq.get());
                if (onFinished != null) onFinished.accept(null);
            } catch (Throwable t) {
                String msg = t.getMessage() == null || t.getMessage().isBlank() ? t.toString() : t.getMessage();
                if (onFinished != null) onFinished.accept(msg);
            }
        });
    }

    /** 返回当前配置引擎的人类可读标签。 */
    public static String describeConfiguredEngine() {
        String id = TtsPrefs.engineId();
        if (TtsPrefs.ENGINE_NARRATOR.equals(id)) return "系统朗读";
        if (TtsPrefs.ENGINE_HTTP_OPENAI.equals(id)) return "HTTP TTS (OpenAI)";
        if (TtsPrefs.ENGINE_HTTP_TEMPLATE.equals(id)) return "HTTP 模板 TTS";
        if (ModTtsRegistry.isModEngineKey(id)) {
            ModTtsEngine eng = ModTtsRegistry.get(id);
            return eng != null ? eng.name() : id;
        }
        return id;
    }

    // ============================================================
    //  核心后台播放循环
    // ============================================================

    private long beginNewSession() {
        long next = sessionSeq.incrementAndGet();
        paused.set(false);
        pcmPlayer.cancel();
        SystemNarratorBackend.clear();
        clearPrefetchCache();
        return next;
    }

    private void clearPrefetchCache() {
        for (Future<AudioDecoder.DecodedPcm> f : prefetchCache.values()) {
            f.cancel(true);
        }
        prefetchCache.clear();
    }

    private boolean isSleepExpired() {
        return sleepMode > 0 && sleepDeadlineMs > 0L && System.currentTimeMillis() >= sleepDeadlineMs;
    }

    private void runBookLoop(long session, OnlineBook.Opened book, int startChap,
                             String initialCachedText, int startSegment,
                             AudioProgressStore.Spot initialResumeAudio) {
        int chapIdx = startChap;
        String cachedTextHint = initialCachedText;
        int segStart = startSegment;
        AudioProgressStore.Spot resumeAudio = initialResumeAudio != null ? initialResumeAudio : AudioProgressStore.Spot.NONE;

        while (session == sessionSeq.get() && chapIdx >= 0 && chapIdx < book.chapterCount()) {
            if (isSleepExpired()) {
                finishBySleep(session);
                return;
            }
            this.currentChapter = chapIdx;
            this.currentChapterTitle = resolveChapterTitle(book, chapIdx);
            this.state = State.LOADING;
            this.lastError = "";
            this.activeNativePcm = null;
            clearPrefetchCache();

            OnlineBook.Chapter chapter = book.chapter(chapIdx);

            // 1. 优先尝试原生有声章节（当书源为有声源，或开启了优先原生音频且模组书源提供了音频流）
            boolean tryNativeAudio = book.source != null
                    && (book.source.isAudioSource()
                    || (TtsPrefs.isPreferNativeAudio() && book.source.isModSource()));
            OnlineBook.ChapterAudio nativeAudio = null;
            if (tryNativeAudio) {
                try {
                    nativeAudio = OnlineBook.fetchChapterAudio(book.source, chapter);
                } catch (IOException e) {
                    if (book.source.isAudioSource()) {
                        failSession(session, "加载有声章节失败: " + e.getMessage());
                        return;
                    }
                    // 普通模组源可选音频失败时静默回退到文字 TTS
                }
            }

            if (session != sessionSeq.get()) return;

            boolean completedChapter;
            if (nativeAudio != null && nativeAudio.hasContent()) {
                completedChapter = playNativeAudioChapter(session, book, chapIdx, nativeAudio, resumeAudio, cachedTextHint);
                cachedTextHint = null;
            } else {
                String text = loadOrFetchChapterText(book, chapIdx, cachedTextHint);
                cachedTextHint = null;
                if (session != sessionSeq.get()) return;
                if (text == null || text.isBlank()) {
                    failSession(session, "本章正文为空，无法朗读");
                    return;
                }
                completedChapter = playTtsChapter(session, book, chapIdx, text, segStart);
            }

            segStart = 0;
            resumeAudio = AudioProgressStore.Spot.NONE;
            if (!completedChapter || session != sessionSeq.get()) {
                return;
            }

            // 本章播完，检查「播完本章停止」与定时关闭
            if (sleepMode == TtsPrefs.SLEEP_AFTER_CHAPTER || isSleepExpired()) {
                if (chapIdx + 1 < book.chapterCount()) {
                    ProgressStore.set(book.cacheKey(), chapIdx + 1, 0);
                    AudioProgressStore.save(book.cacheKey(), chapIdx + 1, 0, 0L, 0L, 0f);
                } else {
                    AudioProgressStore.save(book.cacheKey(), chapIdx, 0, 0L, 0L, 0f);
                }
                finishBySleep(session);
                return;
            }

            if (!TtsPrefs.isAutoNextChapter() || chapIdx + 1 >= book.chapterCount()) {
                if (chapIdx + 1 < book.chapterCount()) {
                    ProgressStore.set(book.cacheKey(), chapIdx + 1, 0);
                    AudioProgressStore.save(book.cacheKey(), chapIdx + 1, 0, 0L, 0L, 0f);
                } else {
                    AudioProgressStore.save(book.cacheKey(), chapIdx, 0, 0L, 0L, 0f);
                }
                if (session == sessionSeq.get()) {
                    state = State.STOPPED;
                    mode = Mode.NONE;
                    currentSegmentProgress = 0.0;
                    currentSpokenText = "";
                    currentParagraphIndex = -1;
                }
                return;
            }

            chapIdx++;
            ProgressStore.set(book.cacheKey(), chapIdx, 0);
            AudioProgressStore.save(book.cacheKey(), chapIdx, 0, 0L, 0L, 0f);
        }
    }

    private boolean playNativeAudioChapter(long session, OnlineBook.Opened book, int chapIdx,
                                           OnlineBook.ChapterAudio audio,
                                           AudioProgressStore.Spot resumeSpot,
                                           String cachedTextHint) {
        this.mode = Mode.NATIVE_AUDIO;
        this.activeEngineLabel = book.source != null ? book.source.name() : "有声音频";
        this.currentSegments = List.of();
        this.currentSegmentIndex = 0;
        this.currentSegmentProgress = 0.0;
        this.currentSpokenText = audio.transcript().isBlank() ? currentChapterTitle : audio.transcript();
        this.currentParagraphIndex = -1;
        this.activeNativeTimeline = new double[0];

        try {
            byte[] rawBytes = audio.audioBytes();
            String fmtHint = audio.format();
            if (rawBytes.length == 0 && !audio.audioUrl().isEmpty()) {
                OnlineHttpClient.BinaryResponse resp = OnlineHttpClient.fetchBinary(
                        audio.audioUrl(), "GET", null, audio.headers(), 30_000, OnlineHttpClient.MAX_AUDIO_BYTES);
                rawBytes = resp.bytes();
                fmtHint = HttpTtsClient.resolveFormatHint(fmtHint, resp.contentType(), resp.url());
            }
            if (session != sessionSeq.get()) return false;

            AudioDecoder.DecodedPcm decoded = AudioDecoder.decode(rawBytes, fmtHint, audio.sampleRate(), audio.channels());
            float speed = TtsPrefs.speed();
            if (Math.abs(speed - 1.0f) >= 0.03f) {
                decoded = AudioDecoder.timeStretch(decoded, speed);
            }
            if (session != sessionSeq.get()) return false;

            // 构建正文时间轴，用于原生有声书（如番茄 AI 听书）实时高亮在读段落与自动翻页
            String syncText = audio.transcript();
            if (syncText.isBlank()) {
                syncText = tryLoadTextForSync(book, chapIdx, cachedTextHint);
            }
            if (!syncText.isBlank()) {
                List<TextSegmenter.Segment> segs = TextSegmenter.segment(currentChapterTitle, syncText);
                if (!segs.isEmpty()) {
                    this.currentSegments = segs;
                    this.activeNativeTimeline = TextSegmenter.buildTimelineFractions(segs);
                }
            }

            long totalDurMs = decoded.durationMs();
            long startPosMs = (resumeSpot != null && resumeSpot.isPresent() && resumeSpot.chapter() == chapIdx)
                    ? resumeSpot.resolveResumePositionMs(totalDurMs, RESUME_REWIND_MS)
                    : 0L;

            this.activeNativePcm = decoded;
            this.pcmPlayer.reset();
            this.state = paused.get() ? State.PAUSED : State.PLAYING;
            if (paused.get()) pcmPlayer.setPaused(true);
            if (totalDurMs > 0L) {
                updateNativeSpokenSegment((double) startPosMs / (double) totalDurMs);
            }

            // 若有同步文本且本地尚未缓存，一并落盘方便阅读页展示
            if (!audio.transcript().isBlank() && OnlineBook.loadChapter(book.dir(), book.source.sourceKey(), chapIdx) == null) {
                OnlineBook.saveChapter(book.dir(), book.source.sourceKey(), chapIdx, audio.transcript());
            }

            String bookKey = book.cacheKey();
            if (totalDurMs > 0L) {
                float initFrac = Math.max(0f, Math.min(1f, (float) ((double) startPosMs / (double) totalDurMs)));
                AudioProgressStore.save(bookKey, chapIdx, 0, startPosMs, totalDurMs, initFrac);
                lastProgressSavedAtMs = System.currentTimeMillis();
            }

            boolean done = pcmPlayer.playBlocking(decoded, startPosMs, TtsPrefs::volume,
                    () -> session != sessionSeq.get() || isSleepExpired(),
                    posMs -> {
                        if (totalDurMs > 0L) {
                            updateNativeSpokenSegment((double) posMs / (double) totalDurMs);
                        }
                        maybeSaveNativeProgress(bookKey, chapIdx, posMs, totalDurMs);
                    });
            long finalPos = pcmPlayer.positionMs();
            this.activeNativePcm = null;
            this.activeNativeTimeline = new double[0];
            if (isSleepExpired()) {
                if (totalDurMs > 0L && finalPos < totalDurMs - 1_500L) {
                    float f = Math.max(0f, Math.min(1f, (float) ((double) finalPos / (double) totalDurMs)));
                    AudioProgressStore.save(bookKey, chapIdx, 0, finalPos, totalDurMs, f);
                }
                finishBySleep(session);
                return false;
            }
            if (!done && totalDurMs > 0L && finalPos > 0L && finalPos < totalDurMs - 1_000L) {
                float f = Math.max(0f, Math.min(1f, (float) ((double) finalPos / (double) totalDurMs)));
                AudioProgressStore.save(bookKey, chapIdx, 0, finalPos, totalDurMs, f);
            }
            return done && session == sessionSeq.get();
        } catch (Throwable t) {
            this.activeNativePcm = null;
            this.activeNativeTimeline = new double[0];
            failSession(session, "有声音频播放失败: " + (t.getMessage() == null ? t.toString() : t.getMessage()));
            return false;
        }
    }

    private String tryLoadTextForSync(OnlineBook.Opened book, int chapIdx, String cachedTextHint) {
        if (cachedTextHint != null && !cachedTextHint.isBlank()) {
            return cachedTextHint;
        }
        try {
            Path dir = book.dir();
            String sourceKey = book.source != null ? book.source.sourceKey() : "";
            String cached = OnlineBook.loadChapter(dir, sourceKey, chapIdx);
            if (cached != null && !cached.isBlank()) {
                return cached;
            }
            if (book.source != null && !book.source.isAudioSource()) {
                String fetched = OnlineBook.fetchChapter(book.source, book.chapter(chapIdx));
                if (fetched != null && !fetched.isBlank()) {
                    OnlineBook.saveChapter(dir, sourceKey, chapIdx, fetched);
                    OfflineCacheManager.invalidateCount(book.cacheKey());
                    return fetched;
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private void updateNativeSpokenSegment(double fraction) {
        double[] timeline = activeNativeTimeline;
        List<TextSegmenter.Segment> segs = currentSegments;
        if (timeline.length == 0 || segs.isEmpty()) return;
        int idx = TextSegmenter.locateSegmentAtFraction(timeline, fraction);
        if (idx < 0 || idx >= segs.size()) return;
        double segProg = TextSegmenter.segmentProgressAtFraction(timeline, idx, fraction);
        if (idx != currentSegmentIndex || currentSpokenText.isEmpty()) {
            TextSegmenter.Segment seg = segs.get(idx);
            this.currentSegmentIndex = idx;
            this.currentSpokenText = seg.text();
            this.currentParagraphIndex = seg.paragraphIndex();
        }
        this.currentSegmentProgress = segProg;
    }

    private void maybeSaveNativeProgress(String bookKey, int chapIdx, long posMs, long totalDurMs) {
        if (totalDurMs <= 0L) return;
        long now = System.currentTimeMillis();
        if (now - lastProgressSavedAtMs < PROGRESS_SAVE_INTERVAL_MS) return;
        lastProgressSavedAtMs = now;
        float frac = Math.max(0f, Math.min(1f, (float) ((double) posMs / (double) totalDurMs)));
        AudioProgressStore.save(bookKey, chapIdx, 0, posMs, totalDurMs, frac);
    }

    private boolean playTtsChapter(long session, OnlineBook.Opened book, int chapIdx,
                                   String chapterText, int startSeg) {
        List<TextSegmenter.Segment> segments = TextSegmenter.segment(currentChapterTitle, chapterText);
        if (segments.isEmpty()) {
            failSession(session, "本章没有可朗读的文字内容");
            return false;
        }
        this.currentSegments = segments;
        String engineId = TtsPrefs.engineId();
        boolean useNarrator = TtsPrefs.ENGINE_NARRATOR.equals(engineId);
        this.mode = useNarrator ? Mode.TTS_NARRATOR : Mode.TTS_AUDIO;
        this.activeEngineLabel = describeConfiguredEngine();

        if (useNarrator && !SystemNarratorBackend.isAvailable()) {
            failSession(session, "系统 Narrator 不可用，请在语音设置中配置 HTTP TTS 或模组语音引擎");
            return false;
        }

        int idx = Math.max(0, Math.min(segments.size() - 1, startSeg));
        String bookKey = book.cacheKey();
        while (idx < segments.size() && session == sessionSeq.get()) {
            if (isSleepExpired()) {
                AudioProgressStore.save(bookKey, chapIdx, idx, 0L, 0L, 0f);
                finishBySleep(session);
                return false;
            }
            TextSegmenter.Segment seg = segments.get(idx);
            this.currentSegmentIndex = idx;
            this.currentSegmentProgress = 0.0;
            this.currentSpokenText = seg.text();
            this.currentParagraphIndex = seg.paragraphIndex();
            long now = System.currentTimeMillis();
            if (idx == startSeg || now - lastProgressSavedAtMs >= 2_000L) {
                lastProgressSavedAtMs = now;
                AudioProgressStore.save(bookKey, chapIdx, idx, 0L, 0L, 0f);
            }

            if (useNarrator) {
                if (!playNarratorSegment(session, seg)) return false;
            } else {
                // 预合成下一段（零延迟衔接）
                schedulePrefetch(session, engineId, segments, idx + 1);
                if (!playAudioTtsSegment(session, engineId, seg)) return false;
            }
            idx++;
        }
        return session == sessionSeq.get();
    }

    private boolean playNarratorSegment(long session, TextSegmenter.Segment seg) {
        while (paused.get() && session == sessionSeq.get()) {
            sleepQuietly(30L);
        }
        if (session != sessionSeq.get()) return false;

        this.state = State.PLAYING;
        float speed = TtsPrefs.speed();
        boolean ok = SystemNarratorBackend.say(seg.text(), true, TtsPrefs.volume());
        if (!ok) {
            failSession(session, "系统朗读输出失败，请检查系统语音或切换 HTTP TTS");
            return false;
        }
        long waitMs = TextSegmenter.estimateDurationMs(seg.text(), speed);
        long startMs = System.currentTimeMillis();
        long deadline = startMs + waitMs;
        this.currentSegmentProgress = 0.0;
        while (System.currentTimeMillis() < deadline) {
            if (session != sessionSeq.get()) {
                SystemNarratorBackend.clear();
                return false;
            }
            if (isSleepExpired()) {
                SystemNarratorBackend.clear();
                finishBySleep(session);
                return false;
            }
            if (paused.get()) {
                SystemNarratorBackend.clear();
                return false;
            }
            long elapsed = Math.max(0L, System.currentTimeMillis() - startMs);
            this.currentSegmentProgress = Math.max(0.0, Math.min(1.0, (double) elapsed / (double) Math.max(1L, waitMs)));
            sleepQuietly(40L);
        }
        this.currentSegmentProgress = 1.0;
        return session == sessionSeq.get();
    }

    private void schedulePrefetch(long session, String engineId, List<TextSegmenter.Segment> segments, int nextIdx) {
        if (nextIdx >= segments.size() || prefetchCache.containsKey(nextIdx)) return;
        String text = segments.get(nextIdx).text();
        float speed = TtsPrefs.speed();
        float vol = TtsPrefs.volume();
        Future<AudioDecoder.DecodedPcm> fut = prefetchExecutor.submit(() -> {
            if (session != sessionSeq.get()) return null;
            return synthesizeToPcm(engineId, text, speed, vol);
        });
        prefetchCache.put(nextIdx, fut);
    }

    private boolean playAudioTtsSegment(long session, String engineId, TextSegmenter.Segment seg) {
        AudioDecoder.DecodedPcm pcm;
        try {
            Future<AudioDecoder.DecodedPcm> cached = prefetchCache.remove(seg.index());
            if (cached != null) {
                this.state = paused.get() ? State.PAUSED : State.LOADING;
                pcm = cached.get();
            } else {
                this.state = paused.get() ? State.PAUSED : State.LOADING;
                pcm = synthesizeToPcm(engineId, seg.text(), TtsPrefs.speed(), TtsPrefs.volume());
            }
        } catch (Throwable t) {
            if (session != sessionSeq.get()) return false;
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            String msg = cause.getMessage() == null || cause.getMessage().isBlank() ? cause.toString() : cause.getMessage();
            failSession(session, "语音合成失败: " + msg);
            return false;
        }
        if (pcm == null || session != sessionSeq.get()) return false;

        try {
            this.pcmPlayer.reset();
            this.currentSegmentProgress = 0.0;
            this.state = paused.get() ? State.PAUSED : State.PLAYING;
            if (paused.get()) pcmPlayer.setPaused(true);
            long segDurMs = pcm.durationMs();
            boolean done = pcmPlayer.playBlocking(pcm, 0L, TtsPrefs::volume,
                    () -> session != sessionSeq.get() || isSleepExpired(),
                    posMs -> {
                        if (segDurMs > 0L) {
                            this.currentSegmentProgress = Math.max(0.0, Math.min(1.0, (double) posMs / (double) segDurMs));
                        }
                    });
            if (isSleepExpired()) {
                finishBySleep(session);
                return false;
            }
            return done && session == sessionSeq.get();
        } catch (IOException e) {
            failSession(session, "音频播放失败: " + e.getMessage());
            return false;
        }
    }

    private static AudioDecoder.DecodedPcm synthesizeToPcm(String engineId, String text,
                                                           float speed, float volume) throws IOException {
        ModTtsEngine.AudioClip clip;
        boolean needSoftwareSpeed = false;

        if (TtsPrefs.ENGINE_HTTP_OPENAI.equals(engineId)) {
            clip = HttpTtsClient.synthesizeOpenAi(text, speed);
        } else if (TtsPrefs.ENGINE_HTTP_TEMPLATE.equals(engineId)) {
            clip = HttpTtsClient.synthesizeTemplate(text, speed);
        } else if (ModTtsRegistry.isModEngineKey(engineId)) {
            ModTtsEngine mod = ModTtsRegistry.get(engineId);
            if (mod == null) {
                throw new IOException("模组语音引擎未注册或已卸载: " + engineId);
            }
            String voice = TtsPrefs.modVoiceId();
            if (voice.isEmpty() && !mod.voices().isEmpty()) {
                voice = mod.voices().get(0).id();
            }
            clip = mod.synthesize(text, new ModTtsEngine.Request(voice, speed, volume));
            if (clip == null || clip.data().length == 0) {
                throw new IOException("模组语音引擎返回空音频");
            }
            needSoftwareSpeed = !mod.supportsSpeed();
        } else {
            throw new IOException("未知的语音引擎: " + engineId);
        }

        AudioDecoder.DecodedPcm decoded = AudioDecoder.decode(
                clip.data(), clip.format(), clip.sampleRate(), clip.channels());
        if (needSoftwareSpeed && Math.abs(speed - 1.0f) >= 0.03f) {
            decoded = AudioDecoder.timeStretch(decoded, speed);
        }
        return decoded;
    }

    private String loadOrFetchChapterText(OnlineBook.Opened book, int chapIdx, String hint) {
        if (hint != null && !hint.isBlank()) return hint;
        Path dir = book.dir();
        String sourceKey = book.source.sourceKey();
        String cached = OnlineBook.loadChapter(dir, sourceKey, chapIdx);
        if (cached != null && !cached.isBlank()) return cached;
        try {
            String fetched = OnlineBook.fetchChapter(book.source, book.chapter(chapIdx));
            if (fetched != null && !fetched.isBlank()) {
                OnlineBook.saveChapter(dir, sourceKey, chapIdx, fetched);
                OfflineCacheManager.invalidateCount(book.cacheKey());
            }
            return fetched;
        } catch (IOException e) {
            OnlineReaderAddon.warn("听书拉取第 {} 章失败: {}", chapIdx + 1, e.toString());
            this.lastError = "加载章节失败: " + e.getMessage();
            return null;
        }
    }

    private void failSession(long session, String message) {
        if (session != sessionSeq.get()) return;
        this.lastError = message == null ? "听书发生未知错误" : message;
        this.state = State.ERROR;
        OnlineReaderAddon.warn("听书出错: {}", this.lastError);
    }

    private void finishBySleep(long session) {
        if (session != sessionSeq.get()) return;
        abandonSharedAudioFocus();
        pcmPlayer.cancel();
        SystemNarratorBackend.clear();
        clearPrefetchCache();
        this.state = State.STOPPED;
        this.mode = Mode.NONE;
        this.sleepMode = TtsPrefs.SLEEP_OFF;
        this.sleepDeadlineMs = 0L;
        this.currentSegmentProgress = 0.0;
        this.currentSpokenText = "";
        this.currentParagraphIndex = -1;
    }

    private static String resolveChapterTitle(OnlineBook.Opened book, int idx) {
        if (book == null || idx < 0 || idx >= book.chapterCount()) return "";
        String t = book.chapter(idx).title();
        return (t == null || t.isBlank()) ? ("第 " + (idx + 1) + " 章") : t;
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    /** 若已安装 mcphone-audio，向全局音频焦点管理器申请焦点（音乐开播时自动暂停听书）。 */
    private void requestSharedAudioFocus() {
        try {
            Class<?> api = Class.forName("com.mcphone.audio.api.McphoneAudioApi");
            Object mgr = api.getMethod("focus").invoke(null);
            mgr.getClass().getMethod("requestFocus", String.class, Runnable.class)
                    .invoke(mgr, AUDIO_FOCUS_OWNER, (Runnable) this::pause);
        } catch (Throwable ignored) {}
    }

    private void abandonSharedAudioFocus() {
        try {
            Class<?> api = Class.forName("com.mcphone.audio.api.McphoneAudioApi");
            Object mgr = api.getMethod("focus").invoke(null);
            mgr.getClass().getMethod("abandonFocus", String.class)
                    .invoke(mgr, AUDIO_FOCUS_OWNER);
        } catch (Throwable ignored) {}
    }

    /** 格式化毫秒为 {@code mm:ss}。 */
    public static String formatDuration(long ms) {
        if (ms <= 0L) return "00:00";
        long totalSec = ms / 1000L;
        long m = totalSec / 60L;
        long s = totalSec % 60L;
        return String.format(java.util.Locale.ROOT, "%02d:%02d", m, s);
    }
}
