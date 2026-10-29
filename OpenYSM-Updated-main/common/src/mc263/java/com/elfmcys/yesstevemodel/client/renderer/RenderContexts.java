package com.elfmcys.yesstevemodel.client.renderer;

import com.elfmcys.yesstevemodel.mixin.client.EntityRenderDispatcherAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockModelResolver;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.server.packs.resources.ResourceManager;

public final class RenderContexts {
    private RenderContexts() {
    }

    public static EntityRendererProvider.Context create(ResourceManager resourceManager) {
        Minecraft minecraft = Minecraft.getInstance();
        EntityRenderDispatcher dispatcher = minecraft.getEntityRenderDispatcher();
        return new EntityRendererProvider.Context(
                dispatcher,
                new BlockModelResolver(minecraft.getModelManager()),
                minecraft.getItemModelResolver(),
                minecraft.getMapRenderer(),
                resourceManager,
                minecraft.getEntityModels(),
                ((EntityRenderDispatcherAccessor) dispatcher).getEquipmentAssetManager(),
                minecraft.getAtlasManager(),
                minecraft.font,
                minecraft.playerSkinRenderCache(),
                minecraft.getPalettedTextureManager()
        );
    }
}
