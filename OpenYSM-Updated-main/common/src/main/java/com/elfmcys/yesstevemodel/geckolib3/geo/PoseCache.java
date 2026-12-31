package com.elfmcys.yesstevemodel.geckolib3.geo;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

import java.util.Arrays;
import java.util.List;

/**
 * Bone matrices of one model instance in the model's own space, kept from frame to frame.
 * <p>
 * An animation update writes at most 30 to refresh-rate times a second, while frames are drawn far more often; in between, usually only
 * the head turns and the whole model moves. The only input of a bone matrix is the instance's bone parameter array (12 floats a bone),
 * so every frame compares that array with the values the matrices were built from and rebuilds just the bones that differ, together
 * with the bones below them. Nothing has to report a change, so no change can be missed.
 * <p>
 * The position of the whole model is not part of the cache: the caller multiplies it in and writes the result to the frame's own
 * arrays. No array of this class is ever handed out for later use, so drawing one model twice in a frame is safe.
 * <p>
 * Not thread safe; used on the render thread, after the animation job of the model has finished.
 */
public final class PoseCache {
    private static final int PARAMS = 12;
    private static final int STATE = 4;

    /** -Dysm.posecache=0 rebuilds every bone every frame, whatever the config says. */
    private static final boolean FORCED_OFF = isOff(System.getProperty("ysm.posecache"));
    /** -Dysm.debug.posecache=verify also builds every frame the old way and logs any difference. */
    public static final boolean VERIFY = "verify".equalsIgnoreCase(System.getProperty("ysm.debug.posecache"));
    private static volatile boolean disabled;

    private final GeoModel mesh;
    private Layout layout;
    /** the parameters the matrices were built from; never the live array */
    private float[] built;
    /** this frame's copy, compared with {@link #built} and then taking its place */
    private float[] next;
    private boolean valid;
    float[] local;
    float[] normal;
    boolean[] visible;
    private boolean[] dirty;
    private Matrix4f[] matrices;

    private int verts = -1;
    private int vertsMask;
    private boolean vertsDoubleSided;

    public PoseCache(GeoModel mesh) {
        this.mesh = mesh;
    }

    private static boolean isOff(@Nullable String value) {
        return value != null && (value.equals("0") || value.equalsIgnoreCase("off") || value.equalsIgnoreCase("false"));
    }

