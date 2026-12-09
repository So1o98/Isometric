package com.iso.map.client.minimap;

import com.iso.map.IsoMap;
import com.iso.map.IsoMapConfig;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.InterModProcessEvent;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Info lines shown with the minimap (coordinates, biome, time...), plus lines added by other mods.
 *
 * Other mods can add a line with no dependency on this mod, using NeoForge's mod-to-mod messages:
 *   InterModComms.sendTo("isomap", "info_line:<name>", () -> (Supplier<Component>) () -> ...);
 *   InterModComms.sendTo("isomap", "info_icon:<name>", () -> iconTextureLocation);   // optional icon
 * or with the API: IsoMapAPI.addInfoLine("<modid>:<name>", () -> ..., icon). Returning null hides the line.
 */
public final class InfoDisplay {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int LINE_HEIGHT = 10;
    /** Size of an icon in front of a line (GUI pixels). */
    private static final int ICON_SIZE = 9;
    private static final String[] DIRECTIONS = {"S", "SW", "W", "NW", "N", "NE", "E", "SE"};

    /** One line ready to draw: its text, and an icon in front of it (or null). */
    private record Line(Component text, ResourceLocation icon) {}

    /** Built-in lines by name. Each returns the text to show, or null to hide the line right now. */
    private static final Map<String, Function<Minecraft, Component>> BUILT_IN = new LinkedHashMap<>();
    /** Readable names for the built-in lines (for the menu). */
    private static final Map<String, String> LABELS = new LinkedHashMap<>();
    /** Lines from other mods, by id ("modid:name"), in the order they were added. */
    private static final Map<String, Supplier<?>> EXTERNAL = new LinkedHashMap<>();
    /** Icons for lines, by id (any line can have one; picture files, drawn square). */
    private static final Map<String, ResourceLocation> ICONS = new HashMap<>();
    /** Lines that threw an error (logged once, then skipped quietly). */
    private static final Set<String> FAILED = ConcurrentHashMap.newKeySet();

    private static Vec3 lastPos;
    private static double speed;

    static {
        builtIn("coords", "Coordinates", InfoDisplay::coords);
        builtIn("facing", "Facing", InfoDisplay::facing);
        builtIn("biome", "Biome", InfoDisplay::biome);
        builtIn("dimension", "Dimension", InfoDisplay::dimension);
        builtIn("time", "Time", InfoDisplay::time);
        builtIn("weather", "Weather", InfoDisplay::weather);
        builtIn("light", "Light level", InfoDisplay::light);
        builtIn("chunk", "Chunk", InfoDisplay::chunk);
        builtIn("speed", "Speed", InfoDisplay::speed);
        builtIn("sleep", "Can sleep", InfoDisplay::sleep);
    }

    private static void builtIn(String id, String label, Function<Minecraft, Component> line) {
        BUILT_IN.put(id, line);
        LABELS.put(id, label);
    }

    private InfoDisplay() {}

    // ---------------------------------------------------------------- lines from other mods

    /** Adds (or replaces) a line from another mod. The supplier may return a Component, a String, or null. */
    public static synchronized void register(String id, Supplier<?> line) {
        if (id == null || line == null) return;
        EXTERNAL.put(id, line);
        FAILED.remove(id);
    }

    /** Gives a line an icon (a picture file, e.g. yourmod:textures/item/coin.png), or removes it with null. */
    public static synchronized void registerIcon(String id, ResourceLocation icon) {
        if (id == null) return;
        if (icon == null) ICONS.remove(id);
        else ICONS.put(id, icon);
    }

    public static synchronized void unregister(String id) {
        EXTERNAL.remove(id);
        ICONS.remove(id);
    }

    private static synchronized Map<String, Supplier<?>> external() {
        return new LinkedHashMap<>(EXTERNAL);
    }

    private static synchronized ResourceLocation iconOf(String id) {
        return ICONS.get(id);
    }

