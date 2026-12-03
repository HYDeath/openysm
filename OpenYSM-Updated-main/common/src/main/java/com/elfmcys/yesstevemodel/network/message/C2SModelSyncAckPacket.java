package com.elfmcys.yesstevemodel.network.message;

import net.minecraft.network.FriendlyByteBuf;
import rip.ysm.api.network.PacketContext;

/**
 * Packet 77 to the OpenYSM Folia bridge. kind 0 says this client acks model downloads; kind 1 carries the
 * model chunk bytes received in the current sync. The bridge then keeps only a small window in flight, so
 * a large download over a slow link does not hold back keep-alives (which would get the player kicked).
 */
public record C2SModelSyncAckPacket(int kind, long receivedBytes) {
    public static C2SModelSyncAckPacket hello() {
        return new C2SModelSyncAckPacket(0, 0L);
    }

    public static C2SModelSyncAckPacket progress(long receivedBytes) {
        return new C2SModelSyncAckPacket(1, receivedBytes);
    }

    public static void encode(C2SModelSyncAckPacket message, FriendlyByteBuf buf) {
        buf.writeByte(message.kind);
        if (message.kind != 0) {
            buf.writeVarLong(message.receivedBytes);
        }
    }

    public static C2SModelSyncAckPacket decode(FriendlyByteBuf buf) {
        int kind = buf.readUnsignedByte();
        return new C2SModelSyncAckPacket(kind, kind != 0 ? buf.readVarLong() : 0L);
    }

    public static void handle(C2SModelSyncAckPacket message, PacketContext ctx) {
    }
}
