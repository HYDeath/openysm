package com.elfmcys.yesstevemodel.client.input;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.input.KeyEvent;
import org.junit.jupiter.api.Test;
import rip.ysm.compat.mc.McClient;

import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 26.3 and 26.1.2 have different numbers for the same key. The tests run once for each game. */
class KeysTest {
    private static final String INPUT = "/com/elfmcys/yesstevemodel/client/input/";
    private static final boolean GAME_261 = InputConstants.KEY_Y == 89;

    @Test
    void everyKeyMappingStartsWithTheKeyOfThisGame() throws Exception {
        assertEquals(List.of(InputConstants.KEY_Y), numbers("PlayerModelToggleKey", "<clinit>"));
        assertEquals(List.of(InputConstants.KEY_Z, InputConstants.KEY_L), numbers("AnimationRouletteKey", "<clinit>"));
        assertEquals(List.of(InputConstants.KEY_B), numbers("DebugAnimationKey", "<clinit>"));
        assertEquals(List.of(InputConstants.KEY_P), numbers("ExtraPlayerRenderKey", "<clinit>"));
        assertEquals(List.of(InputConstants.KEY_EQUALS), numbers("JoinPlayerAnimationKey", "<clinit>"));
        assertEquals(List.of(InputConstants.UNKNOWN.getValue()), numbers("ExtraAnimationKey", "getKeyMappings"));
    }

    /** L opens the advancements and B the buy menu of TACZ, so there YSM wants Alt; a key of the player's own works alone. */
    @Test
    void altIsWantedOnTheDefaultKeyOnly() {
        for (int number : new int[]{InputConstants.KEY_B, InputConstants.KEY_L}) {
            KeyMapping mapping = mapping("key.test.alt." + number, number);
            KeyEvent alone = new KeyEvent(number, 0, 0), alt = new KeyEvent(number, 0, InputConstants.MOD_ALT);
            assertFalse(AltKey.isAsked(1, alone, mapping));
            assertFalse(AltKey.isAsked(1, new KeyEvent(number, 0, InputConstants.MOD_SHIFT), mapping));
            assertTrue(AltKey.isAsked(1, alt, mapping));
            assertFalse(AltKey.isAsked(0, alt, mapping)); // let go
            assertFalse(AltKey.isAsked(2, alt, mapping)); // held
            assertFalse(AltKey.isAsked(1, new KeyEvent(InputConstants.KEY_H, 0, InputConstants.MOD_ALT), mapping));

            mapping.setKey(McClient.keyboard().getOrCreate(InputConstants.KEY_H));
            KeyEvent own = new KeyEvent(InputConstants.KEY_H, 0, 0), ownAlt = new KeyEvent(InputConstants.KEY_H, 0, InputConstants.MOD_ALT);
            assertTrue(AltKey.isAsked(1, own, mapping));
            assertTrue(AltKey.isAsked(1, ownAlt, mapping));
            assertFalse(AltKey.isAsked(1, alt, mapping));
        }
    }

    /** The game counts a press for all mappings on that key before YSM hears of it. */
    @Test
    void withAltTheGameDoesNotSeeThePress() {
        KeyMapping ours = mapping("key.test.ours", InputConstants.KEY_L), advancements = mapping("key.test.advancements", InputConstants.KEY_L), other = mapping("key.test.other.k", InputConstants.KEY_K);
        KeyMapping[] all = {advancements, ours, other};
        KeyMapping.resetMapping();
        KeyEvent alone = new KeyEvent(InputConstants.KEY_L, 0, 0), alt = new KeyEvent(InputConstants.KEY_L, 0, InputConstants.MOD_ALT);
        InputConstants.Key l = McClient.keyboard().getOrCreate(InputConstants.KEY_L);

        KeyMapping.click(l);
        AltKey.keepFromOthers(alone, ours, all);
        assertTrue(advancements.consumeClick());

        KeyMapping.click(l);
        KeyMapping.click(McClient.keyboard().getOrCreate(InputConstants.KEY_K));
        AltKey.keepFromOthers(alt, ours, all);
        assertFalse(advancements.consumeClick());
        assertTrue(other.consumeClick());

        for (KeyMapping mapping : new KeyMapping[]{ours, advancements}) mapping.setKey(McClient.keyboard().getOrCreate(InputConstants.KEY_H)); // the player put both there
        KeyMapping.resetMapping();
        KeyMapping.click(McClient.keyboard().getOrCreate(InputConstants.KEY_H));
        AltKey.keepFromOthers(new KeyEvent(InputConstants.KEY_H, 0, InputConstants.MOD_ALT), ours, all);
        assertTrue(advancements.consumeClick());
    }