    @EventBusSubscriber(modid = IsoMap.MODID, value = Dist.CLIENT)
    public static final class ModEvents {
        /** Picks up "info_line:<name>" and "info_icon:<name>" messages other mods sent during start-up. */
        @SubscribeEvent
        public static void onImc(InterModProcessEvent event) {
            event.getIMCStream(method -> method.startsWith("info_line") || method.startsWith("info_icon"))
                    .forEach(msg -> {
                        String method = msg.method();
                        String name = method.contains(":") ? method.substring(method.indexOf(':') + 1) : "line";
                        String id = msg.senderModId() + ":" + name;
                        Object thing = msg.messageSupplier().get();
                        if (method.startsWith("info_icon")) {
                            if (thing instanceof ResourceLocation icon) registerIcon(id, icon);
                            else LOGGER.warn("IsoMap: {} sent an info icon that isn't a ResourceLocation; ignored", msg.senderModId());
                        } else if (thing instanceof Supplier<?> line) {
                            register(id, line);
                            LOGGER.info("IsoMap: info line {} added", id);
                        } else {
                            LOGGER.warn("IsoMap: {} sent an info line that isn't a Supplier; ignored", msg.senderModId());
                        }
                    });
        }
    }

    // ---------------------------------------------------------------- for the menu

    /** Every line that can be shown: built-in ones, then other mods'. */
    public static List<String> allIds() {
        List<String> out = new ArrayList<>(BUILT_IN.keySet());
        out.addAll(external().keySet());
        return out;
    }

    /** Lines added by other mods. */
    public static List<String> externalIds() {
        return new ArrayList<>(external().keySet());
    }

    /** A readable name for a line. */
    public static String label(String id) {
        String l = LABELS.get(id);
        return l != null ? l : id;
    }

    /** What a line shows right now (for the menu's preview), or null. */
    public static Component preview(String id, Minecraft mc) {
        if (mc.player == null || mc.level == null) return null;
        List<Line> one = new ArrayList<>();
        Function<Minecraft, Component> b = BUILT_IN.get(id);
        if (b != null) {
            add(one, id, () -> b.apply(mc));
        } else {
            Supplier<?> s = external().get(id);
            if (s != null) add(one, id, s);
        }
        return one.isEmpty() ? null : one.get(0).text();
    }

    // ---------------------------------------------------------------- drawing

    /**
     * Draws the lines centred under the minimap (or above it, when the minimap is at the bottom).
     * bx/by/outer = the minimap's outer box, including its border.
     */
    public static void draw(GuiGraphics g, Minecraft mc, int bx, int by, int outer, boolean below) {
        if (mc.player == null || mc.level == null) return;
        List<Line> lines = lines(mc);
        if (lines.isEmpty()) return;
        Font font = mc.font;
        boolean background = IsoMapConfig.INFO_BACKGROUND.get();
        int y = below ? by + outer + 3 : by - 3 - lines.size() * LINE_HEIGHT;
        int centre = bx + outer / 2;
        for (Line line : lines) {
            int iconW = line.icon() != null ? ICON_SIZE + 2 : 0;
            int w = iconW + font.width(line.text());
            int x = Mth.clamp(centre - w / 2, 2, Math.max(2, g.guiWidth() - w - 2));
            if (background) g.fill(x - 2, y - 1, x + w + 2, y + LINE_HEIGHT - 1, 0x90000000);
            if (line.icon() != null) {
                // The whole picture, whatever size it is, squeezed into a small square.
                RenderSystem.enableBlend();
                g.blit(line.icon(), x, y - 1, ICON_SIZE, ICON_SIZE, 0f, 0f, 1, 1, 1, 1);
                RenderSystem.disableBlend();
            }
            g.drawString(font, line.text(), x + iconW, y, 0xFFFFFFFF, true);
            y += LINE_HEIGHT;
        }
    }

    /** The chosen lines in order, then any new lines from other mods that haven't been hidden. */
    private static List<Line> lines(Minecraft mc) {
        List<Line> out = new ArrayList<>();
        List<String> order = InfoLineConfig.shown();
        Map<String, Supplier<?>> ext = external();
        for (String id : order) {
            Function<Minecraft, Component> b = BUILT_IN.get(id);
            if (b != null) {
                add(out, id, () -> b.apply(mc));
            } else {
                Supplier<?> s = ext.get(id);
                if (s != null) add(out, id, s);
            }
        }
        Set<String> hidden = InfoLineConfig.hidden();
        for (Map.Entry<String, Supplier<?>> e : ext.entrySet()) {
            if (!order.contains(e.getKey()) && !hidden.contains(e.getKey())) add(out, e.getKey(), e.getValue());
        }
        return out;
    }

    /** Asks a line for its text; a broken line is logged once and then skipped, so it can't crash the game. */
    private static void add(List<Line> out, String id, Supplier<?> line) {
        if (FAILED.contains(id)) return;
        try {
            Object value = line.get();
            if (value == null) return;
            Component text = value instanceof Component c ? c : Component.literal(String.valueOf(value));
            out.add(new Line(text, iconOf(id)));
        } catch (Throwable t) {
            if (FAILED.add(id)) LOGGER.warn("IsoMap: info line {} failed and was turned off", id, t);
        }
    }

