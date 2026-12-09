package com.iso.map.client.render;

import com.iso.map.IsoMap;
import com.iso.map.IsoMapConfig;
import com.iso.map.client.data.CaveView;
import com.iso.map.client.data.ExploredMap;
import com.iso.map.client.data.MapData;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.slf4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Saves what's on the map screen as a PNG, redrawn from scratch at the sharpest detail that fits
 * (daylight, no clouds or markers). Tiles are drawn in the background and pasted in back-to-front order.
 */
@EventBusSubscriber(modid = IsoMap.MODID, value = Dist.CLIENT)
public final class MapExport {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int TILE = IsoRenderer.TILE;
    private static final int MARGIN = 16;
    /** Largest picture side, and most pixels in total (memory). */
    private static final int MAX_SIDE = 8192;
    private static final long MAX_PIXELS = 32L * 1024 * 1024;
    /** Tiles prepared per game tick, and most tiles drawn ahead of the pasting. */
    private static final int SUBMIT_PER_TICK = 12;
    private static final int MAX_AHEAD = 12;

    private static final ExecutorService BAKERS = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "IsoMap-Export");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    /** One export in progress. s = picture pixels per colour-map pixel; f = tile pixels per colour-map pixel; k = s / f. */
    private static final class Job {
        final List<int[]> tiles;
        final int rot, res, k, focus, layer;
        final boolean shell, shading, small, fancy;
        final int cropLeft, cropTop, width, height;
        final NativeImage canvas;
        final LinkedBlockingQueue<CompletableFuture<IsoRenderer.BakedImage>> order = new LinkedBlockingQueue<>();
        final AtomicInteger done = new AtomicInteger();
        int submitted;
        volatile boolean cancelled;

        Job(List<int[]> tiles, int rot, int res, int k, int focus, int layer, int cropLeft, int cropTop,
            int width, int height, NativeImage canvas) {
            this.tiles = tiles;
            this.rot = rot;
            this.res = res;
            this.k = k;
            this.focus = focus;
            this.layer = layer;
            this.cropLeft = cropLeft;
            this.cropTop = cropTop;
            this.width = width;
            this.height = height;
            this.canvas = canvas;
            this.shell = IsoMapConfig.SHOW_BLOCKS_ABOVE_GROUND.get();
            this.shading = IsoMapConfig.SLOPE_SHADING.get();
            this.small = IsoMapConfig.SHOW_SMALL_BLOCKS.get();
            this.fancy = IsoMapConfig.FANCY_LEAVES.get();
        }
    }

    private static volatile Job job;

    private MapExport() {}

    public static boolean isRunning() {
        return job != null;
    }

    public static int progressPercent() {
        Job j = job;
        return j == null ? 0 : j.done.get() * 100 / Math.max(1, j.tiles.size());
    }

    /** Starts exporting the area of a view (in real screen pixels, like the map draws it). Returns a message to show. */
    public static String start(TileManager.View v) {
        if (job != null) return "Already exporting an image...";
        double zoom = v.zoom();
        if (zoom <= 0) return "Can't export right now";
        double gLeft = v.camX() + (v.left() - v.cx()) / zoom;
        double gRight = v.camX() + (v.right() - v.cx()) / zoom;
        double gTop = v.camY() + (v.top() - v.cy()) / zoom;
        double gBottom = v.camY() + (v.bottom() - v.cy()) / zoom;
        double w = gRight - gLeft, h = gBottom - gTop;

        // The sharpest scale that fits.
        int s = 0;
        for (int c : new int[]{16, 8, 4, 2, 1}) {
            if (w * c <= MAX_SIDE && h * c <= MAX_SIDE && w * c * h * c <= MAX_PIXELS) {
                s = c;
                break;
            }
        }
        if (s == 0) return "Too much on screen to export: zoom in a little";

        // Block textures if they're on and fit that scale; otherwise the colour view, enlarged.
        int res = 0;
        if (IsoMapConfig.TEXTURES.get() != IsoMapConfig.TextureMode.OFF) {
            int max = TileManager.maxResolution();
            for (int r : new int[]{64, 32, 16}) {
                if (r <= max && r / 4 <= s) {
                    res = r;
                    break;
                }
            }
        }
        int f = res == 0 ? 1 : res / 4;
        int k = s / f;

        List<int[]> tiles = new ArrayList<>();
        for (int[] t : TileManager.visibleTiles(v)) { // already back to front
            if (ExploredMap.hasTileData(t[0], t[1])) tiles.add(t);
        }
        if (tiles.isEmpty()) return "Nothing explored here to export";

        int cropLeft = (int) Math.floor(gLeft * s), cropTop = (int) Math.floor(gTop * s);
        int width = (int) Math.ceil(gRight * s) - cropLeft;
        int height = (int) Math.ceil(gBottom * s) - cropTop;
        int layer = CaveView.mapLayer();
        int focus = layer == CaveView.SURFACE ? MapData.NONE : CaveView.focusY(layer);

        NativeImage canvas = new NativeImage(width, height, true);
        Job j = new Job(tiles, v.rot(), res, k, focus, layer, cropLeft, cropTop, width, height, canvas);
        job = j;
        Thread writer = new Thread(() -> composite(j), "IsoMap-ExportWriter");
        writer.setDaemon(true);
        writer.start();
        return "Exporting map image (" + width + " x " + height + ")...";
    }

    /** Each tick: prepares the next few tiles' data (must happen here) and sends them off to be drawn. */
    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        Job j = job;
        if (j == null || j.cancelled) return;
        int n = 0;
        while (n < SUBMIT_PER_TICK && j.submitted < j.tiles.size() && j.submitted - j.done.get() < MAX_AHEAD) {
            int[] t = j.tiles.get(j.submitted++);
            int tx = t[0], tz = t[1];
            MapData data = ExploredMap.buildArea(tx * TILE - MARGIN, tz * TILE - MARGIN, TILE + 2 * MARGIN, j.layer);
            int chunkMargin = 7;
            int minCx = tx * (TILE / 16) - chunkMargin;
            int minCz = tz * (TILE / 16) - chunkMargin;
            int span = TILE / 16 + 2 * chunkMargin;
            IsoRenderer.ChunkMask mask = new IsoRenderer.ChunkMask(minCx, minCz, span, span,
                    ExploredMap.exploredMask(minCx, minCz, span, span));
            j.order.add(CompletableFuture.supplyAsync(() -> IsoRenderer.bake(data, mask, tx * TILE, tz * TILE,
                    j.rot, j.shell, j.shading, j.res, j.small, j.fancy, j.focus), BAKERS));
            n++;
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        Job j = job;
        if (j != null) j.cancelled = true;
    }

    /** Runs on its own thread: pastes the drawn tiles in order, then saves the picture. */
    private static void composite(Job j) {
        try {
            for (int i = 0; i < j.tiles.size() && !j.cancelled; i++) {
                CompletableFuture<IsoRenderer.BakedImage> fut = null;
                while (fut == null && !j.cancelled) fut = j.order.poll(500, TimeUnit.MILLISECONDS);
                if (fut == null) break;
                IsoRenderer.BakedImage img = null;
                try {
                    img = fut.join();
                } catch (Exception e) {
                    LOGGER.warn("IsoMap: a tile failed to draw for the export", e);
                }
                if (img != null) {
                    try {
                        paste(j, img);
                    } finally {
                        img.close();
                    }
                }
                j.done.incrementAndGet();
            }
            if (!j.cancelled) save(j);
        } catch (InterruptedException ignored) {
            // shutting down
        } catch (Throwable t) {
            LOGGER.error("IsoMap: map export failed", t);
            tell(Component.literal("Map export failed (see the log).").withStyle(ChatFormatting.RED));
        } finally {
            // Anything still being drawn is thrown away.
            CompletableFuture<IsoRenderer.BakedImage> left;
            while ((left = j.order.poll()) != null) {
                left.whenComplete((img, ex) -> {
                    if (img != null) img.close();
                });
            }
            j.canvas.close();
            job = null;
        }
    }

    /** Copies one drawn tile into the picture (each tile pixel becomes k x k picture pixels). */
    private static void paste(Job j, IsoRenderer.BakedImage b) {
        NativeImage src = b.image();
        int k = j.k;
        int sw = src.getWidth(), sh = src.getHeight();
        for (int sy = 0; sy < sh; sy++) {
            int oy = (b.originY() + sy) * k - j.cropTop;
            if (oy + k <= 0 || oy >= j.height) continue;
            for (int sx = 0; sx < sw; sx++) {
                int c = src.getPixelRGBA(sx, sy); // ABGR
                if ((c >>> 24) == 0) continue;
                int ox = (b.originX() + sx) * k - j.cropLeft;
                if (ox + k <= 0 || ox >= j.width) continue;
                for (int dy = 0; dy < k; dy++) {
                    int y = oy + dy;
                    if (y < 0 || y >= j.height) continue;
                    for (int dx = 0; dx < k; dx++) {
                        int x = ox + dx;
                        if (x < 0 || x >= j.width) continue;
                        j.canvas.setPixelRGBA(x, y, (c >>> 24) == 255 ? c : over(j.canvas.getPixelRGBA(x, y), c));
                    }
                }
            }
        }
    }

    /** A see-through colour over another (both ABGR). */
    private static int over(int dst, int src) {
        int da = dst >>> 24;
        if (da == 0) return src;
        float a = (src >>> 24) / 255f;
        float b = da / 255f * (1f - a);
        float oa = a + b;
        int r = Math.round(((src & 0xFF) * a + (dst & 0xFF) * b) / oa);
        int g = Math.round((((src >> 8) & 0xFF) * a + ((dst >> 8) & 0xFF) * b) / oa);
        int bl = Math.round((((src >> 16) & 0xFF) * a + ((dst >> 16) & 0xFF) * b) / oa);
        int alpha = Math.min(255, Math.round(oa * 255f));
        return (alpha << 24) | (bl << 16) | (g << 8) | r;
    }

    private static void save(Job j) throws Exception {
        Minecraft mc = Minecraft.getInstance();
        Path dir = mc.gameDirectory.toPath().resolve("screenshots");
        Files.createDirectories(dir);
        String name = "isomap_" + new SimpleDateFormat("yyyy-MM-dd_HH.mm.ss").format(new Date()) + ".png";
        Path file = dir.resolve(name);
        j.canvas.writeToFile(file);
        LOGGER.info("IsoMap: saved map image {}", file);
        tell(Component.literal("Map image saved as ").withStyle(ChatFormatting.GRAY)
                .append(Component.literal(name).withStyle(st -> st.withUnderlined(true).withColor(ChatFormatting.WHITE)
                        .withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_FILE, file.toAbsolutePath().toString())))));
    }

    /** A chat message (from any thread). */
    private static void tell(Component message) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.player != null) mc.player.displayClientMessage(message, false);
        });
    }
}