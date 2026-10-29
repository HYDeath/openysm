package rip.ysm.gpu;

import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel.BakedBone;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel.BakedCube;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel.BakedQuad;
import com.elfmcys.yesstevemodel.mixin.client.GlBufferAccessor;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL45;

public final class GpuMeshBuilder {
   public static GpuMesh build(GeoModel model) {
      if (model.bakedBones != null && !model.bakedBones.isEmpty()) {
         RenderSystem.assertOnRenderThread();
         ByteBuffer modelBuf = serializeModel(model);
         int[] meta = new int[9];
         long handle = GeoModel.nBuildGpuMesh(modelBuf, meta);
         if (handle == 0L) {
            return null;
         } else {
            int vertexCount = meta[0];
            int indexCount = meta[1];
            int boneCount = meta[2];
            ByteBuffer vbuf = GeoModel.nGetGpuMeshVertexBuffer(handle);
            ByteBuffer ibuf = GeoModel.nGetGpuMeshIndexBuffer(handle);
            if (vbuf != null && ibuf != null) {
               vbuf.order(ByteOrder.nativeOrder());
               ibuf.order(ByteOrder.nativeOrder());
               int vao = GL30.glGenVertexArrays();
               int vbo = GlStateManager._glGenBuffers();
               GpuBuffer ibo = RenderSystem.getDevice().createBuffer(() -> "ysm-mesh-ibo", 72, ibuf);
               int ssbo = GlStateManager._glGenBuffers();
               int iboHandle = ((GlBufferAccessor)ibo).ysm$getHandle();
               GL30.glBindVertexArray(vao);
               GlStateManager._glBindBuffer(34962, vbo);
               GL15.glBufferData(34962, vbuf, 35044);
               GlStateManager._glBindBuffer(34963, iboHandle);
               GL20.glEnableVertexAttribArray(0);
               GL20.glVertexAttribPointer(0, 3, 5126, false, 32, 0L);
               GL20.glEnableVertexAttribArray(1);
               GL20.glVertexAttribPointer(1, 2, 5126, false, 32, 12L);
               GL20.glEnableVertexAttribArray(2);
               GL20.glVertexAttribPointer(2, 4, 36255, true, 32, 20L);
               GL20.glEnableVertexAttribArray(3);
               GL30.glVertexAttribIPointer(3, 1, 5123, 32, 24L);
               GL20.glEnableVertexAttribArray(4);
               GL20.glVertexAttribPointer(4, 1, 5121, false, 32, 27L);
               GL30.glBindVertexArray(0);
               GlStateManager._glBindBuffer(34962, 0);
               GlStateManager._glBindBuffer(34963, 0);
               GlStateManager._glBindBuffer(37074, ssbo);
               GL45.glBufferData(37074, (long)boneCount * 144L, 35048);
               GlStateManager._glBindBuffer(37074, 0);
               GeoModel.nReleaseGpuMeshScratch(handle);
               return new GpuMesh(handle, vao, vbo, ibo, ssbo, vertexCount, indexCount, boneCount, meta[3], meta[4], meta[5], meta[6], meta[7], meta[8]);
            } else {
               GeoModel.nFreeGpuMesh(handle);
               return null;
            }
         }
      } else {
         return null;
      }
   }

   private static ByteBuffer serializeModel(GeoModel model) {
      int totalBones = model.bakedBones.size();
      int totalCubes = 0;
      int totalQuads = 0;

      for (BakedBone bone : model.bakedBones) {
         totalCubes += bone.cubes.size();

         for (BakedCube cube : bone.cubes) {
            totalQuads += cube.quads.size();
         }
      }

      int sz = 4 + totalBones * 25 + totalCubes * 5 + totalQuads * 92;
      ByteBuffer buf = ByteBuffer.allocateDirect(sz).order(ByteOrder.nativeOrder());
      buf.putInt(totalBones);

      for (BakedBone bone : model.bakedBones) {
         buf.putInt(bone.parentIdx);
         buf.putInt(bone.partMask);
         buf.put((byte)(bone.glow ? 1 : 0));
         buf.putFloat(bone.pivotX);
         buf.putFloat(bone.pivotY);
         buf.putFloat(bone.pivotZ);
         buf.putInt(bone.cubes.size());

         for (BakedCube cube : bone.cubes) {
            buf.put((byte)(cube.cullable ? 1 : 0));
            buf.putInt(cube.quads.size());

            for (BakedQuad quad : cube.quads) {
               for (int v = 0; v < 4; v++) {
                  buf.putFloat(quad.positions[v].x());
                  buf.putFloat(quad.positions[v].y());
                  buf.putFloat(quad.positions[v].z());
               }

               for (int v = 0; v < 4; v++) {
                  buf.putFloat(quad.uvs[v].x());
                  buf.putFloat(quad.uvs[v].y());
               }

               buf.putFloat(quad.normal.x());
               buf.putFloat(quad.normal.y());
               buf.putFloat(quad.normal.z());
            }
         }
      }

      buf.position(0);
      return buf;
   }
}
