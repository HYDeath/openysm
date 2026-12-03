package com.elfmcys.yesstevemodel.client.renderer.layer;

import rip.ysm.render.YsmBufferSource;

import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import rip.ysm.compat.slashblade.SlashBladeRenderer;
import rip.ysm.compat.slashblade.SlashBladeCompat;
import rip.ysm.compat.gun.swarfare.SWarfareCompat;
import com.elfmcys.yesstevemodel.client.entity.CustomPlayerEntity;
import com.elfmcys.yesstevemodel.client.renderer.RenderContext;
import com.elfmcys.yesstevemodel.geckolib3.geo.GeoLayerRenderer;
import com.elfmcys.yesstevemodel.geckolib3.geo.animated.AnimatedGeoModel;
import rip.ysm.compat.gun.tacz.TacCompat;
import rip.ysm.compat.gun.tacz.TacPoseProbe;
import rip.ysm.compat.gun.tacz.TacHolsterRender;
import com.elfmcys.yesstevemodel.client.entity.IPreviewAnimatable;
import com.elfmcys.yesstevemodel.geckolib3.util.RenderUtils;
import com.elfmcys.yesstevemodel.util.accessors.BufferSourceAccessor;
import com.mojang.blaze3d.vertex.PoseStack;
import rip.ysm.compat.mc.ItemSubmit;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import com.mojang.math.Axis;

public class CustomPlayerItemInHandLayer extends GeoLayerRenderer<CustomPlayerEntity> {

    /** True while the main-hand TACZ gun is rendered inside a step D pose-probe frame. */
    private boolean probeActive;

    public CustomPlayerItemInHandLayer() {
    }

    @Override
    public void render(AvatarRenderState state, PoseStack poseStack, YsmBufferSource bufferSource, int packedLightIn, CustomPlayerEntity entityLivingBaseIn, float limbSwing, float limbSwingAmount, float partialTick, float ageInTicks, float netHeadYaw, float headPitch) {
        LivingEntity entity = entityLivingBaseIn.getEntity();
        AnimatedGeoModel animatedGeoModel = entityLivingBaseIn.getCurrentModel();
        if (animatedGeoModel == null) {
            return;
        }
        if (entityLivingBaseIn.isModelSwitching()) {
            return;
        }
        ItemStack offhandItem = TacCompat.rebuildProxyItem(entity.getOffhandItem());
        ItemStack mainHandItem = TacCompat.rebuildProxyItem(entity.getMainHandItem());
        if (!offhandItem.isEmpty() || !mainHandItem.isEmpty()) {
            poseStack.pushPose();
            boolean useExtraPlayer = entityLivingBaseIn.isRenderLayersFirst();
            if (!animatedGeoModel.rightHandBones().isEmpty()) {
                if (SlashBladeCompat.isSlashBladeItem(mainHandItem)) {
                    SlashBladeRenderer.renderOnEntity(entity, animatedGeoModel, poseStack, bufferSource, packedLightIn, mainHandItem, partialTick);
                } else {
                    TacCompat.handleGunSound(entity, mainHandItem);
                    // Step D probe: this layer owns hand-to-item placement for YSM bodies; TACZ adds only the
                    // gun-local third-person origin/scale. Poses are logged relative to this body-space reference.
                    boolean probeGun = TacPoseProbe.isGun(mainHandItem);
                    if (probeGun) {
                        TacPoseProbe.begin("ysm-body", entity, poseStack, ItemDisplayContext.THIRD_PERSON_RIGHT_HAND.name());
                        probeActive = true;
                    }
                    try {
                        renderItem(animatedGeoModel, entity, mainHandItem, ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, HumanoidArm.RIGHT, poseStack, bufferSource, packedLightIn);
                    } finally {
                        if (probeGun) {
                            probeActive = false;
                            TacPoseProbe.end();
                        }
                    }
                    if (useExtraPlayer && !mainHandItem.isEmpty() && (bufferSource instanceof BufferSourceAccessor)) {
                        ((BufferSourceAccessor) bufferSource).initialize();
                    }
                    TacCompat.handleItemSound(mainHandItem);
                }
            }
            if (!animatedGeoModel.leftHandBones().isEmpty()) {
                if (SlashBladeCompat.isSlashBladeItem(offhandItem)) {
                    SlashBladeRenderer.renderRightWaist(animatedGeoModel, poseStack, bufferSource, packedLightIn, offhandItem);
                } else {
                    if (!SWarfareCompat.isGunItem(offhandItem)) {
                        renderItem(animatedGeoModel, entity, offhandItem, ItemDisplayContext.THIRD_PERSON_LEFT_HAND, HumanoidArm.LEFT, poseStack, bufferSource, packedLightIn);
                    }
                    if (useExtraPlayer && !offhandItem.isEmpty() && (bufferSource instanceof BufferSourceAccessor)) {
                        ((BufferSourceAccessor) bufferSource).initialize();
                    }
                }
            }
            poseStack.popPose();
            TacCompat.applyItemTransform(offhandItem, animatedGeoModel, entity, poseStack, packedLightIn, partialTick);
            SWarfareCompat.applyGunTransform(offhandItem, animatedGeoModel, entity, poseStack, packedLightIn, partialTick);
        }
        submitHolsteredGuns(entityLivingBaseIn, entity, poseStack, packedLightIn);
    }

