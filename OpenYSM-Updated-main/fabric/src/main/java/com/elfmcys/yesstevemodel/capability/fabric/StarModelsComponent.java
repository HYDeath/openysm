package com.elfmcys.yesstevemodel.capability.fabric;

import com.elfmcys.yesstevemodel.capability.StarModelsCapability;
import com.mojang.serialization.Codec;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

public final class StarModelsComponent {

    private final StarModelsCapability capability = new StarModelsCapability();

    public StarModelsCapability capability() {
        return capability;
    }

    public void readData(ValueInput input) {
        capability.clear();
        input.listOrEmpty("StarModels", Codec.STRING).stream().forEach(capability::addModel);
    }

    public void writeData(ValueOutput output) {
        ValueOutput.TypedOutputList<String> list = output.list("StarModels", Codec.STRING);
        for (String s : capability.getStarModels()) {
            list.add(s);
        }
    }
}
