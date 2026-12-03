package com.elfmcys.yesstevemodel.network.message;

import com.elfmcys.yesstevemodel.client.upload.ModelReviewState;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.network.FriendlyByteBuf;
import rip.ysm.api.network.PacketContext;

import java.util.ArrayList;
import java.util.List;

/**
 * Upload info / review data (packet 76). Sent only in reply to {@link C2SModelReviewPacket}, so clients
 * that do not know this packet never receive it.
 *
 * <ul>
 *   <li>kind 0, info: reviewer, uploadEnabled, maxBytes, maxPending, myPending, maxPrivate, myPrivate,
 *       pendingTotal, categories</li>
 *   <li>kind 1, pending list: id, modelId, name, uploader, private, game, character, size, submittedAt</li>
 *   <li>kind 2, review result: ok, message</li>
 * </ul>
 */
public final class S2CModelReviewPacket {
    public static final int KIND_INFO = 0;
    public static final int KIND_LIST = 1;
    public static final int KIND_RESULT = 2;
    /** Upload chunk ack: uploadId, bytes received so far. */
    public static final int KIND_UPLOAD_ACK = 3;

    private final int kind;
    private final ModelReviewState.Info info;
    private final List<ModelReviewState.Entry> entries;
    private final boolean ok;
    private final String message;
    private final long uploadId;
    private final int received;

    private S2CModelReviewPacket(int kind, ModelReviewState.Info info, List<ModelReviewState.Entry> entries, boolean ok, String message) {
        this(kind, info, entries, ok, message, 0L, 0);
    }

    private S2CModelReviewPacket(int kind, ModelReviewState.Info info, List<ModelReviewState.Entry> entries, boolean ok, String message,
                                 long uploadId, int received) {
        this.kind = kind;
        this.info = info;
        this.entries = entries;
        this.ok = ok;
        this.message = message;
        this.uploadId = uploadId;
        this.received = received;
    }

    public static void encode(S2CModelReviewPacket packet, FriendlyByteBuf buf) {
        buf.writeVarInt(packet.kind);
        switch (packet.kind) {
            case KIND_INFO -> {
                ModelReviewState.Info i = packet.info;
                buf.writeBoolean(i.reviewer());
                buf.writeBoolean(i.uploadEnabled());
                buf.writeVarInt(i.maxBytes());
                buf.writeVarInt(i.maxPending());
                buf.writeVarInt(i.myPending());
                buf.writeVarInt(i.maxPrivate());
                buf.writeVarInt(i.myPrivate());
                buf.writeVarInt(i.pendingTotal());
                buf.writeVarInt(i.categories().size());
                i.categories().forEach(buf::writeUtf);
            }
            case KIND_LIST -> {
                buf.writeVarInt(packet.entries.size());
                for (ModelReviewState.Entry e : packet.entries) {
                    buf.writeUtf(e.id());
                    buf.writeUtf(e.modelId());
                    buf.writeUtf(e.name());
                    buf.writeUtf(e.uploader());
                    buf.writeBoolean(e.isPrivate());
                    buf.writeUtf(e.game());
                    buf.writeUtf(e.character());
                    buf.writeVarInt(e.size());
                    buf.writeVarLong(e.submittedAt());
                }
            }
            case KIND_UPLOAD_ACK -> {
                buf.writeVarLong(packet.uploadId);
                buf.writeVarInt(packet.received);
            }
            default -> {
                buf.writeBoolean(packet.ok);
                buf.writeUtf(packet.message);
            }
        }
    }

    public static S2CModelReviewPacket decode(FriendlyByteBuf buf) {
        int kind = buf.readVarInt();
        switch (kind) {
            case KIND_INFO -> {
                boolean reviewer = buf.readBoolean();
                boolean uploadEnabled = buf.readBoolean();
                int maxBytes = buf.readVarInt();
                int maxPending = buf.readVarInt();
                int myPending = buf.readVarInt();
                int maxPrivate = buf.readVarInt();
                int myPrivate = buf.readVarInt();
                int pendingTotal = buf.readVarInt();
                int count = Math.min(buf.readVarInt(), 4096);
                List<String> categories = new ArrayList<>(count);
                for (int n = 0; n < count; n++) {
                    categories.add(buf.readUtf());
                }
                return new S2CModelReviewPacket(kind, new ModelReviewState.Info(reviewer, uploadEnabled, maxBytes, maxPending, myPending,
                        maxPrivate, myPrivate, pendingTotal, List.copyOf(categories)), List.of(), true, "");
            }
            case KIND_LIST -> {
                int count = Math.min(buf.readVarInt(), 4096);
                List<ModelReviewState.Entry> entries = new ArrayList<>(count);
                for (int n = 0; n < count; n++) {
                    entries.add(new ModelReviewState.Entry(buf.readUtf(), buf.readUtf(), buf.readUtf(), buf.readUtf(), buf.readBoolean(),
                            buf.readUtf(), buf.readUtf(), buf.readVarInt(), buf.readVarLong()));
                }
                return new S2CModelReviewPacket(kind, null, List.copyOf(entries), true, "");
            }
            case KIND_UPLOAD_ACK -> {
                return new S2CModelReviewPacket(kind, null, List.of(), true, "", buf.readVarLong(), buf.readVarInt());
            }
            default -> {
                return new S2CModelReviewPacket(KIND_RESULT, null, List.of(), buf.readBoolean(), buf.readUtf());
            }
        }
    }

    public static void handle(S2CModelReviewPacket packet, PacketContext ctx) {
        if (ctx.isClientSide()) {
            ctx.enqueueWork(() -> handleOnClient(packet));
        }
    }

    @Environment(EnvType.CLIENT)
    private static void handleOnClient(S2CModelReviewPacket packet) {
        switch (packet.kind) {
            case KIND_INFO -> ModelReviewState.onInfo(packet.info);
            case KIND_LIST -> ModelReviewState.onList(packet.entries);
            case KIND_UPLOAD_ACK -> com.elfmcys.yesstevemodel.client.upload.ModelUploadSession.onAck(packet.uploadId, packet.received);
            default -> ModelReviewState.onResult(packet.ok, packet.message);
        }
    }
}
