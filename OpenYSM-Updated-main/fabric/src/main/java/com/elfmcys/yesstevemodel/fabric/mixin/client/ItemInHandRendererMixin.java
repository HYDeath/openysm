package com.elfmcys.yesstevemodel.fabric.mixin.client;

import com.elfmcys.yesstevemodel.client.event.ReplacePlayerHandRenderEvent;
import com.elfmcys.yesstevemodel.client.renderer.RenderContext;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AvatarRenderer.class)
public abstract class ItemInHandRendererMixin {

    @Inject(method = "renderRightHand", at = @At("HEAD"), cancellable = true)
    public void ysm$onRenderPlayerArm(PoseStack poseStack, SubmitNodeCollector submitNodeCollector, int packedLight, Identifier identifier, boolean bl, CallbackInfo ci) {
        if (ysm$dispatchHandRender(poseStack, submitNodeCollector, packedLight, HumanoidArm.RIGHT)) {
            ci.cancel();
        }
    }

    @Inject(method = "renderLeftHand", at = @At("HEAD"), cancellable = true)
    public void ysm$onRenderMapHand(PoseStack poseStack, SubmitNodeCollector submitNodeCollector, int packedLight, Identifier identifier, boolean bl, CallbackInfo ci) {
        if (ysm$dispatchHandRender(poseStack, submitNodeCollector, packedLight, HumanoidArm.LEFT)) {
            ci.cancel();
        }
    }

    @Unique
    private boolean ysm$dispatchHandRender(PoseStack poseStack, SubmitNodeCollector submitNodeCollector, int packedLight, HumanoidArm humanoidArm) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || !ysm$shouldReplaceArm(minecraft, humanoidArm)) {
            return false;
        }
        rip.ysm.render.YsmBufferSource bufferSource = rip.ysm.render.YsmBufferSource.immediate();
        RenderContext.enter(submitNodeCollector, null);
        try {
            return ReplacePlayerHandRenderEvent.onRenderArm(minecraft.player, humanoidArm, poseStack, bufferSource, submitNodeCollector, packedLight);
        } finally {
            bufferSource.release();
            RenderContext.exit();
        }
    }

    @Unique
    private boolean ysm$shouldReplaceArm(Minecraft minecraft, HumanoidArm arm) {
        if (minecraft.player != null && ysm$isTaczHeldWeapon(minecraft.player.getMainHandItem())) {
            return false;
        }
        if (arm != HumanoidArm.LEFT) {
            return true;
        }
        ItemStack offhand = minecraft.player.getOffhandItem();
        if (offhand.isEmpty()) {
            return true;
        }
        return ysm$isTaczHeldWeapon(offhand);
    }

    @Unique
    private static volatile Class<?>[] ysm$taczTypes;

    @Unique
    private boolean ysm$isTaczHeldWeapon(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        Object item = stack.getItem();
        for (Class<?> type : ysm$taczItemTypes()) {
            if (type != null && type.isInstance(item)) {
                return true;
            }
        }
        return false;
    }

    @Unique
    private static Class<?>[] ysm$taczItemTypes() {
        Class<?>[] cached = ysm$taczTypes;
        if (cached != null) {
            return cached;
        }
        String[] names = {
                "com.tacz.guns.api.item.IGun",
                "com.tacz.guns.compat.lrtactical.MeleeCompatItem",
                "com.tacz.guns.compat.lrtactical.ThrowableCompatItem"
        };
        Class<?>[] resolved = new Class<?>[names.length];
        for (int i = 0; i < names.length; i++) {
            try {
                resolved[i] = Class.forName(names[i]);
            } catch (ClassNotFoundException ignored) {
                resolved[i] = null;
            }
        }
        ysm$taczTypes = resolved;
        return resolved;
    }
}
