package com.elfmcys.yesstevemodel.capability.fabric;

import com.elfmcys.yesstevemodel.capability.ProjectileCapability;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;

import java.util.Optional;
import java.util.Set;
import com.elfmcys.yesstevemodel.capability.fabric.client.ProjectileCapabilityClientStore;

public final class ProjectileCapabilityImpl {

    private ProjectileCapabilityImpl() {
    }

    public static Optional<ProjectileCapability> get(Entity entity) {
        if (!(entity instanceof Projectile projectile)) {
            return Optional.empty();
        }
        return get(projectile);
    }

    public static Optional<ProjectileCapability> get(Projectile projectile) {
        if (FabricLoader.getInstance().getEnvironmentType() != EnvType.CLIENT || !projectile.level().isClientSide()) {
            return Optional.empty();
        }
        return ProjectileCapabilityClientStore.get(projectile);
    }

    public static Optional<ProjectileCapability> findExisting(Entity entity) {
        if (FabricLoader.getInstance().getEnvironmentType() != EnvType.CLIENT || !(entity instanceof Projectile projectile) || !entity.level().isClientSide()) {
            return Optional.empty();
        }
        return ProjectileCapabilityClientStore.findExisting(projectile);
    }

    public static void collectActiveModelIds(Set<String> out) {
        if (FabricLoader.getInstance().getEnvironmentType() != EnvType.CLIENT || out == null) {
            return;
        }
        ProjectileCapabilityClientStore.collectActiveModelIds(out);
    }

    public static void clearClientStore() {
        if (FabricLoader.getInstance().getEnvironmentType() != EnvType.CLIENT) {
            return;
        }
        ProjectileCapabilityClientStore.clear();
    }
}
