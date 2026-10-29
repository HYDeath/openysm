package rip.ysm.compat.mc;

import com.mojang.blaze3d.vertex.PoseStack;
import org.joml.Quaternionfc;

public final class Poses {
    private Poses() {
    }

    public static void rotate(PoseStack poseStack, Quaternionfc rotation) {
        poseStack.mulPose(rotation);
    }
}
