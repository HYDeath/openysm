package rip.ysm.gpu.skin;

import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.IndexType;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/**
 * Immutable GPU copy of a model's quads, built once from the CPU "fast skin" cache (GeoModel.fast*).
 * Every vertex carries the index of the bone that moves it; the per-frame bone matrices are supplied separately.
 * Quads that the CPU path draws double-sided (non-cullable or mirrored cubes) get a second, reversed copy exactly like
 * {@code NativeModelRenderer.writeQuad} does, so culling behaves the same.
 */
public final class YsmSkinMesh implements AutoCloseable {
    /**
     * The per-quad "needs real blending" bits shipped with the vertices are exact for textures 0..14; bit 15 stands for "any texture
     * >= 15" (conservative). Splitting a translucent-flagged model between GPU and CPU is therefore only done for texture indices below this.
     */
    public static final int EXACT_TEXTURES = 15;

    public final GpuBuffer vertexBuffer;
    public final GpuBuffer indexBuffer;
    public final IndexType indexType;
    public final int indexCount;
    public final int boneCount;
    /** GeoModel.BakedBone.partMask per bone, so the per-frame upload can apply the render part mask without touching the bone list. */
    public final int[] partMasks;

    private YsmSkinMesh(GpuBuffer vertexBuffer, GpuBuffer indexBuffer, IndexType indexType, int indexCount, int boneCount, int[] partMasks) {
        this.vertexBuffer = vertexBuffer;
        this.indexBuffer = indexBuffer;
        this.indexType = indexType;
        this.indexCount = indexCount;
        this.boneCount = boneCount;
        this.partMasks = partMasks;
    }

    /** Returns null when the model has no usable fast cache or no geometry. Must run on the render thread. */
    @Nullable
    public static YsmSkinMesh build(GeoModel model) {
        float[] pos = model.fastPos;
        float[] uv = model.fastUv;
        float[] nor = model.fastNor;
        boolean[] back = model.fastBack;
        int[] start = model.fastBoneStart;
        int[] count = model.fastBoneCount;
        if (pos == null || uv == null || nor == null || back == null || start == null || count == null || model.bakedBones == null) {
            return null;
        }
        int bones = model.bakedBones.size();
        if (bones > 0xFFFF) {
            return null; // the bone index shares a 32-bit attribute with the translucency bits
        }
        long[] trans = model.fastTrans;
        long vertexTotal = 0;
        for (int b = 0; b < bones; b++) {
            for (int q = start[b], end = start[b] + count[b]; q < end; q++) {
                vertexTotal += back[q] ? 8 : 4;
            }
        }
        if (vertexTotal == 0 || vertexTotal > (Integer.MAX_VALUE - 64) / YsmSkinPipelines.VERTEX_SIZE) {
            return null;
        }
        int vertices = (int) vertexTotal;
        IndexType indexType = IndexType.least(vertices);
        int indexCount = vertices / 4 * 6;

        ByteBuffer vb = MemoryUtil.memAlloc(vertices * YsmSkinPipelines.VERTEX_SIZE);
        ByteBuffer ib = MemoryUtil.memAlloc(indexCount * indexType.bytes);
        try {
            int written = 0;
            for (int b = 0; b < bones; b++) {
                for (int q = start[b], end = start[b] + count[b]; q < end; q++) {
                    float nx = nor[q * 3];
                    float ny = nor[q * 3 + 1];
                    float nz = nor[q * 3 + 2];
                    // attribute = bone index (low 16 bits) | per-texture "needs real blending" bits (high 16 bits):
                    // bits 0..14 = textures 0..14, bit 15 = any texture >= 15 (conservative)
                    int packed = b | (translucencyBits(trans != null ? trans[q] : 0L) << 16);
                    int base = written;
                    for (int v = 0; v < 4; v++) {
                        putVertex(vb, pos, q * 12 + v * 3, uv, q * 8 + v * 2, nx, ny, nz, packed);
                        written++;
                    }
                    putQuadIndices(ib, indexType, base);
                    if (back[q]) {
                        base = written;
                        for (int v = 3; v >= 0; v--) {
                            putVertex(vb, pos, q * 12 + v * 3, uv, q * 8 + v * 2, -nx, -ny, -nz, packed);
                            written++;
                        }
                        putQuadIndices(ib, indexType, base);
                    }
                }
            }
            vb.flip();
            ib.flip();
            int[] masks = new int[bones];
            for (int b = 0; b < bones; b++) {
                masks[b] = model.bakedBones.get(b).partMask;
            }
            GpuBuffer vertexBuffer = RenderSystem.getDevice().createBuffer(() -> "YSM skin vertices", GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, vb);
            GpuBuffer indexBuffer;
            try {
                indexBuffer = RenderSystem.getDevice().createBuffer(() -> "YSM skin indices", GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST, ib);
            } catch (Throwable t) {
                vertexBuffer.close();
                throw t;
            }
            return new YsmSkinMesh(vertexBuffer, indexBuffer, indexType, indexCount, bones, masks);
        } finally {
            MemoryUtil.memFree(vb);
            MemoryUtil.memFree(ib);
        }
    }

    private static void putVertex(ByteBuffer out, float[] pos, int p, float[] uv, int u, float nx, float ny, float nz, int boneAndBits) {
        out.putFloat(pos[p]).putFloat(pos[p + 1]).putFloat(pos[p + 2]);
        out.putFloat(uv[u]).putFloat(uv[u + 1]);
        out.putFloat(nx).putFloat(ny).putFloat(nz);
        out.putInt(boneAndBits);
    }

    /** Squeeze GeoModel.fastTrans (64 textures) into 16 bits; bit 15 means "translucent in some texture >= 15". */
    private static int translucencyBits(long mask) {
        long exact = (1L << EXACT_TEXTURES) - 1L;
        int low = (int) (mask & exact);
        return (mask >>> EXACT_TEXTURES) != 0L ? (low | (1 << EXACT_TEXTURES)) : low;
    }

    /** Same split vanilla's shared quad index buffer uses: (0,1,2) and (2,3,0). */
    private static void putQuadIndices(ByteBuffer out, IndexType type, int base) {
        putIndex(out, type, base);
        putIndex(out, type, base + 1);
        putIndex(out, type, base + 2);
        putIndex(out, type, base + 2);
        putIndex(out, type, base + 3);
        putIndex(out, type, base);
    }

    private static void putIndex(ByteBuffer out, IndexType type, int index) {
        if (type == IndexType.SHORT) {
            out.putShort((short) index);
        } else {
            out.putInt(index);
        }
    }

    @Override
    public void close() {
        vertexBuffer.close();
        indexBuffer.close();
    }
}
