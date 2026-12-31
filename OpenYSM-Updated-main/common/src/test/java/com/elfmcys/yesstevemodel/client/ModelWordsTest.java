package com.elfmcys.yesstevemodel.client;

import com.elfmcys.yesstevemodel.resource.ModelWordsBytes;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Row B1: the search for the name that a card shows found only the models that were loaded at that moment. */
class ModelWordsTest {

    private static ModelWords wedding() throws Exception {
        return ModelWords.read(ModelWordsBytes.of("Wedding Fox", "drinks", "Someone", Map.of(
                "zh_cn", Map.of("metadata.name", "花嫁酒狐", "metadata.tips", "一只爱喝葡萄酒的狐狼", "metadata.authors.0.name", "某人", "properties.extra_animation.0", "卖萌"),
                "en_us", Map.of("metadata.name", "Bride"))));
    }

    @Test
    void theShownNameIsFoundInTheLanguageOfThePlayer() throws Exception {
        ModelWords words = wedding();
        assertEquals("花嫁酒狐", words.name("zh_cn"));
        assertTrue(words.matches("花嫁", "zh_cn"));
        assertTrue(words.matches("葡萄酒", "zh_cn"));
        assertTrue(words.matches("某人", "zh_cn"));
        assertFalse(words.matches("bride", "zh_cn"));
        assertFalse(words.matches("卖萌", "zh_cn"), "only what the page searches in with a loaded model");
        assertTrue(words.matches("bride", "de_de"), "a language that the model does not have: English");
        assertTrue(words.matches("someone", "de_de"));
    }

    @Test
    void anAuthorIsNotFoundByTheNameOfTheModel() throws Exception {
        assertTrue(wedding().matchesAuthor("某人", "zh_cn"));
        assertFalse(wedding().matchesAuthor("花嫁", "zh_cn"));
    }

    @Test
    void aModelWithoutLanguagesHasItsOwnName() throws Exception {
        ModelWords words = ModelWords.read(ModelWordsBytes.of("酒狐", "", "A", Map.of()));
        assertEquals("酒狐", words.name("zh_cn"));
        assertTrue(words.matches("酒", "en_us"));
        assertFalse(words.matches("花嫁", "en_us"));
    }
}
