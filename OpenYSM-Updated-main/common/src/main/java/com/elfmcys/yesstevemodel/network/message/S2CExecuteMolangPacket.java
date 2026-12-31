package com.elfmcys.yesstevemodel.network.message;

import com.elfmcys.yesstevemodel.capability.PlayerCapability;
import com.elfmcys.yesstevemodel.event.EntityJoinCallbackEvent;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import rip.ysm.compat.touhoulittlemaid.TouhouMaidCompat;
import com.elfmcys.yesstevemodel.geckolib3.resource.GeckoLibCache;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.value.IValue;
import com.elfmcys.yesstevemodel.network.RemoteNames;
import com.elfmcys.yesstevemodel.util.RateLimitedLog;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import rip.ysm.api.network.PacketContext;

public class S2CExecuteMolangPacket {

    /** The bridges pass on at most 512; this leaves room for {@code /ysm molang} from a console. */
    private static final int MAX_EXPRESSION_LENGTH = 4096;

    private static final RateLimitedLog LOG = new RateLimitedLog(30L);

    private final int[] entityIds;

    private final String expression;

    public S2CExecuteMolangPacket(int entityIds, String expression) {
        this.entityIds = new int[]{entityIds};
        this.expression = expression;
    }

    public S2CExecuteMolangPacket(int[] entityIds, String expression) {
        this.entityIds = entityIds;
        this.expression = expression;
    }

    public static void encode(S2CExecuteMolangPacket message, FriendlyByteBuf buf) {
        buf.writeVarIntArray(message.entityIds);
        buf.writeUtf(message.expression);
    }

    public static S2CExecuteMolangPacket decode(FriendlyByteBuf buf) {
        return new S2CExecuteMolangPacket(buf.readVarIntArray(), buf.readUtf());
    }

    public static void handle(S2CExecuteMolangPacket message, PacketContext ctx) {
        if (!ctx.isClientSide()) {
            return;
        }
        if (message.expression.length() > MAX_EXPRESSION_LENGTH) {
            LOG.warn("Ignored a molang script of " + message.expression.length() + " characters from the server");
            return;
        }
        // The settings of a player (hat, tail) come as scripts, often before the player is in view: they wait like the model does.
        for (int id : message.entityIds) {
            EntityJoinCallbackEvent.addScript(id, entity -> execute(entity, id, message.expression));
        }
    }

    @Environment(EnvType.CLIENT)
    private static void execute(Entity entity, int id, String expression) {
        if (entity instanceof Player) {
            PlayerCapability.get(entity).ifPresent(cap -> {
                IValue script;
                try {
                    script = RemoteNames.read(id, () -> GeckoLibCache.parseSimpleExpression(expression));
                } catch (Exception | StackOverflowError e) {
                    LOG.warn("Failed to parse the molang script " + RateLimitedLog.shorten(expression) + ": " + e);
                    return;
                }
                cap.executeRemoteExpression(script);
            });
        } else if (TouhouMaidCompat.isMaidEntity(entity)) {
            TouhouMaidCompat.playMaidAnimation(entity, expression);
        }
    }
}
