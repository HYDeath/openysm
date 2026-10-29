package com.elfmcys.yesstevemodel.util;

import com.elfmcys.yesstevemodel.client.event.LocalPlayerBodyPolicy;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * True only when the rendered player is the camera entity and the lens is still in that player's eyes.
 * Camera type staying on first person is not enough: freecam and spectator moves keep that flag.
 */
public final class EyeCamera {

    private EyeCamera() {
    }

    public static boolean lockedOn(Player player, Camera camera, float partialTick) {
        if (player == null || camera == null) {
            return false;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.options == null || !minecraft.options.getCameraType().isFirstPerson()) {
            return false;
        }
        if (camera.entity() != player || camera.isDetached() || player.isSleeping()) {
            return false;
        }
        if (!camera.isInitialized()) {
            return true;
        }
        Vec3 eye = player.getEyePosition(partialTick);
        Vec3 at = camera.position();
        if (eye == null || at == null) {
            return false;
        }
        return LocalPlayerBodyPolicy.eyeLocked(true, true, false, false, at.distanceToSqr(eye));
    }
}
