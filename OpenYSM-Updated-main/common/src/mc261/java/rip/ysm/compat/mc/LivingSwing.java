package rip.ysm.compat.mc;

import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;

public final class LivingSwing {
    private LivingSwing() {
    }

    public static boolean swinging(LivingEntity entity) {
        return entity.swinging;
    }

    public static InteractionHand hand(LivingEntity entity) {
        return entity.swingingArm == null ? InteractionHand.MAIN_HAND : entity.swingingArm;
    }

    public static float progress(LivingEntity entity, float partialTick) {
        return entity.getAttackAnim(partialTick);
    }

    public static void swing(LivingEntity entity, InteractionHand hand) {
        entity.swing(hand, true);
    }
}
