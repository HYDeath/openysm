package com.elfmcys.yesstevemodel.mixin.client;

import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.feature.FeatureRendererMap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import rip.ysm.gpu.skin.YsmSkinFeature;

/**
 * Registers the GPU skinning feature with every vanilla FeatureRenderDispatcher (world and picture-in-picture previews alike;
 * only the world path ever submits to it).
 */
@Mixin(FeatureRenderDispatcher.class)
public abstract class FeatureRenderDispatcherMixin {
    @Shadow
    @Final
    private FeatureRendererMap featureRenderers;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void ysm$registerSkinFeature(CallbackInfo ci) {
        this.featureRenderers.put(YsmSkinFeature.TYPE, new YsmSkinFeature.Renderer());
    }
}
