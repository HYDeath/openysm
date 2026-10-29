package com.elfmcys.yesstevemodel.capability.fabric;

import com.elfmcys.yesstevemodel.capability.ProjectileModelCapability;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

public final class ProjectileModelComponent {

    private final ProjectileModelCapability capability = new ProjectileModelCapability();

    public ProjectileModelCapability capability() {
        return capability;
    }

    public void readData(ValueInput input) {
        input.read("ProjectileModel", CompoundTag.CODEC).ifPresent(capability::deserializeNBT);
    }

    public void writeData(ValueOutput output) {
        output.store("ProjectileModel", CompoundTag.CODEC, capability.serializeNBT());
    }
}
