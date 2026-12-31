package rip.ysm.compat.gun.tacz;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Only a clear no of TACZ keeps a key of YSM from working. */
class MatchKeysTest {

    static int asked;

    public static class Tacz {
        public static boolean yes(InputConstants.Key key, KeyMapping mapping) {
            asked++;
            return true;
        }

        public static boolean no(InputConstants.Key key, KeyMapping mapping) {
            asked++;
            return false;
        }

        public static boolean broken(InputConstants.Key key, KeyMapping mapping) {
            throw new IllegalStateException("the other mod fails");
        }

        public static Object other(InputConstants.Key key, KeyMapping mapping) {
            return "no answer";
        }

        public static boolean older(InputConstants.Key key) {
            return false;
        }

        public boolean ofAnObject(InputConstants.Key key, KeyMapping mapping) {
            return false;
        }
    }

    private static boolean ask(String method) {
        return new MatchKeys(Tacz.class.getName(), method).reaches(null, null);
    }

    @Test
    void theMatchDecidesOverAKeyThatMeansSomethingInIt() {
        asked = 0;
        MatchKeys no = new MatchKeys(Tacz.class.getName(), "no");
        assertFalse(no.reaches(null, null));
        assertFalse(no.reaches(null, null), "asked anew for every press");
        assertTrue(ask("yes"));
        assertEquals(3, asked);
    }

    @Test
    void withoutTaczOrWithAnOlderOneEveryKeyWorks() {
        assertTrue(new MatchKeys("no.such.mod.MatchKeys", "reaches").reaches(null, null));
        assertTrue(ask("noSuchMethod"));
        assertTrue(ask("older"), "the same name, other parameters");
    }

    @Test
    void aFaultOfTheOtherModTakesNoKeyAway() {
        assertTrue(ask("broken"));
        assertTrue(ask("other"));
        assertTrue(ask("ofAnObject"));
    }
}
