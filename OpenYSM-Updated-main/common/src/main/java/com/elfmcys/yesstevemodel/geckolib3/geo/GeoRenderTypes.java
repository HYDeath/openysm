package com.elfmcys.yesstevemodel.geckolib3.geo;

import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;
import rip.ysm.compat.mc.McRenderTypes;
import rip.ysm.compat.oculus.OculusCompat;

import java.util.concurrent.ConcurrentHashMap;

final class GeoRenderTypes {
    // 光影包关闭：用带背面剔除的渲染类型（见 McRenderTypes 的说明）
    private static final ConcurrentHashMap<Identifier, RenderType> CUTOUT = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Identifier, RenderType> TRANSLUCENT = new ConcurrentHashMap<>();
    // 光影包开启：保持原来的不剔除类型。此时不补发反向背面，靠"不剔除"实现双面，行为与以前一致。
    private static final ConcurrentHashMap<Identifier, RenderType> CUTOUT_SHADER = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Identifier, RenderType> TRANSLUCENT_SHADER = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Identifier, RenderType> OUTLINE = new ConcurrentHashMap<>();

    private GeoRenderTypes() {
    }

    static RenderType cutout(Identifier texture) {
        if (OculusCompat.isShaderPackInUse()) {
            return CUTOUT_SHADER.computeIfAbsent(texture, RenderTypes::entityCutout);
        }
        return CUTOUT.computeIfAbsent(texture, McRenderTypes::cutoutCull);
    }

    static RenderType outline(Identifier texture) {
        return OUTLINE.computeIfAbsent(texture, RenderTypes::outline);
    }

    static RenderType translucent(Identifier texture) {
        if (OculusCompat.isShaderPackInUse()) {
            // 光影包下半透明本来就退化成 cutout（见 CustomEntityTranslucentRenderType）
            return TRANSLUCENT_SHADER.computeIfAbsent(texture, RenderTypes::entityCutout);
        }
        return TRANSLUCENT.computeIfAbsent(texture, McRenderTypes::translucentCull);
    }
}
