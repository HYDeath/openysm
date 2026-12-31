package com.elfmcys.yesstevemodel.client;

import com.elfmcys.yesstevemodel.client.gui.ModelMetadataPresenter;
import com.elfmcys.yesstevemodel.resource.YSMBinaryDeserializer;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** What the pages show of a model and find it by, kept while the model itself is not loaded: its name, its tips and its authors, in every language it has. */
public record ModelWords(String name, String tips, List<String> authors, Map<String, Map<String, String>> translations) {

    static final ModelWords NONE = new ModelWords("", "", List.of(), Map.of());

    static ModelWords of(RawYsmModel raw) {
        Map<String, Map<String, String>> translations = new HashMap<>();
        raw.languageFiles.forEach((locale, file) -> {
            Map<String, String> own = new HashMap<>();
            file.data.forEach((key, text) -> {
                if (key.startsWith("metadata.")) own.put(key, text);
            });
            translations.put(locale, own);
        });
        List<String> authors = new ArrayList<>();
        raw.metadata.authors.forEach(author -> authors.add(text(author.name)));
        return new ModelWords(text(raw.metadata.name), text(raw.metadata.tips), authors, translations);
    }

    static ModelWords read(byte[] unpacked) throws Exception {
        try (YSMBinaryDeserializer reader = new YSMBinaryDeserializer(unpacked, 32)) {
            return of(reader.deserializeKeepOpen());
        }
    }

    private static String text(String text) {
        return text == null ? "" : text;
    }

    /** The same choice of language as {@link ModelMetadataPresenter#getLocalizedModelStringForLocale}. */
    private String shown(String locale, String key, String otherwise) {
        Map<String, String> own = translations.getOrDefault(locale, translations.get(ModelMetadataPresenter.DEFAULT_LOCALE));
        return own == null ? otherwise : own.getOrDefault(key, otherwise);
    }

    public String name(String locale) {
        return shown(locale, "metadata.name", name);
    }

    /** @param wanted in lower case */
    public boolean matches(String wanted, String locale) {
        return has(name(locale), wanted) || has(shown(locale, "metadata.tips", tips), wanted) || matchesAuthor(wanted, locale);
    }

    public boolean matchesAuthor(String wanted, String locale) {
        for (int i = 0; i < authors.size(); i++) {
            if (has(shown(locale, "metadata.authors." + i + ".name", authors.get(i)), wanted)) return true;
        }
        return false;
    }

    private static boolean has(String text, String wanted) {
        return text.toLowerCase(Locale.ENGLISH).contains(wanted);
    }
}
