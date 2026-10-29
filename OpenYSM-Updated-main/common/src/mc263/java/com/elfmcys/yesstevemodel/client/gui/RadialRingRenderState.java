package com.elfmcys.yesstevemodel.client.gui;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;
import org.joml.Vector2f;

/**
 * 圆环扇片（Pie 轮盘用）。走 GUI 自带的几何提交，不碰任何 GL 调用，
 * 因此在 OpenGL、Vulkan 等所有后端下行为一致。一个扇片只提交一个元素，
 * 内部按弦高误差 ≤ 0.1px 拆成若干四边形去拟合圆弧。
 */
public record RadialRingRenderState(
        Matrix3x2fc pose,
        float centerX, float centerY,
        float innerRadius, float outerRadius,
        float startAngle, float endAngle,
        int segments,
        int color,
        @Nullable ScreenRectangle scissorArea,
        @Nullable ScreenRectangle bounds
) implements GuiElementRenderState {

    private static final float TAU = (float) (Math.PI * 2.0);

    public static RadialRingRenderState of(
            Matrix3x2fc currentPose,
            float centerX, float centerY,
            float innerRadius, float outerRadius,
            float startAngle, float endAngle,
            int color,
            @Nullable ScreenRectangle scissorArea
    ) {
        float inner = Math.max(0.0f, innerRadius);
        float span = Math.min(endAngle - startAngle, TAU);
        int segments = segmentCount(outerRadius, span);
        Matrix3x2f snapshot = new Matrix3x2f(currentPose);
        ScreenRectangle bounds = computeBounds(snapshot, centerX, centerY, inner, outerRadius, startAngle, span, segments, scissorArea);
        return new RadialRingRenderState(snapshot, centerX, centerY, inner, outerRadius, startAngle, startAngle + span, segments, color, scissorArea, bounds);
    }

    @Override
    public void buildVertices(VertexConsumer consumer) {
        float step = (this.endAngle - this.startAngle) / this.segments;
        float cos0 = (float) Math.cos(this.startAngle);
        float sin0 = (float) Math.sin(this.startAngle);
        for (int i = 0; i < this.segments; i++) {
            float angle1 = this.startAngle + step * (i + 1);
            float cos1 = (float) Math.cos(angle1);
            float sin1 = (float) Math.sin(angle1);
            // 顶点顺序与 RadialSliceRenderState 相同：外起、内起、内止、外止
            consumer.addVertexWith2DPose(this.pose, this.centerX + this.outerRadius * cos0, this.centerY + this.outerRadius * sin0).setColor(this.color);
            consumer.addVertexWith2DPose(this.pose, this.centerX + this.innerRadius * cos0, this.centerY + this.innerRadius * sin0).setColor(this.color);
            consumer.addVertexWith2DPose(this.pose, this.centerX + this.innerRadius * cos1, this.centerY + this.innerRadius * sin1).setColor(this.color);
            consumer.addVertexWith2DPose(this.pose, this.centerX + this.outerRadius * cos1, this.centerY + this.outerRadius * sin1).setColor(this.color);
            cos0 = cos1;
            sin0 = sin1;
        }
    }

    @Override
    public RenderPipeline pipeline() {
        return RenderPipelines.GUI;
    }

    @Override
    public TextureSetup textureSetup() {
        return TextureSetup.noTexture();
    }

    private static int segmentCount(float outerRadius, float span) {
        float radius = Math.max(outerRadius, 1.0f);
        float step = 2.0f * (float) Math.acos(Math.max(0.0f, 1.0f - 0.1f / radius));
        step = Mth.clamp(step, 0.05f, 0.5f);
        return Math.max(1, (int) Math.ceil(span / step));
    }

    private static @Nullable ScreenRectangle computeBounds(
            Matrix3x2fc pose,
            float centerX, float centerY,
            float innerRadius, float outerRadius,
            float startAngle, float span, int segments,
            @Nullable ScreenRectangle scissor
    ) {
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        Vector2f tmp = new Vector2f();
        float step = span / segments;
        for (int i = 0; i <= segments; i++) {
            float angle = startAngle + step * i;
            float cos = (float) Math.cos(angle);
            float sin = (float) Math.sin(angle);
            for (int ring = 0; ring < 2; ring++) {
                float radius = ring == 0 ? outerRadius : innerRadius;
                pose.transformPosition(centerX + radius * cos, centerY + radius * sin, tmp);
                minX = Math.min(minX, tmp.x);
                maxX = Math.max(maxX, tmp.x);
                minY = Math.min(minY, tmp.y);
                maxY = Math.max(maxY, tmp.y);
            }
        }
        ScreenRectangle bounds = new ScreenRectangle(Mth.floor(minX), Mth.floor(minY), Mth.ceil(maxX - minX), Mth.ceil(maxY - minY));
        return scissor != null ? bounds.intersection(scissor) : bounds;
    }
}
