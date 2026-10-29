package com.elfmcys.yesstevemodel.client.input;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.capability.PlayerCapability;
import com.elfmcys.yesstevemodel.client.gui.AnimationRouletteScreen;
import com.elfmcys.yesstevemodel.client.model.ModelAssembly;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import com.elfmcys.yesstevemodel.config.ServerConfig;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.resource.models.ModelProperties;
import com.elfmcys.yesstevemodel.util.InputUtil;
import com.mojang.blaze3d.platform.InputConstants;
import dev.architectury.event.EventResult;
import dev.architectury.event.events.client.ClientRawInputEvent;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import rip.ysm.api.PlatformAPI;
import rip.ysm.api.client.KeyMappingFactory;
import rip.ysm.compat.touhoulittlemaid.TouhouLittleMaidCompat;
import rip.ysm.gui.ModernAnimationRouletteScreen;

public final class AnimationRouletteKey {

    public static final KeyMapping KEY_ROULETTE = KeyMappingFactory.createInGameNone("key.yes_steve_model.animation_roulette.desc", rip.ysm.compat.mc.McClient.keyboard(), 29, KeyMappingFactory.YSM_CATEGORY);

    public static final KeyMapping KEY_LOCK = KeyMappingFactory.createInGameAlt("key.yes_steve_model.lock_roulette.desc", rip.ysm.compat.mc.McClient.keyboard(), 15, KeyMappingFactory.YSM_CATEGORY);

    private AnimationRouletteKey() {
    }

    public static void register() {
        if (PlatformAPI.isServer()) {
            return;
        }
        ClientRawInputEvent.KEY_PRESSED.register((client, action, event) -> {
            Minecraft minecraft = Minecraft.getInstance();
            if (rip.ysm.compat.mc.McClient.screen(minecraft) != null
                    || !YesSteveModel.isAvailable()
                    || !InputUtil.isPlayerReady()
                    || action != 1
                    || !InputUtil.isKeyPressed(event, KEY_ROULETTE)) {
                return EventResult.pass();
            }
            if (!NetworkHandler.isClientConnected() || ServerConfig.CAN_SWITCH_MODEL.get()) {
                if (TouhouLittleMaidCompat.isMaidChatAvailable()) {
                    TouhouLittleMaidCompat.openMaidChat();
                } else if (minecraft.player != null) {
                    PlayerCapability.get(minecraft.player).ifPresent(cap -> {
                        String modelId = cap.getModelId();
                        ModelAssembly modelAssembly = cap.getModelAssembly();
                        if (modelAssembly != null) {
                            if (GeneralConfig.effectiveModernRoulette()) {
                                rip.ysm.compat.mc.McClient.setScreen(minecraft, new ModernAnimationRouletteScreen(modelId, modelAssembly, cap));
                            } else {
                                rip.ysm.compat.mc.McClient.setScreen(minecraft, new AnimationRouletteScreen(modelId, modelAssembly, cap));
                            }
                        }
                    });
                }
            }
            return EventResult.pass();
        });
    }
}
