package rip.ysm.gpu;

import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel;
import com.elfmcys.yesstevemodel.mixin.client.GlBufferAccessor;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import java.nio.ByteBuffer;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryUtil;

public final class GpuMesh {
   public final long pointer;
   public final int vao;
   public final int vbo;
   public final GpuBuffer ibo;
   public final int boneSsbo;
   public final int vertexCount;
   public final int indexCount;
   public final int boneCount;
   public final int partMask1Start;
   public final int partMask1Count;
   public final int partMask2Start;
   public final int partMask2Count;
   public final int partMask3Start;
   public final int partMask3Count;
   public final ByteBuffer perFrameBoneBuffer;
   private GpuBuffer xformVbo;
   private boolean disposed = false;

   GpuMesh(
      long pointer,
      int vao,
      int vbo,
      GpuBuffer ibo,
      int boneSsbo,
      int vertexCount,
      int indexCount,
      int boneCount,
      int pm1s,
      int pm1c,
      int pm2s,
      int pm2c,
      int pm3s,
      int pm3c
   ) {
      this.pointer = pointer;
      this.vao = vao;
      this.vbo = vbo;
      this.ibo = ibo;
      this.boneSsbo = boneSsbo;
      this.vertexCount = vertexCount;
      this.indexCount = indexCount;
      this.boneCount = boneCount;
      this.partMask1Start = pm1s;
      this.partMask1Count = pm1c;
      this.partMask2Start = pm2s;
      this.partMask2Count = pm2c;
      this.partMask3Start = pm3s;
      this.partMask3Count = pm3c;
      this.perFrameBoneBuffer = MemoryUtil.memAlloc(boneCount * 144);
   }

   public int indexOffsetBytes(int renderPartMask) {
      if (renderPartMask == 0 || renderPartMask == 3) {
         return 0;
      } else if (renderPartMask == 1) {
         return this.partMask1Start * 4;
      } else {
         return renderPartMask == 2 ? this.partMask2Start * 4 : 0;
      }
   }

   public int indexFirstIndex(int renderPartMask) {
      if (renderPartMask == 0 || renderPartMask == 3) {
         return 0;
      } else if (renderPartMask == 1) {
         return this.partMask1Start;
      } else {
         return renderPartMask == 2 ? this.partMask2Start : 0;
      }
   }

   public int indexDrawCount(int renderPartMask) {
      if (renderPartMask == 0) {
         return this.indexCount;
      } else if (renderPartMask == 3) {
         return this.indexCount;
      } else {
         int self = renderPartMask == 1 ? this.partMask1Count : (renderPartMask == 2 ? this.partMask2Count : 0);
         return self + this.partMask3Count;
      }
   }

   public int iboHandle() {
      return ((GlBufferAccessor)this.ibo).ysm$getHandle();
   }

   public GpuBuffer xformVbo() {
      return this.xformVbo;
   }

   public int xformVboHandle() {
      return this.xformVbo == null ? 0 : ((GlBufferAccessor)this.xformVbo).ysm$getHandle();
   }

   public void ensureXformBuffers() {
      if (this.xformVbo == null) {
         this.xformVbo = RenderSystem.getDevice().createBuffer(() -> "ysm-xform-vbo", 40, (long)this.vertexCount * 36L);
      }
   }

   public void dispose() {
      if (!this.disposed) {
         this.disposed = true;
         GlStateManager._glDeleteBuffers(this.vbo);
         this.ibo.close();
         GlStateManager._glDeleteBuffers(this.boneSsbo);
         GL45.glDeleteVertexArrays(this.vao);
         if (this.xformVbo != null) {
            this.xformVbo.close();
         }

         if (this.pointer != 0L) {
            GeoModel.nFreeGpuMesh(this.pointer);
         }

         MemoryUtil.memFree(this.perFrameBoneBuffer);
      }
   }
}
