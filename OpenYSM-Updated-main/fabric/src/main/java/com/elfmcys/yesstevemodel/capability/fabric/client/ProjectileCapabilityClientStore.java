package com.elfmcys.yesstevemodel.capability.fabric.client;

import com.elfmcys.yesstevemodel.capability.ProjectileCapability;
import net.minecraft.world.entity.projectile.Projectile;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

public final class ProjectileCapabilityClientStore {

    private static final ConcurrentMap<UUID, ProjectileCapability> STORE = new ConcurrentHashMap<>();

    private ProjectileCapabilityClientStore() {
    }

    public static Optional<ProjectileCapability> get(Projectile projectile) {
        return Optional.of(STORE.computeIfAbsent(projectile.getUUID(), uuid -> new ProjectileCapability(projectile)));
    }

    public static void clear() {
        STORE.clear();
    }

    public static void collectActiveModelIds(Set<String> out) {
        for (ProjectileCapability cap : STORE.values()) {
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
