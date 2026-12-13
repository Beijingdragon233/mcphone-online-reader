package com.mcphone.addon.onlinereader.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mcphone.addon.onlinereader.OnlineReaderAddon;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class ProgressStore {
    public record Spot(int chapter, int page) {
        public static final Spot START = new Spot(0, 0);
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static Map<String, Spot> progress;

    private ProgressStore() {}

    public static Spot get(String bookKey) {
        if (bookKey == null) return Spot.START;
        return load().getOrDefault(bookKey, Spot.START);
    }

    public static void set(String bookKey, int chapter, int page) {
        if (bookKey == null) return;
        Spot spot = new Spot(Math.max(0, chapter), Math.max(0, page));
        Map<String, Spot> books = load();
        if (spot.equals(books.get(bookKey))) return;
        books.put(bookKey, spot);
        save();
    }

    private static Map<String, Spot> load() {
        if (progress != null) return progress;

        Map<String, Spot> out = new HashMap<>();
        if (Files.isRegularFile(AppPaths.progressFile())) {
            try (Reader reader = Files.newBufferedReader(AppPaths.progressFile(), StandardCharsets.UTF_8)) {
                State state = GSON.fromJson(reader, State.class);
                if (state != null && state.books != null) {
                    for (Entry entry : state.books) {
                        if (entry == null || entry.file == null) continue;
                        out.put(entry.file, new Spot(Math.max(0, entry.chapter), Math.max(0, entry.page)));
                    }
                }
            } catch (Exception error) {
                OnlineReaderAddon.warn("读取阅读进度失败: {}", error.toString());
            }
        }
        progress = out;
        return out;
    }

    private static void save() {
        State state = new State();
        state.books = new ArrayList<>();
        for (Map.Entry<String, Spot> item : load().entrySet()) {
            Entry entry = new Entry();
            entry.file = item.getKey();
            entry.chapter = item.getValue().chapter();
            entry.page = item.getValue().page();
            state.books.add(entry);
        }

        try {
            AtomicWrite.replace(AppPaths.progressFile(), writer -> GSON.toJson(state, writer));
        } catch (IOException error) {
            OnlineReaderAddon.warn("写入阅读进度失败: {}", error.toString());
        }
    }

    private static final class State {
        List<Entry> books;
    }

    private static final class Entry {
        String file;
        int chapter;
        int page;
    }
}

