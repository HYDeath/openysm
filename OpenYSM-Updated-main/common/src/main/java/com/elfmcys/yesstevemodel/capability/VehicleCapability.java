package com.elfmcys.yesstevemodel.capability;

import com.elfmcys.yesstevemodel.client.entity.GeckoVehicleEntity;
import com.elfmcys.yesstevemodel.molang.runtime.Int2FloatOpenHashMapStruct;
import dev.architectury.injectables.annotations.ExpectPlatform;
import it.unimi.dsi.fastutil.ints.Int2FloatMap;
import it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.world.entity.Entity;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

@Environment(EnvType.CLIENT)
public class VehicleCapability extends GeckoVehicleEntity {

    @ExpectPlatform
    public static Optional<VehicleCapability> get(Entity entity) {
        throw new AssertionError();
    }

    /** Does not create a capability. {@link #get(Entity)} inserts one for every entity it sees. */
    @ExpectPlatform
    public static Optional<VehicleCapability> findExisting(Entity entity) {
        throw new AssertionError();
    }

    @ExpectPlatform
    public static void clearClientStore() {
        throw new AssertionError();
    }

    @ExpectPlatform
    public static void collectActiveModelIds(Set<String> out) {
        throw new AssertionError();
    }

    @Nullable
    private Int2FloatOpenHashMapStruct floatProperties;

    public VehicleCapability(Entity entity) {
        super(entity);
    }

    public void setOwnerModelId(String str) {
        setModelId(str);
        markModelInitialized();
    }

    /** What the next entity object with the same id takes over; null when no model was ever set. */
    @Nullable
    public Consumer<VehicleCapability> heritage() {
        if (!isModelInitialized()) {
            return null;
        }
        String modelId = getModelId();
        Int2FloatOpenHashMapStruct properties = this.floatProperties;
        return next -> {
            next.setOwnerModelId(modelId);
            next.floatProperties = properties;
        };
    }

    public void setFloatMap(@NotNull Int2FloatOpenHashMap int2FloatOpenHashMap) {
        this.floatProperties = new Int2FloatOpenHashMapStruct(int2FloatOpenHashMap);
    }

    public void updateFloatMap(@NotNull Int2FloatMap int2FloatMap) {
        if (this.floatProperties == null) {
            this.floatProperties = new Int2FloatOpenHashMapStruct(new Int2FloatOpenHashMap());
        }
        this.floatProperties.merge(int2FloatMap);
    }

    @Override
    public void setupAnim(float seekTime, boolean isFirstPerson) {
        super.setupAnim(seekTime, isFirstPerson);
        getEvaluationContext().setRoamingProperties(this.floatProperties);
    }
}