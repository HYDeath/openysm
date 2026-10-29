package rip.ysm.gpu;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.util.log.ChatLogger;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import java.nio.ByteBuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

public final class BlurShader {
   private static int program = 0;
   private static int dummyVao = 0;
   private static int locProj = -1;
   private static int locRect = -1;
   private static int locScreenSize = -1;
   private static int locRectSize = -1;
   private static int locRadius = -1;
   private static int locCorner = -1;
   private static int locBlurRadius = -1;
   private static int locGamma = -1;
   private static int locTint = -1;
   private static int locMode = -1;
   private static int locPieCenter = -1;
   private static int locPieInner = -1;
   private static int locPieOuter = -1;
   private static int locPieStart = -1;
   private static int locPieEnd = -1;
   private static int locPieFeather = -1;
   private static boolean failed = false;
   private static int captureTextureId = 0;
   private static int captureWidth = 0;
   private static int captureHeight = 0;
   private static long lastCaptureFrame = -1L;

   private BlurShader() {
   }

   public static synchronized boolean ensureCompiled() {
      if (program != 0) {
         return true;
      } else if (failed) {
         return false;
      } else {
         RenderSystem.assertOnRenderThread();

         try {
            int vs = ShaderUtil.compileShaderFromResource(35633, "/blur.vsh");
            int fs = ShaderUtil.compileShaderFromResource(35632, "/blur.fsh");
            int prog = ShaderUtil.linkProgram(new int[]{vs, fs});
            locProj = GL20.glGetUniformLocation(prog, "u_proj");
            locRect = GL20.glGetUniformLocation(prog, "u_rect");
            locScreenSize = GL20.glGetUniformLocation(prog, "u_screenSize");
            locRectSize = GL20.glGetUniformLocation(prog, "u_rectSize");
            locRadius = GL20.glGetUniformLocation(prog, "u_radius");
            locCorner = GL20.glGetUniformLocation(prog, "u_corner");
            locBlurRadius = GL20.glGetUniformLocation(prog, "u_blurRadius");
            locGamma = GL20.glGetUniformLocation(prog, "u_gamma");
            locTint = GL20.glGetUniformLocation(prog, "u_tint");
            locMode = GL20.glGetUniformLocation(prog, "u_mode");
            locPieCenter = GL20.glGetUniformLocation(prog, "u_pieCenter");
            locPieInner = GL20.glGetUniformLocation(prog, "u_pieInner");
            locPieOuter = GL20.glGetUniformLocation(prog, "u_pieOuter");
            locPieStart = GL20.glGetUniformLocation(prog, "u_pieStart");
            locPieEnd = GL20.glGetUniformLocation(prog, "u_pieEnd");
            locPieFeather = GL20.glGetUniformLocation(prog, "u_pieFeather");
            int locScreen = GL20.glGetUniformLocation(prog, "u_screen");
            GL20.glUseProgram(prog);
            if (locScreen >= 0) {
               GL20.glUniform1i(locScreen, 0);
            }

            GL20.glUseProgram(0);
            dummyVao = GL30.glGenVertexArrays();
            program = prog;
            return true;
         } catch (Throwable var4) {
            ChatLogger.INSTANCE.logFormatted("Failed to compile shader program, please check the log", new Object[0]);
            YesSteveModel.LOGGER.error("Failed to compile shader program.", var4);
            failed = true;
            return false;
         }
      }
   }

   public static int program() {
      return program;
   }

   public static int dummyVao() {
      return dummyVao;
   }

   public static int locProj() {
      return locProj;
   }

   public static int locRect() {
      return locRect;
   }

   public static int locScreenSize() {
      return locScreenSize;
   }

   public static int locRectSize() {
      return locRectSize;
   }

   public static int locRadius() {
      return locRadius;
   }

   public static int locCorner() {
      return locCorner;
   }

   public static int locBlurRadius() {
      return locBlurRadius;
   }

   public static int locGamma() {
      return locGamma;
   }

   public static int locTint() {
      return locTint;
   }

   public static int locMode() {
      return locMode;
   }

   public static int locPieCenter() {
      return locPieCenter;
   }

   public static int locPieInner() {
      return locPieInner;
   }

   public static int locPieOuter() {
      return locPieOuter;
   }

   public static int locPieStart() {
      return locPieStart;
   }

   public static int locPieEnd() {
      return locPieEnd;
   }

   public static int locPieFeather() {
      return locPieFeather;
   }

   public static int captureTextureId() {
      return captureTextureId;
   }

   public static int captureWidth() {
      return captureWidth;
   }

   public static int captureHeight() {
      return captureHeight;
   }

   public static void captureScreen(long frameKey) {
   }

   private static void ensureCaptureTexture(int w, int h) {
      if (captureTextureId == 0 || captureWidth != w || captureHeight != h) {
         if (captureTextureId != 0) {
            GL11.glDeleteTextures(captureTextureId);
         }

         captureTextureId = GL11.glGenTextures();
         GlStateManager._activeTexture(33984);
         GlStateManager._bindTexture(captureTextureId);
         int mipLevels = 1;
         int mw = w;

         for (int mh = h; mw > 1 || mh > 1; mipLevels++) {
            mw = Math.max(1, mw / 2);
            mh = Math.max(1, mh / 2);
         }

         int lw = w;
         int lh = h;

         for (int i = 0; i < mipLevels; i++) {
            GL11.glTexImage2D(3553, i, 32856, lw, lh, 0, 6408, 5121, (ByteBuffer)null);
            lw = Math.max(1, lw / 2);
            lh = Math.max(1, lh / 2);
         }

         GL11.glTexParameteri(3553, 10241, 9987);
         GL11.glTexParameteri(3553, 10240, 9729);
         GL11.glTexParameteri(3553, 10242, 33071);
         GL11.glTexParameteri(3553, 10243, 33071);
         GL11.glTexParameteri(3553, 33084, 0);
         GL11.glTexParameteri(3553, 33085, mipLevels - 1);
         captureWidth = w;
         captureHeight = h;
      }
   }
}
