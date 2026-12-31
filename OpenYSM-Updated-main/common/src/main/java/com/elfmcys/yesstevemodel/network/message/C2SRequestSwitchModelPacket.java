package com.elfmcys.yesstevemodel.network.message;

import com.elfmcys.yesstevemodel.model.ServerModelManager;
import com.elfmcys.yesstevemodel.capability.AuthModelsCapability;
import com.elfmcys.yesstevemodel.capability.ModelInfoCapability;
import com.elfmcys.yesstevemodel.config.ServerConfig;
import com.elfmcys.yesstevemodel.model.format.ServerModelData;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import rip.ysm.api.network.PacketContext;

import java.util.Map;
import java.util.WeakHashMap;

public class C2SRequestSwitchModelPacket {

    static final long TELL_AGAIN_NANOS = 5_000_000_000L;

    private static final Map<ServerPlayer, Long> TOLD = new WeakHashMap<>();

    private final String modelId;

    private final String textureId;

    public C2SRequestSwitchModelPacket(String modelId, String textureId) {
        this.modelId = modelId;
        this.textureId = textureId;
    }

    public static void encode(C2SRequestSwitchModelPacket message, FriendlyByteBuf buf) {
        buf.writeUtf(message.modelId);
        buf.writeUtf(message.textureId);
    }

    public static C2SRequestSwitchModelPacket decode(FriendlyByteBuf buf) {
        return new C2SRequestSwitchModelPacket(buf.readUtf(), buf.readUtf());
    }

    public static void handle(C2SRequestSwitchModelPacket message, PacketContext ctx) {
        if (ctx.isServerSide()) {
            ctx.enqueueWork(() -> {
                ServerPlayer sender = ctx.getSender();
                if (sender == null) {
                    return;
                }
                if (ServerConfig.CAN_SWITCH_MODEL.get()) {
                    handleCapability(message, sender);
                    return;
                }
                ModelInfoCapability.get(sender).ifPresent(cap -> {
                    if (message.modelId.equals(cap.getModelId()) && message.textureId.equals(cap.getSelectTexture())) {
                        return; // a client names what it wears after every list of models, nobody asked for a change
                    }
                    cap.markDirty(); // what the player wears is sent again, which puts the client back
                    if (tellNow(TOLD, sender, System.nanoTime())) {
                        sender.sendSystemMessage(Component.translatableWithFallback("message.yes_steve_model.switch_not_allowed", "This server does not let players change their model."));
                    }
                });
            });
        }
    }

    /** One line for a player at most every five seconds, however often they click. */
    static <P> boolean tellNow(Map<P, Long> told, P player, long now) {
        Long last = told.get(player);
        if (last != null && now - last < TELL_AGAIN_NANOS) {
            return false;
        }
        told.put(player, now);
        return true;
    }

    private static void handleCapability(C2SRequestSwitchModelPacket message, ServerPlayer sender) {
        ModelInfoCapability.get(sender).ifPresent(cap -> {
            AuthModelsCapability.get(sender).ifPresent(cap2 -> {
                if (mayWear(cap2, message.modelId, message.textureId)) {
                    cap.setModelAndTexture(message.modelId, message.textureId);
                } else if (cap.isMandatory() || mayWear(cap2, cap.getModelId(), cap.getSelectTexture())) {
                    cap.markDirty(); // refused: what the player wears is sent again, which puts the client back
                } else {
                    cap.resetToDefault();
                }
                cap.stopAnimation(sender);
            });
        });
    }

    /** A name that a client made up is not in the server's list, whatever its length. */
    private static boolean mayWear(AuthModelsCapability auth, String modelId, String textureId) {
        ServerModelData model = ServerModelManager.getServerModelInfo().get(modelId);
        return model != null && (!ServerModelManager.getAuthModels().contains(modelId) || auth.containsModel(modelId))
                && model.getModelInfo().getTextures().contains(textureId);
    }
}
