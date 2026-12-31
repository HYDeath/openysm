package com.elfmcys.yesstevemodel.client.gui;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/** The cards of one page, and not those of the page after it. */
class ModelPagesTest {

    private static final List<String> MODELS = IntStream.range(0, 22).mapToObj(i -> "m" + i).toList();

    @Test
    void tenCardsAndNoMore() {
        assertEquals(MODELS.subList(0, 10), ModelPages.cards(MODELS, 0, 0));
        assertEquals(MODELS.subList(10, 20), ModelPages.cards(MODELS, 0, 1));
        assertEquals(MODELS.subList(20, 22), ModelPages.cards(MODELS, 0, 2));
    }

    @Test
    void foldersTakeTheirPlaceFirst() {
        assertEquals(MODELS.subList(0, 7), ModelPages.cards(MODELS, 3, 0));
        assertEquals(MODELS.subList(7, 17), ModelPages.cards(MODELS, 3, 1));
        assertEquals(List.of(), ModelPages.cards(MODELS, 12, 0));
        assertEquals(MODELS.subList(0, 8), ModelPages.cards(MODELS, 12, 1));
    }

    @Test
    void aPageThatIsNotThereIsEmpty() {
        assertEquals(List.of(), ModelPages.cards(MODELS, 0, 5));
        assertEquals(List.of(), ModelPages.cards(List.of(), 0, 0));
    }
}
