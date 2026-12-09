package com.iso.map.client.minimap;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.logging.LogUtils;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Which info lines are shown under the minimap, and in what order. Saved in config/isomap-info-lines.json. */
public final class InfoLineConfig {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    public static final List<String> DEFAULT_SHOWN = List.of("coords", "facing", "biome", "time");

    /** What's written to the file. */
    private static final class Data {
        List<String> shown = new ArrayList<>(DEFAULT_SHOWN);
        /** Lines from other mods you've chosen not to see (new ones are shown until you hide them). */
        List<String> hidden = new ArrayList<>();
    }

    private static Data data;

    private InfoLineConfig() {}

    private static Path file() {
        return FMLPaths.CONFIGDIR.get().resolve("isomap-info-lines.json");
    }

    private static Data data() {
        if (data == null) data = load();
        return data;
    }

    /** The lines shown, in order. */
    public static synchronized List<String> shown() {
        return new ArrayList<>(data().shown);
    }

    /** Other mods' lines that are switched off. */
    public static synchronized Set<String> hidden() {
        return new HashSet<>(data().hidden);
    }

    public static synchronized void save(List<String> shown, List<String> hidden) {
        Data d = data();
        d.shown = new ArrayList<>(shown);
        d.hidden = new ArrayList<>(hidden);
        try {
            Path f = file();
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(d, w);
            }
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            LOGGER.error("IsoMap: couldn't save info line settings", e);
        }
    }

    private static Data load() {
        Path f = file();
        Data d = null;
        if (Files.exists(f)) {
            try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                d = GSON.fromJson(r, Data.class);
            } catch (Exception e) {
                LOGGER.error("IsoMap: couldn't read info line settings; using defaults", e);
            }
        }
        if (d == null) d = new Data();
        if (d.shown == null) d.shown = new ArrayList<>(DEFAULT_SHOWN);
        if (d.hidden == null) d.hidden = new ArrayList<>();
        d.shown.removeIf(s -> s == null || s.isBlank());
        d.hidden.removeIf(s -> s == null || s.isBlank());
        return d;
    }
}