

package com.elfmcys.yesstevemodel.geckolib3.geo;

import com.elfmcys.yesstevemodel.NativeLibLoader;
import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.renderer.ModelPreviewRenderer;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.*;
import com.elfmcys.yesstevemodel.util.log.ChatLogger;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.resources.Identifier;
import org.joml.*;
import rip.ysm.compat.oculus.OculusCompat;
import rip.ysm.compat.optifine.OptiFineDetector;
import rip.ysm.gpu.GpuCapability;
import rip.ysm.gpu.GpuRenderPath;
import rip.ysm.gpu.IrisRenderPath;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

public class NativeModelRenderer {
    private static final Matrix4f projectionModelViewMatrix = new Matrix4f();
    /** Session-only. Writing the config from the render thread NPEs when Forge Config API Port shadows the shim. */
    private static volatile boolean gpuDisabledThisSession;

    public static void renderMesh(VertexConsumer buffer, PoseStack.Pose pose, GeoModel model, float[] boneParams, float[] stateBuffer, int textureIndex, int renderPartMask, int packedLight, int packedOverlay, float red, float green, float blue, float alpha) {
        renderMesh(buffer, pose, model, boneParams, stateBuffer, textureIndex, renderPartMask, packedLight, packedOverlay, red, green, blue, alpha, null);
    }

    public static void renderMesh(VertexConsumer buffer, PoseStack.Pose pose, GeoModel model, float[] boneParams, float[] stateBuffer, int textureIndex, int renderPartMask, int packedLight, int packedOverlay, float red, float green, float blue, float alpha, Identifier textureLocation) {
        renderMesh(buffer, pose, model, boneParams, stateBuffer, null, textureIndex, renderPartMask, packedLight, packedOverlay, red, green, blue, alpha, textureLocation);
    }

    /** @param poseCache the cache of the model instance that owns {@code boneParams}, or null */
    public static void renderMesh(VertexConsumer buffer, PoseStack.Pose pose, GeoModel model, float[] boneParams, float[] stateBuffer, @org.jetbrains.annotations.Nullable PoseCache poseCache, int textureIndex, int renderPartMask, int packedLight, int packedOverlay, float red, float green, float blue, float alpha, Identifier textureLocation) {
        OculusCompat.updatePBRState();
        boolean isFirstPersonHand = ModelPreviewRenderer.isFirstPersonOnRenderThread();
        boolean isPreview = ModelPreviewRenderer.isPreview() || ModelPreviewRenderer.isExtraPlayer() || isFirstPersonHand;

        if (!gpuDisabledThisSession && textureLocation != null && NativeLibLoader.isLoaded() && !GeneralConfig.USE_COMPATIBILITY_RENDERER.get() && GeneralConfig.USE_GPU_RENDERER.get()
                && !(OculusCompat.isShaderPackInUse() && isFirstPersonHand)) {

            if(!GpuCapability.isAvailable())
            {
                gpuDisabledThisSession = true;
                if (rip.ysm.compat.mc.McClient.isOpenGlBackend()) {
                    ChatLogger.INSTANCE.logFormatted("Disabled GPU renderer for: %s", GpuCapability.getReason());
                } else {
                    // Vulkan 等非 OpenGL 后端本来就没有 GPU 蒙皮，属于预期情况：只写日志，不往聊天栏刷调试消息
                    YesSteveModel.LOGGER.info("[YSM] GPU skinning is not used: {}", GpuCapability.getReason());
                }
            } else {

            if (OculusCompat.isShaderPackInUse() && !isPreview) {
                if (IrisRenderPath.tryRender(model, pose, boneParams, renderPartMask, packedLight, packedOverlay, red, green, blue, alpha, textureLocation)) {
                    return;
                }
            } else {
                if (GpuRenderPath.tryRender(model, pose, boneParams, stateBuffer, renderPartMask, packedLight, packedOverlay, red, green, blue, alpha, textureLocation)) {
                    return;
                }
            }
            }
        }

        // Only compute projection-modelView matrix when actually needed (SIMD path is disabled)
        if (false && NativeLibLoader.isLoaded() && !GeneralConfig.USE_COMPATIBILITY_RENDERER.get() && !isPreview) { // WIP: SIMD MODEL RENDER
            projectionModelViewMatrix.identity().mul(rip.ysm.compat.mc.McClient.modelViewMatrix());
            nativeRenderModel(
                    buffer,
                    pose,
                    projectionModelViewMatrix,
                    OptiFineDetector.isOptifinePresent(),
                    model,
                    boneParams,
                    stateBuffer,
                    textureIndex,
                    renderPartMask,
                    packedLight,
                    packedOverlay,
                    red, green, blue, alpha,
                    isPreview
            );
        } else {
            renderModel(
                    buffer,
                    pose,
                    projectionModelViewMatrix,
                    OptiFineDetector.isOptifinePresent(),
                    model,
                    boneParams,
                    stateBuffer,
                    poseCache,
                    textureIndex,
                    renderPartMask,
                    packedLight,
                    packedOverlay,
                    red, green, blue, alpha,
                    isPreview
            );
        }
    }