    public static boolean isEnabled() {
        if (FORCED_OFF || disabled) {
            return false;
        }
        if (GeneralConfig.POSE_CACHE == null) {
            return true;
        }
        try {
            return Boolean.TRUE.equals(GeneralConfig.POSE_CACHE.get());
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** After the first failure every model rebuilds its bones each frame again, for the rest of the session. */
    static void disable(Throwable cause) {
        if (!disabled) {
            disabled = true;
            YesSteveModel.LOGGER.warn("[YSM] Pose cache turned off after a failure; bones are rebuilt every frame.", cause);
        }
    }

    /**
     * Brings the matrices up to date with the parameters.
     *
     * @return the number of bones rebuilt, or -1 when this mesh or these arrays cannot be cached (the caller uses the old path)
     */
    int update(@Nullable float[] params, @Nullable float[] state) {
        Layout l = this.layout;
        if (l == null) {
            this.layout = l = Layout.of(this.mesh);
        }
        int bones = l.parents.length;
        int used = bones * PARAMS;
        if (l.order == null || params == null || params.length < used) {
            return -1;
        }
        if (this.built == null) {
            this.built = new float[used];
            this.next = new float[used];
            this.local = new float[bones * 16];
            this.normal = new float[bones * 9];
            this.visible = new boolean[bones];
            this.dirty = new boolean[bones];
            this.matrices = new Matrix4f[bones];
        }
        // Work on a copy. The animation worker can still be writing the live array when the wait for it ran into its limit, and a bone
        // that changed after it was compared would be remembered with its new value but keep its old matrix until it moved again.
        // With one copy for comparing, building and remembering, the worst case is one frame with a mixed pose, as without the cache.
        float[] now = this.next;
        System.arraycopy(params, 0, now, 0, used);
        boolean[] dirty = this.dirty;
        if (!this.valid) {
            Arrays.fill(dirty, true);
        } else {
            // raw bits are compared, so a NaN parameter does not count as changed for ever
            int from = 0;
            int hit = Arrays.mismatch(now, 0, used, this.built, 0, used);
            if (hit < 0) {
                return 0;
            }
            while (hit >= 0) {
                int bone = (from + hit) / PARAMS;
                dirty[bone] = true;
                from = (bone + 1) * PARAMS;
                hit = from >= used ? -1 : Arrays.mismatch(now, from, used, this.built, from, used);
            }
        }
        this.valid = false; // stays false if anything below throws: the next frame starts over
        int rebuilt = 0;
        for (int b : l.order) {
            int parent = l.parents[b];
            if (dirty[b] || (parent >= 0 && dirty[parent])) {
                dirty[b] = true;
                rebuild(l, b, parent, now, state);
                rebuilt++;
            }
        }
        this.next = this.built;
        this.built = now;
        Arrays.fill(dirty, false);
        this.verts = -1;
        this.valid = true;
        return rebuilt;
    }

    /** One bone, with the same operations in the same order as {@code NativeModelRenderer.calculateBoneMatrix}. */
    private void rebuild(Layout l, int b, int parent, float[] params, @Nullable float[] state) {
        int p = b * PARAMS;
        float sx = params[p + 6];
        float sy = params[p + 7];
        float sz = params[p + 8];
        if ((parent >= 0 && !this.visible[parent]) || (sx == 0.0f && sy == 0.0f && sz == 0.0f)) {
            this.visible[b] = false; // nothing reads the matrix of a hidden bone or of the bones below it
            return;
        }
        Matrix4f m = this.matrices[b];
        if (m == null) {
            this.matrices[b] = m = new Matrix4f();
        }
        if (parent >= 0) {
            m.set(this.matrices[parent]);
        } else {
            m.identity();
        }
        float px = l.pivots[b * 3];
        float py = l.pivots[b * 3 + 1];
        float pz = l.pivots[b * 3 + 2];
        m.translate((px - params[p + 3]) * 0.0625f, (py + params[p + 4]) * 0.0625f, (pz + params[p + 5]) * 0.0625f);
        m.rotateZ(params[p + 2]);
        m.rotateY(params[p + 1]);
        m.rotateX(params[p]);
        if (sx != 1.0f || sy != 1.0f || sz != 1.0f) {
            m.scale(sx, sy, sz);
        }
        if (params[p + 11] == 1.0f && state != null) {
            int offset = b * STATE;
            if (offset + 2 < state.length) {
                state[offset] = -m.m30() * 16;
                state[offset + 1] = m.m31() * 16;
                state[offset + 2] = m.m32() * 16;
            }
        }
        m.translate(-px / 16f, -py / 16f, -pz / 16f);
        this.visible[b] = true;
        m.get(this.local, b * 16);
        m.normal(l.scratchNormal).get(this.normal, b * 9);
    }

    /**
     * Writes position-of-the-whole-model * bone for every visible bone that has faces. Bones without faces are only marked visible:
     * their matrices reach no vertex, on the GPU or the CPU.
     */
    void writeTo(Matrix4f root, Matrix3f rootNormal, float[] mats, float[] norms, boolean[] visibleOut) {
        System.arraycopy(this.visible, 0, visibleOut, 0, this.visible.length);
        float r00 = root.m00(), r01 = root.m01(), r02 = root.m02();
        float r10 = root.m10(), r11 = root.m11(), r12 = root.m12();
        float r20 = root.m20(), r21 = root.m21(), r22 = root.m22();
        float r30 = root.m30(), r31 = root.m31(), r32 = root.m32();
        float n00 = rootNormal.m00, n01 = rootNormal.m01, n02 = rootNormal.m02;
        float n10 = rootNormal.m10, n11 = rootNormal.m11, n12 = rootNormal.m12;
        float n20 = rootNormal.m20, n21 = rootNormal.m21, n22 = rootNormal.m22;
        float[] l = this.local;
        float[] n = this.normal;
        for (int b : this.layout.drawn) {
            if (!this.visible[b]) {
                continue;
            }
            int m = b * 16;
            for (int c = 0; c < 16; c += 4) {
                float x = l[m + c];
                float y = l[m + c + 1];
                float z = l[m + c + 2];
                float w = c == 12 ? 1.0f : 0.0f;
                mats[m + c] = r00 * x + (r10 * y + (r20 * z + r30 * w));
                mats[m + c + 1] = r01 * x + (r11 * y + (r21 * z + r31 * w));
                mats[m + c + 2] = r02 * x + (r12 * y + (r22 * z + r32 * w));
                mats[m + c + 3] = w;
            }
            int k = b * 9;
            for (int c = 0; c < 9; c += 3) {
                float x = n[k + c];
                float y = n[k + c + 1];
                float z = n[k + c + 2];
                norms[k + c] = n00 * x + (n10 * y + n20 * z);
                norms[k + c + 1] = n01 * x + (n11 * y + n21 * z);
                norms[k + c + 2] = n02 * x + (n12 * y + n22 * z);
            }
        }
    }

    /** True when the last row is 0 0 0 1, which {@link #writeTo} relies on. Every pose the game hands out is. */
    static boolean affine(Matrix4f root) {
        return root.m03() == 0.0f && root.m13() == 0.0f && root.m23() == 0.0f && root.m33() == 1.0f;
    }

    /** Vertex count for the perf log; counted again only after the pose or the kind of draw changed. */
    int verts(int mask, boolean doubleSided) {
        if (this.verts < 0 || this.vertsMask != mask || this.vertsDoubleSided != doubleSided) {
            this.verts = NativeModelRenderer.countVerts(this.mesh, this.visible, mask, doubleSided);
            this.vertsMask = mask;
            this.vertsDoubleSided = doubleSided;
        }
        return this.verts;
    }

    int boneCount() {
        return this.layout == null ? 0 : this.layout.parents.length;
    }

    /** What the mesh fixes for good: parents, pivots, an order with parents first, and the bones that have faces. */
    private static final class Layout {
        final int[] parents;
        final float[] pivots;
        /** null when the mesh has a bone that is its own ancestor: such a model keeps the old path, which handles that. */
        final int[] order;
        final int[] drawn;
        final Matrix3f scratchNormal = new Matrix3f();

        private Layout(int[] parents, float[] pivots, int[] order, int[] drawn) {
            this.parents = parents;
            this.pivots = pivots;
            this.order = order;
            this.drawn = drawn;
        }

        static Layout of(GeoModel mesh) {
            List<GeoModel.BakedBone> source = mesh.bakedBones;
            int bones = source.size();
            int[] parents = new int[bones];
            float[] pivots = new float[bones * 3];
            int[] drawn = new int[bones];
            int faces = 0;
            for (int b = 0; b < bones; b++) {
                GeoModel.BakedBone bone = source.get(b);
                // out of range counts as no parent, as on the old path
                parents[b] = bone.parentIdx >= 0 && bone.parentIdx < bones ? bone.parentIdx : -1;
                pivots[b * 3] = bone.pivotX;
                pivots[b * 3 + 1] = bone.pivotY;
                pivots[b * 3 + 2] = bone.pivotZ;
                if (mesh.fastBoneCount[b] > 0) {
                    drawn[faces++] = b;
                }
            }
            int[] order = new int[bones];
            boolean[] placed = new boolean[bones];
            int[] chain = new int[bones];
            int count = 0;
            for (int b = 0; b < bones; b++) {
                int depth = 0;
                for (int at = b; at >= 0 && !placed[at]; at = parents[at]) {
                    if (depth == bones) {
                        return new Layout(parents, pivots, null, Arrays.copyOf(drawn, faces));
                    }
                    chain[depth++] = at;
                }
                while (depth > 0) {
                    int at = chain[--depth];
                    placed[at] = true;
                    order[count++] = at;
                }
            }
            return new Layout(parents, pivots, order, Arrays.copyOf(drawn, faces));
        }
    }
}
