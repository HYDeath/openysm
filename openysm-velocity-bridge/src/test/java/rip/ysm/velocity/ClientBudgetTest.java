package rip.ysm.velocity;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientBudgetTest {

    private long now;
    private final ClientBudget budget = new ClientBudget(() -> now);
    private final List<String> sent = new ArrayList<>();
    private long sentBytes;

    private void relay(byte[] payload, boolean toSelf) {
        String text = new String(payload, StandardCharsets.UTF_8);
        sent.add(text.strip());
        sentBytes += payload.length * 100L;
    }

    private static byte[] packet(String text, int length) {
        return (text + " ".repeat(length - text.length())).getBytes(StandardCharsets.UTF_8);
    }

    private int passed(int packet, int length, int perSecond, int seconds) {
        int passed = 0;
        for (int i = 0; i < perSecond * seconds; i++) {
            now += 1_000_000_000L / perSecond;
            passed += budget.allows(packet, length) ? 1 : 0;
        }
        return passed;
    }

    @Test
    void whatARealClientSendsAlwaysPasses() {
        assertEquals(240 * 20, passed(17, 341, 240, 20)); // a slider at 240 frames a second
        assertEquals(20 * 20, passed(15, 250, 20, 20));
        assertEquals(550 * 20, passed(77, 6, 550, 20)); // a fast download
        assertEquals(20 * 20, passed(7, 30, 20, 20));
        assertEquals(2, passed(2, 300, 2, 1));
        assertEquals(40 * 20, passed(72, 30_020, 40, 20));
        assertTrue(passed(29, 60, 1_000, 1) >= 199); // the NPC editor saves many at once
    }

    @Test
    void aFloodIsCutOff() {
        for (int packet : new int[]{5, 7, 18, 23, 24, 26, 29}) {
            now += 10_000_000_000L;
            int passed = passed(packet, 30, 1_000, 10);
            assertTrue(passed >= 1_190 && passed <= 1_201, packet + " passed " + passed);
        }
        assertTrue(passed(17, 30, 10_000, 10) <= 12_001);
        assertTrue(passed(2, 32_000, 1_000, 10) <= 41);
        assertTrue(passed(52, 30, 1_000, 10) <= 121);
        assertFalse(budget.allows(26, 32_000));
        now += 10_000_000_000L;
        assertFalse(budget.allows(75, 32_000));
    }

    /** 144 frames a second with ysm.sync in each, 100 players online, and somebody uses the wheel. */
    @Test
    void syncsLeaveTheWheelAlone() {
        int lost = 0;
        for (int frame = 1; frame <= 144 * 60; frame++) {
            now += 1_000_000_000L / 144;
            if (budget.allows(18, 66)) {
                budget.allowsSyncRelay(70, 100);
            }
            if (frame % 100 == 0 && !(budget.allows(7, 20) && budget.allowsRelay(40, 100))) {
                lost++;
            }
        }
        assertEquals(0, lost);
    }

    /** One player drags a slider before 100 others: too much for the budget, so some values are skipped, but never the last one. */
    @Test
    void theNewestValueOfEachSettingArrives() {
        boolean planned = false;
        long plannedAt = 0L;
        int frames = 240 * 30;
        for (int frame = 1; frame <= frames; frame++) {
            now += 1_000_000_000L / 240;
            String name = frame % 2 == 0 ? "v.a" : "v.b";
            if (budget.setting(name, packet(name + "=" + frame, 341), 100, false, this::relay)) {
                planned = true;
                plannedAt = now;
            }
            if (planned && now - plannedAt >= ClientBudget.LATER_MILLIS * 1_000_000L) {
                planned = budget.sendWaiting(this::relay);
                plannedAt = now;
            }
        }
        for (int i = 0; planned && i < 100; i++) {
            now += ClientBudget.LATER_MILLIS * 1_000_000L;
            planned = budget.sendWaiting(this::relay);
        }
        assertFalse(planned);
        assertEquals("v.a=" + frames, sent.stream().filter(value -> value.startsWith("v.a")).reduce((one, other) -> other).orElseThrow());
        assertEquals("v.b=" + (frames - 1), sent.stream().filter(value -> value.startsWith("v.b")).reduce((one, other) -> other).orElseThrow());
        assertTrue(sent.size() > 500, sent.size() + " of " + frames);
        assertTrue(sentBytes <= 3L * 1024 * 1024 + 31L * 768 * 1024, sentBytes + " bytes");
        int last = 0;
        for (String value : sent) {
            int frame = Integer.parseInt(value.substring(value.indexOf('=') + 1));
            assertTrue(frame > last || frame == last + 1 || last - frame == 1, last + " then " + frame);
            last = Math.max(last, frame);
        }
    }

    @Test
    void whenNobodySendsTheWaitingOnesTheNextSettingAsksAgain() {
        while (!budget.setting("v.a", packet("v.a=1", 1_600), 100, false, this::relay)) {
            assertTrue(sent.size() < 1_000);
        }
        assertFalse(budget.setting("v.a", packet("v.a=2", 1_600), 100, false, this::relay));
        now += 3_000_000_000L; // the call that was planned is gone with its server
        assertTrue(budget.setting("v.a", packet("v.a=3", 1_600), 100, false, this::relay));
        budget.forgetWaiting();
        int before = sent.size();
        assertFalse(budget.sendWaiting(this::relay));
        assertEquals(before, sent.size());
    }

    @Test
    void aSettingIsKnownByItsVariable() {
        assertEquals("v.size", ClientBudget.settingOf("v.size = 0.5;"));
        assertEquals("v.size", ClientBudget.settingOf("v.size=-1.5E-4"));
        assertEquals("v.a=1;v.b=2", ClientBudget.settingOf("v.a=1;v.b=2"));
        assertEquals("v.a=!v.a", ClientBudget.settingOf("v.a=!v.a"));
    }

    /** It runs on the thread of the connection, before anything is limited by what it costs. */
    @Test
    void aTextThatNearlyFitsIsReadQuickly() {
        String[] scripts = {"v.a=1" + " ".repeat(8_000) + "x", "v.a=" + "1".repeat(8_000) + "x", "v." + "a".repeat(8_000) + " ".repeat(8_000) + "x"};
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(3), () -> {
            PersistedState state = new PersistedState();
            for (int i = 0; i < 100; i++) {
                for (String script : scripts) {
                    assertEquals(script, ClientBudget.settingOf(script));
                    state.addExpression(script.replace(" ".repeat(8_000), " ".repeat(500)).replace("1".repeat(8_000), "1".repeat(500)));
                }
            }
        });
    }

    /** An empty packet is not free: with 100 players, 1,000 of them a second are 100,000 packets. */
    @Test
    void manySmallSettingsHaveALimitToo() {
        for (int i = 0; i < 10_000; i++) {
            now += 1_000_000L;
            budget.setting("v.x" + i, packet("a", 20), 100, false, this::relay);
            if (i % 100 == 99) {
                budget.sendWaiting(this::relay);
            }
        }
        assertTrue(sent.size() * 100L * 80 <= 3L * 1024 * 1024 + 11L * 768 * 1024, sent.size() + " packets to 100 players in 10 s");
    }

    @Test
    void aLongSettingOfAnNpcPasses() {
        assertTrue(budget.allows(29, 1 + 3 * 4_096 + 600));
        assertFalse(budget.allows(29, 17_000));
    }
}
