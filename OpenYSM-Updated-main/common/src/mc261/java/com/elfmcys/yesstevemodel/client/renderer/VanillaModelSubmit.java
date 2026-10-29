package com.elfmcys.yesstevemodel.client.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.player.PlayerCapeModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;

public final class VanillaModelSubmit {
    private VanillaModelSubmit() {
    }

    public static void submitCape(SubmitNodeCollector collector, PlayerCapeModel model, AvatarRenderState state, PoseStack poseStack, RenderType renderType, int light, int overlay, int outlineColor) {
        collector.submitModel(model, state, poseStack, renderType, light, overlay, outlineColor, (ModelFeatureRenderer.CrumblingOverlay) null);
    }
}