    public static void renderModel(
            VertexConsumer vertexConsumer,
            PoseStack.Pose pose,
            Matrix4f projectionModelViewMatrix,
            boolean isCompatMode,
            GeoModel mesh,
            float[] boneParams,
            float[] stateBuffer,
            @org.jetbrains.annotations.Nullable PoseCache poseCache,
            int textureIndex, int renderPartMask,
            int packedLight, int packedOverlay,
            float r, float g, float b, float a,
            boolean isPreview) {

        if (mesh.bakedBones == null || mesh.bakedBones.isEmpty()) return;

        long started = com.elfmcys.yesstevemodel.client.perf.YsmPerf.start();
        int emitted;
        if (fastReady(mesh, pose, boneParams, stateBuffer, renderPartMask, packedLight, packedOverlay, r, g, b, a)) {
            emitted = emitFast(vertexConsumer, pose, mesh, boneParams, stateBuffer, poseCache, renderPartMask, packColor(r, g, b, a), packedLight, packedOverlay, !OculusCompat.isShaderPackInUse());
        } else {
            emitted = emitSlow(vertexConsumer, pose, mesh, boneParams, stateBuffer, renderPartMask, packedLight, packedOverlay, r, g, b, a, !OculusCompat.isShaderPackInUse());
        }
        com.elfmcys.yesstevemodel.client.perf.YsmPerf.addSkin(com.elfmcys.yesstevemodel.client.perf.YsmPerf.elapsed(started), emitted);
    }

    public static boolean fastUsable(GeoModel mesh) {
        return fastEnabled() && mesh != null && mesh.bakedBones != null && !mesh.bakedBones.isEmpty() && mesh.fastState != 2;
    }

    /**
     * Bone matrices only. Vertex emission happens later, straight into the final consumer.
     * Returns false when the fast path is off or the first-draw check rejected this model.
     */
    public static boolean fillFrame(SkinFrame frame, PoseStack.Pose pose, GeoModel mesh, float[] boneParams, float[] stateBuffer, @org.jetbrains.annotations.Nullable PoseCache poseCache, int renderPartMask, int packedLight, int packedOverlay, float r, float g, float b, float a) {
        if (!fastReady(mesh, pose, boneParams, stateBuffer, renderPartMask, packedLight, packedOverlay, r, g, b, a)) {
            return false;
        }
        long started = com.elfmcys.yesstevemodel.client.perf.YsmPerf.start();
        boolean doubleSided = !OculusCompat.isShaderPackInUse();
        int bones = mesh.bakedBones.size();
        if (frame.mats.length < bones * 16 || frame.norms.length < bones * 9 || frame.visible.length < bones) {
            return false;
        }
        boolean cached = fillFromCache(poseCache, pose, mesh, boneParams, stateBuffer, frame.mats, frame.norms, frame.visible);
        if (!cached) {
            MeshScratch scratch = prepareBones(pose, mesh, boneParams, stateBuffer);
            System.arraycopy(scratch.boneMats, 0, frame.mats, 0, bones * 16);
            System.arraycopy(scratch.boneNorms, 0, frame.norms, 0, bones * 9);
            System.arraycopy(scratch.visible, 0, frame.visible, 0, bones);
        }
        frame.mesh = mesh;
        frame.boneCount = bones;
        frame.mask = renderPartMask;
        frame.color = packColor(r, g, b, a);
        frame.light = packedLight;
        frame.overlay = packedOverlay;
        frame.doubleSided = doubleSided;
        frame.transFilter = -1;
        int verts = !com.elfmcys.yesstevemodel.client.perf.YsmPerf.isEnabled() ? 0
                : cached ? poseCache.verts(renderPartMask, doubleSided) : countVerts(mesh, frame.visible, renderPartMask, doubleSided);
        com.elfmcys.yesstevemodel.client.perf.YsmPerf.addSkin(com.elfmcys.yesstevemodel.client.perf.YsmPerf.elapsed(started), verts);
        return true;
    }

    /** The frame's full model in one flat colour at full light, for the entity outline (glowing) pass. */
    public static int replayOutline(VertexConsumer consumer, SkinFrame frame, int color) {
        if (frame == null || frame.mesh == null || frame.mesh.fastState != 1) {
            return 0;
        }
        return emitBones(consumer, frame.mesh, frame.visible, frame.mats, frame.norms, frame.mask, color, 0xF000F0,
                net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY, frame.doubleSided, -1);
    }

    public static int replay(VertexConsumer consumer, SkinFrame frame) {
        if (frame == null || frame.mesh == null || frame.mesh.fastState != 1) {
            return 0;
        }
        return emitBones(consumer, frame.mesh, frame.visible, frame.mats, frame.norms, frame.mask, frame.color, frame.light, frame.overlay, frame.doubleSided, frame.transFilter);
    }

    public static final class SkinFrame {
        public GeoModel mesh;
        public float[] mats;
        public float[] norms;
        public boolean[] visible;
        public int boneCount;
        public int mask;
        public int color;
        public int light;
        public int overlay;
        public boolean doubleSided;
        /**
         * -1: emit every quad. t &gt;= 0: emit only the quads that are partially transparent in texture t (the GPU path already drew the
         * opaque ones, only these still need real blending and vanilla's quad sorting).
         */
        public int transFilter = -1;
        /**
         * Number of consumers still reading this frame (26.3: the GPU feature that uploads the bones and the CPU replay of the translucent
         * quads). The last one to finish returns it to the pool. Only touched on the render thread.
         */
        public int refs = 1;
    }

