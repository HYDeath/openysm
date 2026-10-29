package com.elfmcys.yesstevemodel.config;

import com.elfmcys.yesstevemodel.YesSteveModel;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;

import java.util.function.Supplier;

public class ModSoundEvents {

    private static final Identifier CUSTOM_ID = Identifier.fromNamespaceAndPath(YesSteveModel.MOD_ID, "custom");

    private static SoundEvent customSound;

    public static final Supplier<SoundEvent> CUSTOM_SOUND = () -> customSound;

    public static void register() {
        if (customSound == null) {
            customSound = Registry.register(BuiltInRegistries.SOUND_EVENT, CUSTOM_ID, SoundEvent.createFixedRangeEvent(CUSTOM_ID, 16.0f));
        }
    }
}
