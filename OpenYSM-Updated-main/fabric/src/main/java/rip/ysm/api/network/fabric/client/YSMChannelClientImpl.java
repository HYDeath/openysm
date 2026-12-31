package rip.ysm.api.network.fabric.client;

import com.elfmcys.yesstevemodel.util.RateLimitedLog;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.network.protocol.Packet;
import net.minecraft.resources.Identifier;
import rip.ysm.api.network.fabric.YSMChannelImpl;
import rip.ysm.api.network.fabric.YSMPayload;

public final class YSMChannelClientImpl {

    private static final RateLimitedLog LOG = new RateLimitedLog(30L);

    private YSMChannelClientImpl() {
    }

    public static void init(Identifier channelId) {
        ClientPlayNetworking.registerGlobalReceiver(YSMPayload.TYPE, (payload, context) -> {
            try {
                YSMChannelImpl.dispatch(payload.toBuf(), new ClientPacketContext(context.client(), context.player().connection.getConnection()));
            } catch (RuntimeException e) {
                // Servers pass on what other clients send; one unreadable packet must not end this connection.
                LOG.warn("Ignored an unreadable YSM packet: " + e);
            }
        });
    }

    public static void sendToServer(YSMPayload payload) {
        ClientPlayNetworking.send(payload);
    }

    public static Packet<?> toServerboundPacket(YSMPayload payload) {
        return ClientPlayNetworking.createServerboundPacket(payload);
    }
}
