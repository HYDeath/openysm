package com.elfmcys.yesstevemodel.mixin.client;

import com.elfmcys.yesstevemodel.client.ClientModelManager;
import com.elfmcys.yesstevemodel.event.EntityJoinCallbackEvent;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The game gives up the level of a server here: when the player leaves it, and when a proxy moves the player to another one. */
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {

    @Inject(method = "clearLevel()V", at = @At("HEAD"))
    private void ysm$forgetWaitingPackets(CallbackInfo ci) {
        EntityJoinCallbackEvent.forgetWaiting();
        ClientModelManager.leaveServer();
    }
}
