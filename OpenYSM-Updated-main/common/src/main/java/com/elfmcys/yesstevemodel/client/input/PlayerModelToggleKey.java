package com.elfmcys.yesstevemodel.client.input;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.gui.DisclaimerScreen;
import com.elfmcys.yesstevemodel.client.gui.ExtraPlayerConfigScreen;
import com.elfmcys.yesstevemodel.client.gui.PlayerModelScreen;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import com.elfmcys.yesstevemodel.config.ServerConfig;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.util.InputUtil;
import com.mojang.blaze3d.platform.InputConstants;
import dev.architectury.event.EventResult;
import dev.architectury.event.events.client.ClientRawInputEvent;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import rip.ysm.api.PlatformAPI;
import rip.ysm.api.client.KeyMappingFactory;

public final class PlayerModelToggleKey {

    public static final KeyMapping KEY_MAPPING = KeyMappingFactory.createInGameAlt("key.yes_steve_model.player_model.desc", rip.ysm.compat.mc.McClient.keyboard(), 28, KeyMappingFactory.YSM_CATEGORY);

    private PlayerModelToggleKey() {
    }

    public static void register() {
        if (PlatformAPI.isServer()) {
            return;
        }
        ClientRawInputEvent.KEY_PRESSED.register((client, action, event) -> {
            Minecraft minecraft = Minecraft.getInstance();
            if (rip.ysm.compat.mc.McClient.screen(minecraft) != null
                    || !InputUtil.isPlayerReady()
                    || action != 1
                    || !InputUtil.isKeyPressed(event, KEY_MAPPING)) {
                return EventResult.pass();
            }
            onKeyInput(action, event);
            return EventResult.pass();
        });
    }

    private static void onKeyInput(int action, KeyEvent event) {
        if (InputUtil.isPlayerReady() && action == 1 && InputUtil.isKeyPressed(event, KEY_MAPPING)) {
            if (!YesSteveModel.isAvailable()) {
                YesSteveModel.sendUnavailableMessage();
                return;
            }
            if (NetworkHandler.isClientConnected() && !ServerConfig.CAN_SWITCH_MODEL.get()) {
                rip.ysm.compat.mc.McClient.setScreen(Minecraft.getInstance(), new ExtraPlayerConfigScreen(null));
            } else if (DisclaimerScreen.shouldShowDisclaimer()) {
                rip.ysm.compat.mc.McClient.setScreen(Minecraft.getInstance(), new DisclaimerScreen());
            } else {
                rip.ysm.compat.mc.McClient.setScreen(Minecraft.getInstance(), new PlayerModelScreen());
            }
        }
    }
}
