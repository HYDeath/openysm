package com.elfmcys.yesstevemodel.mixin.client;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.entity.EntityRenderCache;
import com.elfmcys.yesstevemodel.client.perf.YsmPerf;
import com.elfmcys.yesstevemodel.client.renderer.ModelPreviewRenderer;
import com.elfmcys.yesstevemodel.util.EyeCamera;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelExtractor.class)
public class WorldRendererMixin {

    // 26.3 把 LevelRenderer.extractLevel 挪到了 LevelExtractor.extract，签名未变。
    @Inject(method = "extract", at = @At("HEAD"))
    private void ysm$beginLevelExtraction(DeltaTracker deltaTracker, Camera camera, float partialTick, CallbackInfo ci) {
        if (YesSteveModel.isAvailable()) {
            YsmPerf.frame();
            Minecraft minecraft = Minecraft.getInstance();
            // Camera type can stay first person after the lens leaves the eyes. Only an eye-locked
            // camera should suppress the local third-person pose; hands still use their own flag.
            boolean firstPerson = EyeCamera.lockedOn(minecraft.player, camera, partialTick);
            ModelPreviewRenderer.setFirstPersonMode(firstPerson);
            long started = YsmPerf.start();
            EntityRenderCache.tick(partialTick);
            YsmPerf.addTick(YsmPerf.elapsed(started));
        }
    }
}
