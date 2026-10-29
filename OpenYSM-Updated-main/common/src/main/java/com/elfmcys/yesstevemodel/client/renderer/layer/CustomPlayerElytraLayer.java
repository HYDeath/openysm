package com.elfmcys.yesstevemodel.client.renderer.layer;

import com.elfmcys.yesstevemodel.client.entity.CustomPlayerEntity;
import com.elfmcys.yesstevemodel.client.renderer.ModelPreviewRenderer;
import com.elfmcys.yesstevemodel.client.renderer.RenderContext;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import com.elfmcys.yesstevemodel.geckolib3.geo.GeoLayerRenderer;
import com.elfmcys.yesstevemodel.geckolib3.geo.animated.AnimatedGeoModel;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.object.equipment.ElytraModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.equipment.EquipmentAsset;
import net.minecraft.world.item.equipment.Equippable;
import rip.ysm.compat.cosmeticarmorreworked.CosmeticArmorHelper;
import rip.ysm.render.YsmBufferSource;

import java.util.Optional;

/**
 * Draws the worn elytra on a YSM model. A model that already has wings is left alone.
 * Custom elytra skins (including CraftEngine equipment assets) go through the vanilla wings renderer.
 */
public class CustomPlayerElytraLayer extends GeoLayerRenderer<CustomPlayerEntity> {

    private static final Identifier WINGS_LOCATION = Identifier.parse("textures/entity/equipment/wings/elytra.png");

    private final ElytraModel elytraModel;
    private final ElytraModel babyElytraModel;
    private final EquipmentLayerRenderer equipmentRenderer;
    private final net.minecraft.client.resources.model.EquipmentAssetManager equipmentAssets;

    public CustomPlayerElytraLayer(EntityRendererProvider.Context context) {
        this.elytraModel = new ElytraModel(context.getModelSet().bakeLayer(ModelLayers.ELYTRA));
        this.babyElytraModel = new ElytraModel(context.getModelSet().bakeLayer(ModelLayers.ELYTRA_BABY));
        this.equipmentRenderer = context.getEquipmentRenderer();
        this.equipmentAssets = context.getEquipmentAssets();
    }

    @Override
    public void render(AvatarRenderState state, PoseStack poseStack, YsmBufferSource bufferSource, int packedLightIn, CustomPlayerEntity entityLivingBaseIn, float limbSwing, float limbSwingAmount, float partialTick, float ageInTicks, float netHeadYaw, float headPitch) {
        if (ModelPreviewRenderer.isPreview() || ModelPreviewRenderer.isExtraPlayer()) {
            return;
        }
        AnimatedGeoModel model = entityLivingBaseIn.getCurrentModel();
        if (model == null) {
            WearableCape.elytra(entityLivingBaseIn, "no-model");
            return;
        }
        ItemStack stack = CosmeticArmorHelper.getElytraItem(entityLivingBaseIn.getEntity());
        if (stack.isEmpty()) {
            WearableCape.elytra(entityLivingBaseIn, "not-worn");
            return;
        }
        boolean hasLocator = !model.elytraBones().isEmpty();
        if (!hasLocator && model.hasBuiltinWing()) {
            WearableCape.elytra(entityLivingBaseIn, "builtin-bone");
            return;
        }
        if (!hasLocator && !fallbackEnabled()) {
            WearableCape.elytra(entityLivingBaseIn, "fallback-off");
            return;
        }
        SubmitNodeCollector collector = RenderContext.collector();
        poseStack.pushPose();
        WearableAnchor.Kind anchor = WearableAnchor.place(poseStack, model, model.elytraBones(), false);
        if (anchor == WearableAnchor.Kind.LOCATOR) {
            rip.ysm.compat.mc.Poses.rotate(poseStack, Axis.ZP.rotationDegrees(180.0f));
        }
        ElytraModel wings = state.isBaby ? this.babyElytraModel : this.elytraModel;
        wings.setupAnim(state);
        Identifier texture = playerTexture(entityLivingBaseIn, state);
        if (renderEquipmentWings(state, stack, poseStack, collector, packedLightIn, wings, texture)) {
            WearableCape.elytra(entityLivingBaseIn, "drawn-asset");
        } else {
            wings.renderToBuffer(poseStack, bufferSource.getBuffer(RenderTypes.armorCutoutNoCull(texture)), packedLightIn, OverlayTexture.NO_OVERLAY, -1);
            WearableCape.elytra(entityLivingBaseIn, "drawn-skin");
        }
        poseStack.popPose();
    }

    private boolean renderEquipmentWings(AvatarRenderState state, ItemStack stack, PoseStack poseStack, SubmitNodeCollector collector, int packedLight, ElytraModel wings, Identifier playerTexture) {
        if (collector == null || this.equipmentRenderer == null) {
            return false;
        }
        Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
        if (equippable == null) {
            return false;
        }
        Optional<ResourceKey<EquipmentAsset>> asset = equippable.assetId();
        if (asset.isEmpty() || this.equipmentAssets == null) {
            return false;
        }
        EquipmentClientInfo info = this.equipmentAssets.get(asset.get());
        if (info == null || info.getLayers(EquipmentClientInfo.LayerType.WINGS).isEmpty()) {
            return false;
        }
        this.equipmentRenderer.renderLayers(EquipmentClientInfo.LayerType.WINGS, asset.get(), wings, state, stack, poseStack, collector, packedLight, playerTexture, state.outlineColor, 0);
        return true;
    }

    private static Identifier playerTexture(CustomPlayerEntity entity, AvatarRenderState state) {
        if (state.skin != null && state.skin.elytra() != null) {
            return state.skin.elytra().texturePath();
        }
        if (entity != null && entity.getEntity() instanceof net.minecraft.client.player.AbstractClientPlayer player && player.getSkin() != null && player.getSkin().elytra() != null) {
            return player.getSkin().elytra().texturePath();
        }
        Identifier cape = WearableCape.capeTexture(state, entity);
        return cape != null ? cape : WINGS_LOCATION;
    }

    private static boolean fallbackEnabled() {
        if (GeneralConfig.VANILLA_ELYTRA_FALLBACK == null) {
            return true;
        }
        try {
            return Boolean.TRUE.equals(GeneralConfig.VANILLA_ELYTRA_FALLBACK.get());
        } catch (Throwable ignored) {
            return true;
        }
    }
}
