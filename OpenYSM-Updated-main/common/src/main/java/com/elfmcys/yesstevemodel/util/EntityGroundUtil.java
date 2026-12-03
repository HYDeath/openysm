package com.elfmcys.yesstevemodel.util;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;

/**
 * Packet-only NPCs (FancyNpcs fake players) are spawned with the on-ground flag left false and never
 * receive a movement packet that corrects it, so every "!onGround" animation (jump, fall) would play
 * forever. For remote entities that are not moving vertically, a block directly under the hitbox counts
 * as standing on the ground.
 */
public final class EntityGroundUtil {
    private EntityGroundUtil() {
    }

    public static boolean onGround(Entity entity) {
        if (entity.onGround()) {
            return true;
        }
        if (entity instanceof LocalPlayer || entity.isPassenger() || entity.isInWater()) {
            return false;
        }
        if (Math.abs(entity.getY() - entity.yo) > 1.0E-4) {
            return false;
        }
        return !entity.level().noCollision(entity, entity.getBoundingBox().move(0.0, -0.06, 0.0));
    }
}
