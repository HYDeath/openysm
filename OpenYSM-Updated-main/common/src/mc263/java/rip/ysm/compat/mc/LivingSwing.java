package rip.ysm.compat.mc;

import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.component.SwingAnimation;

public final class LivingSwing {
    private LivingSwing() {
    }

    public static boolean swinging(LivingEntity entity) {
        return entity.isSwinging();
    }

    public static InteractionHand hand(LivingEntity entity) {
        LivingEntity.SwingDescription swing = entity.getCurrentSwing();
        return swing == null ? InteractionHand.MAIN_HAND : swing.hand();
    }

    public static float progress(LivingEntity entity, float partialTick) {
        return entity.getSwingAnimation(partialTick);
    }

    public static void swing(LivingEntity entity, InteractionHand hand) {
        entity.swing(hand, SwingAnimation.DEFAULT, true);
    }
}
