package com.elfmcys.yesstevemodel.network.message;

import net.minecraft.network.FriendlyByteBuf;
import rip.ysm.api.network.PacketContext;

public class C2SPlayAnimationByNamePacket {
    private final String animationName;

    public C2SPlayAnimationByNamePacket(String animationName) {
        this.animationName = animationName;
    }

    public String animationName() {
        return animationName;
    }

    public static void encode(C2SPlayAnimationByNamePacket message, FriendlyByteBuf buf) {
        buf.writeUtf(message.animationName);
    }

    public static C2SPlayAnimationByNamePacket decode(FriendlyByteBuf buf) {
        return new C2SPlayAnimationByNamePacket(buf.readUtf());
    }

    public static void handle(C2SPlayAnimationByNamePacket message, PacketContext ctx) {
    }
}
