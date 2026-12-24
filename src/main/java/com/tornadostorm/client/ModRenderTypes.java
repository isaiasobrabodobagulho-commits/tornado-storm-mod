package com.tornadostorm.client;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

import java.util.HashMap;
import java.util.Map;

/**
 * Custom RenderTypes for Tornado Storm using standard Minecraft shaders (100% GL4ES / MobileGlues safe)
 * with depth-write disabled (COLOR_WRITE) so layered fluffy clouds and volumetric vortex sheaths
 * blend seamlessly without harsh polygon/billboard cutouts!
 */
public abstract class ModRenderTypes extends RenderType {

    private static final Map<ResourceLocation, RenderType> CLOUD_CACHE = new HashMap<>();

    private ModRenderTypes(String name, VertexFormat format, VertexFormat.Mode mode, int bufferSize,
                           boolean affectsCrumbling, boolean sortOnUpload, Runnable setup, Runnable clear) {
        super(name, format, mode, bufferSize, affectsCrumbling, sortOnUpload, setup, clear);
    }

    /**
     * Soft translucent cloud/funnel layer: reads depth against world terrain,
     * does NOT write depth so overlapping cloud puffs blend smoothly like real volumetric clouds.
     */
    public static RenderType volumetricCloud(ResourceLocation texture) {
        return CLOUD_CACHE.computeIfAbsent(texture, tex -> RenderType.create(
                "tornadostorm_volumetric_cloud_" + tex.getPath().replace('/', '_'),
                DefaultVertexFormat.NEW_ENTITY,
                VertexFormat.Mode.QUADS,
                256,
                true,
                true,
                CompositeState.builder()
                        .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_SHADER)
                        .setTextureState(new RenderStateShard.TextureStateShard(tex, false, false))
                        .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                        .setCullState(NO_CULL)
                        .setLightmapState(LIGHTMAP)
                        .setOverlayState(OVERLAY)
                        .setWriteMaskState(COLOR_WRITE)
                        .createCompositeState(false)
        ));
    }
}
