package com.elfmcys.yesstevemodel.fabric.mixin;

import com.elfmcys.yesstevemodel.fabric.YsmComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The model a player wears, their settings, and the models they may use or marked as favourites are part of the player's save file. */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerDataMixin {

    @Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
    private void ysm$read(ValueInput input, CallbackInfo ci) {
        YsmComponents.read((ServerPlayer) (Object) this, input);
    }

    @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
    private void ysm$write(ValueOutput output, CallbackInfo ci) {
        YsmComponents.write((ServerPlayer) (Object) this, output);
    }
}
