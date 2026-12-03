package com.elfmcys.yesstevemodel.network.message;

import net.minecraft.network.FriendlyByteBuf;
import rip.ysm.api.network.PacketContext;

/**
 * Starts a model upload. The fields after {@code sha256} were added for the review flow: servers that
 * accept uploads reject a start packet without them, so old clients get "please update" instead of a
 * model with no category.
 *
 * @param visibility 0 = public (goes to custom/&lt;game&gt;/), 1 = private (auth/&lt;player&gt;/)
 */
public record C2SModelUploadStartPacket(String modelId, int totalBytes, String sha256,
                                        int visibility, String game, String character, boolean noAdultContent) {

    public static void encode(C2SModelUploadStartPacket message, FriendlyByteBuf buf) {
        buf.writeUtf(message.modelId);
        buf.writeVarInt(message.totalBytes);
        buf.writeUtf(message.sha256);
        buf.writeByte(message.visibility);
        buf.writeUtf(message.game, 256);
        buf.writeUtf(message.character, 256);
        buf.writeBoolean(message.noAdultContent);
    }

    public static C2SModelUploadStartPacket decode(FriendlyByteBuf buf) {
        String modelId = buf.readUtf();
        int totalBytes = buf.readVarInt();
        String sha256 = buf.readUtf();
        if (buf.readableBytes() == 0) {
            return new C2SModelUploadStartPacket(modelId, totalBytes, sha256, 0, "", "", false);
        }
        return new C2SModelUploadStartPacket(modelId, totalBytes, sha256, buf.readByte(), buf.readUtf(256), buf.readUtf(256), buf.readBoolean());
    }

    public static void handle(C2SModelUploadStartPacket message, PacketContext ctx) {
    }
}
