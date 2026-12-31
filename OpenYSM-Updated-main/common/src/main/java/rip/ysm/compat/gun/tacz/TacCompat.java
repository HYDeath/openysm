package rip.ysm.compat.gun.tacz;

import com.elfmcys.yesstevemodel.client.animation.molang.CtrlBinding;
import com.elfmcys.yesstevemodel.client.entity.LivingAnimatable;
import com.elfmcys.yesstevemodel.geckolib3.core.builder.ILoopType;
import com.elfmcys.yesstevemodel.geckolib3.core.event.predicate.AnimationEvent;
import com.elfmcys.yesstevemodel.geckolib3.core.enums.PlayState;
import com.elfmcys.yesstevemodel.geckolib3.geo.animated.AnimatedGeoModel;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.architectury.injectables.annotations.ExpectPlatform;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

public final class TacCompat {

    private TacCompat() {
    }

    public static ItemStack rebuildProxyItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return stack;
        return Proxies.GUNS.rebuild(stack);
    }

    /** A class of its own, so that nothing of TACZ is loaded before the first item is asked about. */
    private static final class Proxies {
        private static final ProxyItems<ItemStack> GUNS = new ProxyItems<>(ItemStack.class, "com.tacz.guns.client.util.ProxyGunRebuilder", "tryRebuild");
    }

    @ExpectPlatform
    public static boolean isLoaded() {
        throw new AssertionError();
    }

    /** Whether the player of this game aims with a gun of TACZ. */
    @ExpectPlatform
    public static boolean isLocalPlayerAiming() {
        throw new AssertionError();
    }

    @ExpectPlatform
    public static void registerControllerFunctions(CtrlBinding binding) {
        throw new AssertionError();
    }

    @ExpectPlatform
    public static void applyItemTransform(ItemStack stack, AnimatedGeoModel model, LivingEntity entity, PoseStack poseStack, int packedLightIn, float partialTicks) {
        throw new AssertionError();
    }

    @ExpectPlatform
    public static PlayState handleTaczAnimState(LivingEntity entity, AnimationEvent<? extends LivingAnimatable<?>> event, String animation, ILoopType loopType) {
        throw new AssertionError();
    }

    @ExpectPlatform
    public static PlayState handleGunHoldAnimState(ItemStack stack, AnimationEvent<? extends LivingAnimatable<?>> event) {
        throw new AssertionError();
    }

    @ExpectPlatform
    public static PlayState handleGunActionAnimState(ItemStack stack, AnimationEvent<? extends LivingAnimatable<?>> event) {
        throw new AssertionError();
    }

    @ExpectPlatform
    public static void handleGunSound(LivingEntity entity, ItemStack stack) {
        throw new AssertionError();
    }

    @ExpectPlatform
    public static void handleItemSound(ItemStack stack) {
        throw new AssertionError();
    }

    @ExpectPlatform
    public static Identifier getGunTexture(ItemStack stack) {
        throw new AssertionError();
    }
}
