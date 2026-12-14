package com.mcphone.addon.onlinereader.client;

import com.mcphone.addon.onlinereader.api.ModTtsEngine;
import com.mcphone.addon.onlinereader.api.ModTtsRegistry;
import com.mcphone.addon.onlinereader.data.OnlineBook;
import com.mcphone.addon.onlinereader.data.audio.AudiobookPlayer;
import com.mcphone.addon.onlinereader.data.audio.TtsPrefs;
import com.mcphone.modernui.api.component.AeroTextField;
import com.mcphone.modernui.api.i18n.ModernI18n;
import com.mcphone.modernui.api.render.AeroGraphics;
import com.mcphone.modernui.api.theme.AeroPalette;
import com.mcphone.modernui.api.widget.AbstractModernWidget;
import com.mcphone.modernui.api.widget.ModernWidget;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * 听书控制与语音设置底部抽屉内容：
 * <ul>
 *   <li><b>播放控制页</b>：书籍/章节状态、当前朗读句/有声音频可拖拽进度条、播控按钮组（上/下章、上/下段、播放/暂停、停止）、
 *       倍速分段选择、音量调节、定时关闭（关 / 15 / 30 / 60 分 / 本章后）、自动连播开关；</li>
 *   <li><b>语音设置页</b>：在「系统朗读（离线）」「HTTP TTS (OpenAI)」「自定义 HTTP 模板」以及所有已注册的
 *       {@link ModTtsEngine} 之间切换，支持表单配置、模组音色选择与一键试听测试。</li>
 * </ul>
 */
final class AudiobookSheet extends AbstractModernWidget {

