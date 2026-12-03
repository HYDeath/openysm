package com.elfmcys.yesstevemodel.client.renderer;

import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.jetbrains.annotations.Nullable;

public final class RenderContext {
    private static final ThreadLocal<SubmitNodeCollector> COLLECTOR = new ThreadLocal<>();
    private static final ThreadLocal<CameraRenderState> CAMERA = new ThreadLocal<>();
    /** Outline (glowing) colour of the entity being rendered, 0 = none. */
    private static final ThreadLocal<int[]> OUTLINE = ThreadLocal.withInitial(() -> new int[1]);

    private RenderContext() {
    }

    public static void enter(SubmitNodeCollector collector, CameraRenderState cameraState) {
        enter(collector, cameraState, 0);
    }

    /** @param outlineColor the entity's {@code EntityRenderState.outlineColor}: when non-zero the model is also drawn into the outline pass */
    public static void enter(SubmitNodeCollector collector, CameraRenderState cameraState, int outlineColor) {
        COLLECTOR.set(collector);
        CAMERA.set(cameraState);
        OUTLINE.get()[0] = outlineColor;
    }

    public static void exit() {
        COLLECTOR.remove();
        CAMERA.remove();
        OUTLINE.get()[0] = 0;
    }

    public static int outlineColor() {
        return OUTLINE.get()[0];
    }

    @Nullable
    public static SubmitNodeCollector collector() {
        return COLLECTOR.get();
    }

    @Nullable
    public static CameraRenderState camera() {
        return CAMERA.get();
    }
}
