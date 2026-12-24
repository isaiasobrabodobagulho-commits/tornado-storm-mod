package com.tornadostorm.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.tornadostorm.entity.DebrisBlockEntity;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Renders tumbling 3D blocks caught inside the tornado vortex.
 */
public class DebrisBlockRenderer extends EntityRenderer<DebrisBlockEntity> {

    private final BlockRenderDispatcher blockRenderer;

    public DebrisBlockRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.blockRenderer = context.getBlockRenderDispatcher();
        this.shadowRadius = 0.0F;
    }

    @Override
    public void render(DebrisBlockEntity entity, float entityYaw, float partialTick,
                       PoseStack poseStack, MultiBufferSource bufferSource, int packedLight) {
        BlockState state = entity.getBlockState();
        if (state.getRenderShape() == RenderShape.INVISIBLE) {
            return;
        }

        poseStack.pushPose();
        float rx = Mth.lerp(partialTick, entity.prevSpinX, entity.spinX);
        float ry = Mth.lerp(partialTick, entity.prevSpinY, entity.spinY);
        float rz = Mth.lerp(partialTick, entity.prevSpinZ, entity.spinZ);

        poseStack.translate(0.0D, 0.45D, 0.0D);
        poseStack.mulPose(Axis.XP.rotationDegrees(rx));
        poseStack.mulPose(Axis.YP.rotationDegrees(ry));
        poseStack.mulPose(Axis.ZP.rotationDegrees(rz));
        poseStack.scale(0.82F, 0.82F, 0.82F);
        poseStack.translate(-0.5D, -0.5D, -0.5D);

        this.blockRenderer.renderSingleBlock(state, poseStack, bufferSource, packedLight, OverlayTexture.NO_OVERLAY);
        poseStack.popPose();
    }

    @Override
    public ResourceLocation getTextureLocation(DebrisBlockEntity entity) {
        return TextureAtlas.LOCATION_BLOCKS;
    }
}
