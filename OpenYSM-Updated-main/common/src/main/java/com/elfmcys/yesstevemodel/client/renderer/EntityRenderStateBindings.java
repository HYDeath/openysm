package com.elfmcys.yesstevemodel.client.renderer;

import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;

public final class EntityRenderStateBindings {

    private EntityRenderStateBindings() {
    }

    public static void bind(EntityRenderState state, Entity entity) {
        if (state != null && entity != null) {
            ((YsmRenderStateAccess) state).ysm$setEntity(entity);
        }
    }

    @Nullable
    public static Entity get(@Nullable EntityRenderState state) {
        return state == null ? null : ((YsmRenderStateAccess) state).ysm$getEntity();
    }
}
