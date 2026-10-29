package com.elfmcys.yesstevemodel.network.message;

import com.elfmcys.yesstevemodel.client.input.JoinPlayerAnimationKey;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.network.FriendlyByteBuf;
import rip.ysm.api.network.PacketContext;

public class S2CJoinAnimationFollowPacket {
    private final int entityId;
    private final boolean following;

    public S2CJoinAnimationFollowPacket(int entityId, boolean following) {
        this.entityId = entityId;
        this.following = following;
    }

    public static void encode(S2CJoinAnimationFollowPacket message, FriendlyByteBuf buf) {
        buf.writeVarInt(message.entityId);
        buf.writeBoolean(message.following);
    }

    public static S2CJoinAnimationFollowPacket decode(FriendlyByteBuf buf) {
        return new S2CJoinAnimationFollowPacket(buf.readVarInt(), buf.readBoolean());
    }

    public static void handle(S2CJoinAnimationFollowPacket message, PacketContext ctx) {
        if (ctx.isClientSide()) {
            handleClient(message.entityId, message.following);
        }
    }

    @Environment(EnvType.CLIENT)
    private static void handleClient(int entityId, boolean following) {
        JoinPlayerAnimationKey.setRemoteFollowerMuted(entityId, following);
    }
}
