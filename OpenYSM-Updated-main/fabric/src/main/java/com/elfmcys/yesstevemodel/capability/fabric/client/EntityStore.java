package com.elfmcys.yesstevemodel.capability.fabric.client;

import com.elfmcys.yesstevemodel.client.entity.GeoEntity;
import com.elfmcys.yesstevemodel.util.GoneEntries;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The models of vehicles or arrows by the id of the entity. The server names such a model once and not again when the entity
 * comes back into view, as a new object with the same id: that one takes over what the last one had.
 */
final class EntityStore<E extends Entity, C extends GeoEntity<?>> {

    private static final long GRACE_TICKS = 20 * 60;
    private static final int MAX_KEPT = 1000;

    final Map<UUID, C> live = new ConcurrentHashMap<>();

    /** For entities that are gone for longer: the name and the settings of the model, without the model. */
    private final Map<UUID, Consumer<C>> kept = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, Consumer<C>> eldest) {
            return size() > MAX_KEPT;
        }
    };

    private final GoneEntries<C> gone = new GoneEntries<>(GRACE_TICKS);
    private final Function<E, C> create;
    private final Function<C, Consumer<C>> heritage;

    /** {@code heritage}: what the next one with this id gets, or null when the server never named a model. */
    EntityStore(Function<E, C> create, Function<C, Consumer<C>> heritage) {
        this.create = create;
        this.heritage = heritage;
    }

    C get(E entity) {
        C known = this.live.get(entity.getUUID());
        if (known != null && (known.entity == entity || !isGone(known))) {
            return known;
        }
        C fresh = this.create.apply(entity);
        Consumer<C> before = known != null ? this.heritage.apply(known) : null;
        synchronized (this.kept) {
            Consumer<C> older = this.kept.remove(entity.getUUID());
            before = before != null ? before : older;
        }
        if (before != null) {
            before.accept(fresh);
        }
        C other = known == null ? this.live.putIfAbsent(entity.getUUID(), fresh) : this.live.replace(entity.getUUID(), known, fresh) ? null : this.live.get(entity.getUUID());
        return other != null ? other : fresh;
    }

    /** Null for an entity that the server has named no model for. */
    C find(E entity) {
        C known = this.live.get(entity.getUUID());
        if (known != null && (known.entity == entity || !isGone(known))) {
            return known;
        }
        boolean named = known != null && known.isModelInitialized();
        synchronized (this.kept) {
            named |= this.kept.containsKey(entity.getUUID());
        }
        return named ? get(entity) : null;
    }

    void clear() {
        this.live.clear();
        synchronized (this.kept) {
            this.kept.clear();
        }
    }

    void sweep(long tick) {
        this.gone.sweep(this.live, cap -> {
            if (!isGone(cap)) {
                return false;
            }
            Consumer<C> before = this.heritage.apply(cap);
            if (before != null) {
                synchronized (this.kept) {
                    this.kept.put(cap.entity.getUUID(), before);
                }
            }
            return true;
        }, tick);
    }

    void collectActiveModelIds(Set<String> out) {
        for (C cap : this.live.values()) {
            String id = cap.getModelId();
            if (id != null && !id.isBlank() && !isGone(cap)) {
                out.add(id);
            }
        }
    }

    static boolean isGone(GeoEntity<?> cap) {
        return cap.entity.isRemoved() || cap.entity.level() != Minecraft.getInstance().level;
    }
}
