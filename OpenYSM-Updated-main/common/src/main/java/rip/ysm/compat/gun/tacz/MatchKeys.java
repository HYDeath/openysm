package rip.ysm.compat.gun.tacz;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.input.KeyEvent;

/**
 * In a CSGO match of TACZ a key belongs to what it means there: by default Z is the radio of the match and the wheel of YSM. TACZ keeps
 * such a press from the key mappings of other mods, but YSM listens to the press itself, so it has to ask. Outside of a match, with a
 * page open, without TACZ and with one that does not know this yet, every key of YSM works as always.
 *
 * <p>TACZ learns of Alt when the game begins with a press, and YSM hears of the press when the game is through with it. So the answer
 * is always about the press that is asked for.
 */
public final class MatchKeys {
    private static final MatchKeys TACZ = new MatchKeys("com.tacz.guns.csgo.client.MatchKeys", "reaches");

    private final String owner;
    private final String method;

    MatchKeys(String owner, String method) {
        this.owner = owner;
        this.method = method;
    }

    /** Whether YSM may act on this press of a key that is the one of this mapping. */
    public static boolean leaves(KeyEvent event, KeyMapping mapping) {
        return TACZ.reaches(InputConstants.getKey(event), mapping);
    }

    boolean reaches(InputConstants.Key key, KeyMapping mapping) {
        try {
            return !Boolean.FALSE.equals(Lookups.method(Lookups.type(owner), method, InputConstants.Key.class, KeyMapping.class).invoke(null, key, mapping));
        } catch (Throwable notThere) {
            return true;
        }
    }
}
