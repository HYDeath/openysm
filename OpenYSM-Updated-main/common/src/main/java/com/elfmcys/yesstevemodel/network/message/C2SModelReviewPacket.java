package com.elfmcys.yesstevemodel.network.message;

import net.minecraft.network.FriendlyByteBuf;
import rip.ysm.api.network.PacketContext;

/**
 * Upload info / model review requests (packet 75). Handled by the OpenYSM Folia bridge.
 *
 * <p>Ops are encoded by number; add new ones at the end only.</p>
 */
public record C2SModelReviewPacket(int op, String id, String a, String b) {
    public static final int OP_INFO = 0;
    public static final int OP_LIST = 1;
    public static final int OP_APPROVE = 2;
    public static final int OP_REJECT = 3;

    public static C2SModelReviewPacket info() {
        return new C2SModelReviewPacket(OP_INFO, "", "", "");
    }

    public static C2SModelReviewPacket list() {
        return new C2SModelReviewPacket(OP_LIST, "", "", "");
    }

    /** @param game empty keeps the uploader's choice */
    public static C2SModelReviewPacket approve(String id, String game, String character) {
        return new C2SModelReviewPacket(OP_APPROVE, id, game, character);
    }

    public static C2SModelReviewPacket reject(String id, String reason) {
        return new C2SModelReviewPacket(OP_REJECT, id, reason, "");
    }

    public static void encode(C2SModelReviewPacket message, FriendlyByteBuf buf) {
        buf.writeVarInt(message.op);
        buf.writeUtf(message.id, 128);
        buf.writeUtf(message.a, 512);
        buf.writeUtf(message.b, 512);
    }

    public static C2SModelReviewPacket decode(FriendlyByteBuf buf) {
        return new C2SModelReviewPacket(buf.readVarInt(), buf.readUtf(128), buf.readUtf(512), buf.readUtf(512));
    }

    public static void handle(C2SModelReviewPacket message, PacketContext ctx) {
    }
}
