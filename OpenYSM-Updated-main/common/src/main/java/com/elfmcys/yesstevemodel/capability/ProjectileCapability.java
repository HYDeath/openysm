package com.elfmcys.yesstevemodel.capability;

import com.elfmcys.yesstevemodel.client.entity.GeckoProjectileEntity;
import com.elfmcys.yesstevemodel.molang.runtime.Int2FloatOpenHashMapStruct;
import dev.architectury.injectables.annotations.ExpectPlatform;
import it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;

import org.jetbrains.annotations.Nullable;

import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

@Environment(EnvType.CLIENT)
public class ProjectileCapability extends GeckoProjectileEntity {

    @ExpectPlatform
    public static Optional<ProjectileCapability> get(Entity entity) {
        throw new AssertionError();
    }

    @ExpectPlatform
    public static Optional<ProjectileCapability> get(Projectile projectile) {
        throw new AssertionError();
    }

    /** Does not make an entry: only what the server has named a model for has one, not every arrow or bullet that is drawn. */
    @ExpectPlatform
    public static Optional<ProjectileCapability> findExisting(Entity entity) {
        throw new AssertionError();
    }

    @ExpectPlatform
    public static void collectActiveModelIds(Set<String> out) {
        throw new AssertionError();
    }

    @ExpectPlatform
    public static void clearClientStore() {
        throw new AssertionError();
    }

    @Nullable
    private Int2FloatOpenHashMapStruct floatProperties;

    public ProjectileCapability(Projectile projectile) {
        super(projectile);
    }

    public void updateModelId(String str) {
        setModelId(str);
        markModelInitialized();
    }

    /** What the next entity object with the same id takes over; null when no model was ever set. */
    @Nullable
    public Consumer<ProjectileCapability> heritage() {
        if (!isModelInitialized()) {
            return null;
        }
        String modelId = getModelId();
        Int2FloatOpenHashMapStruct properties = this.floatProperties;
        return next -> {
            next.updateModelId(modelId);
            next.floatProperties = properties;
        };
    }

    public void setFloatProperties(Int2FloatOpenHashMap int2FloatOpenHashMap) {
        if (int2FloatOpenHashMap != null) {
            this.floatProperties = new Int2FloatOpenHashMapStruct(int2FloatOpenHashMap);
        } else {
            this.floatProperties = null;
        }
    }

    @Override
    public void setupAnim(float seekTime, boolean isFirstPerson) {
        super.setupAnim(seekTime, isFirstPerson);
        getEvaluationContext().setRoamingProperties(this.floatProperties);
    }
}