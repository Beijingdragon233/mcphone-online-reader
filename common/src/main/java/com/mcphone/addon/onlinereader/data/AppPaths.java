package com.mcphone.addon.onlinereader.data;

import java.nio.file.Path;

public final class AppPaths {
    private static final Path ROOT = Path.of("config", "mcphone-online-reader");

    private AppPaths() {}

    public static Path root() {
        return ROOT;
    }

    public static Path sourcesFile() {
        return ROOT.resolve("sources.json");
    }

    public static Path sourceImports() {
        return ROOT.resolve("sources");
    }

    public static Path books() {
        return ROOT.resolve("books");
    }

    public static Path progressFile() {
        return ROOT.resolve("progress.json");
    }

    public static Path coversDir() {
        return ROOT.resolve("covers");
    }

    public static Path rssSourcesFile() {
        return ROOT.resolve("rss_sources.json");
    }

    public static Path rssImports() {
        return ROOT.resolve("rss");
    }

    public static Path rssVarsFile() {
        return ROOT.resolve("rss_vars.json");
    }

    public static Path searchHistoryFile() {
        return ROOT.resolve("search_history.json");
    }

    public static Path sourceFailuresLogFile() {
        return ROOT.resolve("source_failures.log");
    }

    public static Path sourceFailuresJsonFile() {
        return ROOT.resolve("source_failures.json");
    }

    public static Path cookiesFile() {
        return ROOT.resolve("cookies.json");
    }

    public static Path sourceAuthFile() {
        return ROOT.resolve("source_auth.json");
    }

    public static Path bookmarksFile() {
        return ROOT.resolve("bookmarks.json");
    }

    public static Path modSourcesStateFile() {
        return ROOT.resolve("mod_sources.json");
    }

    public static Path ttsPrefsFile() {
        return ROOT.resolve("tts.json");
    }

    public static Path audioProgressFile() {
        return ROOT.resolve("audio_progress.json");
    }
}

