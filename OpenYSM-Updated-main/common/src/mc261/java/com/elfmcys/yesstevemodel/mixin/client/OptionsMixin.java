package com.elfmcys.yesstevemodel.mixin.client;

import com.elfmcys.yesstevemodel.client.input.OldKeyNames;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Options.class)
public class OptionsMixin {
    @Shadow
    @Final
    public KeyMapping[] keyMappings;

    @Inject(method = "load()V", at = @At("RETURN"))
    private void ysm$putBackDeadKeys(CallbackInfo ci) {
        // No save() here: this runs inside the constructor of Options, Minecraft.options is still null, and other mods hook save().
        OldKeyNames.repair(this.keyMappings);
    }
}
