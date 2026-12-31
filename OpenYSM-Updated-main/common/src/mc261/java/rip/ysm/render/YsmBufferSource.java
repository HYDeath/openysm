package rip.ysm.render;

import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel;
import com.elfmcys.yesstevemodel.util.accessors.BufferSourceAccessor;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderType;
import rip.ysm.compat.oculus.OculusCompat;

/**
 * 26.1.2 still has {@code RenderBuffers.bufferSource()}. Vertices go straight into that
 * buffer. 2.6.6.1 flushed it only during an Iris shadow pass; {@code initialize()} is the
 * mid-draw flush used before extra-player item layers.
 */
public final class YsmBufferSource implements BufferSourceAccessor {
    private static final ThreadLocal<YsmBufferSource> LOCAL = ThreadLocal.withInitial(YsmBufferSource::new);

    public static YsmBufferSource immediate() {
        return LOCAL.get();
    }

    public static void recycleFrame() {
    }

    private YsmBufferSource() {
    }

    public VertexConsumer getBuffer(RenderType renderType) {
        return vanilla().getBuffer(renderType);
    }

    /** 26.1.2 writes the fast skin straight into the vanilla buffer. */
    public boolean tryDeferSkin(PoseStack.Pose pose, GeoModel mesh, float[] boneParams, float[] stateBuffer, int renderPartMask, int packedLight, int packedOverlay, float r, float g, float b, float a, RenderType renderType) {
        return false;
    }

    /** Same signature as the 26.3 overload that splits translucent models between GPU and CPU; 26.1.2 has no GPU path. */
    public boolean tryDeferSkin(PoseStack.Pose pose, GeoModel mesh, float[] boneParams, float[] stateBuffer, com.elfmcys.yesstevemodel.geckolib3.geo.PoseCache poseCache, int renderPartMask, int packedLight, int packedOverlay, float r, float g, float b, float a, RenderType renderType, RenderType opaqueType, int textureIndex) {
        return false;
    }

    public void release() {
        if (OculusCompat.isRenderingShadowPass()) {
            vanilla().endBatch();
        }
    }

    public void endBatch() {
        vanilla().endBatch();
    }

    @Override
    public void initialize() {
        MultiBufferSource.BufferSource source = vanilla();
        if (source instanceof BufferSourceAccessor accessor) {
            accessor.initialize();
        }
    }

    private static MultiBufferSource.BufferSource vanilla() {
        return Minecraft.getInstance().renderBuffers().bufferSource();
    }
}
