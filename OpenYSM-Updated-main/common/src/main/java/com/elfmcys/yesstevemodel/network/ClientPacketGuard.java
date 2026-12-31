package com.elfmcys.yesstevemodel.network;

import com.elfmcys.yesstevemodel.network.message.FeedbackData;
import com.elfmcys.yesstevemodel.util.RateLimitedLog;
import com.google.common.collect.MapMaker;
import it.unimi.dsi.fastutil.objects.Object2FloatArrayMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.TamableAnimal;
import org.jetbrains.annotations.Nullable;
import rip.ysm.compat.touhoulittlemaid.TouhouMaidCompat;

import java.util.Map;

/**
 * What the server side of the mod accepts from a client before it passes it on to everybody else. The numbers are those of the
 * Velocity and Folia bridges.
 */
public final class ClientPacketGuard {

    public static final int MAX_EXPRESSION_LENGTH = 512;

    public static final int MAX_VARIABLE_NAME_LENGTH = 64;

    /** Arguments of {@code ysm.sync}. */
    public static final int MAX_SYNC_ARGUMENTS = 16;

    private static final double PACKETS_PER_SECOND = 100.0d;

    private static final double PACKET_BURST = 200.0d;

    private static final RateLimitedLog LOG = new RateLimitedLog(30L);

    private static final Map<ServerPlayer, Bucket> BUCKETS = new MapMaker().weakKeys().makeMap();

    private ClientPacketGuard() {
    }

    /** False when the player sends faster than any menu or slider does. */
    public static boolean allow(ServerPlayer sender) {
        if (BUCKETS.computeIfAbsent(sender, player -> new Bucket()).take()) {
            return true;
        }
        LOG.warn(sender.getScoreboardName() + " sends YSM packets faster than " + (int) PACKETS_PER_SECOND + " a second; the rest is dropped");
        return false;
    }

    /** A client may only speak for its own player, and for a maid that belongs to it. */
    public static boolean mayControl(ServerPlayer sender, @Nullable Entity target) {
        if (target == sender) {
            return true;
        }
        return TouhouMaidCompat.isMaidEntity(target) && target instanceof TamableAnimal maid && maid.isOwnedBy(sender);
    }

    /** Without variables that no client of ours would send: no name, a very long name, or not a number. */
    public static FeedbackData clean(FeedbackData data) {
        Object2FloatArrayMap<String> kept = new Object2FloatArrayMap<>(data.stringValues().size());
        data.stringValues().object2FloatEntrySet().fastForEach(entry -> {
            String name = entry.getKey();
            if (!name.isEmpty() && name.length() <= MAX_VARIABLE_NAME_LENGTH && Float.isFinite(entry.getFloatValue())) {
                kept.put(name, entry.getFloatValue());
            }
        });
        return new FeedbackData(data.entityId(), kept, data.intValues(), data.flags());
    }

    private static final class Bucket {

        private double tokens = PACKET_BURST;

        private long refilledAt = System.nanoTime();

        private synchronized boolean take() {
            long now = System.nanoTime();
            this.tokens = Math.min(PACKET_BURST, this.tokens + (now - this.refilledAt) * 1.0e-9d * PACKETS_PER_SECOND);
            this.refilledAt = now;
            if (this.tokens < 1.0d) {
                return false;
            }
            this.tokens -= 1.0d;
            return true;
        }
    }
}
