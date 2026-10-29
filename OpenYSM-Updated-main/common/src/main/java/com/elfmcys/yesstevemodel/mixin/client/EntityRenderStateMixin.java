package com.elfmcys.yesstevemodel.mixin.client;

import com.elfmcys.yesstevemodel.client.renderer.YsmRenderStateAccess;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(EntityRenderState.class)
public class EntityRenderStateMixin implements YsmRenderStateAccess {
    @Unique
    private Entity ysm$entity;

    @Override
    public Entity ysm$getEntity() {
        return this.ysm$entity;
    }

    @Override
    public void ysm$setEntity(Entity entity) {
        this.ysm$entity = entity;
    }
}
