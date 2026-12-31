package rip.ysm.render;

import com.elfmcys.yesstevemodel.client.perf.YsmPerf;
import com.elfmcys.yesstevemodel.client.renderer.RenderContext;
import com.elfmcys.yesstevemodel.geckolib3.geo.NativeModelRenderer;
import com.elfmcys.yesstevemodel.geckolib3.geo.PoseCache;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel;
import com.elfmcys.yesstevemodel.util.accessors.BufferSourceAccessor;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 26.3 has no {@code MultiBufferSource}. The main mesh is skinned straight into the
 * final consumer from a bone-matrix snapshot. Leftover vertices (armor, elytra, lines)
 * go into fixed 4096-vertex pages, each well under the G1 humongous threshold.
 */
public final class YsmBufferSource implements BufferSourceAccessor {
    private static final int FLOATS = 11;
    private static final int INTS = 4;
    private static final int FLAG_UV3 = 1;
    private static final int FLAG_NORMAL = 2;
    private static final int FLAG_LINE = 4;
    private static final int PAGE_VERTS = 4096;
    private static final int MAX_PAGES = 64;
    private static final int MAX_FRAMES = 32;

    private static final ThreadLocal<ArrayDeque<YsmBufferSource>> SOURCES = ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<ArrayDeque<Page>> FREE_PAGES = ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<ArrayDeque<Page>> DONE_PAGES = ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<ArrayDeque<NativeModelRenderer.SkinFrame>> FREE_FRAMES = ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<ArrayDeque<NativeModelRenderer.SkinFrame>> DONE_FRAMES = ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<ArrayDeque<float[]>[]> FREE_FLOATS = ThreadLocal.withInitial(() -> new ArrayDeque[24]);
    private static final ThreadLocal<ArrayDeque<float[]>> DONE_FLOATS = ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<ArrayDeque<boolean[]>[]> FREE_BOOLS = ThreadLocal.withInitial(() -> new ArrayDeque[24]);
    private static final ThreadLocal<ArrayDeque<boolean[]>> DONE_BOOLS = ThreadLocal.withInitial(ArrayDeque::new);

    private static final PoseStack EMPTY_POSE = new PoseStack();

    private Map<RenderType, RecordingConsumer> buffers = new LinkedHashMap<>();
    private List<SkinJob> skins = new ArrayList<>();

    public static YsmBufferSource immediate() {
        YsmBufferSource source = SOURCES.get().pollFirst();
        if (source == null) {
            source = new YsmBufferSource();
        }
        source.buffers.clear();
        source.skins.clear();
        return source;
    }

    /** Move buffers whose replay already finished back to the free pools. */
    public static void recycleFrame() {
        ArrayDeque<Page> pages = DONE_PAGES.get();
        ArrayDeque<Page> freePages = FREE_PAGES.get();
        Page page;
        while ((page = pages.pollFirst()) != null) {
            if (freePages.size() >= MAX_PAGES) {
                continue;
            }
            page.count = 0;
            freePages.addFirst(page);
        }
        ArrayDeque<NativeModelRenderer.SkinFrame> frames = DONE_FRAMES.get();
        ArrayDeque<NativeModelRenderer.SkinFrame> freeFrames = FREE_FRAMES.get();
        NativeModelRenderer.SkinFrame frame;
        while ((frame = frames.pollFirst()) != null) {
            stash(frame);
            if (freeFrames.size() < MAX_FRAMES) {
                freeFrames.addFirst(frame);
            }
        }
        stashFloats(DONE_FLOATS.get(), FREE_FLOATS.get());
        stashBools(DONE_BOOLS.get(), FREE_BOOLS.get());
    }

    public void release() {
        endBatch();
        ArrayDeque<YsmBufferSource> pool = SOURCES.get();
        if (pool.size() < 8) {
            pool.addFirst(this);
        }
    }

    private YsmBufferSource() {
    }

    public boolean tryDeferSkin(PoseStack.Pose pose, GeoModel mesh, float[] boneParams, float[] stateBuffer, int renderPartMask, int packedLight, int packedOverlay, float r, float g, float b, float a, RenderType renderType) {
        return tryDeferSkin(pose, mesh, boneParams, stateBuffer, null, renderPartMask, packedLight, packedOverlay, r, g, b, a, renderType, null, 0);
    }