    private static final float[] SPEED_STEPS = {0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
    private static final int[] SLEEP_STEPS = {
            TtsPrefs.SLEEP_OFF, 15, 30, 60, TtsPrefs.SLEEP_AFTER_CHAPTER
    };
    private static final String[] FORMAT_STEPS = {"wav", "ogg", "mp3"};

    private final OnlineBook.Opened fallbackBook;
    private final int fallbackChapter;
    private final String fallbackChapterText;
    private final Consumer<String> toast;
    private final Runnable onDismiss;

    private boolean settingsMode;
    private boolean testingVoice;

    // 顶部模式切换
    private final Widgets.Btn modeToggleBtn;

    // 播放控制页按钮
    private final Widgets.IconBtn prevChapBtn;
    private final Widgets.IconBtn prevSegBtn;
    private final Widgets.Btn playPauseBtn;
    private final Widgets.IconBtn nextSegBtn;
    private final Widgets.IconBtn nextChapBtn;
    private final Widgets.IconBtn stopBtn;
    private final Widgets.SegPicker speedPicker;
    private final Widgets.IconBtn volDownBtn;
    private final Widgets.IconBtn volUpBtn;
    private final Widgets.SegPicker sleepPicker;

    // 进度条 / 音量条 / 开关热区
    private int progBarX, progBarY, progBarW, progBarH;
    private int volBarX, volBarY, volBarW, volBarH;
    private int autoNextRowY;
    private int preferNativeRowY;

    // 语音设置页控件
    private final Widgets.Btn engineCycleBtn;
    private final Widgets.Btn voiceCycleBtn;
    private final AeroTextField endpointField;
    private final AeroTextField apiKeyField;
    private final AeroTextField modelField;
    private final AeroTextField voiceField;
    private final AeroTextField templateBodyField;
    private final Widgets.SegPicker methodPicker;
    private final Widgets.SegPicker formatPicker;
    private final Widgets.Btn testVoiceBtn;
    private final Widgets.Btn saveSettingsBtn;

    private String draftEngineId;
    private String draftMethod;
    private String draftFormat;
    private String draftModVoiceId;

    AudiobookSheet(OnlineBook.Opened fallbackBook, int fallbackChapter, String fallbackChapterText,
                   Consumer<String> toast, Runnable onDismiss) {
        this.fallbackBook = fallbackBook;
        this.fallbackChapter = fallbackChapter;
        this.fallbackChapterText = fallbackChapterText;
        this.toast = toast;
        this.onDismiss = onDismiss;

        this.draftEngineId = TtsPrefs.engineId();
        this.draftMethod = TtsPrefs.httpMethod();
        this.draftFormat = TtsPrefs.httpFormat();
        this.draftModVoiceId = TtsPrefs.modVoiceId();

        this.modeToggleBtn = new Widgets.Btn(
                () -> settingsMode
                        ? tr("mcphoneonlinereader.audio.back_controls", "返回播控")
                        : tr("mcphoneonlinereader.audio.settings", "语音设置"),
                this::toggleSettingsMode
        ).style(Widgets.Btn.Style.TONAL).glyph(Glyph.SETTINGS).pad(4);

        this.prevChapBtn = new Widgets.IconBtn(Glyph.BACK, () -> AudiobookPlayer.get().prevChapter());
        this.prevSegBtn = new Widgets.IconBtn(Glyph.CHEV_L, () -> AudiobookPlayer.get().prevSegment());
        this.playPauseBtn = new Widgets.Btn(
                () -> AudiobookPlayer.get().snapshot().isPlaying()
                        ? tr("mcphoneonlinereader.audio.pause", "暂停")
                        : tr("mcphoneonlinereader.audio.play", "播放"),
                this::onPlayPauseClicked
        ).style(Widgets.Btn.Style.FILLED).pad(6);
        this.nextSegBtn = new Widgets.IconBtn(Glyph.CHEV_R, () -> AudiobookPlayer.get().nextSegment());
        this.nextChapBtn = new Widgets.IconBtn(Glyph.PLAY, () -> AudiobookPlayer.get().nextChapter());
        this.stopBtn = new Widgets.IconBtn(Glyph.STOP, () -> {
            AudiobookPlayer.get().stop();
            notifyToast(tr("mcphoneonlinereader.audio.stopped", "已停止听书"));
        });

        this.speedPicker = new Widgets.SegPicker(this::currentSpeedIndex, idx -> {
            float next = SPEED_STEPS[Math.max(0, Math.min(SPEED_STEPS.length - 1, idx))];
            TtsPrefs.setSpeed(next);
            AudiobookPlayer.get().applySettingsChange();
        });
        for (float s : SPEED_STEPS) {
            String label = s == 1.0f ? "1.0x" : (s == 2.0f ? "2.0x" : String.format(Locale.ROOT, "%.2gx", s));
            this.speedPicker.add(() -> label);
        }

        this.volDownBtn = new Widgets.IconBtn(Glyph.MINUS, () -> adjustVolume(-0.10f));
        this.volUpBtn = new Widgets.IconBtn(Glyph.PLUS, () -> adjustVolume(0.10f));

        this.sleepPicker = new Widgets.SegPicker(this::currentSleepIndex, idx -> {
            int mode = SLEEP_STEPS[Math.max(0, Math.min(SLEEP_STEPS.length - 1, idx))];
            AudiobookPlayer.get().setSleepTimer(mode);
            if (mode == TtsPrefs.SLEEP_OFF) {
                notifyToast(tr("mcphoneonlinereader.audio.sleep_off_toast", "已关闭定时停止"));
            } else if (mode == TtsPrefs.SLEEP_AFTER_CHAPTER) {
                notifyToast(tr("mcphoneonlinereader.audio.sleep_chap_toast", "播完本章后自动停止"));
            } else {
                notifyToast(tr("mcphoneonlinereader.audio.sleep_min_toast", "%s 分钟后自动停止", mode));
            }
        })
                .add(() -> tr("mcphoneonlinereader.audio.sleep_off", "关"))
                .add(() -> "15m")
                .add(() -> "30m")
                .add(() -> "60m")
                .add(() -> tr("mcphoneonlinereader.audio.sleep_chap", "本章"));

        // 语音设置控件
        this.engineCycleBtn = new Widgets.Btn(this::draftEngineDisplayName, this::cycleEngine)
                .style(Widgets.Btn.Style.TONAL).pad(5);
        this.voiceCycleBtn = new Widgets.Btn(this::draftModVoiceDisplayName, this::cycleModVoice)
                .style(Widgets.Btn.Style.TONAL).pad(5);

        this.endpointField = new AeroTextField(tr("mcphoneonlinereader.audio.endpoint_hint", "接口地址 URL"))
                .maxLength(240).clearable(true);
        this.endpointField.setText(TtsPrefs.httpEndpoint());

        this.apiKeyField = new AeroTextField(tr("mcphoneonlinereader.audio.apikey_hint", "API Key (可选)"))
                .maxLength(180).clearable(true);
        this.apiKeyField.setText(TtsPrefs.httpApiKey());

        this.modelField = new AeroTextField("Model").maxLength(64);
        this.modelField.setText(TtsPrefs.httpModel());

        this.voiceField = new AeroTextField("Voice").maxLength(64);
        this.voiceField.setText(TtsPrefs.httpVoice());

        this.templateBodyField = new AeroTextField("{\"text\":\"{{speakText}}\",...}").maxLength(360).clearable(true);
        this.templateBodyField.setText(TtsPrefs.httpTemplateBody());

        this.methodPicker = new Widgets.SegPicker(
                () -> "GET".equalsIgnoreCase(draftMethod) ? 1 : 0,
                idx -> draftMethod = idx == 1 ? "GET" : "POST"
        ).add(() -> "POST").add(() -> "GET");

        this.formatPicker = new Widgets.SegPicker(this::draftFormatIndex, idx -> {
            draftFormat = FORMAT_STEPS[Math.max(0, Math.min(FORMAT_STEPS.length - 1, idx))];
        }).add(() -> "WAV").add(() -> "OGG").add(() -> "MP3");

        this.testVoiceBtn = new Widgets.Btn(
                () -> testingVoice
                        ? tr("mcphoneonlinereader.audio.testing", "试听中…")
                        : tr("mcphoneonlinereader.audio.test_voice", "试听"),
                this::onTestVoiceClicked
        ).style(Widgets.Btn.Style.TONAL).glyph(Glyph.PLAY).pad(4);

        this.saveSettingsBtn = new Widgets.Btn(
                () -> tr("mcphoneonlinereader.audio.save", "保存"),
                this::saveSettingsAndReturn
        ).style(Widgets.Btn.Style.FILLED).glyph(Glyph.CHECK).pad(5);
    }

    private static String tr(String key, String fallback, Object... args) {
        return ModernI18n.tr(key, fallback, args);
    }

    private void notifyToast(String msg) {
        if (toast != null && msg != null && !msg.isBlank()) {
            toast.accept(msg);
        }
    }

    private void toggleSettingsMode() {
        settingsMode = !settingsMode;
        if (settingsMode) {
            draftEngineId = TtsPrefs.engineId();
            draftMethod = TtsPrefs.httpMethod();
            draftFormat = TtsPrefs.httpFormat();
            draftModVoiceId = TtsPrefs.modVoiceId();
            endpointField.setText(TtsPrefs.httpEndpoint());
            apiKeyField.setText(TtsPrefs.httpApiKey());
            modelField.setText(TtsPrefs.httpModel());
            voiceField.setText(TtsPrefs.httpVoice());
            templateBodyField.setText(TtsPrefs.httpTemplateBody());
        } else {
            unfocusAllFields();
        }
        if (width > 0 && height > 0) {
            layoutChildren();
        }
    }

    private void onPlayPauseClicked() {
        AudiobookPlayer player = AudiobookPlayer.get();
        AudiobookPlayer.Snapshot snap = player.snapshot();
        if (snap.state() == AudiobookPlayer.State.STOPPED || snap.state() == AudiobookPlayer.State.ERROR) {
            OnlineBook.Opened target = snap.book() != null ? snap.book() : fallbackBook;
            int chap = snap.book() != null ? snap.chapterIndex() : fallbackChapter;
            String textHint = (snap.book() == null) ? fallbackChapterText : null;
            if (target != null) {
                player.startOrResume(target, chap, textHint);
            } else {
                notifyToast(tr("mcphoneonlinereader.audio.no_book", "请先打开一本书再开始听书"));
            }
        } else {
            player.togglePause();
        }
    }

    private void adjustVolume(float delta) {
        TtsPrefs.setVolume(TtsPrefs.volume() + delta);
    }

    private int currentSpeedIndex() {
        float cur = TtsPrefs.speed();
        int best = 1;
        float bestDiff = Float.MAX_VALUE;
        for (int i = 0; i < SPEED_STEPS.length; i++) {
            float d = Math.abs(SPEED_STEPS[i] - cur);
            if (d < bestDiff) {
                bestDiff = d;
                best = i;
            }
        }
        return best;
    }

    private int currentSleepIndex() {
        int cur = AudiobookPlayer.get().snapshot().sleepMode();
        for (int i = 0; i < SLEEP_STEPS.length; i++) {
            if (SLEEP_STEPS[i] == cur) return i;
        }
        return 0;
    }

    private int draftFormatIndex() {
        for (int i = 0; i < FORMAT_STEPS.length; i++) {
            if (FORMAT_STEPS[i].equalsIgnoreCase(draftFormat)) return i;
        }
        return 0;
    }

    private List<String> availableEngineIds() {
        List<String> ids = new ArrayList<>();
        ids.add(TtsPrefs.ENGINE_NARRATOR);
        ids.add(TtsPrefs.ENGINE_HTTP_OPENAI);
        ids.add(TtsPrefs.ENGINE_HTTP_TEMPLATE);
        for (ModTtsEngine mod : ModTtsRegistry.all()) {
            ids.add(ModTtsRegistry.engineKeyOf(mod.id()));
        }
        return ids;
    }

    private void cycleEngine() {
        List<String> ids = availableEngineIds();
        int idx = ids.indexOf(draftEngineId);
        draftEngineId = ids.get((idx + 1) % ids.size());
        if (ModTtsRegistry.isModEngineKey(draftEngineId)) {
            ModTtsEngine mod = ModTtsRegistry.get(draftEngineId);
            if (mod != null && !mod.voices().isEmpty() && draftModVoiceId.isEmpty()) {
                draftModVoiceId = mod.voices().get(0).id();
            }
        }
        unfocusAllFields();
        if (width > 0 && height > 0) layoutChildren();
    }

    private void cycleModVoice() {
        ModTtsEngine mod = ModTtsRegistry.get(draftEngineId);
        if (mod == null || mod.voices().isEmpty()) return;
        List<ModTtsEngine.Voice> voices = mod.voices();
        int cur = 0;
        for (int i = 0; i < voices.size(); i++) {
            if (voices.get(i).id().equals(draftModVoiceId)) {
                cur = i;
                break;
            }
        }
        draftModVoiceId = voices.get((cur + 1) % voices.size()).id();
    }

    private String draftEngineDisplayName() {
        if (TtsPrefs.ENGINE_NARRATOR.equals(draftEngineId)) {
            return tr("mcphoneonlinereader.audio.engine_narrator", "系统朗读 (离线)");
        }
        if (TtsPrefs.ENGINE_HTTP_OPENAI.equals(draftEngineId)) {
            return tr("mcphoneonlinereader.audio.engine_openai", "HTTP TTS (OpenAI)");
        }
        if (TtsPrefs.ENGINE_HTTP_TEMPLATE.equals(draftEngineId)) {
            return tr("mcphoneonlinereader.audio.engine_template", "自定义 HTTP 模板");
        }
        ModTtsEngine mod = ModTtsRegistry.get(draftEngineId);
        if (mod != null) {
            return mod.name() + " (Mod)";
        }
        return draftEngineId;
    }

    private String draftModVoiceDisplayName() {
        ModTtsEngine mod = ModTtsRegistry.get(draftEngineId);
        if (mod == null || mod.voices().isEmpty()) {
            return tr("mcphoneonlinereader.audio.default_voice", "默认音色");
        }
        for (ModTtsEngine.Voice v : mod.voices()) {
            if (v.id().equals(draftModVoiceId)) return v.name();
        }
        return mod.voices().get(0).name();
    }

    private void persistDraftSettings() {
        TtsPrefs.setEngineId(draftEngineId);
        if (TtsPrefs.ENGINE_HTTP_OPENAI.equals(draftEngineId)) {
            TtsPrefs.updateHttpOpenAi(
                    endpointField.text(),
                    apiKeyField.text(),
                    modelField.text(),
                    voiceField.text(),
                    draftFormat
            );
        } else if (TtsPrefs.ENGINE_HTTP_TEMPLATE.equals(draftEngineId)) {
            TtsPrefs.updateHttpTemplate(
                    endpointField.text(),
                    draftMethod,
                    templateBodyField.text(),
                    voiceField.text(),
                    draftFormat
            );
            if (!apiKeyField.text().isBlank()) {
                TtsPrefs.updateHttpOpenAi(
                        endpointField.text(),
                        apiKeyField.text(),
                        TtsPrefs.httpModel(),
                        TtsPrefs.httpVoice(),
                        draftFormat
                );
            }
        } else if (ModTtsRegistry.isModEngineKey(draftEngineId)) {
            TtsPrefs.setModVoiceId(draftModVoiceId);
        }
    }

    private void saveSettingsAndReturn() {
        persistDraftSettings();
        AudiobookPlayer.get().applySettingsChange();
        notifyToast(tr("mcphoneonlinereader.audio.saved", "语音设置已保存"));
        settingsMode = false;
        unfocusAllFields();
        if (width > 0 && height > 0) layoutChildren();
    }

    private void onTestVoiceClicked() {
        if (testingVoice) return;
        persistDraftSettings();
        testingVoice = true;
        AudiobookPlayer.get().testCurrentEngine(err -> Minecraft.getInstance().execute(() -> {
            testingVoice = false;
            if (err == null) {
                notifyToast(tr("mcphoneonlinereader.audio.test_ok", "试听成功"));
            } else {
                notifyToast(tr("mcphoneonlinereader.audio.test_fail", "试听失败: %s", err));
            }
        }));
    }

    private void unfocusAllFields() {
        endpointField.onFocusChanged(false);
        apiKeyField.onFocusChanged(false);
        modelField.onFocusChanged(false);
        voiceField.onFocusChanged(false);
        templateBodyField.onFocusChanged(false);
    }

    @Override
    public int preferredHeight(int availableWidth) {
        if (!settingsMode) {
            // 标题 + 书籍/章节 + 摘要/进度条 + 播控按钮 + 语速 + 音量 + 定时 + 自动连播
            return 172;
        }
        if (TtsPrefs.ENGINE_HTTP_OPENAI.equals(draftEngineId)) return 176;
        if (TtsPrefs.ENGINE_HTTP_TEMPLATE.equals(draftEngineId)) return 176;
        return 136;
    }

    @Override
    public void layout(int x, int y, int width, int height) {
        super.layout(x, y, width, height);
        layoutChildren();
    }

    private void layoutChildren() {
        int mW = Math.min(Math.max(44, modeToggleBtn.prefW()), Math.max(44, width / 2));
        modeToggleBtn.layout(x + width - mW, y, mW, 14);

        if (!settingsMode) {
            layoutControlMode();
        } else {
            layoutSettingsMode();
        }
    }

    private void layoutControlMode() {
        int cy = y + 18;
        // 书籍/章节(20) + 摘要(20) + 进度条(14)
        progBarX = x;
        progBarY = cy + 40;
        progBarW = Math.max(20, width);
        progBarH = 10;

        // 播控行
        int transY = progBarY + 14;
        int iconS = Widgets.IconBtn.SIZE;
        int gap = 3;
        int playW = Math.max(36, Math.min(60, width - iconS * 5 - gap * 5));
        int totalW = iconS * 5 + playW + gap * 5;
        int sx = x + Math.max(0, (width - totalW) / 2);
        prevChapBtn.layout(sx, transY, iconS, iconS);
        sx += iconS + gap;
        prevSegBtn.layout(sx, transY, iconS, iconS);
        sx += iconS + gap;
        playPauseBtn.glyph(AudiobookPlayer.get().snapshot().isPlaying() ? Glyph.PAUSE : Glyph.PLAY);
        playPauseBtn.layout(sx, transY, playW, iconS);
        sx += playW + gap;
        nextSegBtn.layout(sx, transY, iconS, iconS);
        sx += iconS + gap;
        nextChapBtn.layout(sx, transY, iconS, iconS);
        sx += iconS + gap;
        stopBtn.layout(sx, transY, iconS, iconS);

        // 语速行
        int speedY = transY + iconS + 6;
        int labelW = 24;
        speedPicker.layout(x + labelW, speedY, Math.max(30, width - labelW), Widgets.SegPicker.H);

        // 音量行
        int volY = speedY + Widgets.SegPicker.H + 5;
        volDownBtn.layout(x + labelW, volY, 14, 14);
        volUpBtn.layout(x + width - 14, volY, 14, 14);
        volBarX = volDownBtn.x() + 17;
        volBarY = volY;
        volBarW = Math.max(16, volUpBtn.x() - volBarX - 3);
        volBarH = 14;

        // 定时关闭行
        int sleepY = volY + 18;
        sleepPicker.layout(x + labelW, sleepY, Math.max(30, width - labelW), Widgets.SegPicker.H);

        // 自动连播行
        autoNextRowY = sleepY + Widgets.SegPicker.H + 6;
    }

    private void layoutSettingsMode() {
        int cy = y + 18;
        int labelW = 28;
        engineCycleBtn.layout(x + labelW, cy, Math.max(40, width - labelW), 15);
        cy += 19;

        if (TtsPrefs.ENGINE_HTTP_OPENAI.equals(draftEngineId)) {
            endpointField.layout(x, cy, width, 16);
            cy += 19;
            apiKeyField.layout(x, cy, width, 16);
            cy += 19;
            int half = Math.max(20, (width - 4) / 2);
            modelField.layout(x, cy, half, 16);
            voiceField.layout(x + half + 4, cy, width - half - 4, 16);
            cy += 19;
            formatPicker.layout(x + labelW, cy, Math.max(40, width - labelW), Widgets.SegPicker.H);
            cy += Widgets.SegPicker.H + 6;
        } else if (TtsPrefs.ENGINE_HTTP_TEMPLATE.equals(draftEngineId)) {
            endpointField.layout(x, cy, width, 16);
            cy += 19;
            int half = Math.max(28, (width - 4) / 2);
            methodPicker.layout(x, cy, half, Widgets.SegPicker.H);
            formatPicker.layout(x + half + 4, cy, width - half - 4, Widgets.SegPicker.H);
            cy += Widgets.SegPicker.H + 4;
            templateBodyField.layout(x, cy, width, 16);
            cy += 19;
            apiKeyField.layout(x, cy, width, 16);
            cy += 19;
        } else if (ModTtsRegistry.isModEngineKey(draftEngineId)) {
            ModTtsEngine mod = ModTtsRegistry.get(draftEngineId);
            cy += 16; // 描述区
            if (mod != null && !mod.voices().isEmpty()) {
                voiceCycleBtn.layout(x + labelW, cy, Math.max(40, width - labelW), 15);
                cy += 20;
            }
        } else {
            // 系统 Narrator 说明区
            cy += 34;
        }

        preferNativeRowY = cy;
        cy += 18;

        int halfBtn = Math.max(28, (width - 4) / 2);
        testVoiceBtn.layout(x, cy, halfBtn, Widgets.BTN_H);
        saveSettingsBtn.layout(x + halfBtn + 4, cy, width - halfBtn - 4, Widgets.BTN_H);
    }

    @Override
    public void render(AeroGraphics g) {
        if (!visible || width <= 8 || height <= 8) return;
        AeroPalette p = g.palette();
        layoutChildren();

        // 顶行：标题 + 切换按钮
        String heading = settingsMode
                ? tr("mcphoneonlinereader.audio.settings", "语音设置")
                : tr("mcphoneonlinereader.audio.title", "听书播放");
        Ui.bold(g, heading, x, y + 3, p.textPrimary());
        modeToggleBtn.render(g);

        if (!settingsMode) {
            renderControlMode(g, p);
        } else {
            renderSettingsMode(g, p);
        }
    }

    private void renderControlMode(AeroGraphics g, AeroPalette p) {
        AudiobookPlayer.Snapshot snap = AudiobookPlayer.get().snapshot();
        int cy = y + 18;

        String title = !snap.bookTitle().isEmpty()
                ? snap.bookTitle()
                : (fallbackBook != null ? fallbackBook.title : tr("mcphoneonlinereader.audio.idle", "未在播放"));
        String chap = !snap.chapterTitle().isEmpty()
                ? snap.chapterTitle()
                : (fallbackBook != null && fallbackChapter >= 0 && fallbackChapter < fallbackBook.chapterCount()
                ? fallbackBook.chapter(fallbackChapter).title() : "");

        String badge = snap.mode() == AudiobookPlayer.Mode.NATIVE_AUDIO
                ? tr("mcphoneonlinereader.audio.mode_native", "有声")
                : AudiobookPlayer.describeConfiguredEngine();
        int badgeW = Math.min(width / 2, Ui.tw(badge) + 8);
        g.fillRounded(x + width - badgeW, cy, badgeW, 11, 5, Ui.tonal(p));
        Ui.textCenter(g, Ui.fit(g, badge, badgeW - 6), x + width - badgeW / 2, cy + 1, p.accentColor());
        Ui.bold(g, Ui.fit(g, title, Math.max(16, width - badgeW - 4)), x, cy + 1, p.textPrimary());
        cy += 11;
        Ui.text(g, Ui.fit(g, chap, width), x, cy, p.textSecondary());
        cy += 11;

        // 状态 / 当前朗读句 / 错误提示
        if (snap.state() == AudiobookPlayer.State.ERROR && !snap.errorMessage().isBlank()) {
            g.fillRounded(x, cy, width, 16, 4, Ui.dangerBg(p));
            Ui.text(g, Ui.fit(g, snap.errorMessage(), width - 6), x + 3, cy + 4, Ui.danger(p));
        } else {
            String excerpt;
            if (snap.state() == AudiobookPlayer.State.LOADING) {
                excerpt = tr("mcphoneonlinereader.audio.loading", "正在加载/合成语音…");
            } else if (!snap.currentText().isBlank()) {
                excerpt = snap.currentText();
            } else {
                excerpt = tr("mcphoneonlinereader.audio.ready_hint", "点按播放开始后台听书，关闭手机后可继续播放");
            }
            g.fillRounded(x, cy, width, 16, 4, Ui.surface(p));
            Ui.text(g, Ui.fit(g, excerpt, width - 6), x + 3, cy + 4,
                    snap.isPlaying() ? p.accentColor() : p.textSecondary());
        }

        // 进度条（原生音频显示 mm:ss 可拖拽；TTS 显示第 i/N 段）
        float frac = 0f;
        String leftLbl;
        String rightLbl;
        if (snap.mode() == AudiobookPlayer.Mode.NATIVE_AUDIO && snap.durationMs() > 0) {
            frac = Ui.clamp01(snap.positionMs() / (float) snap.durationMs());
            leftLbl = AudiobookPlayer.formatDuration(snap.positionMs());
            rightLbl = AudiobookPlayer.formatDuration(snap.durationMs());
        } else if (snap.totalSegments() > 0) {
            frac = Ui.clamp01((snap.segmentIndex() + 1f) / snap.totalSegments());
            leftLbl = tr("mcphoneonlinereader.audio.segment_pos", "第 %s/%s 段",
                    snap.segmentIndex() + 1, snap.totalSegments());
            rightLbl = snap.totalChapters() > 0
                    ? ((snap.chapterIndex() + 1) + "/" + snap.totalChapters()) : "";
        } else {
            leftLbl = snap.state() == AudiobookPlayer.State.PAUSED
                    ? tr("mcphoneonlinereader.audio.paused", "已暂停")
                    : tr("mcphoneonlinereader.audio.stopped_short", "就绪");
            rightLbl = "";
        }
        Ui.progress(g, progBarX, progBarY, progBarW, 3, frac, p.accentColor(), Ui.track(p));
        Ui.text(g, leftLbl, progBarX, progBarY + 4, p.textSecondary());
        if (!rightLbl.isEmpty()) {
            Ui.text(g, rightLbl, progBarX + progBarW - Ui.tw(rightLbl), progBarY + 4, p.textSecondary());
        }

        // 播控按钮
        prevChapBtn.render(g);
        prevSegBtn.render(g);
        playPauseBtn.render(g);
        nextSegBtn.render(g);
        nextChapBtn.render(g);
        stopBtn.render(g);

        // 语速
        Ui.text(g, tr("mcphoneonlinereader.audio.speed", "语速"), x, speedPicker.y() + 3, p.textSecondary());
        speedPicker.render(g);

        // 音量
        Ui.text(g, tr("mcphoneonlinereader.audio.volume", "音量"), x, volDownBtn.y() + 3, p.textSecondary());
        volDownBtn.render(g);
        float vol = TtsPrefs.volume();
        int barY = volBarY + (volBarH - 4) / 2;
        Ui.progress(g, volBarX, barY, Math.max(8, volBarW - 22), 4, vol, p.accentColor(), Ui.track(p));
        String pct = Math.round(vol * 100f) + "%";
        Ui.text(g, pct, volBarX + volBarW - Ui.tw(pct), volBarY + 3, p.textSecondary());
        volUpBtn.render(g);

        // 定时关闭
        String sleepLbl = tr("mcphoneonlinereader.audio.sleep", "定时");
        if (snap.sleepMode() > 0 && snap.sleepRemainingMs() > 0) {
            sleepLbl = AudiobookPlayer.formatDuration(snap.sleepRemainingMs());
        }
        Ui.text(g, Ui.fit(g, sleepLbl, 23), x, sleepPicker.y() + 3,
                snap.sleepMode() != TtsPrefs.SLEEP_OFF ? p.accentColor() : p.textSecondary());
        sleepPicker.render(g);

        // 自动连播开关
        boolean autoNext = TtsPrefs.isAutoNextChapter();
        boolean hov = g.hovered(x, autoNextRowY, width, 14);
        if (hov) g.fillRounded(x - 2, autoNextRowY, width + 4, 14, 4, Ui.hover(p));
        Ui.text(g, tr("mcphoneonlinereader.audio.auto_next", "播完自动切下一章"), x, autoNextRowY + 3, p.textPrimary());
        Ui.miniSwitch(g, x + width - 19, autoNextRowY + 2, autoNext, p);
    }

    private void renderSettingsMode(AeroGraphics g, AeroPalette p) {
        int cy = y + 18;
        Ui.text(g, tr("mcphoneonlinereader.audio.engine", "引擎"), x, cy + 3, p.textSecondary());
        engineCycleBtn.render(g);
        cy += 19;

        if (TtsPrefs.ENGINE_HTTP_OPENAI.equals(draftEngineId)) {
            endpointField.render(g);
            apiKeyField.render(g);
            modelField.render(g);
            voiceField.render(g);
            Ui.text(g, tr("mcphoneonlinereader.audio.format", "格式"), x, formatPicker.y() + 3, p.textSecondary());
            formatPicker.render(g);
        } else if (TtsPrefs.ENGINE_HTTP_TEMPLATE.equals(draftEngineId)) {
            endpointField.render(g);
            methodPicker.render(g);
            formatPicker.render(g);
            templateBodyField.render(g);
            apiKeyField.render(g);
        } else if (ModTtsRegistry.isModEngineKey(draftEngineId)) {
            ModTtsEngine mod = ModTtsRegistry.get(draftEngineId);
            String desc = (mod != null && !mod.description().isBlank())
                    ? mod.description()
                    : tr("mcphoneonlinereader.audio.mod_engine_desc", "第三方模组提供的语音合成引擎");
            Ui.text(g, Ui.fit(g, desc, width), x, cy + 2, p.textSecondary());
            if (mod != null && !mod.voices().isEmpty()) {
                Ui.text(g, tr("mcphoneonlinereader.audio.voice", "音色"), x, voiceCycleBtn.y() + 3, p.textSecondary());
                voiceCycleBtn.render(g);
            }
        } else {
            boolean avail = com.mcphone.addon.onlinereader.data.audio.SystemNarratorBackend.isAvailable();
            String status = avail
                    ? tr("mcphoneonlinereader.audio.narrator_ok", "系统朗读已就绪（离线零配置）")
                    : tr("mcphoneonlinereader.audio.narrator_no", "未检测到系统 Narrator 语音服务");
            Ui.text(g, Ui.fit(g, status, width), x, cy + 2, avail ? p.accentColor() : Ui.danger(p));
            String tip = tr("mcphoneonlinereader.audio.narrator_tip", "如需自然 AI 人声，可点击上方切换 HTTP TTS 或模组引擎");
            int ty = cy + 13;
            for (String line : Ui.wrap(tip, width, 2)) {
                Ui.text(g, line, x, ty, p.textSecondary());
                ty += 10;
            }
        }

        // 优先使用书源自带原生音频开关
        boolean prefNative = TtsPrefs.isPreferNativeAudio();
        boolean hov = g.hovered(x, preferNativeRowY, width, 14);
        if (hov) g.fillRounded(x - 2, preferNativeRowY, width + 4, 14, 4, Ui.hover(p));
        Ui.text(g, Ui.fit(g, tr("mcphoneonlinereader.audio.prefer_native", "优先播放书源原生有声流"), Math.max(20, width - 24)),
                x, preferNativeRowY + 3, p.textPrimary());
        Ui.miniSwitch(g, x + width - 19, preferNativeRowY + 2, prefNative, p);

        testVoiceBtn.render(g);
        saveSettingsBtn.render(g);
    }

    @Override
    public void tick() {
        if (settingsMode) {
            endpointField.tick();
            apiKeyField.tick();
            modelField.tick();
            voiceField.tick();
            templateBodyField.tick();
        }
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (!visible || !enabled || button != ModernWidget.BUTTON_LEFT) return false;
        if (modeToggleBtn.contains(mx, my) && modeToggleBtn.mouseClicked(mx, my, button)) return true;

        if (!settingsMode) {
            // 原生有声章节进度条点击定位
            AudiobookPlayer.Snapshot snap = AudiobookPlayer.get().snapshot();
            if (snap.mode() == AudiobookPlayer.Mode.NATIVE_AUDIO && snap.durationMs() > 0
                    && mx >= progBarX && mx <= progBarX + progBarW
                    && my >= progBarY - 3 && my <= progBarY + progBarH) {
                float frac = Ui.clamp01((float) ((mx - progBarX) / Math.max(1.0, progBarW)));
                AudiobookPlayer.get().seekAudioFraction(frac);
                return true;
            }
            if (prevChapBtn.contains(mx, my) && prevChapBtn.mouseClicked(mx, my, button)) return true;
            if (prevSegBtn.contains(mx, my) && prevSegBtn.mouseClicked(mx, my, button)) return true;
            if (playPauseBtn.contains(mx, my) && playPauseBtn.mouseClicked(mx, my, button)) return true;
            if (nextSegBtn.contains(mx, my) && nextSegBtn.mouseClicked(mx, my, button)) return true;
            if (nextChapBtn.contains(mx, my) && nextChapBtn.mouseClicked(mx, my, button)) return true;
            if (stopBtn.contains(mx, my) && stopBtn.mouseClicked(mx, my, button)) return true;
            if (speedPicker.mouseClicked(mx, my, button)) return true;
            if (volDownBtn.contains(mx, my) && volDownBtn.mouseClicked(mx, my, button)) return true;
            if (volUpBtn.contains(mx, my) && volUpBtn.mouseClicked(mx, my, button)) return true;
            int barW = Math.max(8, volBarW - 22);
            if (mx >= volBarX && mx <= volBarX + barW && my >= volBarY && my <= volBarY + volBarH) {
                TtsPrefs.setVolume(Ui.clamp01((float) ((mx - volBarX) / Math.max(1.0, barW))));
                return true;
            }
            if (sleepPicker.mouseClicked(mx, my, button)) return true;
            if (mx >= x && mx <= x + width && my >= autoNextRowY && my < autoNextRowY + 14) {
                TtsPrefs.setAutoNextChapter(!TtsPrefs.isAutoNextChapter());
                return true;
            }
            return false;
        }

        // 设置模式
        if (engineCycleBtn.contains(mx, my) && engineCycleBtn.mouseClicked(mx, my, button)) return true;
        if (testVoiceBtn.contains(mx, my) && testVoiceBtn.mouseClicked(mx, my, button)) return true;
        if (saveSettingsBtn.contains(mx, my) && saveSettingsBtn.mouseClicked(mx, my, button)) return true;
        if (mx >= x && mx <= x + width && my >= preferNativeRowY && my < preferNativeRowY + 14) {
            TtsPrefs.setPreferNativeAudio(!TtsPrefs.isPreferNativeAudio());
            return true;
        }

        if (TtsPrefs.ENGINE_HTTP_OPENAI.equals(draftEngineId)) {
            if (formatPicker.mouseClicked(mx, my, button)) return true;
            if (clickOnlyField(endpointField, mx, my, button)) return true;
            if (clickOnlyField(apiKeyField, mx, my, button)) return true;
            if (clickOnlyField(modelField, mx, my, button)) return true;
            if (clickOnlyField(voiceField, mx, my, button)) return true;
        } else if (TtsPrefs.ENGINE_HTTP_TEMPLATE.equals(draftEngineId)) {
            if (methodPicker.mouseClicked(mx, my, button)) return true;
            if (formatPicker.mouseClicked(mx, my, button)) return true;
            if (clickOnlyField(endpointField, mx, my, button)) return true;
            if (clickOnlyField(templateBodyField, mx, my, button)) return true;
            if (clickOnlyField(apiKeyField, mx, my, button)) return true;
        } else if (ModTtsRegistry.isModEngineKey(draftEngineId)) {
            if (voiceCycleBtn.contains(mx, my) && voiceCycleBtn.mouseClicked(mx, my, button)) return true;
        }
        unfocusAllFields();
        return false;
    }

    private boolean clickOnlyField(AeroTextField target, double mx, double my, int button) {
        if (!target.contains(mx, my)) return false;
        unfocusAllFields();
        return TabPage.clickField(target, mx, my, button);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        boolean r = modeToggleBtn.mouseReleased(mx, my, button);
        if (!settingsMode) {
            r |= prevChapBtn.mouseReleased(mx, my, button);
            r |= prevSegBtn.mouseReleased(mx, my, button);
            r |= playPauseBtn.mouseReleased(mx, my, button);
            r |= nextSegBtn.mouseReleased(mx, my, button);
            r |= nextChapBtn.mouseReleased(mx, my, button);
            r |= stopBtn.mouseReleased(mx, my, button);
            r |= volDownBtn.mouseReleased(mx, my, button);
            r |= volUpBtn.mouseReleased(mx, my, button);
        } else {
            r |= engineCycleBtn.mouseReleased(mx, my, button);
            r |= voiceCycleBtn.mouseReleased(mx, my, button);
            r |= testVoiceBtn.mouseReleased(mx, my, button);
            r |= saveSettingsBtn.mouseReleased(mx, my, button);
        }
        return r;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (!settingsMode) return false;
        if (endpointField.capturesKeyboard()) return endpointField.keyPressed(keyCode, scanCode, modifiers);
        if (apiKeyField.capturesKeyboard()) return apiKeyField.keyPressed(keyCode, scanCode, modifiers);
        if (modelField.capturesKeyboard()) return modelField.keyPressed(keyCode, scanCode, modifiers);
        if (voiceField.capturesKeyboard()) return voiceField.keyPressed(keyCode, scanCode, modifiers);
        if (templateBodyField.capturesKeyboard()) return templateBodyField.keyPressed(keyCode, scanCode, modifiers);
        return false;
    }

    @Override
    public boolean charTyped(int codePoint, int modifiers) {
        if (!settingsMode) return false;
        if (endpointField.capturesKeyboard()) return endpointField.charTyped(codePoint, modifiers);
        if (apiKeyField.capturesKeyboard()) return apiKeyField.charTyped(codePoint, modifiers);
        if (modelField.capturesKeyboard()) return modelField.charTyped(codePoint, modifiers);
        if (voiceField.capturesKeyboard()) return voiceField.charTyped(codePoint, modifiers);
        if (templateBodyField.capturesKeyboard()) return templateBodyField.charTyped(codePoint, modifiers);
        return false;
    }

    @Override
    public boolean capturesKeyboard() {
        return settingsMode && (endpointField.capturesKeyboard()
                || apiKeyField.capturesKeyboard()
                || modelField.capturesKeyboard()
                || voiceField.capturesKeyboard()
                || templateBodyField.capturesKeyboard());
    }

    @Override
    public void onInputCancelled() {
        unfocusAllFields();
        modeToggleBtn.onInputCancelled();
        prevChapBtn.onInputCancelled();
        prevSegBtn.onInputCancelled();
        playPauseBtn.onInputCancelled();
        nextSegBtn.onInputCancelled();
        nextChapBtn.onInputCancelled();
        stopBtn.onInputCancelled();
        volDownBtn.onInputCancelled();
        volUpBtn.onInputCancelled();
        engineCycleBtn.onInputCancelled();
        voiceCycleBtn.onInputCancelled();
        testVoiceBtn.onInputCancelled();
        saveSettingsBtn.onInputCancelled();
    }
}
