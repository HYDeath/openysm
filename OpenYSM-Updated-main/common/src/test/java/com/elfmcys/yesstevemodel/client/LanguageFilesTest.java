package com.elfmcys.yesstevemodel.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** A key that one of the three is missing is shown in English there, and a missing %s drops a name or a number. */
class LanguageFilesTest {
    private static final Pattern VALUE = Pattern.compile("%(\\d+\\$)?s");

    private static JsonObject read(String language) throws Exception {
        try (var in = LanguageFilesTest.class.getResourceAsStream("/assets/yes_steve_model/lang/" + language + ".json")) {
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    @Test
    void englishAndBothKindsOfChineseSayTheSame() throws Exception {
        JsonObject english = read("en_us");
        for (String language : List.of("zh_cn", "zh_tw")) {
            JsonObject other = read(language);
            assertEquals(new TreeSet<>(english.keySet()), new TreeSet<>(other.keySet()), language);
            List<String> different = new ArrayList<>();
            for (String key : english.keySet()) {
                if (VALUE.matcher(english.get(key).getAsString()).results().count() != VALUE.matcher(other.get(key).getAsString()).results().count()) {
                    different.add(key);
                }
            }
            assertEquals(List.of(), different, language);
        }
    }

    /** The modern wheel needs the modern settings page: the hint has to name that option as it stands on the page. */
    @Test
    void theHintOfTheWheelNamesTheOtherOption() throws Exception {
        String option = "gui.yes_steve_model.config.roulette_";
        for (String language : List.of("en_us", "zh_cn", "zh_tw")) {
            JsonObject texts = read(language);
            assertTrue(texts.get(option + "mode.desc").getAsString().contains(texts.get(option + "settings_mode").getAsString()), language);
        }
    }
}
