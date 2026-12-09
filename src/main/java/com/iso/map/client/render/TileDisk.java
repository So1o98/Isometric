package com.iso.map.client.render;

import com.iso.map.IsoMapConfig;
import com.iso.map.client.data.ExploredMap;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

/**
 * Optional saving of drawn map tiles to disk, so the map is ready almost instantly after a
 * restart. Tiles are thrown away whenever the blocks they show change.
 */
public final class TileDisk {
    private static final Logger LOGGER = LogUtils.getLogger();
    /** Bump this whenever tiles are drawn differently, so old saved tiles are thrown away. */
    private static final int FORMAT = 3;
    private static final int[] ALL_RES = {0, 16, 32, 64};

    /** One background thread for deleting old files. */
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "IsoMap-TileDisk");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    /** Tiles changed this session whose saved copy must not be used: "tx.tz.rot.res". */
    private static final Set<String> STALE = ConcurrentHashMap.newKeySet();
    private static volatile Path lastStyleFolder;

    private TileDisk() {}

    /**
     * The folder for tiles drawn with these settings and resource packs in the current world,
     * or null if saving is off. Main thread only.
     */
    static Path styleFolder(boolean shell, boolean shading, boolean small, boolean fancy) {
        if (!IsoMapConfig.SAVE_TILES.get()) return null;
        Path base = ExploredMap.mapFolder();
        if (base == null) return null;

        StringBuilder style = new StringBuilder()
                .append(FORMAT).append('|').append(shell).append(shading).append(small).append(fancy);
        for (String pack : Minecraft.getInstance().getResourcePackRepository().getSelectedIds()) {
            style.append('|').append(pack);
        }
        Path root = base.resolve("tiles");
        Path folder = root.resolve(Integer.toHexString(style.toString().hashCode()));
        if (!folder.equals(lastStyleFolder)) {
            lastStyleFolder = folder;
            IO.execute(() -> removeOtherStyles(root, folder)); // tiles for old settings are no use now
        }
        return folder;
    }

    static Path tileFile(Path styleFolder, int tx, int tz, int rot, int res) {
        return styleFolder.resolve("r" + rot).resolve("s" + res).resolve(tx + "." + tz + ".png");
    }

    /** "1.2.png" -> "1.2.o" (where the tile sits, and whether it has a light layer). */
    private static Path originFile(Path png) {
        String name = png.getFileName().toString();
        return png.resolveSibling(name.substring(0, name.length() - 4) + ".o");
    }

    /** "1.2.png" -> "1.2.glow.png" (the night light layer). */
    private static Path glowFile(Path png) {
        String name = png.getFileName().toString();
        return png.resolveSibling(name.substring(0, name.length() - 4) + ".glow.png");
    }

    private static String key(int tx, int tz, int rot, int res) {
        return tx + "." + tz + "." + rot + "." + res;
    }

    static boolean isStale(int tx, int tz, int rot, int res) {
        return STALE.contains(key(tx, tz, rot, res));
    }

    static void clearStale(int tx, int tz, int rot, int res) {
        STALE.remove(key(tx, tz, rot, res));
    }

    /** The blocks in a tile changed: every saved copy of it (all rotations and detail levels) is out of date. */
    static void markStale(int tx, int tz) {
        for (int rot = 0; rot < 4; rot++) {
            for (int res : ALL_RES) STALE.add(key(tx, tz, rot, res));
        }
        Path folder = lastStyleFolder;
        if (folder == null) return;
        IO.execute(() -> {
            for (int rot = 0; rot < 4; rot++) {
                for (int res : ALL_RES) {
                    Path png = tileFile(folder, tx, tz, rot, res);
                    try {
                        Files.deleteIfExists(originFile(png)); // first, so a half-deleted tile is never used
                        Files.deleteIfExists(png);
                        Files.deleteIfExists(glowFile(png));
                    } catch (IOException ignored) {
                        // Not important: it'll just be redrawn later.
                    }
                }
            }
        });
    }

    /** Loads a saved tile, or returns null if there isn't one (or it can't be read). Background threads. */
    static IsoRenderer.BakedImage load(Path png) {
        Path origin = originFile(png);
        if (!Files.exists(png) || !Files.exists(origin)) return null;
        NativeImage main = null;
        try (DataInputStream in = new DataInputStream(Files.newInputStream(origin))) {
            int ox = in.readInt();
            int oy = in.readInt();
            boolean hasGlow = in.readBoolean();
            int gx = in.readInt();
            int gy = in.readInt();
            try (InputStream image = Files.newInputStream(png)) {
                main = NativeImage.read(image);
            }
            if (!hasGlow) return new IsoRenderer.BakedImage(main, ox, oy);
            NativeImage glow;
            try (InputStream image = Files.newInputStream(glowFile(png))) {
                glow = NativeImage.read(image);
            }
            return new IsoRenderer.BakedImage(main, ox, oy, glow, gx, gy);
        } catch (Exception e) {
            if (main != null) main.close();
            return null; // damaged or missing file: it'll be redrawn and saved again
        }
    }

    /** Saves a freshly drawn tile. Background threads. */
    static void save(Path png, IsoRenderer.BakedImage img) {
        try {
            Files.createDirectories(png.getParent());
            Path tmp = png.resolveSibling(png.getFileName() + ".tmp");
            img.image().writeToFile(tmp);
            Files.move(tmp, png, StandardCopyOption.REPLACE_EXISTING);

            NativeImage glow = img.glow();
            if (glow != null) {
                Path glowPng = glowFile(png);
                Path glowTmp = glowPng.resolveSibling(glowPng.getFileName() + ".tmp");
                glow.writeToFile(glowTmp);
                Files.move(glowTmp, glowPng, StandardCopyOption.REPLACE_EXISTING);
            }

            // Written last, so a tile only counts as saved once its pictures are complete.
            try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(originFile(png)))) {
                out.writeInt(img.originX());
                out.writeInt(img.originY());
                out.writeBoolean(glow != null);
                out.writeInt(img.glowX());
                out.writeInt(img.glowY());
            }
        } catch (Exception e) {
            LOGGER.debug("IsoMap: couldn't save tile {}", png, e);
        }
    }

    /** Deletes saved tiles made with other settings or resource packs. */
    private static void removeOtherStyles(Path root, Path keep) {
        if (!Files.isDirectory(root)) return;
        try (Stream<Path> dirs = Files.list(root)) {
            dirs.filter(p -> !p.equals(keep) && Files.isDirectory(p)).forEach(TileDisk::deleteTree);
        } catch (IOException ignored) {
            // Leave them; they're only taking up space.
        }
    }

    private static void deleteTree(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Skip anything that can't be deleted.
                }
            });
        } catch (IOException ignored) {
            // Leave it.
        }
    }
}