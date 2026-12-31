package com.elfmcys.yesstevemodel.client.input;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.gui.ExtraPlayerRenderScreen;
import com.elfmcys.yesstevemodel.util.InputUtil;
import com.mojang.blaze3d.platform.InputConstants;
import dev.architectury.event.EventResult;
import dev.architectury.event.events.client.ClientRawInputEvent;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import rip.ysm.api.PlatformAPI;
import rip.ysm.api.client.KeyMappingFactory;

public final class ExtraPlayerRenderKey {

    public static final KeyMapping KEY_MAPPING = KeyMappingFactory.createInGameAlt("key.yes_steve_model.open_extra_player_render.desc", rip.ysm.compat.mc.McClient.keyboard(), InputConstants.KEY_P, KeyMappingFactory.YSM_CATEGORY);

    private ExtraPlayerRenderKey() {
    }

    public static void register() {
        if (PlatformAPI.isServer()) {
            return;
        }
        ClientRawInputEvent.KEY_PRESSED.register((client, action, event) -> {
            Minecraft minecraft = Minecraft.getInstance();
            if (rip.ysm.compat.mc.McClient.screen(minecraft) == null
                    && YesSteveModel.isAvailable()
                    && InputUtil.isPlayerReady()
                    && action == 1
                    && InputUtil.isKeyPressed(event, KEY_MAPPING)) {
                rip.ysm.compat.mc.McClient.setScreen(minecraft, new ExtraPlayerRenderScreen());
            }
            return EventResult.pass();
        });
    }
}