package com.iso.map.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * A map picture that only lives on the graphics card. Minecraft's DynamicTexture keeps a second copy of
 * every picture in normal memory for as long as it exists; map tiles never need that copy, so this
 * uploads the picture once and frees it straight away, roughly halving the map's memory use.
 */
public final class GpuTexture extends AbstractTexture {

    /** Uploads the picture and closes it. Render thread only. */
    public GpuTexture(NativeImage image) {
        RenderSystem.assertOnRenderThread();
        try {
            TextureUtil.prepareImage(getId(), image.getWidth(), image.getHeight());
            image.upload(0, 0, 0, false);
        } finally {
            image.close();
        }
    }

    @Override
    public void load(ResourceManager resourceManager) {
        // Nothing to load: the picture was uploaded when this was made.
    }

    @Override
    public void close() {
        releaseId();
    }
}
