package com.elfmcys.yesstevemodel.event;

import com.google.common.cache.Cache;
import net.minecraft.world.entity.Entity;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** C6: scripts wait for a player who is not here yet, and never at the cost of the model. R10: nothing waits longer than the server it is from. */
class WaitingPacketsTest {

    @SuppressWarnings("unchecked")
    private static List<Consumer<Entity>> waiting(int id) throws Exception {
        var field = EntityJoinCallbackEvent.class.getDeclaredField("callbackCache"); // TACZ reads it by this name
        field.setAccessible(true);
        return ((Cache<Integer, List<Consumer<Entity>>>) field.get(null)).getIfPresent(id);
    }

    @Test
    void manyScriptsDoNotPushTheModelOut() throws Exception {
        List<String> ran = new ArrayList<>();
        var add = EntityJoinCallbackEvent.class.getDeclaredMethod("addToCallbackList", int.class, Consumer.class);
        add.setAccessible(true);
        var script = Class.forName(EntityJoinCallbackEvent.class.getName() + "$Script").getDeclaredConstructor(Consumer.class);
        script.setAccessible(true);
        add.invoke(null, 7, (Consumer<Entity>) entity -> ran.add("model"));
        for (int i = 0; i < 400; i++) {
            int n = i;
            add.invoke(null, 7, script.newInstance((Consumer<Entity>) entity -> ran.add("script " + n)));
        }
        waiting(7).forEach(action -> action.accept(null));
        assertEquals("model", ran.get(0));
        assertEquals("script 399", ran.get(ran.size() - 1));
        assertEquals(65, ran.size());
    }

    private static void waitFor(int id, Consumer<Entity> action) throws Exception {
        var add = EntityJoinCallbackEvent.class.getDeclaredMethod("addToCallbackList", int.class, Consumer.class);
        add.setAccessible(true);
        add.invoke(null, id, action);
    }

    /** R10: id 40 on arena is somebody else than id 40 in the lobby. */
    @Test
    void whatWaitedForTheServerBeforeReachesNobodyOnTheNextOne() throws Exception {
        List<String> ran = new ArrayList<>();
        waitFor(40, entity -> ran.add("model of the server before"));
        assertEquals(1, waiting(40).size()); // without the change of the server it would be applied to the first entity 40
        EntityJoinCallbackEvent.forgetWaiting();
        assertNull(waiting(40));

        waitFor(40, entity -> ran.add("model of the new server")); // the packet comes before its entity here as well
        waiting(40).forEach(action -> action.accept(null));
        assertEquals(List.of("model of the new server"), ran);
    }

    /** The place where the waiting packets are dropped is passed on a move by a proxy and on leaving, and before the game talks to the next server. */
    @Test
    void theGameGivesUpTheLevelOnEveryWayOffAServer() throws Exception {
        String listener = "net/minecraft/client/multiplayer/ClientPacketListener", game = "net/minecraft/client/Minecraft";
        List<String> move = calls(listener, "handleConfigurationStart", null);
        int given = move.indexOf(game + ".clearClientLevel"), next = move.indexOf("net/minecraft/network/Connection.setupInboundProtocol");
        assertTrue(given >= 0 && given < next, move.toString());
        assertTrue(calls(game, "clearClientLevel", null).contains(listener + ".clearLevel"));
        assertTrue(calls(game, "disconnect", "(Lnet/minecraft/client/gui/screens/Screen;ZZ)V").contains(listener + ".close"));
        assertTrue(calls(listener, "close", null).contains(listener + ".clearLevel"));
        try (InputStream in = WaitingPacketsTest.class.getResourceAsStream("/yes_steve_model.mixins.json")) {
            assertTrue(new String(in.readAllBytes()).contains("\"client.ClientPacketListenerMixin\""));
        }
    }

    private static List<String> calls(String owner, String method, String descriptor) throws Exception {
        List<String> found = new ArrayList<>();
        try (InputStream in = WaitingPacketsTest.class.getResourceAsStream("/" + owner + ".class")) {
            for (var m : ClassFile.of().parse(in.readAllBytes()).methods()) {
                if (m.methodName().equalsString(method) && (descriptor == null || m.methodType().equalsString(descriptor))) {
                    m.code().orElseThrow().forEach(e -> {
                        if (e instanceof InvokeInstruction call) {
                            found.add(call.owner().asInternalName() + "." + call.name().stringValue());
                        }
                    });
                }
            }
        }
        return found;
    }
}
