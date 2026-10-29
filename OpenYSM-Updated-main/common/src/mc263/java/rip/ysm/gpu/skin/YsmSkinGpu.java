package rip.ysm.gpu.skin;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.renderer.ModelPreviewRenderer;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import com.elfmcys.yesstevemodel.geckolib3.geo.NativeModelRenderer;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.jetbrains.annotations.Nullable;
import rip.ysm.compat.oculus.OculusCompat;

/**
 * Decides, per submitted skin job, whether the model is drawn by the GPU (persistent vertex buffer + bone texture, skinned in
 * the vertex shader) or by the CPU replay path. Anything unusual stays on the CPU path, which is the reference behaviour.
 */
public final class YsmSkinGpu {
    // -Dysm.gpuskin=0 forces the CPU path from the start; setForcedOff lets a test harness flip it at runtime for A/B screenshots
    private static volatile boolean forcedOff = isOff(System.getProperty("ysm.gpuskin"));
    private static volatile boolean disabled;

    private YsmSkinGpu() {
    }

    public static void setForcedOff(boolean off) {
        forcedOff = off;
    }

    private static boolean isOff(@Nullable String value) {
        return value != null && (value.equals("0") || value.equalsIgnoreCase("off") || value.equalsIgnoreCase("false"));
    }

    public static boolean isEnabled() {
        if (disabled || forcedOff) {
            return false;
        }
        try {
            return GeneralConfig.USE_GPU_RENDERER != null && GeneralConfig.USE_GPU_RENDERER.get()
                    && GeneralConfig.USE_COMPATIBILITY_RENDERER != null && !GeneralConfig.USE_COMPATIBILITY_RENDERER.get();
        } catch (Throwable t) {
            return false;
        }
    }

    /** After the first failure the GPU path is off for the rest of the session and every model falls back to the CPU path. */
    public static void disable(String where, Throwable cause) {
        if (!disabled) {
            disabled = true;
            YesSteveModel.LOGGER.warn("[YSM] GPU skinning disabled after a failure in {}; falling back to the CPU path.", where, cause);
        }
    }

    /**
     * Queue the frame for GPU drawing. Returns false (nothing queued, frame untouched) when the CPU path should draw it.
     * On true the frame is owned by the GPU feature and released after its bone data has been uploaded.
     */
    public static boolean trySubmit(SubmitNodeCollector collector, RenderType type, NativeModelRenderer.SkinFrame frame, int textureIndex, boolean hideTranslucent) {
        if (!isEnabled()) {
            return false;
        }
        GeoModel model = frame.mesh;
        if (model == null || model.fastState != 1 || model.fastQuads <= 0) {
            return reject("no fast cache");
        }
        // only the opaque cutout entity type this pipeline was cloned from; outlines, translucency and unknown types stay on the CPU
        if (type.isOutline() || type.hasBlending() || type.pipeline() != RenderPipelines.ENTITY_CUTOUT_CULL) {
            return reject("render type " + type.pipeline() + (type.isOutline() ? " (outline)" : "") + (type.hasBlending() ? " (blending)" : ""));
        }
        if (OculusCompat.isShaderPackInUse() || ModelPreviewRenderer.isPreview() || ModelPreviewRenderer.isExtraPlayer() || !frame.doubleSided) {
            return reject("context (shader pack / preview / extra player)");
        }
        SubmitNodeCollection collection;
        if (collector instanceof SubmitNodeCollection direct) {
            collection = direct;
        } else if (collector instanceof SubmitNodeStorage storage) {
            collection = storage.order(0);
        } else {
            return reject("collector " + collector.getClass().getName());
        }
        YsmSkinMesh mesh = YsmSkinMeshes.getOrBuild(model);
        if (mesh == null || frame.boneCount != mesh.boneCount) {
            return reject("mesh unavailable");
        }
        collection.solid.submit(new YsmSkinFeature.Submit(type, mesh, frame, textureIndex, hideTranslucent));
        if (!announced) {
            announced = true;
            YesSteveModel.LOGGER.info("[YSM] GPU skinning is active: first model queued ({} bones, {} indices, {} index type)", mesh.boneCount, mesh.indexCount, mesh.indexType);
        }
        return true;
    }

    /** -Dysm.debug.gpu=1: log once per model/texture how a translucent-flagged texture was split between GPU and CPU. */
    public static void noteHybrid(GeoModel model, int textureIndex, int translucentQuads) {
        if (DEBUG && HYBRID_LOGGED.add(System.identityHashCode(model) + ":" + textureIndex)) {
            YesSteveModel.LOGGER.info("[YSM] GPU hybrid: texture {} flagged translucent, {} of {} quads really need blending (CPU), the rest is drawn on the GPU",
                    textureIndex, translucentQuads, model.fastQuads);
        }
    }

    private static boolean reject(String reason) {
        if (DEBUG && REJECT_LOGGED.add(reason)) {
            YesSteveModel.LOGGER.info("[YSM] GPU skinning declined, using the CPU path: {}", reason);
        }
        return false;
    }

    private static final boolean DEBUG = System.getProperty("ysm.debug.gpu") != null;
    private static final java.util.Set<String> REJECT_LOGGED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Set<String> HYBRID_LOGGED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile boolean announced;
}