    /**
     * @param poseCache    the bone matrices kept for the model instance that owns boneParams, or null
     * @param opaqueType   for a model whose texture is flagged translucent: the cutout render type of the same texture, so the (usually
     *                     overwhelming) majority of opaque quads can go through the GPU path while only the few quads that really need
     *                     blending stay on the CPU translucent pass. Null for everything else.
     * @param textureIndex index of the texture in use (selects which quads count as translucent)
     */
    public boolean tryDeferSkin(PoseStack.Pose pose, GeoModel mesh, float[] boneParams, float[] stateBuffer, PoseCache poseCache, int renderPartMask, int packedLight, int packedOverlay, float r, float g, float b, float a, RenderType renderType, @org.jetbrains.annotations.Nullable RenderType opaqueType, int textureIndex) {
        if (!NativeModelRenderer.fastUsable(mesh)) {
            return false;
        }
        int bones = mesh.bakedBones.size();
        NativeModelRenderer.SkinFrame frame = takeFrame();
        frame.mats = rentFloat(bones * 16);
        frame.norms = rentFloat(bones * 9);
        frame.visible = rentBool(bones);
        if (!NativeModelRenderer.fillFrame(frame, pose, mesh, boneParams, stateBuffer, poseCache, renderPartMask, packedLight, packedOverlay, r, g, b, a)) {
            recycleNow(frame);
            return false;
        }
        skins.add(new SkinJob(renderType, frame, opaqueType, textureIndex));
        return true;
    }

    public VertexConsumer getBuffer(RenderType renderType) {
        return buffers.computeIfAbsent(renderType, ignored -> new RecordingConsumer());
    }

    public void endBatch() {
        if (buffers.isEmpty() && skins.isEmpty()) {
            return;
        }
        List<SkinJob> pendingSkins = this.skins;
        this.skins = new ArrayList<>();
        Map<RenderType, RecordingConsumer> pending = this.buffers;
        this.buffers = new LinkedHashMap<>();
        for (SkinJob job : pendingSkins) {
            submitSkin(job);
        }
        for (Map.Entry<RenderType, RecordingConsumer> entry : pending.entrySet()) {
            submit(entry.getKey(), entry.getValue().finish());
        }
    }

    @Override
    public void initialize() {
        endBatch();
    }

    private static void submitSkin(SkinJob job) {
        SubmitNodeCollector collector = RenderContext.collector();
        if (collector == null) {
            recycleNow(job.frame);
            return;
        }
        NativeModelRenderer.SkinFrame frame = job.frame;
        submitSkinOutline(collector, job, frame);
        // GPU skinning: persistent vertex buffer + bone texture instead of per-frame vertex emission. Falls through to the CPU replay
        // below whenever the model/render type/context isn't eligible, and permanently once the GPU path has failed.
        boolean gpuOwnsFrame = false;
        try {
            GeoModel model = frame.mesh;
            if (job.opaqueType != null) {
                // The texture is flagged translucent as a whole as soon as ONE face has a partially transparent pixel, but on real models
                // that is a handful of faces (median 0.2%, 4% overall in a 276-model library). Draw every other quad on the GPU with the
                // cutout type, and let the CPU emit just the real translucent quads with blending (and vanilla's quad sorting).
                // The per-quad bits shipped to the GPU only cover textures 0..14 exactly, so higher indices keep the all-CPU path.
                int tex = job.textureIndex;
                int translucentQuads = tex >= 0 && tex < rip.ysm.gpu.skin.YsmSkinMesh.EXACT_TEXTURES && model != null && model.fastTransCount != null ? model.fastTransCount[tex] : -1;
                if (translucentQuads >= 0 && rip.ysm.gpu.skin.YsmSkinGpu.trySubmit(collector, job.opaqueType, frame, tex, translucentQuads > 0)) {
                    gpuOwnsFrame = true;
                    rip.ysm.gpu.skin.YsmSkinGpu.noteHybrid(model, tex, translucentQuads);
                    if (translucentQuads > 0) {
                        // The CPU remainder reads the very same bone data (read-only): two consumers share the frame, the last one to
                        // finish returns it to the pool. The GPU job ignores transFilter.
                        frame.transFilter = tex;
                        frame.refs++;
                        submitCpuReplay(collector, job.type, frame);
                    }
                    return;
                }
            } else if (rip.ysm.gpu.skin.YsmSkinGpu.trySubmit(collector, job.type, frame, job.textureIndex, false)) {
                gpuOwnsFrame = true;
                return;
            }
        } catch (Throwable t) {
            rip.ysm.gpu.skin.YsmSkinGpu.disable("submit", t);
            if (gpuOwnsFrame) {
                return; // the frame is already queued for the GPU; never hand it to the CPU replay as well
            }
        }
        submitCpuReplay(collector, job.type, frame);
    }