    private static int emitSlow(VertexConsumer vertexConsumer, PoseStack.Pose pose, GeoModel mesh, float[] boneParams, float[] stateBuffer, int renderPartMask, int packedLight, int packedOverlay, float r, float g, float b, float a, boolean doubleSided) {
        MeshScratch scratch = prepareBones(pose, mesh, boneParams, stateBuffer);
        Matrix4f rootPoseMat = pose.pose();
        Matrix3f rootNormalMC = pose.normal();
        Matrix4f globalBoneMat = scratch.globalBoneMat;
        Matrix3f localNormalMat = scratch.localNormalMat;
        Matrix3f globalNormalMat = scratch.globalNormalMat;
        Vector4f tempPos = scratch.tempPos;
        Vector3f tempNorm = scratch.tempNorm;
        int emitted = 0;
        for (int i = 0; i < mesh.bakedBones.size(); i++) {
            if (!scratch.visible[i]) {
                continue;
            }
            GeoModel.BakedBone bone = mesh.bakedBones.get(i);
            if (renderPartMask != 0 && bone.partMask != renderPartMask && bone.partMask != 3) {
                continue;
            }
            Matrix4f localBoneMat = scratch.assigned[i];
            globalBoneMat.set(rootPoseMat).mul(localBoneMat);
            localBoneMat.normal(localNormalMat);
            globalNormalMat.set(rootNormalMC).mul(localNormalMat);
            for (GeoModel.BakedCube cube : bone.cubes) {
                // 与快路径(buildCache)一致：封闭方块(cullable)只发正面，只有非封闭或镜像(反向)方块才补发反向背面。
                // 否则"反向外壳描边"的背面副本会从外面看到，把模型盖成黑色。
                boolean cubeBack = doubleSided && (!cube.cullable || cubeReversed(cube));
                for (GeoModel.BakedQuad quad : cube.quads) {
                    if (quad.normal == null || quad.positions[0] == null) {
                        continue;
                    }
                    emitted += cubeBack ? 8 : 4;
                    tempNorm.set(quad.normal).mul(globalNormalMat).normalize();
                    for (int v = 0; v < 4; v++) {
                        tempPos.set(quad.positions[v].x(), quad.positions[v].y(), quad.positions[v].z(), 1.0f).mul(globalBoneMat);
                        vertexConsumer.addVertex(tempPos.x(), tempPos.y(), tempPos.z())
                                .setColor(r, g, b, a)
                                .setUv(quad.uvs[v].x(), quad.uvs[v].y())
                                .setOverlay(packedOverlay)
                                .setLight(packedLight)
                                .setNormal(tempNorm.x(), tempNorm.y(), tempNorm.z());
                    }
                    if (cubeBack) {
                        for (int v = 3; v >= 0; v--) {
                            tempPos.set(quad.positions[v].x(), quad.positions[v].y(), quad.positions[v].z(), 1.0f).mul(globalBoneMat);
                            vertexConsumer.addVertex(tempPos.x(), tempPos.y(), tempPos.z())
                                    .setColor(r, g, b, a)
                                    .setUv(quad.uvs[v].x(), quad.uvs[v].y())
                                    .setOverlay(packedOverlay)
                                    .setLight(packedLight)
                                    .setNormal(-tempNorm.x(), -tempNorm.y(), -tempNorm.z());
                        }
                    }
                }
            }
        }
        return emitted;
    }

    private static int emitFast(VertexConsumer consumer, PoseStack.Pose pose, GeoModel mesh, float[] boneParams, float[] stateBuffer, @org.jetbrains.annotations.Nullable PoseCache poseCache, int renderPartMask, int color, int packedLight, int packedOverlay, boolean doubleSided) {
        MeshScratch scratch = MeshScratch.local();
        int bones = mesh.bakedBones.size();
        scratch.ensurePacked(bones);
        if (scratch.visible.length < bones) {
            scratch.prepare(bones);
        }
        if (!fillFromCache(poseCache, pose, mesh, boneParams, stateBuffer, scratch.boneMats, scratch.boneNorms, scratch.visible)) {
            scratch = prepareBones(pose, mesh, boneParams, stateBuffer);
        }
        return emitBones(consumer, mesh, scratch.visible, scratch.boneMats, scratch.boneNorms, renderPartMask, color, packedLight, packedOverlay, doubleSided, -1);
    }

    /** -Dysm.debug.bones=1 : log once per mesh how many bones/faces are actually visible after animation. Off by default. */
    private static final boolean DEBUG_BONES = System.getProperty("ysm.debug.bones") != null;
    private static final java.util.Map<GeoModel, int[]> DEBUG_BONES_SEEN = new java.util.WeakHashMap<>();

    private static void debugBones(GeoModel mesh, boolean[] visible, float[] boneParams) {
        synchronized (DEBUG_BONES_SEEN) {
            // log once per mesh, after the pose has settled (the first frames are not representative)
            int[] calls = DEBUG_BONES_SEEN.computeIfAbsent(mesh, k -> new int[1]);
            if (++calls[0] != 300) {
                return;
            }
        }
        int bones = mesh.bakedBones.size();
        int visibleBones = 0;
        int visibleWithFaces = 0;
        int visibleNoRotation = 0;
        int visibleWithFacesNoRotation = 0;
        int visibleScaled = 0;
        long visibleFaces = 0;
        long totalFaces = 0;
        java.util.Map<String, int[]> groups = new java.util.TreeMap<>();
        for (int b = 0; b < bones; b++) {
            GeoModel.BakedBone bone = mesh.bakedBones.get(b);
            int faces = 0;
            for (GeoModel.BakedCube cube : bone.cubes) {
                faces += cube.quads.size();
            }
            totalFaces += faces;
            String group = bone.name == null ? "?" : bone.name.replaceAll("[0-9]+$", "");
            int[] g = groups.computeIfAbsent(group, k -> new int[4]);
            g[0]++;
            g[2] += faces;
            if (visible[b]) {
                visibleBones++;
                visibleFaces += faces;
                g[1]++;
                g[3] += faces;
                if (faces > 0) {
                    visibleWithFaces++;
                }
                int po = b * 12;
                if (boneParams != null && po + 8 < boneParams.length) {
                    boolean noRotation = boneParams[po] == 0.0f && boneParams[po + 1] == 0.0f && boneParams[po + 2] == 0.0f;
                    if (noRotation) {
                        visibleNoRotation++;
                        if (faces > 0) {
                            visibleWithFacesNoRotation++;
                        }
                    }
                    if (boneParams[po + 6] != 1.0f || boneParams[po + 7] != 1.0f || boneParams[po + 8] != 1.0f) {
                        visibleScaled++;
                    }
                }
            }
        }
        YesSteveModel.LOGGER.info("[YSM-DEBUG] bonestats visible={} withFaces={} noRotation={} (withFaces&noRotation={}) scaled={} of {} bones",
                visibleBones, visibleWithFaces, visibleNoRotation, visibleWithFacesNoRotation, visibleScaled, bones);
        StringBuilder sb = new StringBuilder();
        groups.entrySet().stream()
                .sorted((x, y) -> y.getValue()[3] - x.getValue()[3])
                .limit(30)
                .forEach(e -> sb.append(String.format("%n   %-22s bones %d/%d  faces %d/%d", e.getKey(), e.getValue()[1], e.getValue()[0], e.getValue()[3], e.getValue()[2])));
        YesSteveModel.LOGGER.info("[YSM-DEBUG] bones visible {}/{}, faces visible {}/{}, boneParams={} floats{}", visibleBones, bones, visibleFaces, totalFaces,
                boneParams == null ? -1 : boneParams.length, sb);
    }

