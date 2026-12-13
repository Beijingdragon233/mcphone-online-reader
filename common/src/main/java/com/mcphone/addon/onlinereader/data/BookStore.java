package com.mcphone.addon.onlinereader.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcphone.addon.onlinereader.OnlineReaderAddon;
import com.mcphone.addon.onlinereader.data.rule.LegadoSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class BookStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public record BookMeta(String detailUrl, String title, String coverUrl,
                           String author, String activeSourceKey, List<BookOrigin> origins,
                           String intro) {
        public BookMeta(String detailUrl, String title, String coverUrl) {
            this(detailUrl, title, coverUrl, "", "", List.of(), "");
        }

        public BookMeta(String detailUrl, String title, String coverUrl,
                        String author, String activeSourceKey, List<BookOrigin> origins) {
            this(detailUrl, title, coverUrl, author, activeSourceKey, origins, "");
        }

        public BookMeta {
            detailUrl = detailUrl == null ? "" : detailUrl;
            title = title == null ? "" : title;
            coverUrl = coverUrl == null ? "" : coverUrl;
            author = author == null ? "" : author;
            activeSourceKey = activeSourceKey == null ? "" : activeSourceKey;
            origins = origins == null ? List.of() : List.copyOf(origins);
            intro = intro == null ? "" : intro.trim();
        }
    }

    public record CachedBook(String title, String detailUrl, String cacheKey,
                             Path dir, LegadoSource source, List<OnlineBook.Chapter> chapters,
                             String coverUrl, String author, List<BookOrigin> origins,
                             String intro) {
        public CachedBook(String title, String detailUrl, String cacheKey,
                          Path dir, LegadoSource source, List<OnlineBook.Chapter> chapters) {
            this(title, detailUrl, cacheKey, dir, source, chapters, "", "", List.of(), "");
        }

        public CachedBook(String title, String detailUrl, String cacheKey,
                          Path dir, LegadoSource source, List<OnlineBook.Chapter> chapters,
                          String coverUrl) {
            this(title, detailUrl, cacheKey, dir, source, chapters, coverUrl, "", List.of(), "");
        }

        public CachedBook(String title, String detailUrl, String cacheKey,
                          Path dir, LegadoSource source, List<OnlineBook.Chapter> chapters,
                          String coverUrl, String author, List<BookOrigin> origins) {
            this(title, detailUrl, cacheKey, dir, source, chapters, coverUrl, author, origins, "");
        }

        public CachedBook {
            coverUrl = coverUrl == null ? "" : coverUrl;
            author = author == null ? "" : author;
            origins = origins == null ? List.of() : List.copyOf(origins);
            intro = intro == null ? "" : intro.trim();
        }

        public CachedBook withIntro(String newIntro) {
            return new CachedBook(title, detailUrl, cacheKey, dir, source, chapters,
                    coverUrl, author, origins, newIntro);
        }

        public int originCount() {
            return Math.max(1, origins.size());
        }
    }

    private BookStore() {}

    /** 根据书籍缓存目录计算稳定 cacheKey（{@code <parent>-<dirName>}，与 ProgressStore 对齐）。 */
    public static String cacheKeyOf(Path dir) {
        if (dir == null) return "";
        Path parent = dir.getParent();
        String p = parent == null || parent.getFileName() == null ? "book" : parent.getFileName().toString();
        String n = dir.getFileName() == null ? "0" : dir.getFileName().toString();
        return p + "-" + n;
    }

    public static List<CachedBook> list() {
        return list(AppPaths.books());
    }

    /**
     * 扫描书籍缓存根目录并自动合并重复书籍（按 {@link BookIdentity#sameBook} 判定）：
     * 同书只返回一条统一 {@link CachedBook}，保留阅读进度最高的主目录，合并全部唯一 {@link BookOrigin}、
     * 最佳作者与封面，并迁移重复目录里的已缓存章节后清理重复目录。
     */
    public static List<CachedBook> list(Path root) {
        List<ScannedEntry> scanned = new ArrayList<>();
        if (root == null || !Files.isDirectory(root)) return List.of();

        try (var sourceDirs = Files.list(root)) {
            for (Path sourceDir : sourceDirs.filter(Files::isDirectory).toList()) {
                try (var bookDirs = Files.list(sourceDir)) {
                    for (Path bookDir : bookDirs.filter(Files::isDirectory).toList()) {
                        List<OnlineBook.Chapter> chapters = OnlineBook.loadToc(bookDir);
                        if (chapters.isEmpty()) continue;

                        String cacheKey = cacheKeyOf(bookDir);
                        BookMeta meta = loadMeta(bookDir);
                        String detailUrl = meta.detailUrl();
                        String title = meta.title().isBlank() ? firstChapterTitle(chapters) : meta.title();
                        String coverUrl = meta.coverUrl();
                        String author = BookIdentity.cleanDisplayAuthor(meta.author());

                        LegadoSource source = resolveActiveSource(bookDir, cacheKey, meta.activeSourceKey());
                        String activeKey = !meta.activeSourceKey().isBlank()
                                ? meta.activeSourceKey()
                                : (isPlaceholder(source) ? "" : source.sourceKey());

                        List<BookOrigin> origins = meta.origins();
                        if (!activeKey.isBlank() && !detailUrl.isBlank()) {
                            BookOrigin activeOrigin = new BookOrigin(activeKey, source.name(), detailUrl, coverUrl);
                            origins = BookOrigin.mergeDistinct(List.of(activeOrigin), origins);
                        }

                        ProgressStore.Spot spot = ProgressStore.get(cacheKey);
                        scanned.add(new ScannedEntry(
                                title, detailUrl, cacheKey, bookDir, source, chapters,
                                coverUrl, author, activeKey, origins, meta.intro(), spot));
                    }
                }
            }
        } catch (Exception error) {
            OnlineReaderAddon.warn("扫描在线书架失败: {}", error.toString());
        }

        // 按 BookIdentity 分组合并重复书目
        List<List<ScannedEntry>> groups = new ArrayList<>();
        for (ScannedEntry entry : scanned) {
            List<ScannedEntry> matched = null;
            for (List<ScannedEntry> group : groups) {
                ScannedEntry head = group.get(0);
                if (BookIdentity.sameBook(head.title, head.author, entry.title, entry.author)) {
                    matched = group;
                    break;
                }
            }
            if (matched != null) {
                matched.add(entry);
            } else {
                List<ScannedEntry> fresh = new ArrayList<>();
                fresh.add(entry);
                groups.add(fresh);
            }
        }

        List<CachedBook> out = new ArrayList<>(groups.size());
        for (List<ScannedEntry> group : groups) {
            if (group.size() == 1) {
                ScannedEntry e = group.get(0);
                out.add(new CachedBook(e.title, e.detailUrl, e.cacheKey, e.dir, e.source,
                        e.chapters, e.coverUrl, e.author, e.origins, e.intro));
            } else {
                out.add(consolidateGroup(group));
            }
        }

        out.sort((a, b) -> a.title().compareToIgnoreCase(b.title()));
        return List.copyOf(out);
    }

    /** 查找书架上是否已存在同一本书（按 {@link BookIdentity#sameBook} 跨书源匹配）。 */
    public static CachedBook findMatchingBook(String title, String author) {
        return findMatchingBook(AppPaths.books(), title, author);
    }

    public static CachedBook findMatchingBook(Path booksRoot, String title, String author) {
        if (BookIdentity.normalizeTitle(title).isEmpty()) return null;
        for (CachedBook book : list(booksRoot)) {
            if (BookIdentity.sameBook(title, author, book.title(), book.author())) {
                return book;
            }
        }
        return null;
    }

    /**
     * 向已有书籍目录合并新增来源、作者与封面信息（不丢失阅读进度与当前激活源）。
     */
    public static BookMeta mergeOrigins(Path dir, String author, List<BookOrigin> extraOrigins,
                                        String bestCoverUrl) {
        if (dir == null) return new BookMeta("", "", "");
        BookMeta existing = loadMeta(dir);
        String finalAuthor = !existing.author().isBlank()
                ? existing.author()
                : BookIdentity.cleanDisplayAuthor(author);
        String finalCover = !existing.coverUrl().isBlank()
                ? existing.coverUrl()
                : (bestCoverUrl == null ? "" : bestCoverUrl.trim());
        List<BookOrigin> merged = BookOrigin.mergeDistinct(existing.origins(), extraOrigins);

        saveMeta(dir, existing.detailUrl(), existing.title(), finalCover,
                finalAuthor, existing.activeSourceKey(), merged, existing.intro());
        return new BookMeta(existing.detailUrl(), existing.title(), finalCover,
                finalAuthor, existing.activeSourceKey(), merged, existing.intro());
    }

    /**
     * 读取书籍元数据：优先读 {@code meta.json}（100% 兼容不含 coverUrl/author/origins 的旧版 JSON），
     * 不存在或损坏时平滑回退到旧版 {@code meta.txt}。
     */
    public static BookMeta loadMeta(Path dir) {
        if (dir == null) return new BookMeta("", "", "");
        Path jsonFile = dir.resolve("meta.json");
        if (Files.isRegularFile(jsonFile)) {
            try {
                String raw = Files.readString(jsonFile, StandardCharsets.UTF_8);
                JsonElement el = JsonParser.parseString(raw);
                if (el != null && el.isJsonObject()) {
                    JsonObject obj = el.getAsJsonObject();
                    String detailUrl = jsonString(obj, "detailUrl");
                    String title = jsonString(obj, "title");
                    String coverUrl = jsonString(obj, "coverUrl");
                    String author = jsonString(obj, "author");
                    String activeSourceKey = jsonString(obj, "activeSourceKey");
                    String intro = jsonString(obj, "intro");
                    List<BookOrigin> origins = parseOrigins(obj.get("origins"));
                    if (activeSourceKey.isBlank()) {
                        LegadoSource snap = loadSource(dir);
                        if (snap != null) activeSourceKey = snap.sourceKey();
                    }
                    return new BookMeta(detailUrl, title, coverUrl, author, activeSourceKey, origins, intro);
                }
            } catch (Exception error) {
                OnlineReaderAddon.warn("读取 meta.json 失败 {}: {}", jsonFile, error.toString());
            }
        }

        Path txtFile = dir.resolve("meta.txt");
        if (Files.isRegularFile(txtFile)) {
            try {
                List<String> lines = Files.readAllLines(txtFile, StandardCharsets.UTF_8);
                String detailUrl = lines.size() > 0 ? lines.get(0) : "";
                String title = lines.size() > 1 ? lines.get(1) : "";
                String coverUrl = lines.size() > 2 ? lines.get(2) : "";
                LegadoSource snap = loadSource(dir);
                String activeKey = snap != null ? snap.sourceKey() : "";
                return new BookMeta(detailUrl, title, coverUrl, "", activeKey, List.of());
            } catch (Exception ignored) {
            }
        }
        return new BookMeta("", "", "");
    }

    public static void saveMeta(Path dir, String detailUrl, String title) {
        saveMeta(dir, detailUrl, title, "", "", "", List.of());
    }

    public static void saveMeta(Path dir, String detailUrl, String title, String coverUrl) {
        saveMeta(dir, detailUrl, title, coverUrl, "", "", List.of());
    }

    /**
     * 持久化书籍元数据到 {@code meta.json}（含作者、当前激活源、多书源列表与简介）。
     * 空值字段自动保留磁盘上已有的非空值；{@code origins} 与已有列表按 {@code sourceKey + detailUrl} 去重合并。
     */
    public static void saveMeta(Path dir, String detailUrl, String title, String coverUrl,
                                String author, String activeSourceKey, List<BookOrigin> origins) {
        saveMeta(dir, detailUrl, title, coverUrl, author, activeSourceKey, origins, "");
    }

    public static void saveMeta(Path dir, String detailUrl, String title, String coverUrl,
                                String author, String activeSourceKey, List<BookOrigin> origins,
                                String intro) {
        if (dir == null) return;
        try {
            BookMeta existing = loadMeta(dir);
            String finalDetail = detailUrl != null && !detailUrl.isBlank() ? detailUrl.trim() : existing.detailUrl();
            String finalTitle = title != null && !title.isBlank() ? title.trim() : existing.title();
            String finalCover = coverUrl != null && !coverUrl.isBlank() ? coverUrl.trim() : existing.coverUrl();
            String cleanedAuthor = BookIdentity.cleanDisplayAuthor(author);
            String finalAuthor = !cleanedAuthor.isBlank() ? cleanedAuthor : existing.author();
            String finalActiveKey = activeSourceKey != null && !activeSourceKey.isBlank()
                    ? activeSourceKey.trim() : existing.activeSourceKey();
            String finalIntro = intro != null && !intro.isBlank() ? intro.trim() : existing.intro();
            List<BookOrigin> mergedOrigins = BookOrigin.mergeDistinct(existing.origins(), origins);

            JsonObject obj = new JsonObject();
            obj.addProperty("detailUrl", finalDetail);
            obj.addProperty("title", finalTitle);
            obj.addProperty("coverUrl", finalCover);
            obj.addProperty("author", finalAuthor);
            obj.addProperty("activeSourceKey", finalActiveKey);
            if (!finalIntro.isEmpty()) {
                obj.addProperty("intro", finalIntro);
            }

            JsonArray arr = new JsonArray();
            for (BookOrigin origin : mergedOrigins) {
                if (origin == null || !origin.isValid()) continue;
                JsonObject o = new JsonObject();
                o.addProperty("sourceKey", origin.sourceKey());
                o.addProperty("sourceName", origin.sourceName());
                o.addProperty("detailUrl", origin.detailUrl());
                o.addProperty("coverUrl", origin.coverUrl());
                arr.add(o);
            }
            obj.add("origins", arr);

            AtomicWrite.replace(dir.resolve("meta.json"), writer -> writer.write(GSON.toJson(obj)));
        } catch (Exception error) {
            OnlineReaderAddon.warn("写在线书记录失败: {}", error.toString());
        }
    }

    /** 单独更新已缓存书籍的封面 URL（非空时写盘，保留既有字段与 origins）。 */
    public static void updateCoverUrl(Path dir, String coverUrl) {
        if (dir == null || coverUrl == null || coverUrl.isBlank()) return;
        BookMeta existing = loadMeta(dir);
        if (coverUrl.trim().equals(existing.coverUrl()) && Files.isRegularFile(dir.resolve("meta.json"))) {
            return;
        }
        saveMeta(dir, existing.detailUrl(), existing.title(), coverUrl,
                existing.author(), existing.activeSourceKey(), existing.origins(), existing.intro());
    }

    /** 单独更新已缓存书籍的简介文本（非空时写盘，保留既有字段与 origins）。 */
    public static void updateIntro(Path dir, String intro) {
        if (dir == null || intro == null || intro.isBlank()) return;
        BookMeta existing = loadMeta(dir);
        String cleaned = intro.trim();
        if (cleaned.equals(existing.intro()) && Files.isRegularFile(dir.resolve("meta.json"))) {
            return;
        }
        saveMeta(dir, existing.detailUrl(), existing.title(), existing.coverUrl(),
                existing.author(), existing.activeSourceKey(), existing.origins(), cleaned);
    }

    /** 将当前激活书源的原始 JSON 快照写入 {@code source.json}，换源或书源被删后仍可恢复（模组源无需落盘快照）。 */
    public static void saveSource(Path dir, LegadoSource source) {
        if (dir == null || source == null || isPlaceholder(source) || source.isModSource()) return;
        try {
            AtomicWrite.replace(dir.resolve("source.json"), writer -> writer.write(source.toJson()));
        } catch (Exception error) {
            OnlineReaderAddon.warn("写书籍源快照失败: {}", error.toString());
        }
    }

    /** 从书籍目录读取 {@code source.json} 快照，不存在或损坏返回 null。 */
    public static LegadoSource loadSource(Path dir) {
        if (dir == null) return null;
        Path file = dir.resolve("source.json");
        if (!Files.isRegularFile(file)) return null;
        try {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            LegadoSource.Parse parsed = LegadoSource.parse(raw);
            return parsed.ok() ? parsed.source() : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 删除磁盘上某本书的本地缓存目录（从书架移除时使用）。 */
    public static boolean deleteBook(Path dir) {
        if (dir == null || !Files.exists(dir)) return false;
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                }
            });
            return true;
        } catch (Exception error) {
            OnlineReaderAddon.warn("删除缓存书失败 {}: {}", dir, error.toString());
            return false;
        }
    }

    public static int ingestSourceFiles() {
        Path dir = AppPaths.sourceImports();
        if (!Files.isDirectory(dir)) return 0;
        int imported = 0;
        try (var files = Files.list(dir)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String name = file.getFileName().toString().toLowerCase();
                if (!name.endsWith(".json")) continue;
                String json = Files.readString(file, StandardCharsets.UTF_8);
                int count = OnlineSourceLibrary.importJson(json);
                if (count > 0) {
                    Files.move(file, file.resolveSibling(file.getFileName() + ".imported"));
                    imported += count;
                }
            }
        } catch (Exception error) {
            OnlineReaderAddon.warn("导入书源文件失败: {}", error.toString());
        }
        return imported;
    }

    // ============================================================
    //  内部合并与辅助
    // ============================================================

    private record ScannedEntry(String title, String detailUrl, String cacheKey, Path dir,
                                LegadoSource source, List<OnlineBook.Chapter> chapters,
                                String coverUrl, String author, String activeSourceKey,
                                List<BookOrigin> origins, String intro, ProgressStore.Spot spot) {
        long progressScore() {
            return spot == null ? 0L : spot.chapter() * 10_000L + spot.page();
        }
    }

    private static CachedBook consolidateGroup(List<ScannedEntry> group) {
        group.sort(Comparator.comparingLong(ScannedEntry::progressScore).reversed()
                .thenComparingInt((ScannedEntry e) -> e.chapters.size()).reversed()
                .thenComparing((ScannedEntry e) -> e.coverUrl.isBlank() ? 1 : 0)
                .thenComparing(ScannedEntry::cacheKey));

        ScannedEntry primary = group.get(0);
        String bestTitle = primary.title;
        String bestAuthor = primary.author;
        String bestCover = primary.coverUrl;
        String bestIntro = primary.intro;
        List<BookOrigin> allOrigins = primary.origins;

        for (int i = 1; i < group.size(); i++) {
            ScannedEntry dup = group.get(i);
            if (bestAuthor.isBlank() && !dup.author.isBlank()) bestAuthor = dup.author;
            if (bestCover.isBlank() && !dup.coverUrl.isBlank()) bestCover = dup.coverUrl;
            if (dup.intro.length() > bestIntro.length()) bestIntro = dup.intro;
            allOrigins = BookOrigin.mergeDistinct(allOrigins, dup.origins);
            migrateChapters(dup, primary.dir);
            TocStore.forget(dup.cacheKey);
            deleteBook(dup.dir);
        }

        saveMeta(primary.dir, primary.detailUrl, bestTitle, bestCover,
                bestAuthor, primary.activeSourceKey, allOrigins, bestIntro);

        return new CachedBook(bestTitle, primary.detailUrl, primary.cacheKey, primary.dir,
                primary.source, primary.chapters, bestCover, bestAuthor, allOrigins, bestIntro);
    }

    private static void migrateChapters(ScannedEntry dup, Path primaryDir) {
        Path dupChapters = dup.dir.resolve("chapters");
        if (!Files.isDirectory(dupChapters)) return;
        String dupSourceHash = !dup.activeSourceKey.isBlank()
                ? OnlineBook.hash8(dup.activeSourceKey)
                : (dup.dir.getParent() != null && dup.dir.getParent().getFileName() != null
                        ? dup.dir.getParent().getFileName().toString() : "");

        try (var entries = Files.list(dupChapters)) {
            for (Path entry : entries.toList()) {
                if (Files.isDirectory(entry)) {
                    // 已按源隔离的子目录 chapters/<sourceHash>/
                    Path dstSub = primaryDir.resolve("chapters").resolve(entry.getFileName());
                    copyMissingFiles(entry, dstSub);
                } else if (Files.isRegularFile(entry) && !dupSourceHash.isBlank()) {
                    // 旧版平铺 chapters/00001.txt -> 迁移到主目录对应源子目录
                    Path dstSub = primaryDir.resolve("chapters").resolve(dupSourceHash);
                    Files.createDirectories(dstSub);
                    Path dstFile = dstSub.resolve(entry.getFileName());
                    if (!Files.exists(dstFile)) {
                        Files.copy(entry, dstFile, StandardCopyOption.COPY_ATTRIBUTES);
                    }
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static void copyMissingFiles(Path srcDir, Path dstDir) throws IOException {
        Files.createDirectories(dstDir);
        try (var files = Files.list(srcDir)) {
            for (Path f : files.filter(Files::isRegularFile).toList()) {
                Path dst = dstDir.resolve(f.getFileName());
                if (!Files.exists(dst)) {
                    Files.copy(f, dst, StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
        }
    }

    private static LegadoSource resolveActiveSource(Path bookDir, String cacheKey, String activeSourceKey) {
        if (activeSourceKey != null && !activeSourceKey.isBlank()) {
            LegadoSource byKey = OnlineSourceLibrary.byKey(activeSourceKey);
            if (byKey != null) return byKey;
            LegadoSource snap = loadSource(bookDir);
            if (snap != null && activeSourceKey.equals(snap.sourceKey())) return snap;
        }
        LegadoSource snap = loadSource(bookDir);
        if (snap != null) {
            LegadoSource live = OnlineSourceLibrary.byKey(snap.sourceKey());
            return live != null ? live : snap;
        }
        LegadoSource byHash = sourceFor(cacheKey);
        return byHash != null ? byHash : LegadoSource.placeholder(cacheKey);
    }

    private static boolean isPlaceholder(LegadoSource source) {
        return source == null || source.url().startsWith("https://removed.invalid/");
    }

    private static LegadoSource sourceFor(String cacheKey) {
        int dash = cacheKey.indexOf('-');
        String prefix = dash <= 0 ? "" : cacheKey.substring(0, dash);
        for (OnlineSourceLibrary.Entry entry : OnlineSourceLibrary.all()) {
            if (OnlineBook.hash8(entry.source.sourceKey()).equals(prefix)) return entry.source;
        }
        return null;
    }

    private static List<BookOrigin> parseOrigins(JsonElement el) {
        if (el == null || !el.isJsonArray()) return List.of();
        List<BookOrigin> out = new ArrayList<>();
        for (JsonElement item : el.getAsJsonArray()) {
            if (!item.isJsonObject()) continue;
            JsonObject o = item.getAsJsonObject();
            BookOrigin origin = new BookOrigin(
                    jsonString(o, "sourceKey"),
                    jsonString(o, "sourceName"),
                    jsonString(o, "detailUrl"),
                    jsonString(o, "coverUrl"));
            if (origin.isValid()) out.add(origin);
        }
        return BookOrigin.mergeDistinct(out, List.of());
    }

    private static String jsonString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return "";
        try {
            return el.getAsString();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private static String firstChapterTitle(List<OnlineBook.Chapter> chapters) {
        for (OnlineBook.Chapter chapter : chapters) {
            if (chapter.title() != null && !chapter.title().isBlank()) return chapter.title();
        }
        return chapters.size() + " 章";
    }
}
