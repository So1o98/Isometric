package com.iso.map.client.data;

import com.iso.map.IsoMap;
import com.mojang.logging.LogUtils;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Deletes the maps of single-player worlds that no longer exist (deleted in the world list, or by hand).
 * Checked whenever the title screen or the world list opens. Server maps are never touched here.
 */
@EventBusSubscriber(modid = IsoMap.MODID, value = Dist.CLIENT)
public final class MapCleanup {
    private static final Logger LOGGER = LogUtils.getLogger();

    private MapCleanup() {}

    @SubscribeEvent
    public static void onScreenOpening(ScreenEvent.Opening event) {
        Screen screen = event.getNewScreen();
        if (screen instanceof TitleScreen || screen instanceof SelectWorldScreen) cleanUp();
    }

    /** Finds single-player maps without a world, and deletes them in the background. */
    public static void cleanUp() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null || mc.getSingleplayerServer() != null) return; // never while a world is open
        Path saves = mc.getLevelSource().getBaseDir();
        Path maps = mc.gameDirectory.toPath().resolve("isomap");
        if (!Files.isDirectory(saves) || !Files.isDirectory(maps)) return;

        // The map folder name each existing world would have (same naming as ExploredMap).
        Set<String> worlds = new HashSet<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(saves)) {
            for (Path p : stream) {
                if (Files.isDirectory(p)) worlds.add(safe("sp_" + p.getFileName()));
            }
        } catch (IOException e) {
            LOGGER.warn("IsoMap: couldn't look through the saves folder; no maps cleaned up", e);
            return;
        }

        List<Path> gone = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(maps)) {
            for (Path p : stream) {
                String name = p.getFileName().toString();
                if (Files.isDirectory(p) && name.startsWith("sp_") && !worlds.contains(name)) gone.add(p);
            }
        } catch (IOException e) {
            LOGGER.warn("IsoMap: couldn't look through the map folder", e);
            return;
        }
        if (gone.isEmpty()) return;

        Util.ioPool().execute(() -> {
            for (Path p : gone) {
                if (deleteFolder(p)) LOGGER.info("IsoMap: deleted the map of a world that no longer exists: {}", p.getFileName());
            }
        });
    }

    /** Deletes a folder and everything in it. Returns true if it worked. */
    public static boolean deleteFolder(Path folder) {
        try (Stream<Path> walk = Files.walk(folder)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            return true;
        } catch (IOException e) {
            LOGGER.warn("IsoMap: couldn't delete {}", folder, e);
            return false;
        }
    }

    /** Same as ExploredMap's folder naming. */
    static String safe(String name) {
        return name.replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}