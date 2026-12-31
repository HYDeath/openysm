package com.elfmcys.yesstevemodel.client.input;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.KeyMapping;

/**
 * Only 26.1.2. Until 2026-12-26 this mod named its keys there by the numbers of 26.3, so Y was key 28, which no keyboard has,
 * and the game wrote those names into options.txt. A default that comes from such a file goes back to the default of today;
 * whatever the player chose stays, and so does every key that is not ours.
 */
public final class OldKeyNames {
    private static final String OURS = "key.yes_steve_model.";
    /** No key of 26.1.2 has one of these names, so nobody can have chosen them. */
    private static final Map<String, String> NO_KEY = Map.of(
            OURS + "player_model.desc", "key.keyboard.28",
            OURS + "animation_roulette.desc", "key.keyboard.29",
            OURS + "lock_roulette.desc", "key.keyboard.15",
            OURS + "open_extra_player_render.desc", "key.keyboard.19");
    /** These are the names of real keys as well: the full stop, 5 and 0. */
    private static final Map<String, String> ALSO_A_KEY = new HashMap<>();

    static {
        ALSO_A_KEY.put(OURS + "join_animation.desc", "key.keyboard.period");
        ALSO_A_KEY.put(OURS + "debug_animation.desc", "key.keyboard.5");
        for (int i = 0; i <= 7; i++) {
            ALSO_A_KEY.put(OURS + "extra_animation." + i + ".desc", "key.keyboard.0");
        }
    }

    private OldKeyNames() {
    }

    /**
     * After options.txt was read. Returns whether something was put back. The file keeps the old names until the game writes it the
     * next time, for example when the player changes a key; until then this comes to the same result at every start.
     */
    public static boolean repair(KeyMapping[] all) {
        int certain = 0;
        int possible = 0;
        for (KeyMapping mapping : all) {
            certain += holds(mapping, NO_KEY) ? 1 : 0;
            possible += holds(mapping, ALSO_A_KEY) ? 1 : 0;
        }
        // One name that is no key proves an old file. Without one all the others together do: nobody puts ten of our keys there by hand.
        if (certain == 0 && possible < ALSO_A_KEY.size()) {
            return false;
        }
        for (KeyMapping mapping : all) {
            if (holds(mapping, NO_KEY) || holds(mapping, ALSO_A_KEY)) {
                mapping.setKey(mapping.getDefaultKey());
            }
        }
        KeyMapping.resetMapping();
        return true;
    }

    private static boolean holds(KeyMapping mapping, Map<String, String> old) {
        return mapping.saveString().equals(old.get(mapping.getName()));
    }
}