    /** Called every tick: works out how fast you're moving. */
    public static void tick(Minecraft mc) {
        LocalPlayer p = mc.player;
        if (p == null) {
            lastPos = null;
            speed = 0;
            return;
        }
        Vec3 now = p.position();
        if (lastPos != null) {
            double perSecond = Math.hypot(now.x - lastPos.x, now.z - lastPos.z) * 20;
            if (perSecond < 200) speed = speed * 0.7 + perSecond * 0.3; // ignore teleports
        }
        lastPos = now;
    }

    // ---------------------------------------------------------------- built-in lines

    private static Component coords(Minecraft mc) {
        LocalPlayer p = mc.player;
        return Component.literal(p.getBlockX() + ", " + p.getBlockY() + ", " + p.getBlockZ());
    }

    private static Component facing(Minecraft mc) {
        float yaw = (Mth.wrapDegrees(mc.player.getYRot()) + 360f) % 360f;
        String dir = DIRECTIONS[Math.round(yaw / 45f) % 8];
        return Component.literal("Facing " + dir + " (" + Math.round(yaw) + "\u00B0)");
    }

    private static Component biome(Minecraft mc) {
        Holder<Biome> biome = mc.level.getBiome(mc.player.blockPosition());
        Optional<ResourceKey<Biome>> key = biome.unwrapKey();
        if (key.isEmpty()) return Component.literal("Unknown biome");
        String lang = "biome." + key.get().location().getNamespace() + "." + key.get().location().getPath();
        return I18n.exists(lang) ? Component.translatable(lang) : Component.literal(prettify(key.get().location().getPath()));
    }

    private static Component dimension(Minecraft mc) {
        return Component.literal(prettify(mc.level.dimension().location().getPath()));
    }

    private static Component time(Minecraft mc) {
        long t = mc.level.getDayTime();
        long day = t / 24000 + 1;
        int timeOfDay = (int) (t % 24000);
        int hours = (timeOfDay / 1000 + 6) % 24;
        int minutes = (timeOfDay % 1000) * 60 / 1000;
        return Component.literal(String.format("Day %d, %02d:%02d", day, hours, minutes));
    }

    private static Component weather(Minecraft mc) {
        ClientLevel level = mc.level;
        if (level.isThundering()) return Component.literal("Thunderstorm");
        if (level.isRaining()) {
            BlockPos pos = mc.player.blockPosition();
            Biome.Precipitation rain = level.getBiome(pos).value().getPrecipitationAt(pos);
            if (rain == Biome.Precipitation.SNOW) return Component.literal("Snowing");
            if (rain == Biome.Precipitation.RAIN) return Component.literal("Raining");
        }
        return Component.literal("Clear");
    }

    private static Component light(Minecraft mc) {
        BlockPos pos = mc.player.blockPosition();
        int block = mc.level.getBrightness(LightLayer.BLOCK, pos);
        int sky = mc.level.getBrightness(LightLayer.SKY, pos);
        Component c = Component.literal("Light " + block + " (sky " + sky + ")");
        return block == 0 ? c.copy().withStyle(ChatFormatting.RED) : c; // mobs can spawn in total darkness
    }

    private static Component chunk(Minecraft mc) {
        LocalPlayer p = mc.player;
        return Component.literal("Chunk " + (p.getBlockX() >> 4) + ", " + (p.getBlockZ() >> 4)
                + " (" + (p.getBlockX() & 15) + ", " + (p.getBlockZ() & 15) + ")");
    }

    private static Component speed(Minecraft mc) {
        return Component.literal(String.format("%.1f m/s", speed));
    }

    /** Only shown when you could sleep now. */
    private static Component sleep(Minecraft mc) {
        ClientLevel level = mc.level;
        if (!level.dimensionType().bedWorks()) return null;
        int timeOfDay = (int) (level.getDayTime() % 24000);
        boolean canSleep = level.isThundering() || (timeOfDay >= 12542 && timeOfDay <= 23459);
        return canSleep ? Component.literal("You can sleep").withStyle(ChatFormatting.AQUA) : null;
    }

    /** "the_nether" -> "The Nether". */
    private static String prettify(String id) {
        StringBuilder out = new StringBuilder();
        for (String word : id.split("[_/]")) {
            if (word.isEmpty()) continue;
            if (out.length() > 0) out.append(' ');
            out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return out.toString();
    }
}