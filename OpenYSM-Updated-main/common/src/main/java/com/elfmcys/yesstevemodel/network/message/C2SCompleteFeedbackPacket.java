package com.elfmcys.yesstevemodel.network.message;

import com.elfmcys.yesstevemodel.capability.ModelInfoCapability;
import com.elfmcys.yesstevemodel.capability.VehicleModelCapability;
import com.elfmcys.yesstevemodel.network.ClientPacketGuard;
import rip.ysm.compat.touhoulittlemaid.TouhouMaidCompat;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import rip.ysm.api.network.PacketContext;

public record C2SCompleteFeedbackPacket(FeedbackData feedbackData) {

    public static void encode(C2SCompleteFeedbackPacket message, FriendlyByteBuf buf) {
        FeedbackData.writeToBuf(message.feedbackData, buf);
    }

    public static C2SCompleteFeedbackPacket decode(FriendlyByteBuf buf) {
        return new C2SCompleteFeedbackPacket(FeedbackData.readFromBuf(buf, false));
    }

    public static void handle(C2SCompleteFeedbackPacket message, PacketContext ctx) {
        if (ctx.isServerSide() && ctx.getSender() != null) {
            ServerPlayer sender = ctx.getSender();
            ctx.enqueueWork(() -> handleOnServer(message, sender));
        }
    }

    public static void handleOnServer(C2SCompleteFeedbackPacket message, ServerPlayer sender) {
        if (!ClientPacketGuard.allow(sender)) {
            return;
        }
        Entity entity = ((ServerLevel) sender.level()).getEntity(message.feedbackData.flags());
        if (!ClientPacketGuard.mayControl(sender, entity)) {
            return;
        }
        FeedbackData feedbackData = ClientPacketGuard.clean(message.feedbackData);
        if (TouhouMaidCompat.isMaidEntity(entity)) {
            TouhouMaidCompat.applyFeedback(entity, feedbackData);
        } else if (entity instanceof ServerPlayer serverPlayer) {
            ModelInfoCapability.get(serverPlayer).ifPresent(cap -> {
                cap.applyFeedback(serverPlayer, feedbackData);
                if (serverPlayer.getVehicle() != null && serverPlayer.getVehicle().getFirstPassenger() == serverPlayer) {
                    VehicleModelCapability.get(serverPlayer.getVehicle()).ifPresent(vehicleCap -> {
                        cap.getMolangVars().ifPresent(map -> vehicleCap.setModel(cap.getModelId(), map));
                    });
                }
            });
        }
    }
}