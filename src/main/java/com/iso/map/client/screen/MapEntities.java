package com.iso.map.client.screen;

import com.iso.map.IsoMapConfig;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.model.AgeableListModel;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HeadedModel;
import net.minecraft.client.model.HierarchicalModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.VehicleEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.util.ObfuscationReflectionHelper;
import org.lwjgl.opengl.GL11;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.iso.map.client.data.CaveView;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Mobs, other players, items and vehicles on the map. Zoomed in, each gets an icon (a small 3D head
 * made from its model, or its face cut from its texture) in a frame coloured by what kind it is. Zoomed out, dots.
 */
public final class MapEntities {
    /** Inside size of an icon frame (GUI units). Set from the settings at the start of each draw. */
    private static int ICON = 14;
    /** Most mobs drawn as faces at once (the nearest ones); the rest are dots. */
    private static final int MAX_ICONS = 64;
    /** Faces are shown once a block is at least this big on screen (GUI units). */
    private static final double ICONS_FROM_BLOCK = 3.0;
    /** Each icon is drawn a little nearer the screen than the one behind it (item icons are 3D). */
    private static final int Z_STEP = 50;
    /** Texture size used for working out face positions (any big number works; positions are fractions). */
    private static final int UV_SCALE = 4096;

    private static final int HOSTILE = 0xE05A4F;
    private static final int NEUTRAL = 0xE8C547;
    private static final int PASSIVE = 0x6CCB5F;
    private static final int PLAYER = 0xFFFFFF;
    private static final int ITEM = 0xA0A0A0;

    /** One thing to draw: where it is on screen and its frame colour. */
    private record Spot(Entity entity, int x, int y, int colour) {}

    /** Where a mob type's face is on its texture (fractions 0-1), and the face's width / height. */
    private record Face(float u0, float v0, float u1, float v1, float aspect) {}

    private static final Face NO_FACE = new Face(0, 0, 0, 0, 0);
    private static final Map<EntityType<?>, Face> FACES = new HashMap<>();
    private static Method headPartsMethod;

    private MapEntities() {}

    /**
     * Draws everything nearby that's switched on in the settings. Positions are worked out the same
     * way as the player's head. Returns the one under the mouse, or null.
     */
    public static Entity draw(GuiGraphics g, int rot, double camX, double camY, double zoomGui,
                              double cx, double cy, int left, int top, int right, int bottom,
                              float partialTick, int mouseX, int mouseY) {
        ICON = Math.max(8, IsoMapConfig.ENTITY_ICON_SIZE.get() / 2 * 2); // even, so the frame sits centred
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LocalPlayer me = mc.player;
        if (level == null || me == null) return null;

        List<Spot> spots = new ArrayList<>();
        for (Entity e : level.entitiesForRendering()) {
            if (e == me || e == mc.getCameraEntity()) continue;
            if (!e.isAlive() || e.isInvisibleTo(me)) continue;
            int colour = colourOf(e);
            if (colour < 0) continue; // a kind that's switched off (or never shown)
            // Underground mobs are hidden on the surface view; in cave view only that level's mobs and players show.
            boolean caveView = CaveView.mapLayer() != CaveView.SURFACE;
            if ((caveView || !(e instanceof Player)) && !seen(level, e)) continue;

            Vec3 pos = e.getPosition(partialTick);
            double fi = rotI(pos.x - 0.5, pos.z - 0.5, rot) + 0.5;
            double fj = rotJ(pos.x - 0.5, pos.z - 0.5, rot) + 0.5;
            double gx = (fi - fj) * 2;
            double gy = (fi + fj) - 2 * pos.y + 2;
            int x = (int) Math.round(cx + (gx - camX) * zoomGui);
            int y = (int) Math.round(cy + (gy - camY) * zoomGui);
            if (x < left - ICON || x > right + ICON || y < top - ICON || y > bottom + ICON) continue;
            spots.add(new Spot(e, x, y, colour));
        }
        if (spots.isEmpty()) return null;

        // Which ones get an icon: players always; the rest only when zoomed in, nearest first.
        Set<Entity> icons = new HashSet<>();
        boolean zoomedIn = zoomGui * 4 >= ICONS_FROM_BLOCK;
        List<Spot> byDistance = new ArrayList<>(spots);
        byDistance.sort(Comparator.comparingDouble(s -> s.entity().distanceToSqr(me)));
        int count = 0;
        for (Spot s : byDistance) {
            if (s.entity() instanceof Player) {
                icons.add(s.entity());
            } else if (zoomedIn && count < MAX_ICONS) {
                icons.add(s.entity());
                count++;
            }
        }
        spots.sort(Comparator.comparingInt(Spot::y)); // back to front

        // Dots first, then icons on top (each slightly nearer the screen than the last).
        for (Spot s : spots) {
            if (!icons.contains(s.entity())) drawDot(g, s);
        }
        g.pose().pushPose();
        for (Spot s : spots) {
            if (!icons.contains(s.entity())) continue;
            g.pose().translate(0, 0, Z_STEP);
            drawIcon(g, s, true);
        }
        g.pose().popPose();
        // Item icons leave depth behind; clear it so everything drawn after shows on top as normal.
        g.flush();
        RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);

