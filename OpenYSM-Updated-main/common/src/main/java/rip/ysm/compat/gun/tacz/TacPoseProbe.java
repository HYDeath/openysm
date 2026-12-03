package rip.ysm.compat.gun.tacz;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Method;

/**
 * Optional bridge to TACZ's {@code cn.sh1rocu.tacz.compat.GunPoseProbe} (investigation step D).
 *
 * <p>The YSM body path opens a {@code ysm-body} frame at the item layer, so TACZ's gun-local stages are logged
 * relative to the same body-space reference. Resolved once; when TACZ is missing, is too old, or diagnostics are
 * off, every call is a single boolean check.
 */
public final class TacPoseProbe {
    private static final Method BEGIN;
    private static final Method MARK;
    private static final Method END;
    private static final boolean ENABLED;
    private static final Class<?> GUN_TYPE;

    static {
        Method begin = null, mark = null, end = null;
        Class<?> gunType = null;
        boolean enabled = false;
        try {
            Class<?> probe = Class.forName("cn.sh1rocu.tacz.compat.GunPoseProbe");
            begin = probe.getMethod("begin", String.class, LivingEntity.class, PoseStack.class, String.class);
            mark = probe.getMethod("mark", String.class, PoseStack.class);
            end = probe.getMethod("end");
            enabled = (boolean) probe.getMethod("isEnabled").invoke(null);
            gunType = Class.forName("com.tacz.guns.api.item.IGun");
        } catch (Throwable ignored) {
            // TACZ absent or older than the probe.
        }
        BEGIN = begin;
        MARK = mark;
        END = end;
        GUN_TYPE = gunType;
        ENABLED = enabled && begin != null && mark != null && end != null && gunType != null;
    }

    private TacPoseProbe() {
    }

    public static boolean isEnabled() {
        return ENABLED;
    }

    /** True for a TACZ gun item (after proxy rebuild); false whenever the probe is disabled. */
    public static boolean isGun(ItemStack stack) {
        return ENABLED && stack != null && !stack.isEmpty() && GUN_TYPE.isInstance(stack.getItem());
    }

    public static void begin(String owner, LivingEntity entity, PoseStack poseStack, String context) {
        if (!ENABLED) return;
        try {
            BEGIN.invoke(null, owner, entity, poseStack, context);
        } catch (Throwable ignored) {
        }
    }

    public static void mark(String stage, PoseStack poseStack) {
        if (!ENABLED) return;
        try {
            MARK.invoke(null, stage, poseStack);
        } catch (Throwable ignored) {
        }
    }

    public static void end() {
        if (!ENABLED) return;
        try {
            END.invoke(null);
        } catch (Throwable ignored) {
        }
    }
}