    /**
     * Glowing entity: vanilla draws the outline from what is submitted with an outline render type (SubmitNodeCollection routes
     * those to its outline phase). Replays the same posed frame once more in the outline colour; counts as one more consumer of
     * the frame. If the outline phase does not run, the frame is simply not pooled again (garbage collected).
     */
    private static void submitSkinOutline(SubmitNodeCollector collector, SkinJob job, NativeModelRenderer.SkinFrame frame) {
        int color = com.elfmcys.yesstevemodel.client.renderer.RenderContext.outlineColor();
        if (color == 0) {
            return;
        }
        RenderType base = job.opaqueType != null ? job.opaqueType : job.type;
        RenderType outline = base.isOutline() ? base : base.outline().orElse(null);
        if (outline == null) {
            return;
        }
        frame.refs++;
        collector.submitCustomGeometry(EMPTY_POSE, outline, (pose, output) -> {
            NativeModelRenderer.replayOutline(output, frame, color);
            releaseFrame(frame);
        });
    }

    private static void submitCpuReplay(SubmitNodeCollector collector, RenderType type, NativeModelRenderer.SkinFrame frame) {
        collector.submitCustomGeometry(EMPTY_POSE, type, (pose, output) -> {
            long started = YsmPerf.start();
            long before = YsmPerf.allocated();
            int verts = NativeModelRenderer.replay(output, frame);
            YsmPerf.addReplay(YsmPerf.elapsed(started), verts);
            long after = YsmPerf.allocated();
            if (before >= 0L && after >= before) {
                YsmPerf.addReplayBytes(after - before);
            }
            releaseFrame(frame);
        });
    }

    private static void submit(RenderType renderType, RecordedMesh mesh) {
        if (mesh.total == 0) {
            mesh.recycle();
            return;
        }
        SubmitNodeCollector collector = RenderContext.collector();
        if (collector == null) {
            mesh.recycle();
            return;
        }
        int outlineColor = RenderContext.outlineColor();
        RenderType outline = outlineColor == 0 || renderType.isOutline() ? null : renderType.outline().orElse(null);
        if (outline != null) {
            mesh.refs++;
            collector.submitCustomGeometry(EMPTY_POSE, outline, (pose, output) -> {
                replayOutline(output, mesh, outlineColor);
                mesh.recycle();
            });
        }
        collector.submitCustomGeometry(EMPTY_POSE, renderType, (pose, output) -> {
            long started = YsmPerf.start();
            long before = YsmPerf.allocated();
            replay(output, mesh);
            YsmPerf.addReplay(YsmPerf.elapsed(started), mesh.total);
            long after = YsmPerf.allocated();
            if (before >= 0L && after >= before) {
                YsmPerf.addReplayBytes(after - before);
            }
            mesh.recycle();
        });
    }

    /** Positions and UVs of the recorded mesh in one flat colour, for the outline pass. */
    private static void replayOutline(VertexConsumer output, RecordedMesh mesh, int color) {
        for (Page page : mesh.pages) {
            float[] f = page.f;
            int count = page.count;
            for (int i = 0; i < count; i++) {
                int fBase = i * FLOATS;
                if ((page.n[i * INTS + 3] & FLAG_LINE) != 0) {
                    continue;
                }
                output.addVertex(f[fBase], f[fBase + 1], f[fBase + 2], color, f[fBase + 3], f[fBase + 4],
                        net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY, 0xF000F0, f[fBase + 7], f[fBase + 8], f[fBase + 9]);
            }
        }
    }

