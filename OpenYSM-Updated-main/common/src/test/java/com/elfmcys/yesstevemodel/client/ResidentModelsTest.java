package com.elfmcys.yesstevemodel.client;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** C5: more models than the cap, all of them needed, is no reason to do anything. */
class ResidentModelsTest {

    private static Set<String> models(int from, int to) {
        Set<String> set = new LinkedHashSet<>();
        for (int i = from; i < to; i++) set.add("m" + i);
        return set;
    }

    @Test
    void nothingGoesWhileAllAreNeeded() {
        assertEquals(List.of(), ClientModelManager.surplusModels(models(0, 16), 8, models(0, 16)));
        assertEquals(List.of(), ClientModelManager.surplusModels(models(0, 8), 8, Set.of()));
    }

    @Test
    void whatIsNotNeededGoesAndNoMore() {
        assertEquals(models(12, 16), Set.copyOf(ClientModelManager.surplusModels(models(0, 16), 8, models(0, 12))));
        assertEquals(8, ClientModelManager.surplusModels(models(0, 16), 8, Set.of()).size());
    }
}
