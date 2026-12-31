package com.elfmcys.yesstevemodel.util;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import rip.ysm.api.client.KeyMappingFactory;
import rip.ysm.compat.gun.tacz.MatchKeys;

public class InputUtil {
    /** Every key of YSM that acts on a press itself asks here, or in AltKey: a match may have the key for something else. */
    public static boolean isKeyPressed(KeyEvent event, KeyMapping keyMapping) {
        return KeyMappingFactory.isActiveAndMatches(keyMapping, event) && MatchKeys.leaves(event, keyMapping);
    }

    public static boolean isPlayerReady() {
        Minecraft minecraft = Minecraft.getInstance();
        if (rip.ysm.compat.mc.McClient.overlay(minecraft) != null || rip.ysm.compat.mc.McClient.screen(minecraft) != null || !minecraft.mouseHandler.isMouseGrabbed()) {
            return false;
        }
        return minecraft.isWindowActive();
    }
}
