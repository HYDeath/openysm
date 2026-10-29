package com.elfmcys.yesstevemodel.client.renderer;

import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;
import rip.ysm.compat.mc.McRenderTypes;
import rip.ysm.compat.oculus.OculusCompat;

public final class CustomEntityTranslucentRenderType {

    private CustomEntityTranslucentRenderType() {
    }

    public static RenderType get(Identifier identifier) {
        if (OculusCompat.isShaderPackInUse()) {
            return RenderTypes.entityCutout(identifier);
        }
        return McRenderTypes.translucentCull(identifier);
    }
}
