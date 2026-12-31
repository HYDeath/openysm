package com.elfmcys.yesstevemodel.network.message;

import com.elfmcys.yesstevemodel.util.PlayerLimit;
import com.elfmcys.yesstevemodel.capability.AuthModelsCapability;
import com.elfmcys.yesstevemodel.capability.StarModelsCapability;
import com.elfmcys.yesstevemodel.model.ServerModelManager;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import rip.ysm.api.network.PacketContext;

import java.time.Duration;

public class C2SRequestModelResyncPacket {

    /** Every request makes the whole list of models anew. */
    private static final PlayerLimit LIMIT = new PlayerLimit(5, Duration.ofSeconds(5));

    public static C2SRequestModelResyncPacket decode(FriendlyByteBuf buf) {
        return new C2SRequestModelResyncPacket();
    }

    public static void encode(C2SRequestModelResyncPacket message, FriendlyByteBuf buf) {
    }

    public static void handle(C2SRequestModelResyncPacket message, PacketContext ctx) {
        ServerPlayer sender = ctx.getSender();
        if (sender == null || !LIMIT.allow(sender.getUUID())) {
            return;
        }
        ServerModelManager.validatePlayerModel(sender);
        AuthModelsCapability.get(sender).ifPresent(cap -> NetworkHandler.sendToClientPlayer(new S2CSyncAuthModelsPacket(cap.getAuthModels()), sender));
        StarModelsCapability.get(sender).ifPresent(cap -> NetworkHandler.sendToClientPlayer(new S2CSyncStarModelsPacket(cap.getStarModels()), sender));
        ServerModelManager.requestPlayerAuth(sender, null);
    }
}
