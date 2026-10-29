package com.elfmcys.yesstevemodel.capability.fabric;

import com.elfmcys.yesstevemodel.capability.VehicleCapability;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.entity.Entity;

import java.util.Optional;
import java.util.Set;
import com.elfmcys.yesstevemodel.capability.fabric.client.VehicleCapabilityClientStore;

public final class VehicleCapabilityImpl {

    private VehicleCapabilityImpl() {
    }

    public static Optional<VehicleCapability> get(Entity entity) {
        if (FabricLoader.getInstance().getEnvironmentType() != EnvType.CLIENT || !entity.level().isClientSide()) {
            return Optional.empty();
        }
        return VehicleCapabilityClientStore.get(entity);
    }

    public static Optional<VehicleCapability> findExisting(Entity entity) {
        if (FabricLoader.getInstance().getEnvironmentType() != EnvType.CLIENT || entity == null || !entity.level().isClientSide()) {
            return Optional.empty();
        }
        return VehicleCapabilityClientStore.findExisting(entity);
    }

    public static void clearClientStore() {
        if (FabricLoader.getInstance().getEnvironmentType() != EnvType.CLIENT) {
            return;
        }
        VehicleCapabilityClientStore.clear();
    }

    public static void collectActiveModelIds(Set<String> out) {
        if (FabricLoader.getInstance().getEnvironmentType() != EnvType.CLIENT || out == null) {
            return;
        }
        VehicleCapabilityClientStore.collectActiveModelIds(out);
    }
}