    /** N-4: 26.3 counts the mouse buttons from 1, with the right one as 3. */
    @Test
    void theRightButtonTurnsTheFigure() throws Exception {
        List<Integer> set = new ArrayList<>();
        int[] last = {Integer.MIN_VALUE};
        try (InputStream in = KeysTest.class.getResourceAsStream("/com/elfmcys/yesstevemodel/client/gui/ExtraPlayerRenderScreen.class")) {
            for (MethodModel m : ClassFile.of().parse(in.readAllBytes()).methods()) {
                m.code().ifPresent(code -> code.forEach(e -> {
                    if (e instanceof ConstantInstruction c && c.constantValue() instanceof Integer i) {
                        last[0] = i;
                    } else if (e instanceof FieldInstruction f && f.opcode() == Opcode.PUTFIELD && f.name().equalsString("turnButton")) {
                        set.add(last[0]);
                    }
                }));
            }
        }
        assertEquals(List.of(InputConstants.MOUSE_BUTTON_RIGHT, InputConstants.MOUSE_BUTTON_LEFT), set); // the second on Android
    }

    /** N-7: the game does not tell that a key was let go while a screen is open. */
    @Test
    void anOpenScreenLetsAllKeysGo() throws Exception {
        ClassFile file = ClassFile.of();
        Class<?> state = define(file.transformClass(file.parse(bytes("InputStateKey")), ClassTransform.transformingMethodBodies((code, e) -> {
            if (e instanceof InvokeInstruction call && call.name().equalsString("isAvailable")) {
                code.iconst_1();
            } else if (e instanceof InvokeInstruction call && call.name().equalsString("isPlayerReady")) {
                code.ldc("ysm.test.ready").invokestatic(ClassDesc.of("java.lang.Boolean"), "getBoolean", MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)Z"));
            } else {
                code.with(e);
            }
        })));
        Method key = state.getDeclaredMethod("onKeyInput", int.class, int.class), mouse = state.getDeclaredMethod("onMouseInput", int.class, int.class), tick = state.getMethod("tick");
        key.setAccessible(true);
        mouse.setAccessible(true);
        boolean[] keys = (boolean[]) state.getField("keyStates").get(null), buttons = (boolean[]) state.getField("mouseStates").get(null);
        try {
            for (boolean closedBeforeTheTick : new boolean[]{false, true}) {
                System.setProperty("ysm.test.ready", "true");
                key.invoke(null, InputConstants.KEY_W, 1);
                mouse.invoke(null, InputConstants.MOUSE_BUTTON_RIGHT, 1);
                tick.invoke(null);
                assertTrue(keys[87] && buttons[1]);

                System.setProperty("ysm.test.ready", "false");
                if (closedBeforeTheTick) {
                    key.invoke(null, InputConstants.KEY_W, 0);
                } else {
                    tick.invoke(null);
                }
                System.setProperty("ysm.test.ready", "true");
                assertFalse(keys[87] || buttons[1]);
                key.invoke(null, InputConstants.KEY_W, 2); // still held: up until it is pressed again
                assertFalse(keys[87]);
                key.invoke(null, InputConstants.KEY_W, 1);
                assertTrue(keys[87]);
                key.invoke(null, InputConstants.KEY_W, 0);
                assertFalse(keys[87]);
            }
        } finally {
            System.clearProperty("ysm.test.ready");
        }
    }

