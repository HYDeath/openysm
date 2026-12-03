package com.elfmcys.yesstevemodel.client.event;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.capability.PlayerCapability;
import com.elfmcys.yesstevemodel.client.renderer.ModelPreviewRenderer;
import com.elfmcys.yesstevemodel.client.renderer.RenderContext;
import com.elfmcys.yesstevemodel.client.renderer.RendererManager;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import com.elfmcys.yesstevemodel.util.EyeCamera;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.player.Player;
import rip.ysm.compat.mc.McClient;
import rip.ysm.compat.oculus.OculusCompat;
import rip.ysm.compat.xaero.RadarIconGuard;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class ReplacePlayerRenderEvent {

    private static final Set<String> brokenModelLog = ConcurrentHashMap.newKeySet();

    private ReplacePlayerRenderEvent() {
    }

    public static boolean onRenderPlayerPre(Player entity, AvatarRenderState renderState, float partialTick, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState cameraState) {
        if (!YesSteveModel.isAvailable() || RadarIconGuard.isActive()) {
            return false;
        }
        LocalPlayer localPlayer = Minecraft.getInstance().player;
        if (entity.equals(localPlayer) && GeneralConfig.DISABLE_SELF_MODEL.get().booleanValue()) {
            return false;
        }
        if ((!entity.equals(localPlayer) && GeneralConfig.DISABLE_OTHER_MODEL.get().booleanValue()) || entity.isSpectator()) {
            return false;
        }
        if (localPlayer != null && !entity.equals(localPlayer) && ysm$beyondModelDistance(localPlayer, entity)) {
            return false;
        }
        boolean[] cancelled = {false};
        PlayerCapability.get(entity).ifPresent(cap -> {
            if (!cap.isModelActive()) {
                return;
            }
            boolean hideHead = false;
            if (entity.equals(localPlayer)) {
                boolean preview = ModelPreviewRenderer.isPreview() || ModelPreviewRenderer.isExtraPlayer();
                // Shadow passes still submit the local player while the game camera sits in the eyes.
                // The shadow needs the whole model, including the head.
                boolean eyeLocked = !preview && !OculusCompat.isPBRActive() && cameraLockedOnEyes(entity, partialTick);
                LocalPlayerBodyPolicy.Body decision = LocalPlayerBodyPolicy.choose(true, preview, eyeLocked, true);
                if (decision == LocalPlayerBodyPolicy.Body.VANILLA_FIRST_PERSON) {
                    return;
                }
                hideHead = decision == LocalPlayerBodyPolicy.Body.YSM_HIDE_HEAD;
            }
            cancelled[0] = true;
            if (hideHead) {
                LocalPlayerBodyPolicy.beginEyeBody();
            }
            rip.ysm.render.YsmBufferSource bufferSource = rip.ysm.render.YsmBufferSource.immediate();
            // Glowing players and NPCs: vanilla draws their outline from the submitted model; YSM's geometry has to opt in.
            RenderContext.enter(collector, cameraState, ModelPreviewRenderer.isPreview() ? 0 : renderState.outlineColor);
            long started = com.elfmcys.yesstevemodel.client.perf.YsmPerf.start();
            long before = com.elfmcys.yesstevemodel.client.perf.YsmPerf.allocated();
            try {
                int packedLight = ModelPreviewRenderer.isPreview()
                        ? 0x00F000F0
                        : renderState.lightCoords;
                RendererManager.getPlayerRenderer().render(entity, renderState, entity.getYRot(), ModelPreviewRenderer.isPreview() ? 1.0f : partialTick, poseStack, bufferSource, packedLight);
                bufferSource.release();
            } catch (Throwable renderFailure) {
                String modelId = cap.getModelId();
                if (brokenModelLog.add(modelId == null ? "" : modelId)) {
                    YesSteveModel.LOGGER.error("[YSM] skipped broken model render: {}", modelId, renderFailure);
                }
            } finally {
                if (hideHead) {
                    LocalPlayerBodyPolicy.endEyeBody();
                }
                com.elfmcys.yesstevemodel.client.perf.YsmPerf.addPlayer(com.elfmcys.yesstevemodel.client.perf.YsmPerf.elapsed(started));
                long after = com.elfmcys.yesstevemodel.client.perf.YsmPerf.allocated();
                if (before >= 0L && after >= before) {
                    com.elfmcys.yesstevemodel.client.perf.YsmPerf.addPlayerBytes(after - before);
                }
                RenderContext.exit();
            }
        });
        return cancelled[0];
    }

    private static boolean cameraLockedOnEyes(Player player, float partialTick) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.gameRenderer == null) {
            return false;
        }
        Camera camera = McClient.mainCamera(minecraft.gameRenderer);
        return EyeCamera.lockedOn(player, camera, partialTick);
    }

    private static boolean ysm$beyondModelDistance(net.minecraft.world.entity.player.Player camera, Player entity) {
        int limit = 128;
        if (GeneralConfig.MODEL_RENDER_DISTANCE != null) {
            try {
                limit = GeneralConfig.MODEL_RENDER_DISTANCE.get();
            } catch (Throwable ignored) {
                limit = 128;
            }
        }
        if (limit <= 0 || camera.level() != entity.level()) {
            return false;
        }
        double max = (double) limit * (double) limit;
        return camera.distanceToSqr(entity) > max;
    }
}
