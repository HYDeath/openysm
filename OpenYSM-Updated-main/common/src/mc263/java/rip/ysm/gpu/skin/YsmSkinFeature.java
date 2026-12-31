package rip.ysm.gpu.skin;

import com.elfmcys.yesstevemodel.client.perf.YsmPerf;
import com.elfmcys.yesstevemodel.geckolib3.geo.NativeModelRenderer;
import com.elfmcys.yesstevemodel.geckolib3.geo.PoseCache;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.buffers.TransientMemory;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRenderer;
import net.minecraft.client.renderer.feature.FeatureRendererType;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;
import rip.ysm.render.YsmBufferSource;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A vanilla "feature" that draws GPU-skinned YSM models. Vanilla gives {@link Renderer#executeGroup} the render pass of the
 * current phase, so depth, fog, lighting, culling and draw order all come from the engine; we only swap the geometry source:
 * a persistent vertex/index buffer plus a per-frame bone texture instead of per-frame vertex emission.
 */
public final class YsmSkinFeature {
    public static final FeatureRendererType<Submit> TYPE = FeatureRendererType.create("YsmSkin");

    /** 4 texels of model matrix + 3 texels of normal matrix, RGBA32F. */
    private static final int BONE_BYTES = 7 * 16;
    private static final int BONE_FLOATS = BONE_BYTES / 4;
    private static final long UPLOAD_ALIGNMENT = 256L;
    /** std140 YsmDraw: vec4 Tint, ivec2 OverlayUV, ivec2 LightUV, ivec4 Options. */
    private static final int DRAW_BYTES = 48;

    /**
     * The OpenGL backend's texel-buffer binding ignores the slice offset (see {@link Renderer#prepare}); Vulkan keeps binding the
     * slice itself with a base of 0. Decided from the buffer's own class, which names its backend package.
     */
    private static boolean bindsWholeTexelBuffer(GpuBufferSlice slice) {
        return slice.buffer().getClass().getName().contains(".backend.opengl.");
    }

    private YsmSkinFeature() {
    }

    /**
     * @param textureIndex    index of the texture the model is drawn with (selects the translucency bit in the vertex attribute)
     * @param hideTranslucent true when the CPU draws the partially transparent quads with blending, so the GPU must skip them
     */
    public record Submit(RenderType renderType, YsmSkinMesh mesh, NativeModelRenderer.SkinFrame frame, int textureIndex, boolean hideTranslucent) implements SubmitNode {
        @Override
        public FeatureRendererType<Submit> featureType() {
            return TYPE;
        }
    }

    private record Prepared(PreparedRenderType prepared, YsmSkinMesh mesh, GpuBufferSlice bones, GpuBufferSlice draw) {
    }

    public static final class Renderer implements FeatureRenderer<Submit> {
        private final List<List<Prepared>> groups = new ArrayList<>();
        private boolean drawAnnounced;
        private ByteBuffer boneScratch = MemoryUtil.memAlloc(BONE_BYTES * 256);
        private final ByteBuffer drawScratch = MemoryUtil.memAlloc(DRAW_BYTES);
        private float[] packed = new float[BONE_FLOATS * 256];
        private static long byteChecks;
        private static long byteErrors;
        private static long byteLog;

        @Override
        public void prepareGroup(FeatureFrameContext context, List<Submit> submits, boolean strictlyOrdered) {
            List<Prepared> prepared = new ArrayList<>(submits.size());
            long started = YsmPerf.start();
            for (Submit submit : submits) {
                try {
                    Prepared one = prepare(submit);
                    if (one != null) {
                        prepared.add(one);
                    }
                } catch (Throwable t) {
                    YsmSkinGpu.disable("prepare", t);
                } finally {
                    YsmBufferSource.releaseGpuFrame(submit.frame());
                }
            }
            // exactly one entry per prepareGroup call: vanilla indexes executeGroup by the order groups were prepared
            this.groups.add(prepared);
            YsmPerf.addReplay(YsmPerf.elapsed(started), 0);
        }

        @Nullable
        private Prepared prepare(Submit submit) {
            NativeModelRenderer.SkinFrame frame = submit.frame();
            YsmSkinMesh mesh = submit.mesh();
            int bones = mesh.boneCount;
            if (frame.mats == null || frame.norms == null || frame.visible == null || frame.boneCount != bones) {
                return null;
            }
            PreparedRenderType prepared = submit.renderType().prepare();

            ByteBuffer bonesData = boneBuffer(bones * BONE_BYTES);
            if (PoseCache.isEnabled()) {
                if (this.packed.length < bones * BONE_FLOATS) {
                    this.packed = new float[Math.max(bones * BONE_FLOATS, this.packed.length * 2)];
                }
                packBones(frame.mats, frame.norms, frame.visible, mesh.partMasks, frame.mask, bones, this.packed);
                bonesData.asFloatBuffer().put(this.packed, 0, bones * BONE_FLOATS);
                bonesData.limit(bones * BONE_BYTES);
                if (PoseCache.VERIFY) {
                    checkBytes(bonesData, frame, mesh);
                }
            } else {
                writeBones(bonesData, frame, mesh);
                bonesData.flip();
            }

            TransientMemory memory = RenderSystem.getDevice().createCommandEncoder().transientMemory();
            GpuBufferSlice boneSlice = memory.uploadGpu(bonesData, UPLOAD_ALIGNMENT, GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, bonesData.remaining(), 16L);
            // The OpenGL backend binds a texel-buffer uniform with glTexBuffer, i.e. the WHOLE buffer from offset 0, and drops the
            // slice offset. Every draw then read the bones of whatever sat at the start of the transient buffer, so with two or more
            // models on screen all of them were posed with the first one's skeleton (models drawn inside each other, or garbled).
            // On OpenGL the shader therefore adds this draw's first texel itself (transient buffers cannot be re-sliced to offset 0).
            int texelBase = 0;
            if (boneSlice.offset() != 0L && bindsWholeTexelBuffer(boneSlice)) {
                long base = boneSlice.offset() / 16L;
                if (boneSlice.offset() % 16L != 0L || base + (long) bones * 7L > Integer.MAX_VALUE) {
                    return null;
                }
                texelBase = (int) base;
            }

            int color = frame.color;
            ByteBuffer draw = this.drawScratch;
            draw.clear();
            draw.putFloat(((color >> 16) & 255) / 255.0f).putFloat(((color >> 8) & 255) / 255.0f).putFloat((color & 255) / 255.0f).putFloat(((color >>> 24) & 255) / 255.0f);
            draw.putInt(frame.overlay & 0xFFFF).putInt((frame.overlay >>> 16) & 0xFFFF);
            draw.putInt(frame.light & 0xFFFF).putInt((frame.light >>> 16) & 0xFFFF);
            draw.putInt(Math.max(0, Math.min(submit.textureIndex(), 15))).putInt(submit.hideTranslucent() ? 1 : 0).putInt(texelBase).putInt(0);
            draw.flip();

            GpuBufferSlice drawSlice = memory.uploadGpu(draw, UPLOAD_ALIGNMENT, GpuBuffer.USAGE_UNIFORM, draw.remaining(), DRAW_BYTES);
            return new Prepared(prepared, mesh, boneSlice, drawSlice);
        }

        /**
         * The bones in the layout of the shader's BoneData, as plain floats that go into the buffer in one copy. Writing them one putFloat
         * at a time took 0.2 ms a frame for 21 models in one game session and 1.4 ms in the next, for the same models.
         * Every float is written, so nothing of the model packed before is left in a hidden bone.
         */
        private static void packBones(float[] mats, float[] norms, boolean[] visible, int[] partMasks, int mask, int bones, float[] out) {
            for (int b = 0; b < bones; b++) {
                int o = b * BONE_FLOATS;
                if (!visible[b] || (mask != 0 && partMasks[b] != mask && partMasks[b] != 3)) {
                    Arrays.fill(out, o, o + BONE_FLOATS, 0.0f);
                    continue;
                }
                System.arraycopy(mats, b * 16, out, o, 16);
                int n = b * 9;
                out[o + 16] = norms[n];
                out[o + 17] = norms[n + 1];
                out[o + 18] = norms[n + 2];
                out[o + 19] = 0.0f;
                out[o + 20] = norms[n + 3];
                out[o + 21] = norms[n + 4];
                out[o + 22] = norms[n + 5];
                out[o + 23] = 0.0f;
                out[o + 24] = norms[n + 6];
                out[o + 25] = norms[n + 7];
                out[o + 26] = norms[n + 8];
                out[o + 27] = 0.0f;
            }
        }

        /** The way it was done before {@link #packBones}; used with the pose cache off, and to check the new way. */
        private static void writeBones(ByteBuffer bonesData, NativeModelRenderer.SkinFrame frame, YsmSkinMesh mesh) {
            int bones = mesh.boneCount;
            int mask = frame.mask;
            float[] mats = frame.mats;
            float[] norms = frame.norms;
            boolean[] visible = frame.visible;
            for (int b = 0; b < bones; b++) {
                boolean show = visible[b];
                if (show && mask != 0) {
                    int partMask = mesh.partMasks[b];
                    show = partMask == mask || partMask == 3;
                }
                if (show) {
                    int m = b * 16;
                    for (int k = 0; k < 16; k++) {
                        bonesData.putFloat(mats[m + k]);
                    }
                    int n = b * 9;
                    for (int c = 0; c < 3; c++) {
                        bonesData.putFloat(norms[n + c * 3]).putFloat(norms[n + c * 3 + 1]).putFloat(norms[n + c * 3 + 2]).putFloat(0.0f);
                    }
                } else {
                    for (int k = 0; k < 14; k++) {
                        bonesData.putLong(0L);
                    }
                }
            }
        }

        /** -Dysm.debug.posecache=verify : both ways have to give the same bytes. */
        private void checkBytes(ByteBuffer got, NativeModelRenderer.SkinFrame frame, YsmSkinMesh mesh) {
            ByteBuffer want = MemoryUtil.memAlloc(mesh.boneCount * BONE_BYTES);
            try {
                writeBones(want, frame, mesh);
                want.flip();
                int at = got.mismatch(want);
                byteChecks++;
                if (at >= 0 && byteErrors++ < 20) {
                    com.elfmcys.yesstevemodel.YesSteveModel.LOGGER.error("[YSM] pose cache differs: uploaded byte {} of {} (bone {} of {})", at, want.limit(), at / BONE_BYTES, mesh.boneCount);
                }
                long now = System.currentTimeMillis();
                if (now - byteLog > 5000L) {
                    byteLog = now;
                    com.elfmcys.yesstevemodel.YesSteveModel.LOGGER.info("[YSM] bone upload check: {} uploads, {} with a different byte", byteChecks, byteErrors);
                }
            } finally {
                MemoryUtil.memFree(want);
            }
        }

        private ByteBuffer boneBuffer(int bytes) {
            if (this.boneScratch.capacity() < bytes) {
                int capacity = this.boneScratch.capacity();
                while (capacity < bytes) {
                    capacity <<= 1;
                }
                MemoryUtil.memFree(this.boneScratch);
                this.boneScratch = MemoryUtil.memAlloc(capacity);
            }
            this.boneScratch.clear();
            return this.boneScratch;
        }

        @Override
        public void executeGroup(
                FeatureFrameContext context, @Nullable OitStage stage, RenderPass renderPass, int groupIndex, List<Submit> submits, boolean strictlyOrdered
        ) {
            if (groupIndex < 0 || groupIndex >= this.groups.size()) {
                return;
            }
            List<Prepared> prepared = this.groups.get(groupIndex);
            if (prepared.isEmpty()) {
                return;
            }
            try {
                CompiledRenderPipeline pipeline = RenderSystem.getCompiledPipeline(YsmSkinPipelines.cutoutCull());
                if (!drawAnnounced) {
                    drawAnnounced = true;
                    com.elfmcys.yesstevemodel.YesSteveModel.LOGGER.info("[YSM] GPU skinning: first draw submitted ({} model(s) in this group)", prepared.size());
                }
                for (Prepared one : prepared) {
                    renderPass.pushDebugGroup(() -> "YSM skin");
                    try {
                        draw(renderPass, pipeline, one);
                    } finally {
                        renderPass.popDebugGroup();
                    }
                }
            } catch (Throwable t) {
                YsmSkinGpu.disable("execute", t);
            }
        }

        private static void draw(RenderPass renderPass, CompiledRenderPipeline pipeline, Prepared one) {
            PreparedRenderType prepared = one.prepared();
            renderPass.setPipeline(pipeline);
            if (prepared.scissorState().enabled()) {
                renderPass.enableScissor(prepared.scissorState().x(), prepared.scissorState().y(), prepared.scissorState().width(), prepared.scissorState().height());
            }
            RenderSystem.bindDefaultUniforms(renderPass);
            renderPass.setUniform("DynamicTransforms", prepared.dynamicTransforms());
            renderPass.setUniform("YsmDraw", one.draw());
            renderPass.setUniform("BoneData", one.bones());
            for (PreparedRenderType.Texture texture : prepared.textures()) {
                renderPass.setUniform(texture.name(), texture.textureView(), texture.sampler());
            }
            YsmSkinMesh mesh = one.mesh();
            renderPass.setVertexBuffer(0, mesh.vertexBuffer.slice());
            renderPass.setIndexBuffer(mesh.indexBuffer, mesh.indexType);
            renderPass.drawIndexed(mesh.indexCount, 1, 0, 0, 0);
        }

        @Override
        public void finishExecute(FeatureFrameContext context) {
            this.groups.clear();
        }

        @Override
        public void close() {
            MemoryUtil.memFree(this.boneScratch);
            MemoryUtil.memFree(this.drawScratch);
        }
    }
}
