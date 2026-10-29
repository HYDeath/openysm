package com.elfmcys.yesstevemodel.capability.fabric.client;

import com.elfmcys.yesstevemodel.capability.VehicleCapability;
import net.minecraft.world.entity.Entity;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

public final class VehicleCapabilityClientStore {

    private static final ConcurrentMap<UUID, VehicleCapability> STORE = new ConcurrentHashMap<>();

    private VehicleCapabilityClientStore() {
    }

    public static Optional<VehicleCapability> get(Entity entity) {
        return Optional.of(STORE.computeIfAbsent(entity.getUUID(), uuid -> new VehicleCapability(entity)));
    }

    public static Optional<VehicleCapability> findExisting(Entity entity) {
        if (entity == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(STORE.get(entity.getUUID()));
    }

    public static void clear() {
        STORE.clear();
    }

    public static void collectActiveModelIds(Set<String> out) {
        for (VehicleCapability cap : STORE.values()) {
            if (cap == null) {
                continue;
            }
            String id = cap.getModelId();
            if (id != null && !id.isBlank()) {
                out.add(id);
            }
        }
    }
}
