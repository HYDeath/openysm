package com.elfmcys.yesstevemodel.fabric;

import com.elfmcys.yesstevemodel.capability.fabric.AuthModelsComponent;
import com.elfmcys.yesstevemodel.capability.fabric.ModelInfoComponent;
import com.elfmcys.yesstevemodel.capability.fabric.ProjectileModelComponent;
import com.elfmcys.yesstevemodel.capability.fabric.StarModelsComponent;
import com.elfmcys.yesstevemodel.capability.fabric.VehicleModelComponent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;

import java.util.Map;
import java.util.WeakHashMap;

public final class YsmComponents {

    private static final Map<Player, StarModelsComponent> STAR_MODELS = new WeakHashMap<>();
    private static final Map<Player, AuthModelsComponent> AUTH_MODELS = new WeakHashMap<>();
    private static final Map<Player, ModelInfoComponent> MODEL_INFO = new WeakHashMap<>();
    private static final Map<Projectile, ProjectileModelComponent> PROJECTILE_MODEL = new WeakHashMap<>();
    private static final Map<Entity, VehicleModelComponent> VEHICLE_MODEL = new WeakHashMap<>();

    private YsmComponents() {
    }

    public static StarModelsComponent starModels(Player player) {
        return STAR_MODELS.computeIfAbsent(player, p -> new StarModelsComponent());
    }

    public static AuthModelsComponent authModels(Player player) {
        return AUTH_MODELS.computeIfAbsent(player, p -> new AuthModelsComponent());
    }

    public static ModelInfoComponent modelInfo(Player player) {
        return MODEL_INFO.computeIfAbsent(player, p -> new ModelInfoComponent());
    }

    public static ProjectileModelComponent projectileModel(Projectile projectile) {
        return PROJECTILE_MODEL.computeIfAbsent(projectile, p -> new ProjectileModelComponent());
    }

    public static VehicleModelComponent vehicleModel(Entity entity) {
        return VEHICLE_MODEL.computeIfAbsent(entity, e -> new VehicleModelComponent());
    }
}
