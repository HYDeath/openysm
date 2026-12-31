package com.elfmcys.yesstevemodel.fabric;

import com.elfmcys.yesstevemodel.capability.fabric.AuthModelsComponent;
import com.elfmcys.yesstevemodel.capability.fabric.ModelInfoComponent;
import com.elfmcys.yesstevemodel.capability.fabric.ProjectileModelComponent;
import com.elfmcys.yesstevemodel.capability.fabric.StarModelsComponent;
import com.elfmcys.yesstevemodel.capability.fabric.VehicleModelComponent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

public final class YsmComponents {

    private static final String SAVE_KEY = "yes_steve_model";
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

    /** Below one entry of the player's save file; without it (a new player, or a file from before) everything stays at its default. */
    public static void read(ServerPlayer player, ValueInput input) {
        input.child(SAVE_KEY).ifPresent(saved -> {
            modelInfo(player).readData(saved);
            authModels(player).readData(saved);
            starModels(player).readData(saved);
        });
    }

    public static void write(ServerPlayer player, ValueOutput output) {
        ValueOutput saved = output.child(SAVE_KEY);
        modelInfo(player).writeData(saved);
        authModels(player).writeData(saved);
        starModels(player).writeData(saved);
    }

    /**
     * The player who respawned is a new object that took over the entity id of the old one, and entities are equal when their ids are. So
     * the maps find what belongs to the old object, but forget it as soon as that object is gone. From here on it belongs to the new one.
     */
    public static void respawned(ServerPlayer player) {
        for (Map<Player, ?> components : List.of(STAR_MODELS, AUTH_MODELS, MODEL_INFO)) {
            handOver(components, player);
        }
    }

    private static <T> void handOver(Map<Player, T> components, ServerPlayer player) {
        T component = components.remove(player);
        if (component != null) {
            components.put(player, component);
        }
    }

    public static ProjectileModelComponent projectileModel(Projectile projectile) {
        return PROJECTILE_MODEL.computeIfAbsent(projectile, p -> new ProjectileModelComponent());
    }

    public static VehicleModelComponent vehicleModel(Entity entity) {
        return VEHICLE_MODEL.computeIfAbsent(entity, e -> new VehicleModelComponent());
    }
}
