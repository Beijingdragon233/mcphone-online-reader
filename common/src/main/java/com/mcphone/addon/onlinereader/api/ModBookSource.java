package com.mcphone.addon.onlinereader.api;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * 第三方 / 附属 Minecraft 模组书源扩展接口（loader-agnostic，Fabric / NeoForge 通用）。
 *
 * <h2>注册方式（二选一）</h2>
 * <ol>
 *   <li><b>代码显式注册</b>：在你的模组客户端或通用初始化阶段调用
 *       {@link ModBookSourceRegistry#register(ModBookSource)}；</li>
 *   <li><b>Java SPI 自动发现</b>：在附属模组资源目录放置
 *       {@code META-INF/services/com.mcphone.addon.onlinereader.api.ModBookSource}，
 *       每行写一个具备无参构造函数的实现类全限定名，阅读器首次加载书源库时会自动发现并注册。</li>
 * </ol>
 *
 * <h2>能力说明</h2>
 * 注册后的模组书源将自动融入阅读器的全部核心流程：
 * 书源管理（启用/停用开关、分组、异常诊断）、并发聚合搜索、发现书城榜单、
 * 书籍详情与目录、正文阅读、离线批量缓存、一键检查更新、换源对齐与书签。
 * 所有抓取方法均在后台 I/O 线程调用，允许安全执行阻塞网络或磁盘操作，切勿在其中直接操作 Minecraft 渲染线程对象。
 */
public interface ModBookSource {

    /**
     * 全球唯一的稳定书源 ID（建议采用 {@code "modid:source_name"} 形式，如 {@code "myaddon:opds"}）。
     * 用于生成内部 {@code sourceKey = "mod://" + id}、缓存目录隔离与持久化启用态，发布后请勿随意更改。
     */
    String id();

    /** 书源展示名称（显示在书源列表、搜索结果、发现书城与书架中）。 */
    String name();

    /** 书源分组名（支持逗号分隔多分组），用于搜索范围按组筛选；默认归入 {@code "Mod"} 分组。 */
    default String group() {
        return "Mod";
    }

    /** 书源说明或副标题（可选，显示在书源详情面板）。 */
    default String description() {
        return "";
    }

    /** 可选官网或服务主页 URL（若为合法 http/https 地址，点击「原站」按钮可在浏览器中打开）。 */
    default String homeUrl() {
        return "";
    }

    /** 首次发现该模组书源时是否默认启用（玩家之后可在书源页手动开关）。 */
    default boolean defaultEnabled() {
        return true;
    }

    /**
     * 按关键词分页搜索书籍（后台线程调用）。
     *
     * @param keyword   搜索关键词
     * @param pageIndex 页码（从 {@code 0} 开始）
     * @return 命中书籍列表，无结果返回空列表
     */
    List<BookEntry> search(String keyword, int pageIndex) throws IOException;

    /**
     * 拉取书籍详情与完整目录（后台线程调用）。
     *
     * @param bookUrl {@link BookEntry#bookUrl()} 返回的书籍标识或 URL
     */
    BookDetail fetchDetail(String bookUrl) throws IOException;

    /**
     * 拉取单章正文纯文本（后台线程调用；段落间使用 {@code \n} 分隔）。
     *
     * @param chapterUrl {@link ChapterEntry#chapterUrl()} 返回的章节标识或 URL
     */
    String fetchChapter(String chapterUrl) throws IOException;

    /** 可选：单独拉取书籍简介（书架手动刷新简介时调用）；默认直接返回空串以复用详情页简介。 */
    default String fetchIntro(String bookUrl) throws IOException {
        return "";
    }

    // ============================================================
    //  可选：原生有声书 / 音频章节能力
    // ============================================================

    /**
     * 该书源是否属于有声书源（类似 Legado {@code bookSourceType == 1}）。
     * <p>返回 {@code true} 时，书源列表与详情页会标注「有声」徽章，打开章节后可直接以听书模式播放。</p>
     * <p>即使普通文字书源返回 {@code false}，也仍可覆写 {@link #fetchChapterAudio(String)} 为文字书提供可选的官方/定制音频朗读流。</p>
     */
    default boolean isAudioSource() {
        return false;
    }

    /**
     * 可选：拉取单章原生音频资源（后台线程调用）。
     * <p>返回 {@code null} 表示该章节不提供原生音频，阅读器将自动回退至 TTS 语音合成朗读。</p>
     *
     * @param chapterUrl {@link ChapterEntry#chapterUrl()} 返回的章节标识或 URL
     */
    default AudioResource fetchChapterAudio(String chapterUrl) throws IOException {
        return null;
    }

    // ============================================================
    //  可选：发现 / 书城榜单能力
    // ============================================================

    /** 是否在「发现」书城页暴露榜单与分类。 */
    default boolean supportsExplore() {
        return false;
    }

    /** 返回发现页分类/榜单列表（后台线程调用）。 */
    default List<ExploreCategory> exploreCategories() throws IOException {
        return List.of();
    }

    /**
     * 按发现分类分页拉取书单（后台线程调用）。
     *
     * @param category  用户选中的分类
     * @param pageIndex 页码（从 {@code 0} 开始）
     */
    default List<BookEntry> explore(ExploreCategory category, int pageIndex) throws IOException {
        return List.of();
    }

    // ============================================================
    //  可选：账号登录 / 配置表单能力
    // ============================================================

    /** 是否在书源详情页展示「登录」入口。 */
    default boolean supportsLogin() {
        return false;
    }

    /** 是否已登录（用于展示「已登录」状态胶囊；默认由 {@code SourceAuthStore} 自动判断）。 */
    default boolean isLoggedIn() {
        return false;
    }

    /** 可选网页登录 URL（合法 http/https 地址；打开内置浏览器登录后自动同步会话 Cookie）。 */
    default String loginUrl() {
        return "";
    }

    /**
     * 可选登录配置表单 JSON（兼容 Legado {@code loginUi} 语法，如
     * {@code [{"name":"API地址","type":"text"},{"name":"Token","type":"password"}]}）。
     */
    default String loginUiJson() {
        return "";
    }

    /**
     * 当玩家在登录表单保存配置或退出登录时回调通知附属模组。
     *
     * @param loginInfo    表单键值映射（已持久化）
     * @param loginHeaders 登录请求头映射（含 Cookie / Token）
     */
    default void onLoginUpdated(Map<String, String> loginInfo, Map<String, String> loginHeaders) {}

    // ============================================================
    //  公开数据传输记录
    // ============================================================

    /** 搜索或发现书单中的一本书籍摘要。 */
    record BookEntry(
            String bookUrl,
            String title,
            String author,
            String intro,
            String coverUrl,
            String kind,
            String wordCount,
            String lastChapter
    ) {
        public BookEntry(String bookUrl, String title, String author, String intro, String coverUrl) {
            this(bookUrl, title, author, intro, coverUrl, "", "", "");
        }

        public BookEntry {
            bookUrl = bookUrl == null ? "" : bookUrl.trim();
            title = title == null ? "" : title.trim();
            author = author == null ? "" : author.trim();
            intro = intro == null ? "" : intro.trim();
            coverUrl = coverUrl == null ? "" : coverUrl.trim();
            kind = kind == null ? "" : kind.trim();
            wordCount = wordCount == null ? "" : wordCount.trim();
            lastChapter = lastChapter == null ? "" : lastChapter.trim();
        }
    }

    /** 发现页分类条目；{@code header == true} 表示仅作分组标题（不可点击抓取）。 */
    record ExploreCategory(String id, String title, boolean header) {
        public ExploreCategory {
            id = id == null ? "" : id.trim();
            title = title == null ? "" : title.trim();
            header = header || id.isEmpty();
        }

        public static ExploreCategory of(String id, String title) {
            return new ExploreCategory(id, title, false);
        }

        public static ExploreCategory header(String title) {
            return new ExploreCategory("", title, true);
        }
    }

    /** 书籍目录中的单个章节（可选携带所属分卷名 {@code volume}，空串表示未分卷）。 */
    record ChapterEntry(String title, String chapterUrl, String volume) {
        public ChapterEntry(String title, String chapterUrl) {
            this(title, chapterUrl, "");
        }

        public ChapterEntry {
            title = title == null ? "" : title.trim();
            chapterUrl = chapterUrl == null ? "" : chapterUrl.trim();
            volume = volume == null ? "" : volume.trim();
        }
    }

    /** 书籍详情与完整目录。 */
    record BookDetail(
            String bookUrl,
            String title,
            String author,
            String intro,
            String coverUrl,
            List<ChapterEntry> chapters
    ) {
        public BookDetail {
            bookUrl = bookUrl == null ? "" : bookUrl.trim();
            title = title == null ? "" : title.trim();
            author = author == null ? "" : author.trim();
            intro = intro == null ? "" : intro.trim();
            coverUrl = coverUrl == null ? "" : coverUrl.trim();
            chapters = chapters == null ? List.of() : List.copyOf(chapters);
        }
    }

    /**
     * 单章原生音频资源（供有声书源或文字书的原生听书流返回）。
     *
     * @param audioUrl   远程音频直链 URL（支持 WAV / OGG / MP3）；与 {@code audioBytes} 二选一
     * @param audioBytes 已拉取或本地合成的音频字节（支持 WAV / OGG / MP3 / 16-bit LE PCM）
     * @param format     格式提示（{@code "wav"} / {@code "ogg"} / {@code "mp3"} / {@code "pcm"}；空串时自动嗅探）
     * @param headers    抓取 {@code audioUrl} 所需附带的请求头（如 Referer / Cookie / Authorization）
     * @param transcript 可选同步文本/台词（若非空，阅读器正文页将一并展示）
     * @param sampleRate 仅 {@code format="pcm"} 时有效（如 24000 / 44100）
     * @param channels   仅 {@code format="pcm"} 时有效（1 单声道 / 2 立体声）
     */
    record AudioResource(
            String audioUrl,
            byte[] audioBytes,
            String format,
            Map<String, String> headers,
            String transcript,
            int sampleRate,
            int channels
    ) {
        public AudioResource {
            audioUrl = audioUrl == null ? "" : audioUrl.trim();
            audioBytes = audioBytes == null ? new byte[0] : audioBytes;
            format = format == null ? "" : format.trim().toLowerCase(java.util.Locale.ROOT);
            headers = headers == null ? Map.of() : Map.copyOf(headers);
            transcript = transcript == null ? "" : transcript;
            sampleRate = sampleRate <= 0 ? 24000 : sampleRate;
            channels = channels <= 0 ? 1 : channels;
        }

        public static AudioResource ofUrl(String audioUrl) {
            return new AudioResource(audioUrl, new byte[0], "", Map.of(), "", 24000, 1);
        }

        public static AudioResource ofUrl(String audioUrl, Map<String, String> headers) {
            return new AudioResource(audioUrl, new byte[0], "", headers, "", 24000, 1);
        }

        public static AudioResource ofBytes(byte[] bytes, String format) {
            return new AudioResource("", bytes, format, Map.of(), "", 24000, 1);
        }

        public static AudioResource ofPcm(byte[] pcm16Le, int sampleRate, int channels) {
            return new AudioResource("", pcm16Le, "pcm", Map.of(), "", sampleRate, channels);
        }

        public AudioResource withTranscript(String text) {
            return new AudioResource(audioUrl, audioBytes, format, headers, text, sampleRate, channels);
        }

        public boolean hasContent() {
            return !audioUrl.isEmpty() || audioBytes.length > 0;
        }
    }
}
