package com.elfmcys.yesstevemodel.geckolib3.geo;

import rip.ysm.render.YsmBufferSource;

import com.elfmcys.yesstevemodel.geckolib3.core.AnimatableEntity;
import com.elfmcys.yesstevemodel.geckolib3.core.util.Color;
import com.elfmcys.yesstevemodel.geckolib3.geo.animated.AnimatedGeoModel;
import com.elfmcys.yesstevemodel.geckolib3.util.EModelRenderCycle;
import com.elfmcys.yesstevemodel.geckolib3.util.IRenderCycle;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public interface IGeoRenderer<T extends AnimatableEntity<?>> {
    YsmBufferSource getCurrentRTB();

    default void setCurrentRTB(YsmBufferSource bufferSource) {
    }

    default void renderWithBone(AnimatedGeoModel model, T animatable, float partialTick, PoseStack poseStack, @Nullable YsmBufferSource bufferSource, @Nullable VertexConsumer vertexConsumer, int packedLight, int packedOverlayIn, float red, float green, float blue, float alpha) {
        setCurrentRTB(bufferSource);
        renderEarly(animatable, poseStack, partialTick, bufferSource, vertexConsumer, packedLight, packedOverlayIn, red, green, blue, alpha);
        renderLate(animatable, poseStack, partialTick, bufferSource, vertexConsumer, packedLight, packedOverlayIn, red, green, blue, alpha);
    }

    default void renderWithBoneAndRenderType(AnimatedGeoModel model, T animatable, float partialTick, RenderType renderType, PoseStack poseStack, @Nullable YsmBufferSource bufferSource, int i, @Nullable VertexConsumer vertexConsumer, int i2, int i3, float f2, float f3, float f4, float f5) {
        renderWithBoneAndRenderType(model, animatable, partialTick, renderType, poseStack, bufferSource, i, vertexConsumer, i2, i3, f2, f3, f4, f5, null);
    }

    default void renderWithBoneAndRenderType(AnimatedGeoModel model, T animatable, float partialTick, RenderType renderType, PoseStack poseStack, @Nullable YsmBufferSource bufferSource, int i, @Nullable VertexConsumer vertexConsumer, int i2, int i3, float f2, float f3, float f4, float f5, @Nullable Identifier textureOverride) {
        animatable.resetAnimationState();
        // 第 5 个参数是"部位掩码"(renderPartMask)，主体渲染必须是 0。这里曾把贴图序号 i 传进去，
        // 结果切到第 2、3 套贴图时 mask=1/2，只剩左臂/右臂的骨骼被绘制，整个模型消失。
        // CPU 回退路径一直是 renderMesh(..., 贴图序号 i, 部位掩码 0, ...)，这里与之保持一致。
        Identifier tex = textureOverride == null ? animatable.getTextureLocation() : textureOverride;
        // 贴图被标成"半透明"的模型：同一张贴图的镂空渲染类型交给 GPU 路径画不透明的面（i 是贴图序号，用来找出哪些面真的半透明）。
        // 贴图被外部覆盖时（textureOverride）半透明位是按模型自己的贴图扫出来的，对不上，保持整模型走 CPU。
        RenderType opaqueType = textureOverride == null && renderType != null && renderType == GeoRenderTypes.translucent(tex) ? GeoRenderTypes.cutout(tex) : null;
        if (vertexConsumer == null && bufferSource != null && bufferSource.tryDeferSkin(poseStack.last(), model.getGeoModel(), model.getMatrixData(), model.getAbsPivotData(), model.getPoseCache(), 0, i2, i3, f2, f3, f4, f5, renderType, opaqueType, i)) {
            setCurrentModelRenderCycle(EModelRenderCycle.REPEATED);
            return;
        }
        if (vertexConsumer == null) {
            vertexConsumer = bufferSource.getBuffer(renderType);
        }
        NativeModelRenderer.renderMesh(vertexConsumer, poseStack.last(), model.getGeoModel(), model.getMatrixData(), model.getAbsPivotData(), model.getPoseCache(), i, 0, i2, i3, f2, f3, f4, f5, tex);
        setCurrentModelRenderCycle(EModelRenderCycle.REPEATED);
    }

    default void renderEarly(T animatable, PoseStack poseStack, float partialTick,
                             @Nullable YsmBufferSource bufferSource, @Nullable VertexConsumer buffer, int packedLight,
                             int packedOverlayIn, float red, float green, float blue, float alpha) {
        if (getCurrentModelRenderCycle() == EModelRenderCycle.INITIAL) {
            float width = animatable.getHeightScale();
            float height = animatable.getWidthScale();
            poseStack.scale(width, height, width);
        }
    }

    default void renderLate(T animatable, PoseStack poseStack, float partialTick, YsmBufferSource bufferSource,
                            @Nullable VertexConsumer buffer, int packedLight, int packedOverlayIn, float red, float green, float blue,
                            float alpha) {
    }

    @Nullable
    default RenderType getRenderType(Identifier identifier, boolean z, boolean z2, boolean z3) {
        if (z) {
            if (z3) {
                return GeoRenderTypes.translucent(identifier);
            }
            return GeoRenderTypes.cutout(identifier);
        }
        if (z2) {
            return GeoRenderTypes.outline(identifier);
        }
        return null;
    }

    default Color getRenderColor(T animatable, float partialTick, PoseStack poseStack, @Nullable YsmBufferSource bufferSource, @Nullable VertexConsumer buffer, int packedLight) {
        return Color.WHITE;
    }

    @NotNull
    default IRenderCycle getCurrentModelRenderCycle() {
        return EModelRenderCycle.INITIAL;
    }

    default void setCurrentModelRenderCycle(IRenderCycle cycle) {
    }
}