    /** What ysm.keyboard and ysm.mouse answer: a model asks for the numbers of GLFW, whatever the game uses. */
    @Test
    void aModelSeesTheSameNumberForTheSameKeyInBothGames() throws Exception {
        ClassFile file = ClassFile.of();
        Class<?> state = define(file.transformClass(file.parse(bytes("InputStateKey")), ClassTransform.transformingMethodBodies((code, e) -> {
            if (e instanceof InvokeInstruction call && (call.name().equalsString("isAvailable") || call.name().equalsString("isPlayerReady"))) {
                code.iconst_1(); // as in the game
            } else {
                code.with(e);
            }
        })));
        Map<Integer, Integer> keys = new LinkedHashMap<>();
        keys.put(InputConstants.KEY_W, 87);
        keys.put(InputConstants.KEY_B, 66);
        keys.put(InputConstants.KEY_0, 48);
        keys.put(InputConstants.KEY_5, 53);
        keys.put(InputConstants.KEY_SPACE, 32);
        keys.put(InputConstants.KEY_ESCAPE, 256);
        keys.put(InputConstants.KEY_LEFT, 263);
        keys.put(InputConstants.KEY_F5, 294);
        keys.put(InputConstants.KEY_LSHIFT, 340);
        keys.put(InputConstants.KEY_EQUALS, 61);
        assertOnly(state, "onKeyInput", "keyStates", keys);
        Map<Integer, Integer> buttons = new LinkedHashMap<>();
        buttons.put(InputConstants.MOUSE_BUTTON_LEFT, 0);
        buttons.put(InputConstants.MOUSE_BUTTON_RIGHT, 1);
        buttons.put(InputConstants.MOUSE_BUTTON_MIDDLE, 2);
        buttons.put(InputConstants.MOUSE_BUTTON_4, 3);
        buttons.put(InputConstants.MOUSE_BUTTON_5, 4);
        assertOnly(state, "onMouseInput", "mouseStates", buttons);
    }

    @Test
    void anOldFileGetsTheKeysOfToday() throws Exception {
        if (!GAME_261) {
            assertThrows(ClassNotFoundException.class, () -> Class.forName("com.elfmcys.yesstevemodel.client.input.OldKeyNames")); // 26.3 always had the right numbers
            return;
        }
        List<KeyMapping> all = ours("key.keyboard.28", "key.keyboard.29", "key.keyboard.15", "key.keyboard.5", "key.keyboard.19", "key.keyboard.period", "key.keyboard.0");
        KeyMapping hotbar = read("key.test.hotbar.5", InputConstants.KEY_5, "key.keyboard.5"), other = read("key.test.other", InputConstants.KEY_K, "key.keyboard.28"), zero = read("key.test.zero", InputConstants.KEY_K, "key.keyboard.0");
        all.addAll(List.of(hotbar, other, zero));
        assertTrue(repair(all));
        List<String> today = new ArrayList<>(List.of("key.keyboard.y", "key.keyboard.z", "key.keyboard.l", "key.keyboard.b", "key.keyboard.p", "key.keyboard.equal"));
        for (int i = 0; i <= 7; i++) today.add("key.keyboard.unknown");
        today.addAll(List.of("key.keyboard.5", "key.keyboard.28", "key.keyboard.0")); // not ours
        assertEquals(today, names(all));
        assertTrue(hotbar.matches(new KeyEvent(InputConstants.KEY_5, 0, 0)));
        assertTrue(zero.matches(new KeyEvent(InputConstants.KEY_0, 0, 0)));

        assertFalse(repair(all)); // the second start
        assertEquals(today, names(all));
    }

    @Test
    void whatThePlayerChoseStays() throws Exception {
        if (!GAME_261) {
            return;
        }
        // an old file in which the player had put the menu on K, the lock on nothing and one extra animation on 7
        List<KeyMapping> old = ours("key.keyboard.k", "key.keyboard.29", "key.keyboard.unknown", "key.keyboard.5", "key.keyboard.19", "key.keyboard.period", "key.keyboard.0");
        old.get(8).setKey(InputConstants.getKey("key.keyboard.7"));
        assertTrue(repair(old));
        assertEquals(List.of("key.keyboard.k", "key.keyboard.z", "key.keyboard.unknown", "key.keyboard.b", "key.keyboard.p", "key.keyboard.equal", "key.keyboard.unknown", "key.keyboard.unknown", "key.keyboard.7"), names(old).subList(0, 9));

        // a file of today: 5, the full stop and 0 are real keys, and here the player wants them
        List<KeyMapping> own = ours("key.keyboard.y", "key.keyboard.z", "key.keyboard.l", "key.keyboard.5", "key.keyboard.p", "key.keyboard.period", "key.keyboard.unknown");
        own.get(6).setKey(InputConstants.getKey("key.keyboard.0"));
        List<String> before = names(own);
        assertFalse(repair(own));
        assertEquals(before, names(own));

        // every key but those three was changed in an old file: still an old file
        List<KeyMapping> changed = ours("key.keyboard.k", "key.keyboard.j", "key.keyboard.h", "key.keyboard.5", "key.keyboard.g", "key.keyboard.period", "key.keyboard.0");
        assertTrue(repair(changed));
        assertEquals(List.of("key.keyboard.k", "key.keyboard.j", "key.keyboard.h", "key.keyboard.b", "key.keyboard.g", "key.keyboard.equal", "key.keyboard.unknown"), names(changed).subList(0, 7));
    }

