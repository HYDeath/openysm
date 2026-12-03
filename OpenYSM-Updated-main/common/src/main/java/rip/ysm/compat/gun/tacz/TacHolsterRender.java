package rip.ysm.compat.gun.tacz;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.world.entity.LivingEntity;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Optional bridge to TACZ's {@code cn.sh1rocu.tacz.compat.HolsteredGunRender}: draws TACZ holstered guns
 * (off-hand gun at the hip, non-selected hotbar guns on the back) on YSM bodies.
 *
 * <p>TACZ draws them from vanilla's {@code ItemInHandLayer}, which never runs for a player YSM renders.
 * Resolved once; a TACZ build without the entry point (or no TACZ) makes every call a no-op.
 */
public final class TacHolsterRender {
    private static final MethodHandle SUBMIT = resolve();
    private static boolean failed;

    private TacHolsterRender() {
    }

    private static MethodHandle resolve() {
        try {
            Class<?> type = Class.forName("cn.sh1rocu.tacz.compat.HolsteredGunRender");
            return MethodHandles.publicLookup().findStatic(type, "submitFromBodyRoot",
                    MethodType.methodType(void.class, LivingEntity.class, PoseStack.class, SubmitNodeCollector.class, int.class));
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean isAvailable() {
        return SUBMIT != null && !failed;
    }

    /** @param bodyRootPose pose after the body rotations, feet at the origin, y up; restored on return. */
    public static void submit(LivingEntity entity, PoseStack bodyRootPose, SubmitNodeCollector collector, int packedLight) {
        if (!isAvailable()) return;
        try {
            SUBMIT.invokeExact(entity, bodyRootPose, collector, packedLight);
        } catch (Throwable error) {
            // Never break player rendering for an optional cosmetic; stop calling after the first failure.
            failed = true;
            com.elfmcys.yesstevemodel.YesSteveModel.LOGGER.warn("[YsmTaczDiag] holstered TACZ gun rendering disabled", error);
        }
    }
}
