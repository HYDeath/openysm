package rip.ysm.folia;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientPacketsTest {

    private static final int ME = 1234;

    private static byte[] molang(String expression, int entityId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(17);
        OpenYSMFoliaBridgePlugin.writeUtf(out, expression);
        OpenYSMFoliaBridgePlugin.writeVarInt(out, entityId);
        return out.toByteArray();
    }

    private static byte[] feedback(int entityId, int count, Object... values) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(15);
        out.writeBytes(ByteBuffer.allocate(4).putInt(77).array());
        OpenYSMFoliaBridgePlugin.writeVarInt(out, entityId);
        out.write(count);
        for (int i = 0; i < values.length; i += 2) {
            OpenYSMFoliaBridgePlugin.writeUtf(out, (String) values[i]);
            out.writeBytes(ByteBuffer.allocate(4).putFloat((Float) values[i + 1]).array());
        }
        return out.toByteArray();
    }

    private static byte[] sync(int count, int floats) {
        byte[] data = new byte[2 + floats * 4];
        data[1] = (byte) count;
        return data;
    }

    @Test
    void scriptsForTheOwnPlayerPass() {
        assertEquals("v.hat=1;", ClientPackets.executeMolang(molang("v.hat=1;", ME), ME));
        assertNotNull(ClientPackets.executeMolang(molang("a".repeat(512), ME), ME));
    }

    @Test
    void scriptsForSomebodyElseAreRefused() {
        assertNull(ClientPackets.executeMolang(molang("v.hat=1;", ME + 1), ME));
        assertNull(ClientPackets.executeMolang(molang("v.hat=1;", 0), ME));
        assertNull(ClientPackets.executeMolang(molang("v.hat=1;", -1), ME));
    }

    @Test
    void longEmptyAndBrokenScriptsAreRefused() {
        assertNull(ClientPackets.executeMolang(molang("a".repeat(513), ME), ME));
        assertNull(ClientPackets.executeMolang(molang(" ", ME), ME));
        assertNull(ClientPackets.executeMolang(new byte[]{17}, ME));
        assertNull(ClientPackets.executeMolang(new byte[]{17, 100, 'v'}, ME));
    }

    @Test
    void settingsAreOnlyTakenForTheOwnPlayer() {
        ClientPackets.Feedback mine = ClientPackets.completeFeedback(feedback(ME, 2, "size", 1.5f, "hat", 0f), ME);
        assertEquals(77, mine.modelHashId());
        assertEquals(1.5f, mine.values().get("size"));
        assertEquals(2, mine.values().size());
        assertNull(ClientPackets.completeFeedback(feedback(ME + 1, 1, "size", 1.5f), ME));
        assertNull(ClientPackets.completeFeedback(feedback(ME, 65, "size", 1.5f), ME));
        assertNull(ClientPackets.completeFeedback(feedback(ME, 1, "x".repeat(65), 1f), ME));
        assertNull(ClientPackets.completeFeedback(feedback(ME, 1, "size", Float.NaN), ME));
        assertEquals(1, ClientPackets.completeFeedback(feedback(ME, 40, "size", 1.5f), ME).values().size());
    }

    @Test
    void syncNumbersNeedARightCount() {
        assertArrayEquals(new byte[]{2, 0, 0, 0, 0, 0, 0, 0, 0}, ClientPackets.animationExpression(sync(2, 2)));
        assertNotNull(ClientPackets.animationExpression(sync(0, 0)));
        assertNotNull(ClientPackets.animationExpression(sync(16, 16)));
        assertNull(ClientPackets.animationExpression(sync(-5, 0)));
        assertNull(ClientPackets.animationExpression(sync(3, 2)));
        assertNull(ClientPackets.animationExpression(sync(17, 17)));
        assertNull(ClientPackets.animationExpression(new byte[]{16}));
    }

    @Test
    void refusedScriptsAreNotStored() {
        PersistedPlayerState state = new PersistedPlayerState();
        state.addExpression("a".repeat(513));
        state.addExpression("");
        state.addExpression(null);
        for (int i = 0; i < 200; i++) {
            state.addExpression("v.x" + i + "=1;");
        }
        assertEquals(128, state.expressions().size());
        assertEquals("v.x199=1;", state.expressions().get(127));
        for (int i = 0; i < 500; i++) {
            state.putMolangVar("v" + i, i);
        }
        assertEquals(256, state.molangVars().size());
    }
}
