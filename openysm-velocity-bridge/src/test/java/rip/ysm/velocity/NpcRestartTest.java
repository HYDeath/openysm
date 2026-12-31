package rip.ysm.velocity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P6: after a restart of the backend its entity ids belong to others; nobody may be shown as an NPC from before. */
class NpcRestartTest {

    private static final String NPC_MODEL = "npc/guard";
    private BridgeHarness harness;
    private BridgeHarness.FakeServer lobby;
    @TempDir
    private Path dir;

    @BeforeEach
    void start() throws Exception {
        BridgeHarness.installTestModel(dir);
        harness = new BridgeHarness(BridgeHarness.bridgeLoader(), dir, "lobby");
        harness.awaitModels();
        lobby = harness.servers.get("lobby");
    }

    @AfterEach
    void stop() {
        harness.shutdown();
        assertEquals(List.of(), harness.counters.taskErrors);
    }

    /** @param start null: a companion from before 2026-12-29 */
    private static byte[] hello(UUID start) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, BridgeProtocol.M2P_HELLO);
        YsmWire.writeVarInt(out, BridgeProtocol.COMPANION_PROTO_VERSION);
        YsmWire.writeUtf(out, "Folia");
        if (start != null) {
            java.nio.ByteBuffer id = java.nio.ByteBuffer.allocate(16).putLong(start.getMostSignificantBits()).putLong(start.getLeastSignificantBits());
            out.writeBytes(id.array());
        }
        return out.toByteArray();
    }

    private static byte[] npcState(int entityId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, BridgeProtocol.M2P_NPC_STATE);
        YsmWire.writeVarInt(out, entityId);
        for (String text : List.of("Guard", NPC_MODEL, "default", "", "")) {
            YsmWire.writeUtf(out, text);
        }
        return out.toByteArray();
    }

    private BridgeHarness.FakePlayer join(int index, UUID start) {
        BridgeHarness.FakePlayer player = harness.join(index, "lobby", false);
        harness.advance(1_000L);
        harness.companionSays(lobby, player, hello(start));
        harness.companionSays(lobby, player, BridgeHarness.entityIdPayload(player));
        return player;
    }

    private long timesShown(BridgeHarness.FakePlayer viewer, int entityId) {
        return harness.counters.perPlayer.getOrDefault(viewer.id, List.of()).stream()
                .filter(packet -> packet.entityId() == entityId && packet.model().startsWith(NPC_MODEL + ":")).count();
    }

    @Test
    void theNpcsOfTheLastStartAreForgotten() {
        UUID first = UUID.randomUUID();
        BridgeHarness.FakePlayer early = join(1, first);
        harness.companionSays(lobby, early, npcState(5_000));
        harness.advance(5_000L);
        BridgeHarness.FakePlayer second = join(2, first); // the same start: everything stays
        harness.advance(5_000L);
        assertTrue(timesShown(second, 5_000) > 0);
        harness.disconnect(early);
        harness.disconnect(second);
        harness.advance(1_000L);
        BridgeHarness.FakePlayer late = join(3, UUID.randomUUID());
        harness.advance(10_000L);
        assertEquals(0, timesShown(late, 5_000));
    }

    @Test
    void anOlderCompanionWorksAsBefore() {
        BridgeHarness.FakePlayer early = join(1, null);
        harness.companionSays(lobby, early, npcState(5_000));
        harness.advance(5_000L);
        BridgeHarness.FakePlayer second = join(2, null);
        harness.advance(5_000L);
        assertTrue(timesShown(second, 5_000) > 0);
    }
}
