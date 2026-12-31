package com.elfmcys.yesstevemodel.capability;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** C13: the list is saved with the player, and the client names what goes in. */
class StarModelsLimitTest {

    @Test
    void madeUpNamesDoNotFillTheSave() {
        StarModelsCapability stars = new StarModelsCapability();
        stars.addModel("x".repeat(30_000));
        assertEquals(0, stars.getStarModels().size());
        for (int i = 0; i < 100_000; i++) stars.addModel("m" + i);
        assertEquals(2000, stars.getStarModels().size());
        stars.removeModel("m0");
        stars.addModel("real");
        assertTrue(stars.containsModel("real"));
    }
}
