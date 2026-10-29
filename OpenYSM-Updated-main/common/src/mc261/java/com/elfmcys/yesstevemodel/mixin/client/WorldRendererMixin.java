package com.elfmcys.yesstevemodel.mixin.client;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.entity.EntityRenderCache;
import com.elfmcys.yesstevemodel.client.perf.YsmPerf;
import com.elfmcys.yesstevemodel.client.renderer.ModelPreviewRenderer;
import com.elfmcys.yesstevemodel.util.EyeCamera;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public class WorldRendererMixin {

    @Inject(method = "extractLevel", at = @At("HEAD"))
    private void ysm$beginLevelExtraction(DeltaTracker deltaTracker, Camera camera, float partialTick, CallbackInfo ci) {
        if (YesSteveModel.isAvailable()) {
            YsmPerf.frame();
            Minecraft minecraft = Minecraft.getInstance();
            boolean firstPerson = EyeCamera.lockedOn(minecraft.player, camera, partialTick);
            ModelPreviewRenderer.setFirstPersonMode(firstPerson);
            long started = YsmPerf.start();
            EntityRenderCache.tick(partialTick);
            YsmPerf.addTick(YsmPerf.elapsed(started));
        }
    }

    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void ysm$endLevelRender(CallbackInfo ci) {
        if (YesSteveModel.isAvailable()) {
            EntityRenderCache.clear();
            ModelPreviewRenderer.setFirstPersonMode(false);
        }
    }
}
