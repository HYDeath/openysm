package com.elfmcys.yesstevemodel.client.renderer.layer;

import com.elfmcys.yesstevemodel.client.entity.CustomPlayerEntity;
import com.elfmcys.yesstevemodel.client.renderer.ModelPreviewRenderer;
import com.elfmcys.yesstevemodel.client.renderer.RenderContext;
import com.elfmcys.yesstevemodel.client.renderer.VanillaModelSubmit;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import com.elfmcys.yesstevemodel.geckolib3.core.processor.IBone;
import com.elfmcys.yesstevemodel.geckolib3.geo.GeoLayerRenderer;
import com.elfmcys.yesstevemodel.geckolib3.geo.animated.AnimatedGeoModel;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.player.PlayerCapeModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.EquipmentAssetManager;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.equipment.EquipmentAsset;
import net.minecraft.world.item.equipment.Equippable;
import rip.ysm.compat.cosmeticarmorreworked.CosmeticArmorHelper;
import rip.ysm.render.YsmBufferSource;

import java.util.List;

/**
 * Vanilla cape for YSM models that do not model one themselves.
 * Hidden while an elytra is worn, matching vanilla.
 */
public class CustomPlayerCapeLayer extends GeoLayerRenderer<CustomPlayerEntity> {

    private final PlayerCapeModel model;
    private final EquipmentAssetManager equipmentAssets;

    public CustomPlayerCapeLayer(EntityRendererProvider.Context context) {
        this.model = new PlayerCapeModel(context.bakeLayer(ModelLayers.PLAYER_CAPE));
        this.equipmentAssets = context.getEquipmentAssets();
    }

    @Override
    public void render(AvatarRenderState state, PoseStack poseStack, YsmBufferSource bufferSource, int packedLightIn, CustomPlayerEntity entityLivingBaseIn, float limbSwing, float limbSwingAmount, float partialTick, float ageInTicks, float netHeadYaw, float headPitch) {
        if (ModelPreviewRenderer.isPreview() || ModelPreviewRenderer.isExtraPlayer()) {
            return;
        }
        if (!fallbackEnabled()) {
            WearableCape.cape(entityLivingBaseIn, "fallback-off");
            return;
        }
        AnimatedGeoModel geo = entityLivingBaseIn.getCurrentModel();
        if (geo == null) {
            WearableCape.cape(entityLivingBaseIn, "no-model");
            return;
        }
        if (state.isInvisible) {
            WearableCape.cape(entityLivingBaseIn, "invisible");
            return;
        }
        Identifier texture = WearableCape.capeTexture(state, entityLivingBaseIn);
        if (texture == null) {
            WearableCape.cape(entityLivingBaseIn, WearableCape.missReason(state, entityLivingBaseIn));
            return;
        }
        ItemStack chest = chestStack(state, entityLivingBaseIn);
        if (!CosmeticArmorHelper.getElytraItem(entityLivingBaseIn.getEntity()).isEmpty() || hasLayer(chest, EquipmentClientInfo.LayerType.WINGS)) {
            WearableCape.cape(entityLivingBaseIn, "hidden-by-elytra");
            return;
        }
        SubmitNodeCollector collector = RenderContext.collector();
        if (collector == null) {
            WearableCape.cape(entityLivingBaseIn, "no-submit");
            return;
        }
        poseStack.pushPose();
        List<? extends IBone> dedicated = geo.capeBones();
        boolean borrowedElytra = false;
        if (dedicated.isEmpty()) {
            dedicated = geo.elytraBones();
            borrowedElytra = !dedicated.isEmpty();
        }
        WearableAnchor.Kind anchor = WearableAnchor.place(poseStack, geo, dedicated, !borrowedElytra);
        if (anchor == WearableAnchor.Kind.LOCATOR) {
            rip.ysm.compat.mc.Poses.rotate(poseStack, Axis.ZP.rotationDegrees(180.0f));
            if (borrowedElytra) {
                poseStack.translate(0.0f, 0.0f, -2.0f / 16.0f);
            }
        }
        if (hasLayer(chest, EquipmentClientInfo.LayerType.HUMANOID)) {
            poseStack.translate(0.0f, -0.053125f, 0.06875f);
        }
        this.model.setupAnim(state);
        if (anchor == WearableAnchor.Kind.BODY) {
            this.model.body.setPos(0.0f, 0.0f, 0.0f);
            this.model.body.setRotation(0.0f, 0.0f, 0.0f);
        }
        VanillaModelSubmit.submitCape(collector, this.model, state, poseStack, RenderTypes.entitySolid(texture), packedLightIn, OverlayTexture.NO_OVERLAY, state.outlineColor);
        poseStack.popPose();
        WearableCape.cape(entityLivingBaseIn, "drawn");
    }

    private static ItemStack chestStack(AvatarRenderState state, CustomPlayerEntity entity) {
        if (state.chestEquipment != null && !state.chestEquipment.isEmpty()) {
            return state.chestEquipment;
        }
        return entity.getEntity().getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST);
    }

    private boolean hasLayer(ItemStack stack, EquipmentClientInfo.LayerType type) {
        if (stack == null || stack.isEmpty() || this.equipmentAssets == null) {
            return false;
        }
        Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
        if (equippable == null || equippable.assetId().isEmpty()) {
            return false;
        }
        ResourceKey<EquipmentAsset> asset = equippable.assetId().get();
        EquipmentClientInfo info = this.equipmentAssets.get(asset);
        return info != null && !info.getLayers(type).isEmpty();
    }

    private static boolean fallbackEnabled() {
        if (GeneralConfig.VANILLA_CAPE_FALLBACK == null) {
            return true;
        }
        try {
            return Boolean.TRUE.equals(GeneralConfig.VANILLA_CAPE_FALLBACK.get());
        } catch (Throwable ignored) {
            return true;
        }
    }
}