    /** our mappings with the defaults of today, after a file with these names was read: menu, wheel, lock, debug, display, join, and the last one eight times */
    private static List<KeyMapping> ours(String... saved) {
        String[] names = {"player_model", "animation_roulette", "lock_roulette", "debug_animation", "open_extra_player_render", "join_animation"};
        int[] today = {InputConstants.KEY_Y, InputConstants.KEY_Z, InputConstants.KEY_L, InputConstants.KEY_B, InputConstants.KEY_P, InputConstants.KEY_EQUALS};
        List<KeyMapping> all = new ArrayList<>();
        for (int i = 0; i < names.length; i++) all.add(read("key.yes_steve_model." + names[i] + ".desc", today[i], saved[i]));
        for (int i = 0; i <= 7; i++) all.add(read("key.yes_steve_model.extra_animation." + i + ".desc", InputConstants.UNKNOWN.getValue(), saved[6]));
        return all;
    }

    private static KeyMapping mapping(String name, int number) {
        return new KeyMapping(name, McClient.keyboard(), number, KeyMapping.Category.MISC);
    }

    private static KeyMapping read(String name, int number, String saved) {
        KeyMapping mapping = mapping(name, number);
        mapping.setKey(InputConstants.getKey(saved));
        return mapping;
    }

    private static List<String> names(List<KeyMapping> all) {
        return all.stream().map(KeyMapping::saveString).toList();
    }

    private static boolean repair(List<KeyMapping> all) throws Exception {
        return (boolean) Class.forName("com.elfmcys.yesstevemodel.client.input.OldKeyNames").getMethod("repair", KeyMapping[].class).invoke(null, (Object) all.toArray(new KeyMapping[0]));
    }

    /** each of these pressed alone sets its own number and no other, and letting it go clears it */
    private static void assertOnly(Class<?> state, String method, String field, Map<Integer, Integer> expected) throws Exception {
        Method input = state.getDeclaredMethod(method, int.class, int.class);
        input.setAccessible(true);
        boolean[] pressed = (boolean[]) state.getField(field).get(null);
        for (Map.Entry<Integer, Integer> e : expected.entrySet()) {
            input.invoke(null, e.getKey(), 1);
            List<Integer> down = new ArrayList<>();
            for (int i = 0; i < pressed.length; i++) if (pressed[i]) down.add(i);
            assertEquals(List.of(e.getValue()), down, method + " " + e.getKey());
            input.invoke(null, e.getKey(), 0);
            assertFalse(pressed[e.getValue()]);
        }
    }

    /** the key number that each new key mapping gets in that method */
    private static List<Integer> numbers(String type, String method) throws Exception {
        List<Integer> found = new ArrayList<>();
        int[] last = {Integer.MIN_VALUE};
        for (MethodModel m : ClassFile.of().parse(bytes(type)).methods()) {
            if (m.methodName().equalsString(method)) {
                m.code().orElseThrow().forEach(e -> {
                    if (e instanceof ConstantInstruction c && c.constantValue() instanceof Integer i) {
                        last[0] = i;
                    } else if (e instanceof InvokeInstruction call && call.name().stringValue().startsWith("createInGame")) {
                        found.add(last[0]);
                    }
                });
            }
        }
        return found;
    }

    private static byte[] bytes(String type) throws Exception {
        try (InputStream in = KeysTest.class.getResourceAsStream(INPUT + type + ".class")) {
            return in.readAllBytes();
        }
    }

    private static Class<?> define(byte[] changed) throws Exception {
        return MethodHandles.lookup().defineHiddenClass(changed, true).lookupClass();
    }
}
