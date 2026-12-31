package com.elfmcys.yesstevemodel.client.input;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.renderer.AnimationDebugOverlay;
import com.elfmcys.yesstevemodel.util.InputUtil;
import com.mojang.blaze3d.platform.InputConstants;
import dev.architectury.event.EventResult;
import dev.architectury.event.events.client.ClientRawInputEvent;
import net.minecraft.client.KeyMapping;
import rip.ysm.api.PlatformAPI;
import rip.ysm.api.client.KeyMappingFactory;

public final class DebugAnimationKey {

    public static final KeyMapping KEY_MAPPING = KeyMappingFactory.createInGameAlt("key.yes_steve_model.debug_animation.desc", rip.ysm.compat.mc.McClient.keyboard(), InputConstants.KEY_B, KeyMappingFactory.YSM_CATEGORY);

    private DebugAnimationKey() {
    }

    public static void register() {
        if (PlatformAPI.isServer()) {
            return;
        }
        ClientRawInputEvent.KEY_PRESSED.register((client, action, event) -> {
            if (YesSteveModel.isAvailable() && InputUtil.isPlayerReady() && AltKey.isAsked(action, event, KEY_MAPPING)) {
                if (!AnimationDebugOverlay.isDebugActive()) {
                    AnimationDebugOverlay.tryUpdateFromHitResult();
                } else {
                    AnimationDebugOverlay.clearActiveModel();
                }
                AltKey.keepFromOthers(event, KEY_MAPPING, client.options.keyMappings);
            }
            return EventResult.pass();
        });
    }
}