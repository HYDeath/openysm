package com.elfmcys.yesstevemodel.client.input;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.input.KeyEvent;
import rip.ysm.compat.gun.tacz.MatchKeys;

/**
 * For keys that Minecraft or TACZ use as well (L: advancements, B: buy menu). On Fabric a key mapping cannot ask for Alt by itself, so
 * it is asked here, and only while the mapping is on its default key: a key that the player chose works alone.
 */
public final class AltKey {

    private AltKey() {
    }

    public static boolean isAsked(int action, KeyEvent event, KeyMapping mapping) {
        return action == 1 && mapping.matches(event) && (event.hasAltDown() || !mapping.isDefault()) && MatchKeys.leaves(event, mapping);
    }

    /**
     * Pressed with Alt, the key is meant for YSM alone; without this the advancements or the buy menu would open as well. The game has
     * already counted the press for every mapping on that key when YSM hears of it, and looks at the counts in the next tick.
     */
    public static void keepFromOthers(KeyEvent event, KeyMapping mapping, KeyMapping[] all) {
        if (!event.hasAltDown() || !mapping.isDefault()) {
            return;
        }
        for (KeyMapping other : all) {
            if (other != mapping && other.matches(event)) {
                while (other.consumeClick()) {
                    // one press less each time
                }
            }
        }
    }
}