    /**
     * TACZ holstered guns (off-hand gun at the hip, other hotbar guns on the back). Vanilla players get these
     * from TACZ's ItemInHandLayer hook, which never runs for a YSM body, so this layer provides them. Runs
     * even with empty hands, because hotbar guns are drawn regardless. Skipped for model previews.
     */
    private static void submitHolsteredGuns(CustomPlayerEntity animatable, LivingEntity entity, PoseStack poseStack, int packedLight) {
        if (animatable instanceof IPreviewAnimatable || !TacHolsterRender.isAvailable()) {
            return;
        }
        SubmitNodeCollector collector = RenderContext.collector();
        if (collector == null) {
            return;
        }
        poseStack.pushPose();
        // GeoReplacedEntityRenderer lifts the model by 0.01 before its layers; TACZ expects body-root space.
        poseStack.translate(0.0d, -0.01d, 0.0d);
        TacHolsterRender.submit(entity, poseStack, collector, packedLight);
        poseStack.popPose();
    }

    public void renderItem(AnimatedGeoModel model, LivingEntity livingEntity, ItemStack itemStack, ItemDisplayContext itemDisplayContext, HumanoidArm humanoidArm, PoseStack poseStack, YsmBufferSource multiBufferSource, int i) {
        if (!itemStack.isEmpty()) {
            SubmitNodeCollector collector = RenderContext.collector();
            if (collector == null) {
                return;
            }
            boolean isLeftHand = humanoidArm == HumanoidArm.LEFT;
            poseStack.pushPose();
            if (probeActive) TacPoseProbe.mark("ysm.beforeLocator", poseStack);
            if (!applyItemBoneTransform(humanoidArm, poseStack, model)) {
                if (probeActive) TacPoseProbe.mark("ysm.afterLocator", poseStack);
                poseStack.translate(0.0d, -0.0625d, -0.1d);
                rip.ysm.compat.mc.Poses.rotate(poseStack, Axis.XP.rotationDegrees(-90.0f));
                if (SWarfareCompat.isGunItem(itemStack)) {
                    poseStack.translate(0.1d, 0.0d, 0.0d);
                    poseStack.scale(1.25f, 1.25f, 1.25f);
                }
                if (probeActive) TacPoseProbe.mark("ysm.itemSubmit", poseStack);
                ItemSubmit.submit(livingEntity, itemStack, itemDisplayContext, poseStack, collector, i);
            } else {
                if (probeActive) TacPoseProbe.mark("ysm.locatorHidden", poseStack);
            }
            poseStack.popPose();
            (isLeftHand ? model.rightHandChain() : model.leftHandChains()).forEach(list -> {
                poseStack.pushPose();
                if (!RenderUtils.prepMatrixForLocator(poseStack, list)) {
                    poseStack.translate(0.0d, -0.0625d, -0.1d);
                    rip.ysm.compat.mc.Poses.rotate(poseStack, Axis.XP.rotationDegrees(-90.0f));
                    if (SWarfareCompat.isGunItem(itemStack)) {
                        poseStack.scale(1.25f, 1.25f, 1.25f);
                    }
                    if (probeActive) TacPoseProbe.mark("ysm.extraHandGroupSubmit", poseStack);
                    ItemSubmit.submit(livingEntity, itemStack, itemDisplayContext, poseStack, collector, i);
                }
                poseStack.popPose();
            });
        }
    }

    public boolean applyItemBoneTransform(HumanoidArm humanoidArm, PoseStack poseStack, AnimatedGeoModel model) {
        if (humanoidArm == HumanoidArm.LEFT) {
            return RenderUtils.prepMatrixForLocator(poseStack, model.leftHandBones());
        }
        return RenderUtils.prepMatrixForLocator(poseStack, model.rightHandBones());
    }
}
