package com.elfmcys.yesstevemodel.geckolib3.util;

import com.elfmcys.yesstevemodel.geckolib3.core.processor.IBone;
import com.mojang.blaze3d.vertex.PoseStack;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** An item on a locator that a model scales to nothing is not worked out: nobody could see it. */
class HiddenLocatorTest {

    private static IBone bone(float x, float y, float z) {
        return (IBone) Proxy.newProxyInstance(IBone.class.getClassLoader(), new Class<?>[]{IBone.class}, (self, method, args) -> switch (method.getName()) {
            case "getScaleX" -> x;
            case "getScaleY" -> y;
            case "getScaleZ" -> z;
            case "getPivotX", "getPivotY", "getPivotZ", "getPositionX", "getPositionY", "getPositionZ" -> 3.0f;
            default -> method.getReturnType() == float.class ? 0.0f : null;
        });
    }

    private static boolean hidden(IBone... bones) {
        return RenderUtils.prepMatrixForLocator(new PoseStack(), List.of(bones));
    }

    private static final IBone SEEN = bone(1, 1, 1), GONE = bone(0, 0, 0);

    @Test
    void theLocatorItselfCanHide() {
        assertTrue(hidden(SEEN, GONE));
        assertTrue(hidden(GONE));
    }

    @Test
    void aBoneAboveItHidesAsBefore() {
        assertTrue(hidden(GONE, SEEN));
        assertTrue(hidden(SEEN, GONE, SEEN));
        assertTrue(hidden(GONE, GONE));
    }

    @Test
    void whatCanBeSeenStays() {
        assertFalse(hidden(SEEN));
        assertFalse(hidden(SEEN, SEEN, SEEN));
        assertFalse(hidden(SEEN, bone(0.01f, 0.01f, 0.01f)));
        assertFalse(hidden(SEEN, bone(0, 1, 1)), "flat is not hidden");
    }

    @Test
    void theOthersGetTheSameMatrixAsBefore() {
        PoseStack pose = new PoseStack(), wanted = new PoseStack(); // elytra, parrot, helmet and preview only use the matrix
        IBone last = bone(0.5f, 2, 1);
        RenderUtils.prepMatrixForLocator(pose, List.of(SEEN, last));
        RenderUtils.prepMatrixForBone(wanted, SEEN);
        RenderUtils.translateMatrixToBone(wanted, last);
        RenderUtils.translateToPivotPoint(wanted, last);
        RenderUtils.rotateMatrixAroundBone(wanted, last);
        RenderUtils.scaleMatrixForBone(wanted, last);
        assertTrue(new Matrix4f(pose.last().pose()).equals(wanted.last().pose(), 1.0e-6f));
    }
}
