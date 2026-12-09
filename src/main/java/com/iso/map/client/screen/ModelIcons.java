package com.iso.map.client.screen;

import com.iso.map.IsoMap;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.logging.LogUtils;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.model.AgeableListModel;
import net.minecraft.client.model.ColorableHierarchicalModel;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HeadedModel;
import net.minecraft.client.model.HierarchicalModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.AbstractFish;
import net.minecraft.world.entity.animal.TropicalFish;
import net.minecraft.world.entity.player.Player;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Makes small 3D icons of mob heads (like Xaero's), using each mob's real model and texture.
 * Each kind of mob (and each texture variant) is drawn once into a small picture, then reused.
 * Fish are drawn from the side; mobs without a head show their whole body.
 */
@EventBusSubscriber(modid = IsoMap.MODID, value = Dist.CLIENT)
public final class ModelIcons {
    private static final Logger LOGGER = LogUtils.getLogger();
    /** Size the head is drawn at, before shrinking (bigger = smoother edges). */
    private static final int RENDER = 64;
    /** Size of the finished icon picture. */
    private static final int OUT = 32;
    /** How many new icons to make per frame (each one costs a little time). */
    private static final int PER_FRAME = 2;
    private static final int MAX_QUEUE = 64;

    private static final Map<String, ResourceLocation> READY = new HashMap<>();
    private static final Set<String> FAILED = new HashSet<>();
    private static final Map<String, LivingEntity> QUEUE = new LinkedHashMap<>();
    private static TextureTarget target;
    private static int counter;
    private static Method headPartsMethod;

    private ModelIcons() {}

    // ---------------------------------------------------------------- use

    /**
     * The icon for this entity, or null if there isn't one (yet). The first time a kind of mob is
     * asked for, it's queued and made over the next frames; until then this returns null.
     */
    public static ResourceLocation get(Entity e) {
        if (!(e instanceof LivingEntity le) || e instanceof Player) return null;
        String key = keyOf(le);
        if (key == null) return null;
        ResourceLocation icon = READY.get(key);
        if (icon != null || FAILED.contains(key)) return icon;
        if (QUEUE.size() < MAX_QUEUE) QUEUE.putIfAbsent(key, le);
        return null;
    }

    /** Draws the icon in a size x size square. Returns false (and draws nothing) if there's no icon. */
    public static boolean draw(GuiGraphics g, Entity e, int x, int y, int size) {
        ResourceLocation icon = get(e);
        if (icon == null) return false;
        RenderSystem.enableBlend();
        g.blit(icon, x, y, size, size, 0f, 0f, OUT, OUT, OUT, OUT);
        RenderSystem.disableBlend();
        return true;
    }

    /** Forgets every icon (they're made again when needed). */
    public static void clear() {
        Minecraft mc = Minecraft.getInstance();
        for (ResourceLocation loc : READY.values()) mc.getTextureManager().release(loc);
        READY.clear();
        FAILED.clear();
        QUEUE.clear();
    }

    /** One icon per kind of mob and texture (so cat colours, villager types etc. each get their own). */
    private static String keyOf(LivingEntity e) {
        try {
            EntityRenderer<? super LivingEntity> r = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(e);
            if (!(r instanceof LivingEntityRenderer<?, ?>)) return null;
            ResourceLocation tex = r.getTextureLocation(e);
            if (tex == null) return null;
            String key = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()) + "|" + tex;
            if (e instanceof TropicalFish fish) key += "|" + fish.getBaseColor().getName();
            return key;
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------------------------------------------------------- events

    /** Makes queued icons at the very start of a frame, when nothing else is being drawn. */
    @SubscribeEvent
    public static void onFrame(RenderFrameEvent.Pre event) {
        if (QUEUE.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            QUEUE.clear();
            return;
        }
        Iterator<Map.Entry<String, LivingEntity>> it = QUEUE.entrySet().iterator();
        int made = 0;
        while (made < PER_FRAME && it.hasNext()) {
            Map.Entry<String, LivingEntity> job = it.next();
            it.remove();
            String key = job.getKey();
            if (READY.containsKey(key) || FAILED.contains(key)) continue;
            made++;
            ResourceLocation icon = null;
            try {
                icon = bake(mc, job.getValue());
            } catch (Throwable t) {
                LOGGER.debug("IsoMap: couldn't make a model icon for {}", key, t);
            }
            if (icon != null) READY.put(key, icon);
            else FAILED.add(key);
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        clear();
    }

    // ---------------------------------------------------------------- making an icon

    private static ResourceLocation bake(Minecraft mc, LivingEntity e) {
        EntityRenderer<? super LivingEntity> r = mc.getEntityRenderDispatcher().getRenderer(e);
        if (!(r instanceof LivingEntityRenderer<?, ?> lr)) return null;
        EntityModel<?> model = lr.getModel();
        ResourceLocation tex = r.getTextureLocation(e);
        if (model == null || tex == null) return null;

        boolean side = e instanceof AbstractFish;
        List<ModelPart> head = side ? null : headParts(model);
        List<PartPose> saved = new ArrayList<>();
        if (head != null) {
            // Straighten the head (no looking around), remembering how it was so we can put it back.
            for (ModelPart p : head) {
                saved.add(p.storePose());
                p.resetPose();
            }
        } else {
            prepareWhole(model, e);
        }
        try {
            // First pass: measure the head, so it can be centred and sized to fill the icon.
            Bounds b = new Bounds();
            PoseStack measure = new PoseStack();
            orient(measure, side);
            drawModel(measure, b, model, head);
            if (!b.any) return null;
            float extent = Math.max(b.maxX - b.minX, b.maxY - b.minY);
            if (extent < 1.0E-4f) return null;
            float scale = RENDER * 0.86f / extent;
            float cx = (b.minX + b.maxX) / 2f;
            float cy = (b.minY + b.maxY) / 2f;
            float cz = (b.minZ + b.maxZ) / 2f;

            NativeImage big = render(mc, tex, model, head, side, scale, cx, cy, cz);
            NativeImage small = shrinkWithOutline(big);
            big.close();

            DynamicTexture texture = new DynamicTexture(small);
            ResourceLocation loc = ResourceLocation.fromNamespaceAndPath(IsoMap.MODID, "model_icon/" + counter++);
            mc.getTextureManager().register(loc, texture);
            texture.setFilter(true, false);
            return loc;
        } finally {
            if (head != null) {
                for (int i = 0; i < head.size(); i++) head.get(i).loadPose(saved.get(i));
            }
        }
    }

    /** Draws the model into the offscreen picture and reads it back. */
    private static NativeImage render(Minecraft mc, ResourceLocation tex, EntityModel<?> model, List<ModelPart> head,
                                      boolean side, float scale, float cx, float cy, float cz) {
        if (target == null) {
            target = new TextureTarget(RENDER, RENDER, true, Minecraft.ON_OSX);
            target.setClearColor(0f, 0f, 0f, 0f);
        }
        target.clear(Minecraft.ON_OSX);
        target.bindWrite(true);

        Matrix4f oldProjection = new Matrix4f(RenderSystem.getProjectionMatrix());
        VertexSorting oldSorting = RenderSystem.getVertexSorting();
        float oldFogStart = RenderSystem.getShaderFogStart();
        Matrix4fStack view = RenderSystem.getModelViewStack();
        view.pushMatrix();
        view.identity();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0f, RENDER, RENDER, 0f, -1000f, 1000f),
                VertexSorting.ORTHOGRAPHIC_Z);
        RenderSystem.setShaderFogStart(Float.MAX_VALUE); // no fog (e.g. underwater) on the icon
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        Lighting.setupForEntityInInventory();
        RenderSystem.enableDepthTest();
        try {
            PoseStack ps = new PoseStack();
            ps.translate(RENDER / 2f, RENDER / 2f, 0f);
            ps.scale(scale, scale, scale);
            ps.translate(-cx, -cy, -cz);
            orient(ps, side);
            MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
            drawModel(ps, buffers.getBuffer(RenderType.entityCutoutNoCull(tex)), model, head);
            buffers.endBatch();
        } finally {
            Lighting.setupFor3DItems();
            RenderSystem.setShaderFogStart(oldFogStart);
            view.popMatrix();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(oldProjection, oldSorting);
            mc.getMainRenderTarget().bindWrite(true);
        }

        NativeImage img = new NativeImage(RENDER, RENDER, false);
        RenderSystem.activeTexture(33984); // GL_TEXTURE0
        RenderSystem.bindTexture(target.getColorTextureId());
        img.downloadTexture(0, false);
        img.flipY(); // pictures read back from the graphics card come out upside down
        return img;
    }

    /** Faces the model towards the viewer (or shows its side, for fish). */
    private static void orient(PoseStack ps, boolean side) {
        ps.scale(1f, 1f, -1f);
        if (side) ps.mulPose(Axis.YP.rotationDegrees(90f));
    }

    private static void drawModel(PoseStack ps, VertexConsumer vc, EntityModel<?> model, List<ModelPart> head) {
        int light = LightTexture.FULL_BRIGHT;
        int overlay = OverlayTexture.NO_OVERLAY;
        if (head != null) {
            for (ModelPart p : head) p.render(ps, vc, light, overlay);
        } else {
            model.renderToBuffer(ps, vc, light, overlay, -1);
        }
    }

    /** Puts a whole-body model in a calm pose (and gives tropical fish their colour). */
    @SuppressWarnings("unchecked")
    private static void prepareWhole(EntityModel<?> model, LivingEntity e) {
        if (model instanceof ColorableHierarchicalModel<?> colourable && e instanceof TropicalFish fish) {
            colourable.setColor(fish.getBaseColor().getTextureDiffuseColor());
        }
        try {
            ((EntityModel<LivingEntity>) model).setupAnim(e, 0f, 0f, 0f, 0f, 0f);
        } catch (Throwable ignored) {
            // some models need more than this; they're drawn as they are
        }
    }

    // ---------------------------------------------------------------- finding the head

    /** The model parts that make up the head, or null to draw the whole model. */
    private static List<ModelPart> headParts(EntityModel<?> model) {
        if (model instanceof HeadedModel headed) return List.of(headed.getHead());
        if (model instanceof HierarchicalModel<?> h) {
            Optional<ModelPart> p = h.getAnyDescendantWithName("head");
            if (p.isPresent()) return List.of(p.get());
        }
        if (model instanceof AgeableListModel<?>) {
            List<ModelPart> parts = ageableHeads(model);
            if (!parts.isEmpty()) return parts;
        }
        ModelPart field = headField(model);
        return field != null ? List.of(field) : null;
    }

    /** Cows, pigs, chickens etc. list their head parts (chickens: head, beak and wattle). */
    private static List<ModelPart> ageableHeads(EntityModel<?> model) {
        List<ModelPart> out = new ArrayList<>();
        try {
            if (headPartsMethod == null) {
                headPartsMethod = AgeableListModel.class.getDeclaredMethod("headParts");
                headPartsMethod.setAccessible(true);
            }
            Object parts = headPartsMethod.invoke(model);
            if (parts instanceof Iterable<?> list) {
                for (Object o : list) if (o instanceof ModelPart p) out.add(p);
            }
        } catch (Throwable ignored) {
            // fall through to the other ways of finding a head
        }
        return out;
    }

    /** Last try: a model part simply called "head" (e.g. llamas). */
    private static ModelPart headField(EntityModel<?> model) {
        for (Class<?> c = model.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType() != ModelPart.class || !f.getName().equals("head") || Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    if (f.get(model) instanceof ModelPart p) return p;
                } catch (Throwable ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- picture work

    /** Halves the size (smoothing the edges), then adds a thin black outline around the shape. */
    private static NativeImage shrinkWithOutline(NativeImage big) {
        int f = RENDER / OUT;
        int[] r = new int[OUT * OUT];
        int[] g = new int[OUT * OUT];
        int[] b = new int[OUT * OUT];
        int[] a = new int[OUT * OUT];
        for (int y = 0; y < OUT; y++) {
            for (int x = 0; x < OUT; x++) {
                long sr = 0, sg = 0, sb = 0, sa = 0;
                for (int dy = 0; dy < f; dy++) {
                    for (int dx = 0; dx < f; dx++) {
                        int c = big.getPixelRGBA(x * f + dx, y * f + dy); // ABGR
                        int ca = c >>> 24;
                        sr += (long) (c & 0xFF) * ca;
                        sg += (long) ((c >> 8) & 0xFF) * ca;
                        sb += (long) ((c >> 16) & 0xFF) * ca;
                        sa += ca;
                    }
                }
                int i = y * OUT + x;
                a[i] = (int) (sa / (f * f));
                if (sa > 0) {
                    r[i] = (int) (sr / sa);
                    g[i] = (int) (sg / sa);
                    b[i] = (int) (sb / sa);
                }
            }
        }
        NativeImage out = new NativeImage(OUT, OUT, true);
        for (int y = 0; y < OUT; y++) {
            for (int x = 0; x < OUT; x++) {
                int i = y * OUT + x;
                int ca = a[i], cr = r[i], cg = g[i], cb = b[i];
                if (ca < 128 && touchesShape(a, x, y)) {
                    // outline: what's there, laid over solid black
                    cr = cr * ca / 255;
                    cg = cg * ca / 255;
                    cb = cb * ca / 255;
                    ca = 255;
                }
                out.setPixelRGBA(x, y, (ca << 24) | (cb << 16) | (cg << 8) | cr);
            }
        }
        return out;
    }

    private static boolean touchesShape(int[] a, int x, int y) {
        return solid(a, x - 1, y) || solid(a, x + 1, y) || solid(a, x, y - 1) || solid(a, x, y + 1);
    }

    private static boolean solid(int[] a, int x, int y) {
        return x >= 0 && y >= 0 && x < OUT && y < OUT && a[y * OUT + x] >= 128;
    }

    /** Collects the corners of everything drawn, to measure it. Draws nothing. */
    private static final class Bounds implements VertexConsumer {
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        boolean any;

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            any = true;
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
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
            return this;
        }
    }
}