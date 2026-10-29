package com.elfmcys.yesstevemodel.network.message;

import net.minecraft.network.FriendlyByteBuf;
import rip.ysm.api.network.PacketContext;

public class C2SJoinAnimationFollowPacket {
    private final boolean following;

    public C2SJoinAnimationFollowPacket(boolean following) {
        this.following = following;
    }

    public boolean isFollowing() {
        return following;
    }

    public static void encode(C2SJoinAnimationFollowPacket message, FriendlyByteBuf buf) {
        buf.writeBoolean(message.following);
    }

    public static C2SJoinAnimationFollowPacket decode(FriendlyByteBuf buf) {
        return new C2SJoinAnimationFollowPacket(buf.readBoolean());
    }

    public static void handle(C2SJoinAnimationFollowPacket message, PacketContext ctx) {
    }
}
