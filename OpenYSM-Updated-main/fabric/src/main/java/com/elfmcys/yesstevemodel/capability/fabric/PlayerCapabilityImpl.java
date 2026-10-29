package com.elfmcys.yesstevemodel.capability.fabric;

import com.elfmcys.yesstevemodel.capability.PlayerCapability;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.util.Optional;
import java.util.Set;
import com.elfmcys.yesstevemodel.capability.fabric.client.PlayerCapabilityClientStore;

public final class PlayerCapabilityImpl {

    private PlayerCapabilityImpl() {
    }

    public static Optional<PlayerCapability> get(Player player) {
        if (FabricLoader.getInstance().getEnvironmentType() != EnvType.CLIENT) {
            return Optional.empty();
        }
        return PlayerCapabilityClientStore.get(player);
    }

    public static Optional<PlayerCapability> get(Entity entity) {
        if (!(entity instanceof Player player)) {
            return Optional.empty();
        }
        return get(player);
    }

    public static void collectActiveModelIds(Set<String> out) {
        if (FabricLoader.getInstance().getEnvironmentType() != EnvType.CLIENT || out == null) {
            return;
        }
        PlayerCapabilityClientStore.collectActiveModelIds(out);
    }

    public static void clearClientStore() {
        if (FabricLoader.getInstance().getEnvironmentType() != EnvType.CLIENT) {
            return;
        }
        PlayerCapabilityClientStore.clear();
    }
}
