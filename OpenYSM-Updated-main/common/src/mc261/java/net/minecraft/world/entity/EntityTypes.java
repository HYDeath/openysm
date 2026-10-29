package net.minecraft.world.entity;

import net.minecraft.world.entity.animal.equine.Horse;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.vehicle.boat.Boat;

/**
 * 26.3 renamed these constants onto {@code EntityTypes}. 26.1.2 still keeps them on {@code EntityType}.
 */
public final class EntityTypes {
    public static final EntityType<Horse> HORSE = EntityType.HORSE;
    public static final EntityType<Pig> PIG = EntityType.PIG;
    public static final EntityType<Boat> OAK_BOAT = EntityType.OAK_BOAT;

    private EntityTypes() {
    }
}
