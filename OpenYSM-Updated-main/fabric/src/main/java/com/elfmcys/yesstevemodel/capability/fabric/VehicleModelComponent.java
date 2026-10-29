package com.elfmcys.yesstevemodel.capability.fabric;

import com.elfmcys.yesstevemodel.capability.VehicleModelCapability;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

public final class VehicleModelComponent {

    private final VehicleModelCapability capability = new VehicleModelCapability();

    public VehicleModelCapability capability() {
        return capability;
    }

    public void readData(ValueInput input) {
        input.read("VehicleModel", CompoundTag.CODEC).ifPresent(capability::deserializeNBT);
    }

    public void writeData(ValueOutput output) {
        output.store("VehicleModel", CompoundTag.CODEC, capability.serializeNBT());
    }
}
