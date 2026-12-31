package com.elfmcys.yesstevemodel.network.message;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** CanSwitchModel=false: who tries it gets one line about it, not one for every click. */
class SwitchNotAllowedTest {

    @Test
    void oneLineInFiveSecondsForEachPlayer() {
        Map<String, Long> told = new HashMap<>();
        long start = -3_000_000_000L; // the clock of the machine may begin below zero
        assertTrue(C2SRequestSwitchModelPacket.tellNow(told, "a", start));
        assertFalse(C2SRequestSwitchModelPacket.tellNow(told, "a", start + 1));
        assertFalse(C2SRequestSwitchModelPacket.tellNow(told, "a", start + C2SRequestSwitchModelPacket.TELL_AGAIN_NANOS - 1));
        assertTrue(C2SRequestSwitchModelPacket.tellNow(told, "b", start + 1));
        assertTrue(C2SRequestSwitchModelPacket.tellNow(told, "a", start + C2SRequestSwitchModelPacket.TELL_AGAIN_NANOS));
        assertFalse(C2SRequestSwitchModelPacket.tellNow(told, "a", start + C2SRequestSwitchModelPacket.TELL_AGAIN_NANOS + 1));
    }
}
