package rip.ysm.compat.mc;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

public final class ItemSubmit {
    private static final ThreadLocal<ItemStackRenderState> STATES = ThreadLocal.withInitial(ItemStackRenderState::new);

    private ItemSubmit() {
    }

    public static void submit(LivingEntity entity, ItemStack stack, ItemDisplayContext context, PoseStack poseStack, SubmitNodeCollector collector, int packedLight) {
        if (collector == null || stack == null || stack.isEmpty()) {
            return;
        }
        ItemStackRenderState state = STATES.get();
        state.clear();
        Minecraft.getInstance().getItemModelResolver().updateForLiving(state, stack, context, entity);
        state.submit(poseStack, collector, packedLight, OverlayTexture.NO_OVERLAY, 0);
    }
}