    /** Bone matrices from the instance's cache. False: nothing useful was written, take {@link #prepareBones}. */
    private static boolean fillFromCache(@org.jetbrains.annotations.Nullable PoseCache cache, PoseStack.Pose pose, GeoModel mesh, float[] boneParams, float[] stateBuffer, float[] mats, float[] norms, boolean[] visible) {
        if (cache == null || !PoseCache.isEnabled() || !PoseCache.affine(pose.pose())) {
            return false;
        }
        try {
            float[] stateBefore = PoseCache.VERIFY && stateBuffer != null ? stateBuffer.clone() : null;
            int rebuilt = cache.update(boneParams, stateBuffer);
            if (rebuilt < 0) {
                return false;
            }
            cache.writeTo(pose.pose(), pose.normal(), mats, norms, visible);
            com.elfmcys.yesstevemodel.client.perf.YsmPerf.addPose(rebuilt, cache.boneCount());
            if (PoseCache.VERIFY) {
                // copies: the immediate path hands in the scratch arrays that prepareBones is about to fill
                float[] gotMats = mats.clone();
                float[] gotNorms = norms.clone();
                boolean[] gotVisible = visible.clone();
                PoseCheck.compare(mesh, prepareBones(pose, mesh, boneParams, stateBefore), gotMats, gotNorms, gotVisible, stateBuffer, stateBefore, boneParams, rebuilt);
            }
            return true;
        } catch (Throwable t) {
            PoseCache.disable(t);
            return false;
        }
    }

    /** -Dysm.debug.posecache=verify : the cached matrices against a full rebuild of the same frame. */
    private static final class PoseCheck {
        private static long checks, reused, bad, lastLog;
        private static int logged;
        private static float worst;

        static void compare(GeoModel mesh, MeshScratch full, float[] mats, float[] norms, boolean[] visible, float[] state, float[] fullState, float[] params, int rebuilt) {
            int bones = mesh.bakedBones.size();
            String wrong = null;
            for (int b = 0; b < bones && wrong == null; b++) {
                String name = mesh.bakedBones.get(b).name;
                if (visible[b] != full.visible[b]) {
                    wrong = name + " visible " + visible[b] + " expected " + full.visible[b];
                } else if (visible[b] && mesh.fastBoneCount[b] > 0) {
                    for (int k = 0; k < 16; k++) {
                        wrong = differs(wrong, name, "matrix", k, mats[b * 16 + k], full.boneMats[b * 16 + k]);
                    }
                    for (int k = 0; k < 9; k++) {
                        wrong = differs(wrong, name, "normal", k, norms[b * 9 + k], full.boneNorms[b * 9 + k]);
                    }
                }
                if (visible[b] && state != null && params[b * 12 + 11] == 1.0f) {
                    for (int k = 0; k < 3; k++) {
                        wrong = differs(wrong, name, "pivot", k, state[b * 4 + k], fullState[b * 4 + k]);
                    }
                }
            }
            checks++;
            if (rebuilt == 0) {
                reused++;
            }
            if (wrong != null) {
                bad++;
            }
            if (wrong != null && logged++ < 5) {
                YesSteveModel.LOGGER.error("[YSM] pose cache differs: {} (rebuilt {} of {} bones)", wrong, rebuilt, bones);
            }
            long now = System.currentTimeMillis();
            if (now - lastLog > 5000L) {
                lastLog = now;
                logged = 0; // at most five reports per five seconds, so an early burst cannot hide later ones
                YesSteveModel.LOGGER.info("[YSM] pose cache check: {} poses, {} reused unchanged, {} wrong, largest difference {}", checks, reused, bad, worst);
            }
        }

        private static String differs(String wrong, String bone, String what, int k, float got, float want) {
            if (Float.isNaN(got) && Float.isNaN(want)) {
                return wrong;
            }
            // relative above 1: positions are measured from the camera and grow with the distance
            float error = java.lang.Math.abs(got - want) / java.lang.Math.max(1.0f, java.lang.Math.abs(want));
            if (error > worst) {
                worst = error;
            }
            return wrong != null || error <= 1.0e-4f ? wrong : bone + " " + what + "[" + k + "] " + got + " expected " + want;
        }
    }

