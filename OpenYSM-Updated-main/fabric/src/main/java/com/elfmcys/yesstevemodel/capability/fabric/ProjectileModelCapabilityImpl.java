package com.elfmcys.yesstevemodel.capability.fabric;

import com.elfmcys.yesstevemodel.capability.ProjectileModelCapability;
import com.elfmcys.yesstevemodel.fabric.YsmComponents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;

import java.util.Optional;

public final class ProjectileModelCapabilityImpl {

    private ProjectileModelCapabilityImpl() {
    }

    public static Optional<ProjectileModelCapability> get(Entity entity) {
        if (!(entity instanceof Projectile)) {
            return Optional.empty();
        }
        return Optional.of(YsmComponents.projectileModel((Projectile) entity).capability());
    }

    public static Optional<ProjectileModelCapability> get(Projectile projectile) {
        return Optional.of(YsmComponents.projectileModel(projectile).capability());
    }
}
