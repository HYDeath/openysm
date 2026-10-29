package com.elfmcys.yesstevemodel.mixin.client;

import com.elfmcys.yesstevemodel.client.renderer.CustomPlayerRenderer;
import com.elfmcys.yesstevemodel.client.renderer.ModelPreviewRenderer;
import com.elfmcys.yesstevemodel.client.renderer.PreviewEntityRegistry;
import com.elfmcys.yesstevemodel.client.renderer.RenderContext;
import com.elfmcys.yesstevemodel.client.renderer.RendererManager;
import com.elfmcys.yesstevemodel.event.api.SpecialPlayerRenderEvent;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.pip.GuiEntityRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GuiEntityRenderer.class)
public class GuiEntityRendererMixin {

    // CallbackInfo only: 26.1.2 renderToTexture has no SubmitNodeCollector parameter.
    @Inject(method = "renderToTexture*", at = @At("HEAD"))
    private void ysm$enterPreviewMode(CallbackInfo ci) {
        ModelPreviewRenderer.setPreviewMode(true);
    }

    @Inject(method = "renderToTexture*", at = @At("RETURN"))
    private void ysm$exitPreviewMode(CallbackInfo ci) {
        ModelPreviewRenderer.setPreviewMode(false);
    }

    @Redirect(
            method = "renderToTexture*",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lnet/minecraft/client/renderer/state/level/CameraRenderState;DDDLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V"
            )
    )
    private void ysm$redirectPreviewDispatch(
            EntityRenderDispatcher dispatcher,
            EntityRenderState state,
            CameraRenderState cameraState,
            double x, double y, double z,
            PoseStack poseStack,
            SubmitNodeCollector collector
    ) {
        PreviewEntityRegistry.Entry entry = PreviewEntityRegistry.getEntry(state);
        if (entry != null && entry.animatable() != null && state instanceof AvatarRenderState playerState) {
            try {
                rip.ysm.render.YsmBufferSource bufferSource = rip.ysm.render.YsmBufferSource.immediate();
                RenderContext.enter(collector, cameraState);
                try {
                    if (entry.beforeEntity() != null) {
                        entry.beforeEntity().render(poseStack, bufferSource, state.lightCoords);
                    }
                    CustomPlayerRenderer renderer = RendererManager.getPlayerRenderer();
                    float framePartialTick = Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false);
                    Identifier textureOverride = null;
                    if (entry.animatable().getEntity() instanceof Player player) {
                        SpecialPlayerRenderEvent textureEvent = new SpecialPlayerRenderEvent(player, entry.animatable(), entry.animatable().getModelId());
                        if (SpecialPlayerRenderEvent.post(textureEvent).isFalse()) {
                            return;
                        }
                        textureOverride = textureEvent.getTextureLocation();
                    }
                    renderer.renderEntityWithTexture(entry.animatable(), playerState, textureOverride, 0.0f, framePartialTick, poseStack, bufferSource, state.lightCoords);
                    if (entry.afterEntity() != null) {
                        entry.afterEntity().render(poseStack, bufferSource, state.lightCoords);
                    }
                } finally {
                    bufferSource.release();
                    RenderContext.exit();
                }
            } finally {
                PreviewEntityRegistry.remove(state);
            }
            return;
        }
        dispatcher.submit(state, cameraState, x, y, z, poseStack, collector);
    }
}