        // The one under the mouse: icons win over dots, and the front-most wins.
        if (mouseY < top || mouseY >= bottom) return null;
        Entity hovered = null;
        for (Spot s : spots) {
            if (!icons.contains(s.entity()) && Math.abs(mouseX - s.x()) <= 3 && Math.abs(mouseY - s.y()) <= 3) {
                hovered = s.entity();
            }
        }
        int r = ICON / 2 + 1;
        for (Spot s : spots) {
            if (icons.contains(s.entity()) && Math.abs(mouseX - s.x()) <= r && Math.abs(mouseY - s.y()) <= r) {
                hovered = s.entity();
            }
        }
        return hovered;
    }

    /** Name, health and distance for the one under the mouse. */
    public static void drawTooltip(GuiGraphics g, Font font, Entity e, int mouseX, int mouseY) {
        List<Component> lines = new ArrayList<>();
        lines.add(e.getDisplayName());
        if (e instanceof LivingEntity le && !(e instanceof Player)) {
            lines.add(Component.literal("Health " + (int) Math.ceil(le.getHealth()) + " / "
                    + (int) Math.ceil(le.getMaxHealth())).withStyle(ChatFormatting.GRAY));
        }
        if (e instanceof ItemEntity item && item.getItem().getCount() > 1) {
            lines.add(Component.literal("x" + item.getItem().getCount()).withStyle(ChatFormatting.GRAY));
        }
        LocalPlayer me = Minecraft.getInstance().player;
        if (me != null) {
            lines.add(Component.literal(Math.round(me.distanceTo(e)) + " m away").withStyle(ChatFormatting.GRAY));
        }
        g.renderComponentTooltip(font, lines, mouseX, mouseY);
    }

    /**
     * One entity's icon (head, player face, item or spawn egg), centred on (x, y) with the given
     * size. Used by the minimap. Does nothing for kinds that are switched off.
     */
    public static void drawIconAt(GuiGraphics g, Entity e, int x, int y, int size) {
        int colour = colourOf(e);
        if (colour < 0) return;
        int saved = ICON;
        ICON = size;
        drawIcon(g, new Spot(e, x, y, colour), false); // no frame on the minimap: just the head
        ICON = saved;
    }

    /** True if this kind of entity is shown (by the Entities settings). */
    public static boolean isShown(Entity e) {
        return colourOf(e) >= 0;
    }

    // ---------------------------------------------------------------- drawing

    private static void drawDot(GuiGraphics g, Spot s) {
        g.fill(s.x() - 2, s.y() - 2, s.x() + 3, s.y() + 3, 0xC0000000);
        g.fill(s.x() - 1, s.y() - 1, s.x() + 2, s.y() + 2, 0xFF000000 | s.colour());
    }

    private static void drawIcon(GuiGraphics g, Spot s, boolean frame) {
        int h = ICON / 2;
        int x0 = s.x() - h, y0 = s.y() - h, x1 = s.x() + h, y1 = s.y() + h;
        Entity e = s.entity();

        // A 3D model head, if that style is chosen and this mob's icon has been made.
        boolean model = e instanceof LivingEntity && !(e instanceof Player)
                && IsoMapConfig.ENTITY_ICON_STYLE.get() == IsoMapConfig.EntityIconStyle.MODEL
                && ModelIcons.get(e) != null;

        if (frame) {
            g.fill(x0 - 1, y0 - 1, x1 + 1, y1 + 1, 0xFF000000 | s.colour());
            g.fill(x0, y0, x1, y1, 0xE0181818);
        } else if (e instanceof LivingEntity && !model) {
            g.fill(x0, y0, x1, y1, 0xFF000000); // minimap: a thin black outline around the face
        }

        if (model) {
            // The model icon has its own outline, so on the minimap it can use the whole square.
            if (frame) ModelIcons.draw(g, e, x0 + 1, y0 + 1, ICON - 2);
            else ModelIcons.draw(g, e, x0, y0, ICON);
            return;
        }

        if (e instanceof AbstractClientPlayer p) {
            PlayerFaceRenderer.draw(g, p.getSkin(), x0 + 1, y0 + 1, ICON - 2);
        } else if (e instanceof LivingEntity le) {
            if (!drawFace(g, le, x0, y0)) {
                // No face found on its model: its spawn egg, if it has one.
                SpawnEggItem egg = SpawnEggItem.byId(le.getType());
                if (egg != null) drawItem(g, new ItemStack(egg), s.x(), s.y());
                else g.fill(s.x() - 2, s.y() - 2, s.x() + 2, s.y() + 2, 0xFF000000 | s.colour());
            }
        } else {
            ItemStack stack = itemOf(e);
            if (!stack.isEmpty()) drawItem(g, stack, s.x(), s.y());
        }
    }

    /** An item icon, shrunk to fit inside the frame. */
    private static void drawItem(GuiGraphics g, ItemStack stack, int cx, int cy) {
        float scale = (ICON - 2) / 16f;
        g.pose().pushPose();
        g.pose().translate(cx, cy, 0);
        g.pose().scale(scale, scale, scale);
        g.renderItem(stack, -8, -8);
        g.pose().popPose();
    }

    /** The front of the mob's head, cut from its texture. Returns false if no face could be found. */
    private static boolean drawFace(GuiGraphics g, LivingEntity e, int x0, int y0) {
        Face f = faceOf(e);
        if (f == NO_FACE) return false;
        ResourceLocation texture;
        try {
            texture = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(e).getTextureLocation(e);
        } catch (Exception ex) {
            return false;
        }
        if (texture == null) return false;

        // Keep the face's shape: fill the frame's width or height, whichever is longer.
        int size = ICON - 2;
        int w = size, h = size;
        if (f.aspect() > 1f) h = Math.max(1, Math.round(size / f.aspect()));
        else w = Math.max(1, Math.round(size * f.aspect()));
        int x = x0 + 1 + (size - w) / 2;
        int y = y0 + 1 + (size - h) / 2;

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        g.blit(texture, x, y, w, h,
                f.u0() * UV_SCALE, f.v0() * UV_SCALE,
                Math.max(1, Math.round((f.u1() - f.u0()) * UV_SCALE)),
                Math.max(1, Math.round((f.v1() - f.v0()) * UV_SCALE)),
                UV_SCALE, UV_SCALE);
        RenderSystem.disableBlend();
        return true;
    }

    // ---------------------------------------------------------------- finding faces on textures

    /** Where this kind of mob's face is on its texture (worked out once per mob type, then remembered). */
    private static Face faceOf(LivingEntity e) {
        Face known = FACES.get(e.getType());
        if (known != null) return known;
        Face found = findFace(e);
        FACES.put(e.getType(), found);
        return found;
    }

    /**
     * Looks at the mob's model: finds its head, then the front of the head (the side facing north in
     * the model, which is where every Minecraft model puts the face), and reads where that is on the texture.
     */
    private static Face findFace(LivingEntity e) {
        try {
            EntityRenderer<?> renderer = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(e);
            if (!(renderer instanceof LivingEntityRenderer<?, ?> living)) return NO_FACE;
            ModelPart.Cube cube = headCube(living.getModel());
            if (cube == null) return NO_FACE;

            // "Draw" the head block into a collector that just notes each corner's texture position
            // and which way its side faces. Every 4 corners make one side.
            CornerCollector corners = new CornerCollector();
            cube.compile(new PoseStack().last(), corners, 0, 0, -1);
            List<float[]> c = corners.corners;
            for (int i = 0; i + 3 < c.size(); i += 4) {
                if (c.get(i)[2] > -0.5f) continue; // only the front of the head
                float u0 = 1, v0 = 1, u1 = 0, v1 = 0;
                for (int k = i; k < i + 4; k++) {
                    float[] corner = c.get(k);
                    u0 = Math.min(u0, corner[0]);
                    v0 = Math.min(v0, corner[1]);
                    u1 = Math.max(u1, corner[0]);
                    v1 = Math.max(v1, corner[1]);
                }
                float w = cube.maxX - cube.minX, h = cube.maxY - cube.minY;
                if (u1 <= u0 || v1 <= v0 || w <= 0 || h <= 0) return NO_FACE;
                return new Face(u0, v0, u1, v1, w / h);
            }
        } catch (Throwable ignored) {
            // Some modded models can't be read this way: they get their spawn egg instead.
        }
        return NO_FACE;
    }

    /**
     * Stands in for a real drawing target: instead of drawing, it writes down each corner's
     * texture position (u, v) and which way the side it belongs to faces (only the z part is kept).
     */
    private static final class CornerCollector implements VertexConsumer {
        final List<float[]> corners = new ArrayList<>(); // {u, v, normal z}
        private float[] current;

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            current = new float[3];
            corners.add(current);
            return this;
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            if (current != null) {
                current[0] = u;
                current[1] = v;
            }
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            if (current != null) current[2] = z;
            return this;
        }
    }

    /** The main block of a model's head, found whichever way the model is built. */
    private static ModelPart.Cube headCube(EntityModel<?> model) throws Exception {
        if (model instanceof HeadedModel headed) return firstCube(headed.getHead());
        if (model instanceof HierarchicalModel<?> hierarchical) return namedHeadCube(hierarchical.root());
        if (model instanceof AgeableListModel<?> ageable) {
            if (headPartsMethod == null) {
                headPartsMethod = ObfuscationReflectionHelper.findMethod(AgeableListModel.class, "headParts");
            }
            Object parts = headPartsMethod.invoke(ageable);
            if (parts instanceof Iterable<?> iterable) {
                for (Object part : iterable) {
                    if (part instanceof ModelPart head) return firstCube(head);
                }
            }
        }
        return null;
    }

    /** The first block in a model part (its own blocks come before its children's). */
    private static ModelPart.Cube firstCube(ModelPart part) {
        ModelPart.Cube[] found = new ModelPart.Cube[1];
        part.visit(new PoseStack(), (pose, path, index, cube) -> {
            if (found[0] == null) found[0] = cube;
        });
        return found[0];
    }

    /** The first block of the part called "head" (or with "head" in its name) anywhere in a model. */
    private static ModelPart.Cube namedHeadCube(ModelPart root) {
        ModelPart.Cube[] exact = new ModelPart.Cube[1];
        ModelPart.Cube[] loose = new ModelPart.Cube[1];
        root.visit(new PoseStack(), (pose, path, index, cube) -> {
            String last = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
            if (last.equals("head")) {
                if (exact[0] == null) exact[0] = cube;
            } else if (last.contains("head") && loose[0] == null) {
                loose[0] = cube;
            }
        });
        return exact[0] != null ? exact[0] : loose[0];
    }

    // ---------------------------------------------------------------- what to show

    /** Frame colour for this kind of thing, or -1 if it isn't shown. */
    private static int colourOf(Entity e) {
        if (e instanceof Player) return IsoMapConfig.SHOW_PLAYERS.get() ? PLAYER : -1;
        if (e instanceof ItemEntity || e instanceof VehicleEntity) return IsoMapConfig.SHOW_ITEMS.get() ? ITEM : -1;
        if (e instanceof NeutralMob) return IsoMapConfig.SHOW_HOSTILE.get() ? NEUTRAL : -1;
        if (e instanceof Enemy) return IsoMapConfig.SHOW_HOSTILE.get() ? HOSTILE : -1;
        if (e instanceof Mob) return IsoMapConfig.SHOW_PASSIVE.get() ? PASSIVE : -1;
        return -1; // arrows, armour stands, item frames, paintings...
    }

    /**
     * True if the map camera could see it: some daylight reaches where it is (outside, under trees,
     * in shallow water). Deep in caves there's none, so cave mobs are hidden.
     * In dimensions without daylight (the Nether), everything nearby is shown.
     */
    private static boolean seen(ClientLevel level, Entity e) {
        int layer = CaveView.mapLayer();
        if (layer != CaveView.SURFACE) return CaveView.inBand(layer, e.getY()); // cave view: only within that level
        if (!level.dimensionType().hasSkyLight()) return true;
        BlockPos p = BlockPos.containing(e.getX(), e.getY() + 0.5, e.getZ());
        return level.getBrightness(LightLayer.SKY, p) > 0;
    }

    /** The item to show for a dropped item, boat or minecart. */
    private static ItemStack itemOf(Entity e) {
        if (e instanceof ItemEntity item) return item.getItem();
        try {
            ItemStack stack = e.getPickResult();
            return stack == null ? ItemStack.EMPTY : stack;
        } catch (Exception ex) {
            return ItemStack.EMPTY;
        }
    }

    // Same maths as IsoRenderer.rotI/rotJ, for decimals.
    private static double rotI(double x, double z, int rot) {
        return rot == 1 ? -z : rot == 2 ? -x : rot == 3 ? z : x;
    }

    private static double rotJ(double x, double z, int rot) {
        return rot == 1 ? x : rot == 2 ? -z : rot == 3 ? -x : z;
    }
}