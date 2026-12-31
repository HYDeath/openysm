package com.elfmcys.yesstevemodel.capability.fabric.client;

import com.elfmcys.yesstevemodel.capability.ProjectileCapability;
import net.minecraft.world.entity.projectile.Projectile;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public final class ProjectileCapabilityClientStore {

    private static final EntityStore<Projectile, ProjectileCapability> ENTITIES = new EntityStore<>(ProjectileCapability::new, ProjectileCapability::heritage);

    private static final Map<UUID, ProjectileCapability> STORE = ENTITIES.live;

    private ProjectileCapabilityClientStore() {
    }

    public static Optional<ProjectileCapability> get(Projectile projectile) {
        return Optional.of(ENTITIES.get(projectile));
    }

    public static Optional<ProjectileCapability> findExisting(Projectile projectile) {
        return Optional.ofNullable(ENTITIES.find(projectile));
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
