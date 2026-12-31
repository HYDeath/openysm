package rip.ysm.velocity;

import com.velocitypowered.api.event.connection.DisconnectEvent.LoginStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Velocity reports the end of a connection by the player's id. It may be another connection of theirs than the one that plays. */
class LoginOrderTest {

    private static final String TEAM = "misc/4_default_controllers";
    private static final String OWN = "misc/1_alex:tartaric_acid";
    private BridgeHarness harness;

    @BeforeEach
    void start(@TempDir Path dir) throws Exception {
        BridgeHarness.writePersistedStates(dir, IntStream.range(0, 3).mapToObj(BridgeHarness::idOf).toList());
        BridgeHarness.installTestModel(dir);
        harness = new BridgeHarness(BridgeHarness.bridgeLoader(), dir, "arena", "lobby");
        harness.clientsDownloadModels = true;
        harness.awaitModels();
    }

    @AfterEach
    void stop() {
        harness.shutdown();
        assertEquals(List.of(), harness.counters.taskErrors);
    }

    private void pass(long virtualMillis) throws InterruptedException {
        for (long t = 0; t < virtualMillis; t += 50L) {
            harness.advance(50L);
            Thread.sleep(3L);
        }
    }

    private String worn(BridgeHarness.FakePlayer viewer, BridgeHarness.FakePlayer player) {
        return harness.counters.perPlayer.getOrDefault(viewer.id, List.of()).stream()
                .filter(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && r.entityId() == player.entityId).map(BridgeHarness.Received::model).reduce((x, y) -> y).orElse(null);
    }

    private int scripts(BridgeHarness.FakePlayer viewer, BridgeHarness.FakePlayer source, String script) {
        return (int) harness.scripts(viewer, source).stream().filter(r -> r.script().equals(script)).count();
    }

    private void assertWorks(BridgeHarness.FakePlayer player, BridgeHarness.FakePlayer other, String mark) throws InterruptedException {
        harness.clientSends(player, BridgeHarness.script(player, "v." + mark + "=1"));
        harness.clientSends(other, BridgeHarness.script(other, "v." + mark + "=2"));
        pass(200L);
        assertEquals(1, scripts(other, player, "v." + mark + "=1"), "the other one does not see what the player does");
        assertEquals(1, scripts(player, other, "v." + mark + "=2"), "the player does not see what the other one does");
    }

    @Test
    void aRefusedSecondLoginChangesNothing() throws Exception {
        BridgeHarness.FakePlayer player = harness.join(1, "arena");
        BridgeHarness.FakePlayer other = harness.join(2, "arena");
        pass(18_000L);
        harness.companionSays(player.server, player, BridgeHarness.force(player, TEAM, "blue"));
        pass(200L);
        assertWorks(player, other, "before");

        harness.disconnect(harness.connect(1), LoginStatus.CONFLICTING_LOGIN);
        assertWorks(player, other, "after");
        harness.companionSays(player.server, player, BridgeHarness.entityIdPayload(player)); // the companion repeats it now and then
        harness.companionSays(player.server, player, BridgeHarness.clearForce(player));
        pass(200L);
        assertEquals(OWN, worn(other, player));
        assertEquals(OWN, worn(player, player));
    }

    /** The player's game crashed in a match, and they are back at once, in the lobby. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aNewLoginRightAfterTheOldOne(boolean endReportedFirst) throws Exception {
        BridgeHarness.FakePlayer other = harness.join(2, "lobby");
        BridgeHarness.FakePlayer old = harness.join(1, "arena");
        pass(18_000L);
        harness.companionSays(old.server, old, BridgeHarness.force(old, TEAM, "blue"));
        pass(200L);

        if (endReportedFirst) {
            harness.disconnect(old);
        }
        old.server.players.remove(old);
        BridgeHarness.FakePlayer player = harness.join(1, "lobby");
        if (!endReportedFirst) {
            pass(100L);
            harness.disconnect(old);
        }
        pass(18_000L);
        assertTrue(player.syncedAt > 0L, "no models for the new connection");
        assertEquals(OWN, worn(other, player));
        assertEquals(OWN, worn(player, player));
        assertWorks(player, other, "again");
        harness.disconnect(player);
        assertTrue(((java.util.Map<?, ?>) harness.field("entityIds")).keySet().stream().noneMatch(player.id::equals), "nothing is left of a player who quit");
    }
}
