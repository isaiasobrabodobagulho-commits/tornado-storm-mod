package com.tornadostorm.client;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

import java.util.HashMap;
import java.util.Map;

/**
 * Custom RenderTypes for Tornado Storm v4.1 (100% GL4ES / MobileGlues / Mali-G57 safe):
 * - Uses RENDERTYPE_BEACON_BEAM_SHADER (DefaultVertexFormat.BLOCK): ZERO alpha discard,
 *   ZERO stale double-lighting (minecraft_mix_light), native linear fog, and bilinear filtering (blur=true).
 * - Uses COLOR_WRITE (depth-test ON against world terrain, depth-write OFF) so layered clouds,
 *   wall cloud, funnel collar, and ground dust puffs blend seamlessly without cutouts or z-fighting.
 * - Disables sortOnUpload and affectsCrumbling so our back-to-front puff sorting is never duplicated.
 */
public abstract class ModRenderTypes extends RenderType {

    private static final Map<ResourceLocation, RenderType> CLOUD_CACHE = new HashMap<>();
    private static final Map<ResourceLocation, RenderType> FUNNEL_CULLED_CACHE = new HashMap<>();

    private static final RenderType SKY_DOME = RenderType.create(
            "tornadostorm_sky_dome",
            DefaultVertexFormat.POSITION_COLOR,
            VertexFormat.Mode.QUADS,
            1024,
            false,
            false,
            CompositeState.builder()
                    .setShaderState(POSITION_COLOR_SHADER)
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false)
    );

    private static final RenderType LIGHTNING_ADDITIVE = RenderType.create(
            "tornadostorm_lightning_additive",
            DefaultVertexFormat.POSITION_COLOR,
            VertexFormat.Mode.QUADS,
            2048,
            false,
            false,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_LIGHTNING_SHADER)
                    .setTransparencyState(ADDITIVE_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false)
    );

    private static final RenderType RADAR_DISPLAY = RenderType.create(
            "tornadostorm_radar_display",
            DefaultVertexFormat.POSITION_COLOR,
            VertexFormat.Mode.QUADS,
            2048,
            false,
            false,
            CompositeState.builder()
                    .setShaderState(POSITION_COLOR_SHADER)
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false)
    );

    private ModRenderTypes(String name, VertexFormat format, VertexFormat.Mode mode, int bufferSize,
                           boolean affectsCrumbling, boolean sortOnUpload, Runnable setup, Runnable clear) {
        super(name, format, mode, bufferSize, affectsCrumbling, sortOnUpload, setup, clear);
    }

    /**
     * Soft translucent billboard cloud / dust / rain shaft layer (NO_CULL, blur=true, no alpha discard, COLOR_WRITE).
     */
    public static RenderType volumetricCloud(ResourceLocation texture) {
        return CLOUD_CACHE.computeIfAbsent(texture, tex -> RenderType.create(
                "tornadostorm_volumetric_cloud_" + tex.getPath().replace('/', '_'),
                DefaultVertexFormat.BLOCK,
                VertexFormat.Mode.QUADS,
                4096,
                false,
                false,
                CompositeState.builder()
                        .setShaderState(RENDERTYPE_BEACON_BEAM_SHADER)
                        .setTextureState(new RenderStateShard.TextureStateShard(tex, true, false))
                        .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                        .setCullState(NO_CULL)
                        .setWriteMaskState(COLOR_WRITE)
                        .createCompositeState(false)
        ));
    }

    /**
     * Backface-culled translucent vortex funnel layer (CULL, outward CCW winding, blur=true,
     * no alpha discard, COLOR_WRITE). Eliminates back-face overlap, vertical rips, and depth-fighting.
     */
    public static RenderType volumetricFunnelCulled(ResourceLocation texture) {
        return FUNNEL_CULLED_CACHE.computeIfAbsent(texture, tex -> RenderType.create(
                "tornadostorm_funnel_culled_" + tex.getPath().replace('/', '_'),
                DefaultVertexFormat.BLOCK,
                VertexFormat.Mode.QUADS,
                4096,
                false,
                false,
                CompositeState.builder()
                        .setShaderState(RENDERTYPE_BEACON_BEAM_SHADER)
                        .setTextureState(new RenderStateShard.TextureStateShard(tex, true, false))
                        .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                        .setCullState(CULL)
                        .setWriteMaskState(COLOR_WRITE)
                        .createCompositeState(false)
        ));
    }

    /**
     * Smooth gradient sky overcast dome (no texture, no lighting, no hard edges).
     */
    public static RenderType skyDome() {
        return SKY_DOME;
    }

    /**
     * Additive glowing 3D lightning bolt shader (no discard, blends additively over storm clouds).
     */
    public static RenderType lightningAdditive() {
        return LIGHTNING_ADDITIVE;
    }

    /**
     * Emissive 3D Doppler Weather Radar display surface (POSITION_COLOR, crisp unlit pixels, GL4ES safe).
     */
    public static RenderType radarDisplay() {
        return RADAR_DISPLAY;
    }
}
