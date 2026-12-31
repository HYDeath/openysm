package com.elfmcys.yesstevemodel.capability.fabric.client;

import com.elfmcys.yesstevemodel.capability.VehicleCapability;
import net.minecraft.world.entity.Entity;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public final class VehicleCapabilityClientStore {

    private static final EntityStore<Entity, VehicleCapability> ENTITIES = new EntityStore<>(VehicleCapability::new, VehicleCapability::heritage);

    private static final Map<UUID, VehicleCapability> STORE = ENTITIES.live;

    private VehicleCapabilityClientStore() {
    }

    public static Optional<VehicleCapability> get(Entity entity) {
        return Optional.of(ENTITIES.get(entity));
    }

    public static Optional<VehicleCapability> findExisting(Entity entity) {
        return entity == null ? Optional.empty() : Optional.ofNullable(ENTITIES.find(entity));
    }

    public static void clear() {
        ENTITIES.clear();
    }

    public static void sweep(long tick) {
        ENTITIES.sweep(tick);
    }

    public static void collectActiveModelIds(Set<String> out) {
        ENTITIES.collectActiveModelIds(out);
    }
}
