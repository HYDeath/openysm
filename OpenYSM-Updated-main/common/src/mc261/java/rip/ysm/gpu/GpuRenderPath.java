package rip.ysm.gpu;

import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel.BakedBone;
import com.mojang.blaze3d.vertex.PoseStack.Pose;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;

public final class GpuRenderPath {
   private static final float[] rootPoseScratch = new float[16];
   private static final float[] rootNormalScratch = new float[9];
   private static final float[] modelViewScratch = new float[16];
   private static final ConcurrentHashMap<Long, GpuMesh> meshMap = new ConcurrentHashMap<>();
   private static final AtomicLong ref = new AtomicLong(1L);
   private static final Matrix4f pivotAbsScratchMat = new Matrix4f();
   private static int[] pivotAbsPathScratch = new int[64];

   public static boolean tryRender(
      GeoModel model,
      Pose pose,
      float[] boneParams,
      float[] stateBuffer,
      int renderPartMask,
      int packedLight,
      int packedOverlay,
      float r,
      float g,
      float b,
      float a,
      Identifier textureLocation
   ) {
      return false;
   }

   public static void disposeMesh(GeoModel model) {
      if (model.gpuMeshHandle != 0L) {
         GpuMesh mesh = meshMap.remove(model.gpuMeshHandle);
         if (mesh != null) {
            mesh.dispose();
         }

         model.gpuMeshHandle = 0L;
      }
   }

   public static GpuMesh getOrBuildMesh(GeoModel model) {
      if (model.gpuMeshHandle == 0L) {
         GpuMesh mesh = GpuMeshBuilder.build(model);
         if (mesh == null) {
            return null;
         }

         model.gpuMeshHandle = encodeMeshRef(mesh);
      }

      return decodeMeshRef(model.gpuMeshHandle);
   }

   private static long encodeMeshRef(GpuMesh mesh) {
      long ref = GpuRenderPath.ref.getAndIncrement();
      meshMap.put(ref, mesh);
      return ref;
   }

   private static GpuMesh decodeMeshRef(long ref) {
      return meshMap.get(ref);
   }

   private static void updatePivotAbsStateBuffer(GeoModel model, float[] boneParams, float[] stateBuffer) {
      if (stateBuffer != null && boneParams != null) {
         if (model.bakedBones != null && !model.bakedBones.isEmpty()) {
            int boneCount = model.bakedBones.size();

            for (int i = 0; i < boneCount; i++) {
               int pOffset = i * 12;
               if (pOffset + 11 >= boneParams.length) {
                  break;
               }

               float unk3 = boneParams[pOffset + 11];
               if (unk3 == 1.0F) {
                  int sOffset = i * 4;
                  if (sOffset + 2 < stateBuffer.length) {
                     computeOnePivotAbs(i, model.bakedBones, boneParams, stateBuffer, sOffset);
                  }
               }
            }
         }
      }
   }

   private static void computeOnePivotAbs(int targetIdx, List<BakedBone> bones, float[] boneParams, float[] stateBuffer, int stateOffset) {
      int depth = 0;
      int idx = targetIdx;

      while (idx != -1) {
         if (depth >= pivotAbsPathScratch.length) {
            int[] newPath = new int[pivotAbsPathScratch.length * 2];
            System.arraycopy(pivotAbsPathScratch, 0, newPath, 0, pivotAbsPathScratch.length);
            pivotAbsPathScratch = newPath;
         }

         pivotAbsPathScratch[depth++] = idx;
         idx = bones.get(idx).parentIdx;
      }

      Matrix4f localMat = pivotAbsScratchMat.identity();
      boolean isVisible = true;

      for (int p = depth - 1; p >= 0; p--) {
         int boneIdx = pivotAbsPathScratch[p];
         BakedBone bone = bones.get(boneIdx);
         int pOffset = boneIdx * 12;
         if (pOffset + 11 >= boneParams.length) {
            return;
         }

         float animRx = boneParams[pOffset];
         float animRy = boneParams[pOffset + 1];
         float animRz = boneParams[pOffset + 2];
         float animTx = boneParams[pOffset + 3];
         float animTy = boneParams[pOffset + 4];
         float animTz = boneParams[pOffset + 5];
         float animSx = boneParams[pOffset + 6];
         float animSy = boneParams[pOffset + 7];
         float animSz = boneParams[pOffset + 8];
         if (animSx == 0.0F && animSy == 0.0F && animSz == 0.0F) {
            isVisible = false;
         }

         if (!isVisible) {
            return;
         }

         localMat.translate((bone.pivotX - animTx) * 0.0625F, (bone.pivotY + animTy) * 0.0625F, (bone.pivotZ + animTz) * 0.0625F);
         localMat.rotateZ(animRz);
         localMat.rotateY(animRy);
         localMat.rotateX(animRx);
         if (animSx != 1.0F || animSy != 1.0F || animSz != 1.0F) {
            localMat.scale(animSx, animSy, animSz);
         }

         if (boneIdx == targetIdx) {
            stateBuffer[stateOffset] = -localMat.m30() * 16.0F;
            stateBuffer[stateOffset + 1] = localMat.m31() * 16.0F;
            stateBuffer[stateOffset + 2] = localMat.m32() * 16.0F;
            return;
         }

         localMat.translate(-bone.pivotX / 16.0F, -bone.pivotY / 16.0F, -bone.pivotZ / 16.0F);
      }
   }
}
