package com.elfmcys.yesstevemodel.resource;

import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;

/** A model with names, as it lies unpacked in the cache of a client. */
public final class ModelWordsBytes {
    private ModelWordsBytes() {
    }

    public static byte[] of(String name, String tips, String author, java.util.Map<String, java.util.Map<String, String>> languages) throws Exception {
        RawYsmModel model = Models.of("Root", "");
        model.metadata.name = name;
        model.metadata.tips = tips;
        RawYsmModel.RawMetadata.Author who = new RawYsmModel.RawMetadata.Author();
        who.name = author;
        model.metadata.authors.add(who);
        languages.forEach((locale, texts) -> model.languageFiles.put(locale, new RawYsmModel.RawLanguageFile("", texts)));
        return Models.bytes(model);
    }
}