    private static void replay(VertexConsumer output, RecordedMesh mesh) {
        for (Page page : mesh.pages) {
            float[] f = page.f;
            int[] n = page.n;
            int count = page.count;
            for (int i = 0; i < count; i++) {
                int fBase = i * FLOATS;
                int nBase = i * INTS;
                int flags = n[nBase + 3];
                if ((flags & (FLAG_UV3 | FLAG_LINE)) == 0 && (flags & FLAG_NORMAL) != 0) {
                    output.addVertex(f[fBase], f[fBase + 1], f[fBase + 2], n[nBase], f[fBase + 3], f[fBase + 4], n[nBase + 1], n[nBase + 2], f[fBase + 7], f[fBase + 8], f[fBase + 9]);
                    continue;
                }
                output.addVertex(f[fBase], f[fBase + 1], f[fBase + 2]);
                output.setColor(n[nBase]);
                output.setUv(f[fBase + 3], f[fBase + 4]);
                output.setOverlay(n[nBase + 1]);
                output.setLight(n[nBase + 2]);
                if ((flags & FLAG_UV3) != 0) {
                    VertexUv3.apply(output, f[fBase + 5], f[fBase + 6]);
                }
                if ((flags & FLAG_NORMAL) != 0) {
                    output.setNormal(f[fBase + 7], f[fBase + 8], f[fBase + 9]);
                }
                if ((flags & FLAG_LINE) != 0) {
                    output.setLineWidth(f[fBase + 10]);
                }
            }
        }
    }

    /** The GPU feature copied the bone data into GPU memory; this consumer is done with the frame. */
    public static void releaseGpuFrame(NativeModelRenderer.SkinFrame frame) {
        releaseFrame(frame);
    }

    /** One consumer is done with the frame; the last one hands the frame's arrays back to the pools. */
    private static void releaseFrame(NativeModelRenderer.SkinFrame frame) {
        if (--frame.refs <= 0) {
            DONE_FRAMES.get().addFirst(frame);
        }
    }

    private static void recycleNow(NativeModelRenderer.SkinFrame frame) {
        stash(frame);
        if (FREE_FRAMES.get().size() < MAX_FRAMES) {
            FREE_FRAMES.get().addFirst(frame);
        }
    }

    private static void stash(NativeModelRenderer.SkinFrame frame) {
        if (frame.mats != null) {
            DONE_FLOATS.get().addFirst(frame.mats);
            frame.mats = null;
        }
        if (frame.norms != null) {
            DONE_FLOATS.get().addFirst(frame.norms);
            frame.norms = null;
        }
        if (frame.visible != null) {
            DONE_BOOLS.get().addFirst(frame.visible);
            frame.visible = null;
        }
        frame.mesh = null;
    }

    private static NativeModelRenderer.SkinFrame takeFrame() {
        NativeModelRenderer.SkinFrame frame = FREE_FRAMES.get().pollFirst();
        if (frame == null) {
            frame = new NativeModelRenderer.SkinFrame();
        }
        frame.refs = 1;
        return frame;
    }

    private static float[] rentFloat(int needed) {
        int cap = bucket(needed);
        ArrayDeque<float[]> pool = pool(FREE_FLOATS.get(), cap);
        float[] array = pool.pollFirst();
        return array != null ? array : new float[cap];
    }

    private static boolean[] rentBool(int needed) {
        int cap = bucket(needed);
        ArrayDeque<boolean[]> pool = pool(FREE_BOOLS.get(), cap);
        boolean[] array = pool.pollFirst();
        return array != null ? array : new boolean[cap];
    }

    private static int bucket(int needed) {
        int cap = 64;
        while (cap < needed) {
            cap <<= 1;
        }
        return cap;
    }

    private static <T> ArrayDeque<T> pool(ArrayDeque<T>[] pools, int cap) {
        int slot = Integer.numberOfTrailingZeros(cap);
        ArrayDeque<T> pool = pools[slot];
        if (pool == null) {
            pool = new ArrayDeque<>();
            pools[slot] = pool;
        }
        return pool;
    }

    private static void stashFloats(ArrayDeque<float[]> done, ArrayDeque<float[]>[] free) {
        float[] array;
        while ((array = done.pollFirst()) != null) {
            if (array.length == 0 || Integer.bitCount(array.length) != 1) {
                continue;
            }
            ArrayDeque<float[]> pool = pool(free, array.length);
            if (pool.size() < 8) {
                pool.addFirst(array);
            }
        }
    }

    private static void stashBools(ArrayDeque<boolean[]> done, ArrayDeque<boolean[]>[] free) {
        boolean[] array;
        while ((array = done.pollFirst()) != null) {
            if (array.length == 0 || Integer.bitCount(array.length) != 1) {
                continue;
            }
            ArrayDeque<boolean[]> pool = pool(free, array.length);
            if (pool.size() < 8) {
                pool.addFirst(array);
            }
        }
    }

