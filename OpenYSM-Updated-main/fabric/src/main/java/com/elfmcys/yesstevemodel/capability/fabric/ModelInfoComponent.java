package com.elfmcys.yesstevemodel.capability.fabric;

import com.elfmcys.yesstevemodel.capability.ModelInfoCapability;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

public final class ModelInfoComponent {

    private final ModelInfoCapability capability = new ModelInfoCapability();

    public ModelInfoCapability capability() {
        return capability;
    }

    public void readData(ValueInput input) {
        input.read("ModelInfo", CompoundTag.CODEC).ifPresent(capability::deserializeNBT);
    }

    public void writeData(ValueOutput output) {
        output.store("ModelInfo", CompoundTag.CODEC, capability.serializeNBT());
    }
}
