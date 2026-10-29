package com.elfmcys.yesstevemodel.client.event;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalPlayerBodyPolicyTest {

    @Test
    void vanillaEyeCameraDoesNotDrawABodyUntilSomethingSubmitsOne() {
        assertTrue(LocalPlayerBodyPolicy.eyeLocked(true, true, false, false, 0.0D));
        assertEquals(LocalPlayerBodyPolicy.Body.VANILLA_FIRST_PERSON,
                LocalPlayerBodyPolicy.choose(true, false, true, false));
    }

    @Test
    void eyeCameraBodySubmitHidesTheHead() {
        assertEquals(LocalPlayerBodyPolicy.Body.YSM_HIDE_HEAD,
                LocalPlayerBodyPolicy.choose(true, false, true, true));
    }

    @Test
    void cameraLeavingTheEyesDrawsTheFullModel() {
        assertFalse(LocalPlayerBodyPolicy.eyeLocked(true, true, false, false, 1.0D));
        assertFalse(LocalPlayerBodyPolicy.eyeLocked(true, true, true, false, 0.0D));
        assertFalse(LocalPlayerBodyPolicy.eyeLocked(true, false, false, false, 0.0D));
        assertFalse(LocalPlayerBodyPolicy.eyeLocked(false, true, true, false, 4.0D));
        assertFalse(LocalPlayerBodyPolicy.eyeLocked(true, true, false, true, 0.0D));
        assertEquals(LocalPlayerBodyPolicy.Body.YSM,
                LocalPlayerBodyPolicy.choose(true, false, false, true));
    }

    @Test
    void viewBobInsideTheHeadStaysEyeLocked() {
        double bob = 0.15D * 0.15D;
        assertTrue(bob < LocalPlayerBodyPolicy.EYE_LOCK_RADIUS_SQR);
        assertTrue(LocalPlayerBodyPolicy.eyeLocked(true, true, false, false, bob));
    }

    @Test
    void otherPlayersAndPreviewsStayFullModels() {
        assertEquals(LocalPlayerBodyPolicy.Body.YSM,
                LocalPlayerBodyPolicy.choose(false, false, true, true));
        assertEquals(LocalPlayerBodyPolicy.Body.YSM,
                LocalPlayerBodyPolicy.choose(true, true, true, true));
    }
}