    private static final class SkinJob {
        final RenderType type;
        final NativeModelRenderer.SkinFrame frame;
        final RenderType opaqueType;
        final int textureIndex;

        SkinJob(RenderType type, NativeModelRenderer.SkinFrame frame, RenderType opaqueType, int textureIndex) {
            this.type = type;
            this.frame = frame;
            this.opaqueType = opaqueType;
            this.textureIndex = textureIndex;
        }
    }

    private static final class Page {
        final float[] f = new float[PAGE_VERTS * FLOATS];
        final int[] n = new int[PAGE_VERTS * INTS];
        int count;
    }

    private static final class RecordedMesh {
        final List<Page> pages = new ArrayList<>(2);
        int total;
        /** Consumers still to replay this mesh (the normal pass, plus the outline pass of a glowing entity). */
        int refs = 1;

        void recycle() {
            if (--refs > 0) {
                return;
            }
            refs = 1;
            ArrayDeque<Page> done = DONE_PAGES.get();
            for (Page page : pages) {
                done.addFirst(page);
            }
            pages.clear();
            total = 0;
        }
    }

    private static final class RecordingConsumer implements VertexConsumer {
        private final RecordedMesh mesh = new RecordedMesh();
        private Page page;
        private int index = -1;

        RecordedMesh finish() {
            this.page = null;
            this.index = -1;
            return mesh;
        }

        private void begin(float x, float y, float z) {
            if (page == null || page.count >= PAGE_VERTS) {
                page = FREE_PAGES.get().pollFirst();
                if (page == null) {
                    page = new Page();
                }
                page.count = 0;
                mesh.pages.add(page);
            }
            index = page.count++;
            int fBase = index * FLOATS;
            int nBase = index * INTS;
            page.f[fBase] = x;
            page.f[fBase + 1] = y;
            page.f[fBase + 2] = z;
            page.n[nBase] = 0xFFFFFFFF;
            page.n[nBase + 1] = 0;
            page.n[nBase + 2] = 0;
            page.n[nBase + 3] = 0;
            mesh.total++;
        }

        @Override
        public void addVertex(float x, float y, float z, int color, float u, float v, int overlay, int light, float nx, float ny, float nz) {
            begin(x, y, z);
            int fBase = index * FLOATS;
            int nBase = index * INTS;
            page.n[nBase] = color;
            page.f[fBase + 3] = u;
            page.f[fBase + 4] = v;
            page.n[nBase + 1] = overlay;
            page.n[nBase + 2] = light;
            page.f[fBase + 7] = nx;
            page.f[fBase + 8] = ny;
            page.f[fBase + 9] = nz;
            page.n[nBase + 3] = FLAG_NORMAL;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            begin(x, y, z);
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            return setColor((alpha & 255) << 24 | (red & 255) << 16 | (green & 255) << 8 | (blue & 255));
        }

        @Override
        public VertexConsumer setColor(int color) {
            if (index >= 0) {
                page.n[index * INTS] = color;
            }
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            if (index >= 0) {
                int fBase = index * FLOATS;
                page.f[fBase + 3] = u;
                page.f[fBase + 4] = v;
            }
            return this;
        }

        @Override
        public VertexConsumer setOverlay(int overlay) {
            if (index >= 0) {
                page.n[index * INTS + 1] = overlay;
            }
            return this;
        }

        @Override
        public VertexConsumer setLight(int light) {
            if (index >= 0) {
                page.n[index * INTS + 2] = light;
            }
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            return setOverlay((u & 65535) | ((v & 65535) << 16));
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            return setLight((u & 65535) | ((v & 65535) << 16));
        }

        @Override
        public VertexConsumer setUv3(float u, float v) {
            if (index >= 0) {
                int fBase = index * FLOATS;
                page.f[fBase + 5] = u;
                page.f[fBase + 6] = v;
                page.n[index * INTS + 3] |= FLAG_UV3;
            }
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            if (index >= 0) {
                int fBase = index * FLOATS;
                page.f[fBase + 7] = x;
                page.f[fBase + 8] = y;
                page.f[fBase + 9] = z;
                page.n[index * INTS + 3] |= FLAG_NORMAL;
            }
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            if (index >= 0) {
                page.f[index * FLOATS + 10] = width;
                page.n[index * INTS + 3] |= FLAG_LINE;
            }
            return this;
        }
    }
}
