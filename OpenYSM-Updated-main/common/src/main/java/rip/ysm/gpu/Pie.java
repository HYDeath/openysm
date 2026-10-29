package rip.ysm.gpu;

import com.elfmcys.yesstevemodel.client.gui.RadialRingRenderState;
import com.elfmcys.yesstevemodel.mixin.client.GuiGraphicsExtractorAccessor;
import com.mojang.renderpearl.backend.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import rip.ysm.compat.mc.McClient;

public final class Pie {
    public static final float tau = (float) (Math.PI * 2.0);
    private static final Matrix4f mvpScratch = new Matrix4f();
    private static final float[] mvpFloats = new float[16];

    public static void draw(GuiGraphicsExtractor graphics, float centerX, float centerY, float innerRadius, float outerRadius, float startAngle, float endAngle, int rgba) {
        draw(graphics, centerX, centerY, innerRadius, outerRadius, startAngle, endAngle, rgba, 1.0f);
    }

    public static void draw(GuiGraphicsExtractor graphics, float centerX, float centerY, float innerRadius, float outerRadius, float startAngle, float endAngle, int rgba, float feather) {
        // 非 OpenGL 后端（Vulkan 等）没有 GL 上下文，不能走 shader；shader 编译失败时也一并回退。
        // 注意 || 的短路顺序：非 OpenGL 时绝不能去碰 PieShader（会调用裸 GL）。
        if (!McClient.isOpenGlBackend() || !PieShader.ensureCompiled()) {
            drawFallback(graphics, centerX, centerY, innerRadius, outerRadius, startAngle, endAngle, rgba);
            return;
        }

        float pad = feather + 1.0f;
        float rectX = centerX - outerRadius - pad;
        float rectY = centerY - outerRadius - pad;
        float rectW = (outerRadius + pad) * 2.0f;
        float rectH = (outerRadius + pad) * 2.0f;

        int sw = Minecraft.getInstance().getWindow().getGuiScaledWidth();
        int sh = Minecraft.getInstance().getWindow().getGuiScaledHeight();
        mvpScratch.identity().ortho(0.0f, sw, sh, 0.0f, 1000.0f, 21000.0f);
        mvpScratch.mul(rip.ysm.compat.mc.McClient.modelViewMatrix());
        mvpScratch.mul(graphics.pose());
        mvpScratch.get(mvpFloats);

        float cr = ((rgba >> 16) & 0xFF) / 255.0f;
        float cg = ((rgba >> 8) & 0xFF) / 255.0f;
        float cb = (rgba & 0xFF) / 255.0f;
        float ca = ((rgba >> 24) & 0xFF) / 255.0f;

        GlStateManager._enableBlend(0);
        GlStateManager._blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GlStateManager._disableCull();
        GlStateManager._disableDepthTest();

        GlStateManager._glUseProgram(PieShader.program());

        if (PieShader.locProj() >= 0) GL20.glUniformMatrix4fv(PieShader.locProj(), false, mvpFloats);
        if (PieShader.locRect() >= 0) GL20.glUniform4f(PieShader.locRect(), rectX, rectY, rectW, rectH);
        if (PieShader.locCenter() >= 0) GL20.glUniform2f(PieShader.locCenter(), centerX, centerY);
        if (PieShader.locOuterRadius() >= 0) GL20.glUniform1f(PieShader.locOuterRadius(), outerRadius);
        if (PieShader.locInnerRadius() >= 0) GL20.glUniform1f(PieShader.locInnerRadius(), Math.max(0.0f, innerRadius));
        if (PieShader.locStartAngle() >= 0) GL20.glUniform1f(PieShader.locStartAngle(), startAngle);
        if (PieShader.locEndAngle() >= 0) GL20.glUniform1f(PieShader.locEndAngle(), endAngle);
        if (PieShader.locColor() >= 0) GL20.glUniform4f(PieShader.locColor(), cr, cg, cb, ca);
        if (PieShader.locFeather() >= 0) GL20.glUniform1f(PieShader.locFeather(), feather);

        GlStateManager._glBindVertexArray(PieShader.dummyVao());
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 6);

        GlStateManager._glUseProgram(0);
        GlStateManager._glBindVertexArray(0);

        GlStateManager._disableBlend(0);
    }

    /**
     * 与后端无关的回退路径：不用 shader，向 GUI 提交一个 RadialRingRenderState，
     * 由原版 GUI 渲染器统一绘制（OpenGL/Vulkan 通用），没有 feather 抗锯齿。
     */
    private static void drawFallback(GuiGraphicsExtractor graphics, float centerX, float centerY, float innerRadius, float outerRadius, float startAngle, float endAngle, int rgba) {
        if ((rgba >>> 24) == 0 || outerRadius <= 0.0f || endAngle <= startAngle) return;
        ((GuiGraphicsExtractorAccessor) graphics).ysm$getGuiRenderState().addGuiElement(
                RadialRingRenderState.of(graphics.pose(), centerX, centerY, innerRadius, outerRadius, startAngle, endAngle, rgba, null));
    }
}
