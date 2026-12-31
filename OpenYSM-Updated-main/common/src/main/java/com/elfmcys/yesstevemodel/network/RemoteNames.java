package com.elfmcys.yesstevemodel.network;

import com.elfmcys.yesstevemodel.geckolib3.core.molang.util.StringPool;
import com.elfmcys.yesstevemodel.util.RateLimitedLog;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.Minecraft;

import java.lang.ref.WeakReference;

/**
 * Names of variables in packets of other clients. Every name the game has seen is kept until it ends, so one player may bring in only so
 * many new ones. The names of a model that is loaded are known already and are never refused.
 */
@Environment(EnvType.CLIENT)
public final class RemoteNames {

    private static final int MAX_NEW_PER_ENTITY = 512;

    private static final int MAX_NEW = 32768;

    private static final RateLimitedLog LOG = new RateLimitedLog(30L);

    private static final Int2IntOpenHashMap NEW_BY_ENTITY = new Int2IntOpenHashMap();

    private static WeakReference<Object> world = new WeakReference<>(null);

    private static int total;

    private RemoteNames() {
    }

    /** Runs {@code action}, which reads something the player with this entity id sent; ends with an exception when it has too many new names. */
    public static <T, E extends Exception> T read(int entityId, StringPool.ThrowingSupplier<T, E> action) throws E {
        return StringPool.withNewNames(() -> allow(entityId), action);
    }

    /** The number of this name, or {@link StringPool#NONE} when it is new and the player already brought in too many. */
    public static int id(int entityId, String name) {
        int known = StringPool.getName(name);
        return known != StringPool.NONE ? known : allow(entityId) ? StringPool.computeIfAbsent(name) : StringPool.NONE;
    }

    private static synchronized boolean allow(int entityId) {
        Minecraft minecraft = Minecraft.getInstance();
        Object level = minecraft == null ? null : minecraft.level;
        if (world.get() != level) { // entity ids start over
            world = new WeakReference<>(level);
            NEW_BY_ENTITY.clear();
        }
        if (total >= MAX_NEW || NEW_BY_ENTITY.get(entityId) >= MAX_NEW_PER_ENTITY) {
            LOG.warn("Ignored new names in the YSM packets of entity " + entityId + ", there were too many");
            return false;
        }
        total++;
        NEW_BY_ENTITY.addTo(entityId, 1);
        return true;
    }
}