    private static MeshScratch prepareBones(PoseStack.Pose pose, GeoModel mesh, float[] boneParams, float[] stateBuffer) {
        MeshScratch scratch = MeshScratch.local();
        int bones = mesh.bakedBones.size();
        scratch.prepare(bones);
        Matrix4f identity = scratch.identityMat.identity();
        for (int i = 0; i < bones; i++) {
            calculateBoneMatrix(i, mesh.bakedBones, boneParams, scratch.assigned, scratch.visible, identity, stateBuffer, scratch);
        }
        if (DEBUG_BONES && bones > 100) {
            debugBones(mesh, scratch.visible, boneParams);
        }
        Matrix4f root = pose.pose();
        Matrix3f rootNormal = pose.normal();
        scratch.ensurePacked(bones);
        for (int i = 0; i < bones; i++) {
            if (!scratch.visible[i]) {
                continue; // 隐藏骨骼的矩阵没人读（emitBones/countVerts/GPU 上传都先判断 visible）
            }
            Matrix4f local = scratch.assigned[i];
            scratch.globalBoneMat.set(root).mul(local);
            scratch.globalBoneMat.get(scratch.boneMats, i * 16);
            local.normal(scratch.localNormalMat);
            scratch.globalNormalMat.set(rootNormal).mul(scratch.localNormalMat);
            scratch.globalNormalMat.get(scratch.boneNorms, i * 9);
        }
        return scratch;
    }

    private static int emitBones(VertexConsumer consumer, GeoModel mesh, boolean[] visible, float[] mats, float[] norms, int mask, int color, int light, int overlay, boolean doubleSided, int transFilter) {
        int emitted = 0;
        int bones = mesh.bakedBones.size();
        long[] trans = mesh.fastTrans;
        long transBit = transFilter >= 0 && trans != null ? 1L << java.lang.Math.min(transFilter, 63) : 0L;
        for (int b = 0; b < bones; b++) {
            if (!visible[b]) {
                continue;
            }
            GeoModel.BakedBone bone = mesh.bakedBones.get(b);
            if (mask != 0 && bone.partMask != mask && bone.partMask != 3) {
                continue;
            }
            int start = mesh.fastBoneStart[b];
            int count = mesh.fastBoneCount[b];
            int m = b * 16;
            int n = b * 9;
            if (transBit == 0L) {
                for (int q = 0; q < count; q++) {
                    emitted += writeQuad(consumer, mesh, start + q, mats, m, norms, n, color, light, overlay, doubleSided);
                }
            } else {
                for (int q = 0; q < count; q++) {
                    if ((trans[start + q] & transBit) != 0L) {
                        emitted += writeQuad(consumer, mesh, start + q, mats, m, norms, n, color, light, overlay, doubleSided);
                    }
                }
            }
        }
        return emitted;
    }

