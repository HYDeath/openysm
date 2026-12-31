package rip.ysm.compat.gun.tacz;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** What an optional mod has is looked up once, and what it has not is not searched for again in every frame. */
class LookupsTest {

    public static class Rebuilder {

        public static String tryRebuild(String item) {
            if (item.equals("broken")) throw new IllegalStateException("the other mod fails");
            if (item.equals("nothing")) return null;
            return "real " + item;
        }

        public static String wrongKind(Integer item) {
            return "not a number";
        }
    }

    @Test
    void withoutTheOtherModEveryItemStaysWhatItIs() {
        ProxyItems<String> none = new ProxyItems<>(String.class, "no.such.mod.Rebuilder", "tryRebuild");
        String item = new String("sword");
        for (int i = 0; i < 3; i++) assertSame(item, none.rebuild(item));
        assertSame(item, new ProxyItems<>(String.class, Rebuilder.class.getName(), "noSuchMethod").rebuild(item));
    }

    @Test
    void withItTheRealOneComesAndItsFaultsGiveTheItemBack() {
        ProxyItems<String> guns = new ProxyItems<>(String.class, Rebuilder.class.getName(), "tryRebuild");
        assertEquals("real gun", guns.rebuild("gun"));
        assertEquals("broken", guns.rebuild("broken"));
        assertEquals("nothing", guns.rebuild("nothing"));
        assertEquals("real gun", guns.rebuild("gun"), "a fault does not switch it off");
        assertEquals(5, new ProxyItems<>(Integer.class, Rebuilder.class.getName(), "wrongKind").rebuild(5));
    }

    @Test
    void aMissingClassIsSearchedForOnce() {
        ClassNotFoundException first = assertThrows(ClassNotFoundException.class, () -> Lookups.type("no.such.mod.Gun"));
        assertSame(first, assertThrows(ClassNotFoundException.class, () -> Lookups.type("no.such.mod.Gun")), "the same exception, not a new search");
    }

    @Test
    void classesAndMethodsAreTheSameEveryTime() throws Exception {
        assertSame(Rebuilder.class, Lookups.type(Rebuilder.class.getName()));
        assertSame(Lookups.method(Rebuilder.class, "tryRebuild", String.class), Lookups.method(Rebuilder.class, "tryRebuild", String.class));
        NoSuchMethodException first = assertThrows(NoSuchMethodException.class, () -> Lookups.method(Rebuilder.class, "ofANewerVersion"));
        assertSame(first, assertThrows(NoSuchMethodException.class, () -> Lookups.method(Rebuilder.class, "ofANewerVersion")));
        assertEquals("real gun", Lookups.method(Lookups.type(Rebuilder.class.getName()), "tryRebuild", String.class).invoke(null, "gun"));
    }
}
