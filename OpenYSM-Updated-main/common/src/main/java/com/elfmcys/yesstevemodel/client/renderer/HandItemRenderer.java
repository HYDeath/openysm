package com.elfmcys.yesstevemodel.client.renderer;

import rip.ysm.render.YsmBufferSource;

import com.elfmcys.yesstevemodel.capability.PlayerCapability;
import com.elfmcys.yesstevemodel.client.entity.PlayerGeoEntity;
import com.elfmcys.yesstevemodel.client.model.ModelAssembly;
import com.elfmcys.yesstevemodel.event.api.SpecialPlayerRenderEvent;
import com.elfmcys.yesstevemodel.geckolib3.geo.LayerTypeConstants;
import com.elfmcys.yesstevemodel.geckolib3.geo.NativeModelRenderer;
import com.elfmcys.yesstevemodel.geckolib3.geo.animated.AnimatedGeoModel;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.HumanoidArm;

public class HandItemRenderer {

    private PlayerGeoEntity geoModel = null;

    public void renderHandItem(LocalPlayer localPlayer, ModelAssembly modelAssembly, PlayerCapability capability, HumanoidArm arm, PoseStack poseStack, YsmBufferSource bufferSource, SubmitNodeCollector collector, int packedLight, float partialTick) {
        AnimatedGeoModel model;
        if (this.geoModel == null || this.geoModel.getEntity() != localPlayer) {
            this.geoModel = new PlayerGeoEntity(localPlayer, capability);
        }
        ModelPreviewRenderer.setFirstPersonHandMode(true);
        try {
            this.geoModel.tickModel();
            if (this.geoModel.processAnimation(partialTick) == null || (model = this.geoModel.getCurrentModel()) == null) {
                return;
            }
            SpecialPlayerRenderEvent event = new SpecialPlayerRenderEvent(localPlayer, capability, capability.getModelId());
            if (SpecialPlayerRenderEvent.post(event).isFalse()) {
                return;
            }
            Identifier Identifier = event.getTextureLocation() == null ? capability.getTextureLocation() : event.getTextureLocation();
            int textureIndex = event.getTextureLocation() == null ? capability.getTextureIndex() : 0;
            RenderType renderType = CustomEntityTranslucentRenderType.get(Identifier);
            int renderPartMask = arm == HumanoidArm.LEFT ? LayerTypeConstants.TYPE_LEFT : LayerTypeConstants.TYPE_RIGHT;
            poseStack.pushPose();
            if (arm == HumanoidArm.LEFT) {
                poseStack.translate(0.25d, 1.8d, 0.0d);
            } else {
                poseStack.translate(-0.25d, 1.8d, 0.0d);
            }
            poseStack.scale(-1.0f, -1.0f, 1.0f);
            if (collector != null) {
                AnimatedGeoModel submittedModel = model;
                collector.submitCustomGeometry(poseStack, renderType, (pose, buffer) -> NativeModelRenderer.renderMesh(buffer, pose, submittedModel.getGeoModel(), submittedModel.getMatrixData(), submittedModel.getAbsPivotData(), textureIndex, renderPartMask, packedLight, OverlayTexture.NO_OVERLAY, 1.0f, 1.0f, 1.0f, 1.0f, Identifier));
            } else {
                VertexConsumer buffer = bufferSource.getBuffer(renderType);
                NativeModelRenderer.renderMesh(buffer, poseStack.last(), model.getGeoModel(), model.getMatrixData(), model.getAbsPivotData(), textureIndex, renderPartMask, packedLight, OverlayTexture.NO_OVERLAY, 1.0f, 1.0f, 1.0f, 1.0f, Identifier);
            }
            poseStack.popPose();
        } finally {
            ModelPreviewRenderer.setFirstPersonHandMode(false);
        }
    }
}