    private static int writeQuad(VertexConsumer consumer, GeoModel mesh, int quad, float[] mats, int m, float[] norms, int n, int color, int light, int overlay, boolean doubleSided) {
        int p = quad * 12;
        int u = quad * 8;
        int nn = quad * 3;
        float qx = mesh.fastNor[nn];
        float qy = mesh.fastNor[nn + 1];
        float qz = mesh.fastNor[nn + 2];
        float nx = norms[n] * qx + norms[n + 3] * qy + norms[n + 6] * qz;
        float ny = norms[n + 1] * qx + norms[n + 4] * qy + norms[n + 7] * qz;
        float nz = norms[n + 2] * qx + norms[n + 5] * qy + norms[n + 8] * qz;
        float len = (float) java.lang.Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len > 1.0e-8f) {
            nx /= len;
            ny /= len;
            nz /= len;
        }
        for (int v = 0; v < 4; v++) {
            putVertex(consumer, mesh.fastPos, p + v * 3, mesh.fastUv, u + v * 2, mats, m, color, overlay, light, nx, ny, nz);
        }
        if (!(doubleSided && mesh.fastBack[quad])) {
            return 4;
        }
        for (int v = 3; v >= 0; v--) {
            putVertex(consumer, mesh.fastPos, p + v * 3, mesh.fastUv, u + v * 2, mats, m, color, overlay, light, -nx, -ny, -nz);
        }
        return 8;
    }

    private static void putVertex(VertexConsumer consumer, float[] pos, int p, float[] uv, int u, float[] mats, int m, int color, int overlay, int light, float nx, float ny, float nz) {
        float px = pos[p];
        float py = pos[p + 1];
        float pz = pos[p + 2];
        float x = mats[m] * px + mats[m + 4] * py + mats[m + 8] * pz + mats[m + 12];
        float y = mats[m + 1] * px + mats[m + 5] * py + mats[m + 9] * pz + mats[m + 13];
        float z = mats[m + 2] * px + mats[m + 6] * py + mats[m + 10] * pz + mats[m + 14];
        consumer.addVertex(x, y, z, color, uv[u], uv[u + 1], overlay, light, nx, ny, nz);
    }

    static int countVerts(GeoModel mesh, boolean[] visible, int mask, boolean doubleSided) {
        int verts = 0;
        int bones = mesh.bakedBones.size();
        for (int b = 0; b < bones; b++) {
            if (!visible[b]) {
                continue;
            }
            GeoModel.BakedBone bone = mesh.bakedBones.get(b);
            if (mask != 0 && bone.partMask != mask && bone.partMask != 3) {
                continue;
            }
            int start = mesh.fastBoneStart[b];
            int count = mesh.fastBoneCount[b];
            for (int q = 0; q < count; q++) {
                verts += doubleSided && mesh.fastBack[start + q] ? 8 : 4;
            }
        }
        return verts;
    }

    private static boolean fastEnabled() {
        if (GeneralConfig.FAST_SKIN == null) {
            return true;
        }
        try {
            return Boolean.TRUE.equals(GeneralConfig.FAST_SKIN.get());
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static boolean fastReady(GeoModel mesh, PoseStack.Pose pose, float[] boneParams, float[] stateBuffer, int mask, int light, int overlay, float r, float g, float b, float a) {
        if (!fastEnabled() || mesh.fastState == 2) {
            return false;
        }
        if (mesh.fastState == 1) {
            return true;
        }
        synchronized (mesh) {
            if (mesh.fastState == 1) {
                return true;
            }
            if (mesh.fastState == 2) {
                return false;
            }
            buildCache(mesh);
            // Verify against private copies of the animation state. verify() evaluates the pose twice (slow path, then fast path) and the
            // async animation worker keeps writing boneParams in between: if bones switch visibility while an animation starts, the two
            // passes see different poses, the vertex counts differ and a perfectly good model was rejected for the whole session
            // ("fast skin fallback ... maxErr=1.0", which also meant no GPU skinning for it). With one snapshot both passes see the same pose.
            float[] paramsSnapshot = boneParams == null ? null : boneParams.clone();
            float[] stateSnapshot = stateBuffer == null ? null : stateBuffer.clone();
            float error = verify(mesh, pose, paramsSnapshot, stateSnapshot, mask, light, overlay, r, g, b, a);
            if (error > 1.0e-3f) {
                mesh.fastState = 2;
                YesSteveModel.LOGGER.warn("[YSM] fast skin fallback quads={} maxErr={}", mesh.fastQuads, error);
                return false;
            }
            mesh.fastState = 1;
            return true;
        }
    }

    private static void buildCache(GeoModel mesh) {
        int bones = mesh.bakedBones.size();
        int quads = 0;
        for (int b = 0; b < bones; b++) {
            for (GeoModel.BakedCube cube : mesh.bakedBones.get(b).cubes) {
                quads += cube.quads.size();
            }
        }
        float[] pos = new float[quads * 12];
        float[] uv = new float[quads * 8];
        float[] nor = new float[quads * 3];
        boolean[] back = new boolean[quads];
        long[] trans = new long[quads];
        int[] transCount = new int[64];
        int[] start = new int[bones];
        int[] count = new int[bones];
        int q = 0;
        for (int b = 0; b < bones; b++) {
            start[b] = q;
            for (GeoModel.BakedCube cube : mesh.bakedBones.get(b).cubes) {
                boolean reversed = false;
                for (GeoModel.BakedQuad quad : cube.quads) {
                    if (reversed(quad)) {
                        reversed = true;
                        break;
                    }
                }
                boolean drawBack = !cube.cullable || reversed;
                for (GeoModel.BakedQuad quad : cube.quads) {
                    for (int v = 0; v < 4; v++) {
                        Vector3f position = quad.positions[v];
                        Vector2f tex = quad.uvs[v];
                        int p = q * 12 + v * 3;
                        int t = q * 8 + v * 2;
                        if (position != null) {
                            pos[p] = position.x();
                            pos[p + 1] = position.y();
                            pos[p + 2] = position.z();
                        }
                        if (tex != null) {
                            uv[t] = tex.x();
                            uv[t + 1] = tex.y();
                        }
                    }
                    int n = q * 3;
                    if (quad.normal != null) {
                        nor[n] = quad.normal.x();
                        nor[n + 1] = quad.normal.y();
                        nor[n + 2] = quad.normal.z();
                    }
                    back[q] = drawBack;
                    long translucentMask = quad.translucentMask;
                    trans[q] = translucentMask;
                    if (translucentMask != 0L) {
                        for (int t = 0; t < 64; t++) {
                            if (((translucentMask >>> t) & 1L) != 0L) {
                                transCount[t]++;
                            }
                        }
                    }
                    q++;
                }
            }
            count[b] = q - start[b];
        }
        mesh.fastPos = pos;
        mesh.fastUv = uv;
        mesh.fastNor = nor;
        mesh.fastBack = back;
        mesh.fastTrans = trans;
        mesh.fastTransCount = transCount;
        mesh.fastBoneStart = start;
        mesh.fastBoneCount = count;
        mesh.fastQuads = quads;
    }

    private static boolean cubeReversed(GeoModel.BakedCube cube) {
        for (GeoModel.BakedQuad quad : cube.quads) {
            if (reversed(quad)) {
                return true;
            }
        }
        return false;
    }

    private static boolean reversed(GeoModel.BakedQuad quad) {
        if (quad.normal == null || quad.positions[0] == null || quad.positions[1] == null || quad.positions[2] == null) {
            return false;
        }
        float ax = quad.positions[1].x() - quad.positions[0].x();
        float ay = quad.positions[1].y() - quad.positions[0].y();
        float az = quad.positions[1].z() - quad.positions[0].z();
        float bx = quad.positions[2].x() - quad.positions[0].x();
        float by = quad.positions[2].y() - quad.positions[0].y();
        float bz = quad.positions[2].z() - quad.positions[0].z();
        float nx = ay * bz - az * by;
        float ny = az * bx - ax * bz;
        float nz = ax * by - ay * bx;
        float len2 = nx * nx + ny * ny + nz * nz;
        if (len2 <= 1.0e-10f && quad.positions[3] != null) {
            bx = quad.positions[3].x() - quad.positions[0].x();
            by = quad.positions[3].y() - quad.positions[0].y();
            bz = quad.positions[3].z() - quad.positions[0].z();
            nx = ay * bz - az * by;
            ny = az * bx - ax * bz;
            nz = ax * by - ay * bx;
            len2 = nx * nx + ny * ny + nz * nz;
            if (len2 <= 1.0e-10f) {
                return false;
            }
        }
        float dot = nx * quad.normal.x() + ny * quad.normal.y() + nz * quad.normal.z();
        return dot < -1.0e-5f;
    }

    /** Front-face positions only. Returns the largest absolute error, or a sentinel above the threshold. */
    private static float verify(GeoModel mesh, PoseStack.Pose pose, float[] boneParams, float[] stateBuffer, int mask, int light, int overlay, float r, float g, float b, float a) {
        FrontCapture slow = new FrontCapture();
        emitSlow(slow, pose, mesh, boneParams, stateBuffer, mask, light, overlay, r, g, b, a, false);
        FrontCapture fast = new FrontCapture();
        emitFast(fast, pose, mesh, boneParams, stateBuffer, null, mask, packColor(r, g, b, a), light, overlay, false);
        if (slow.count != fast.count) {
            YesSteveModel.LOGGER.warn("[YSM] fast skin verify: vertex count differs (slow path {} vs fast path {}), mask={}", slow.count, fast.count, mask);
            return 1.0f;
        }
        float max = 0.0f;
        int n = slow.count * 3;
        for (int i = 0; i < n; i++) {
            float delta = java.lang.Math.abs(slow.xyz[i] - fast.xyz[i]);
            if (delta > max) {
                max = delta;
            }
        }
        return max;
    }

    private static int packColor(float r, float g, float b, float a) {
        return ((int) (a * 255.0f) & 255) << 24
                | ((int) (r * 255.0f) & 255) << 16
                | ((int) (g * 255.0f) & 255) << 8
                | ((int) (b * 255.0f) & 255);
    }

    private static final class FrontCapture implements VertexConsumer {
        float[] xyz = new float[256 * 3];
        int count;

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            int base = count * 3;
            if (base + 3 > xyz.length) {
                xyz = java.util.Arrays.copyOf(xyz, xyz.length * 2);
            }
            xyz[base] = x;
            xyz[base + 1] = y;
            xyz[base + 2] = z;
            count++;
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            return this;
        }

        @Override
        public VertexConsumer setColor(int color) {
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            return this;
        }

        public VertexConsumer setUv3(float u, float v) {
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            return this;
        }
    }

    private static long lastBoneCycleWarnMillis;

    private static Matrix4f calculateBoneMatrix(int idx, java.util.List<GeoModel.BakedBone> bones, float[] boneParams, Matrix4f[] cache, boolean[] visibleCache, Matrix4f rootPose, float[] stateBuffer, MeshScratch scratch) {
        int boneCount = bones.size();
        if (idx < 0 || idx >= boneCount || idx >= cache.length || idx >= visibleCache.length) {
            return rootPose;
        }
        if (cache[idx] != null) return cache[idx];
        if (idx < scratch.visiting.length && scratch.visiting[idx]) {
            long now = System.currentTimeMillis();
            if (now - lastBoneCycleWarnMillis > 5000L) {
                lastBoneCycleWarnMillis = now;
                GeoModel.BakedBone cyclic = bones.get(idx);
                YesSteveModel.LOGGER.warn("[YSM] skipped cyclic bone parent: {}", cyclic == null ? idx : cyclic.name);
            }
            Matrix4f broken = scratch.borrow(idx).set(rootPose);
            cache[idx] = broken;
            visibleCache[idx] = false;
            return broken;
        }
        if (idx < scratch.visiting.length) {
            scratch.visiting[idx] = true;
        }

        GeoModel.BakedBone bone = bones.get(idx);
        Matrix4f parentMatrix = rootPose;
        boolean isVisible = true;

        if (bone.parentIdx != -1) {
            parentMatrix = calculateBoneMatrix(bone.parentIdx, bones, boneParams, cache, visibleCache, rootPose, stateBuffer, scratch);
            // 如果父骨骼不可見，子骨骼必然跟著不可見
            if (bone.parentIdx >= 0 && bone.parentIdx < visibleCache.length && !visibleCache[bone.parentIdx]) {
                isVisible = false;
            }
        }

        int pOffset = idx * 12;
        if (boneParams == null || pOffset < 0 || pOffset + 11 >= boneParams.length) {
            Matrix4f missing = scratch.borrow(idx).set(parentMatrix);
            cache[idx] = missing;
            visibleCache[idx] = false;
            if (idx < scratch.visiting.length) {
                scratch.visiting[idx] = false;
            }
            return missing;
        }

        // 隐藏的骨骼（自己缩放为 0，或父骨骼不可见）：它和它整个子树的矩阵没有任何读取者——
        // 蒙皮发射、矩阵打包、GPU 骨骼纹理都先看 visible。直接复用父矩阵占位，省掉全部矩阵运算。
        // Doro 这类模型 993 根骨骼里运行时只有一百多根可见，这一项是 fillFrame 的大头。
        if (!isVisible || (boneParams[pOffset + 6] == 0.0f && boneParams[pOffset + 7] == 0.0f && boneParams[pOffset + 8] == 0.0f)) {
            cache[idx] = parentMatrix;
            visibleCache[idx] = false;
            if (idx < scratch.visiting.length) {
                scratch.visiting[idx] = false;
            }
            return parentMatrix;
        }

        Matrix4f localMat = scratch.borrow(idx);
        localMat.set(parentMatrix);
        float animRx = boneParams[pOffset];
        float animRy = boneParams[pOffset + 1];
        float animRz = boneParams[pOffset + 2];
        float animTx = boneParams[pOffset + 3];
        float animTy = boneParams[pOffset + 4];
        float animTz = boneParams[pOffset + 5];
        float animSx = boneParams[pOffset + 6];
        float animSy = boneParams[pOffset + 7];
        float animSz = boneParams[pOffset + 8];

        float unk1 = boneParams[pOffset + 9];
        float unk2 = boneParams[pOffset + 10];
        float unk3 = boneParams[pOffset + 11];

        if (unk1 != 0.0F && unk2 != 0.0F && unk3 != 0.0F) {
            //"".hashCode();
        }

        if (animSx == 0.0f && animSy == 0.0f && animSz == 0.0f) {
            isVisible = false;
        }/* else if (unk1 == 1 || unk2 == 1) isVisible = false;*/

        localMat.translate(
                (bone.pivotX - animTx) * 0.0625f,
                (bone.pivotY + animTy) * 0.0625f,
                (bone.pivotZ + animTz) * 0.0625f
        );
        localMat.rotateZ(animRz);
        localMat.rotateY(animRy);
        localMat.rotateX(animRx);

//        if (bone.name.equals("gun")) {
//            //"".hashCode();
//        }

        if (animSx != 1.0f || animSy != 1.0f || animSz != 1.0f) {
            localMat.scale(animSx, animSy, animSz);
        }

        if (unk3 == 1.0F && stateBuffer != null && isVisible) {
            int offset = idx * 4;
            // bone pivot abs
            if (offset + 2 < stateBuffer.length) {
                stateBuffer[offset + 0] =-localMat.m30() * 16;
                stateBuffer[offset + 1] = localMat.m31() * 16;
                stateBuffer[offset + 2] = localMat.m32() * 16;
            }
        }

        localMat.translate(-bone.pivotX / 16f, -bone.pivotY / 16f, -bone.pivotZ / 16f);

        cache[idx] = localMat;
        visibleCache[idx] = isVisible; // 保存當前骨骼的可見性
        if (idx < scratch.visiting.length) {
            scratch.visiting[idx] = false;
        }
        return localMat;
    }

    private static final class MeshScratch {
        private static final ThreadLocal<MeshScratch> LOCAL = ThreadLocal.withInitial(MeshScratch::new);

        final Matrix4f projMat = new Matrix4f();
        final Matrix4f identityMat = new Matrix4f();
        final Matrix4f globalBoneMat = new Matrix4f();
        final Matrix4f projBoneMat = new Matrix4f();
        final Matrix3f localNormalMat = new Matrix3f();
        final Matrix3f globalNormalMat = new Matrix3f();
        final Vector4f tempPos = new Vector4f();
        final Vector3f tempNorm = new Vector3f();
        Matrix4f[] pool = new Matrix4f[32];
        Matrix4f[] assigned = new Matrix4f[32];
        boolean[] visible = new boolean[32];
        boolean[] visiting = new boolean[32];
        float[] boneMats = new float[32 * 16];
        float[] boneNorms = new float[32 * 9];

        static MeshScratch local() {
            return LOCAL.get();
        }

        void prepare(int count) {
            if (assigned.length < count) {
                assigned = new Matrix4f[count];
                visible = new boolean[count];
                visiting = new boolean[count];
                pool = java.util.Arrays.copyOf(pool, count);
            }
            java.util.Arrays.fill(assigned, 0, count, null);
            java.util.Arrays.fill(visible, 0, count, false);
            java.util.Arrays.fill(visiting, 0, count, false);
        }

        void ensurePacked(int bones) {
            if (boneMats.length < bones * 16) {
                boneMats = new float[bones * 16];
            }
            if (boneNorms.length < bones * 9) {
                boneNorms = new float[bones * 9];
            }
        }

        Matrix4f borrow(int idx) {
            Matrix4f matrix = pool[idx];
            if (matrix == null) {
                pool[idx] = matrix = new Matrix4f();
            }
            return matrix;
        }
    }

    private static final float[] matrixTransferArray = new float[48];
    @SuppressWarnings("unused") // TODO: native中直接往VertexConsumer中的buffer写入顶点
    public static void submitVertices(Object v, int vertexCount, ByteBuffer fBuf, ByteBuffer iBuf) {
        FloatBuffer f = fBuf.order(ByteOrder.nativeOrder()).asFloatBuffer();
        IntBuffer in = iBuf.order(ByteOrder.nativeOrder()).asIntBuffer();
        int fIdx = 0, iIdx = 0;

        for (int i = 0; i < vertexCount; i++) {
            ((VertexConsumer) v)
                    .addVertex(f.get(fIdx),     f.get(fIdx + 1), f.get(fIdx + 2))
                    .setColor(f.get(fIdx + 3), f.get(fIdx + 4), f.get(fIdx + 5), f.get(fIdx + 6))
                    .setUv(f.get(fIdx + 7), f.get(fIdx + 8))
                    .setOverlay(in.get(iIdx))
                    .setLight(in.get(iIdx + 1))
                    .setNormal(f.get(fIdx + 9), f.get(fIdx + 10), f.get(fIdx + 11));
            fIdx += 12;
            iIdx += 2;
        }
    }


    public static void nativeRenderModel( // TODO:
            VertexConsumer vertexConsumer, PoseStack.Pose pose, Matrix4f projectionModelViewMatrix,
            boolean isCompatMode, GeoModel mesh, float[] boneVertex, float[] stateBuffer,
            int textureIndex, int renderPartMask, int packedLight, int packedOverlay,
            float r, float g, float b, float a, boolean isPreview) {

        if (mesh.nativeModelHandle == 0) return;

        pose.pose().get(matrixTransferArray, 0);
        pose.normal().get(matrixTransferArray, 16);
        projectionModelViewMatrix.get(matrixTransferArray, 32);

        GeoModel.nComputeModelVertices(
                mesh.nativeModelHandle,
                vertexConsumer,
                matrixTransferArray,
                boneVertex,
                renderPartMask,
                packedLight, packedOverlay,
                r, g, b, a
        );
    }
}
