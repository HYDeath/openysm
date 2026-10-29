package com.elfmcys.yesstevemodel.mixin.client;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.access.IEntityRenderDispatcher;
import com.elfmcys.yesstevemodel.capability.VehicleCapability;
import com.elfmcys.yesstevemodel.client.renderer.CustomFishingHookRenderer;
import com.elfmcys.yesstevemodel.client.renderer.CustomProjectileRenderer;
import com.elfmcys.yesstevemodel.client.renderer.CustomVehicleRenderer;
import com.elfmcys.yesstevemodel.client.renderer.EntityRenderStateBindings;
import com.elfmcys.yesstevemodel.client.renderer.EtfRenderStateGuard;
import com.elfmcys.yesstevemodel.client.renderer.ModelPreviewRenderer;
import com.elfmcys.yesstevemodel.client.renderer.RenderContext;
import com.elfmcys.yesstevemodel.client.renderer.RendererManager;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.entity.projectile.Projectile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherMixin implements IEntityRenderDispatcher {

    @Override
    @Unique
    public Entity ysm$getEntityForState(EntityRenderState state) {
        return EntityRenderStateBindings.get(state);
    }

    @WrapWithCondition(
            method = "submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lnet/minecraft/client/renderer/state/level/CameraRenderState;DDDLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"
            )
    )
    private boolean ysm$wrapEntityRendererSubmit(
            EntityRenderer<?, ?> renderer,
            EntityRenderState state,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            CameraRenderState cameraState
    ) {
        if (!YesSteveModel.isAvailable()) {
            return true;
        }
        Entity entity = EntityRenderStateBindings.get(state);
        if (entity == null) {
            return true;
        }

        float partialTick = Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(true);
        boolean otherEntity = !(entity instanceof net.minecraft.world.entity.player.Player);
        long hookStart = otherEntity ? com.elfmcys.yesstevemodel.client.perf.YsmPerf.start() : 0L;
        try {
        if (entity instanceof Projectile projectile) {
            if (GeneralConfig.DISABLE_PROJECTILE_MODEL.get()) {
                return true;
            }
            rip.ysm.render.YsmBufferSource bufferSource = rip.ysm.render.YsmBufferSource.immediate();
            int packedLight = state.lightCoords;
            RenderContext.enter(collector, cameraState);
            try {
                if (projectile instanceof FishingHook fishingHook) {
                    return CustomFishingHookRenderer.tryRenderCustomHook(fishingHook, state, partialTick, poseStack, bufferSource, packedLight);
                }
                return CustomProjectileRenderer.renderProjectile(projectile, state, partialTick, poseStack, bufferSource, packedLight);
            } finally {
                bufferSource.release();
                RenderContext.exit();
            }
        }

        if (GeneralConfig.DISABLE_VEHICLE_MODEL.get()) {
            return true;
        }

        // Passenger bone pose only. Does not touch the render state ETF already mounted.
        ModelPreviewRenderer.renderVehicleModel(entity, poseStack, partialTick);
        if (!ysm$vehicleModelReady(entity)) {
            return true;
        }

        rip.ysm.render.YsmBufferSource bufferSource = rip.ysm.render.YsmBufferSource.immediate();
        int packedLight = state.lightCoords;
        RenderContext.enter(collector, cameraState);
        try {
            Object savedEtfState = EtfRenderStateGuard.capture(state);
            try {
                RendererManager.getVehicleRenderer().extractRenderState(entity, state, partialTick);
            } finally {
                EtfRenderStateGuard.restore(state, savedEtfState);
            }
            return CustomVehicleRenderer.renderVehicle(entity, state, entity.getRotationVector().x, partialTick, poseStack, bufferSource, packedLight);
        } finally {
            bufferSource.release();
            RenderContext.exit();
        }
        } finally {
            if (otherEntity) {
                com.elfmcys.yesstevemodel.client.perf.YsmPerf.addHook(com.elfmcys.yesstevemodel.client.perf.YsmPerf.elapsed(hookStart));
            }
        }
    }

    @Unique
    private static boolean ysm$vehicleModelReady(Entity entity) {
        return VehicleCapability.findExisting(entity)
                .filter(cap -> cap.isModelInitialized() && cap.isModelReady())
                .isPresent();
    }
}
