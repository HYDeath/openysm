package rip.ysm.folia;

import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * What each model on the server looks like, so an upload can be compared with what is already there: the same
 * file, or the same model in another version (same geometry, a shared texture, or the same name by the same
 * author).
 */
final class ModelSimilarityIndex {

    /** Why two models are considered the same, strongest first. */
    enum Reason {
        IDENTICAL("完全相同"),
        SAME_GEOMETRY("模型结构相同，可能是同一模型的其他版本"),
        SAME_TEXTURE("贴图相同，可能是同一模型的其他版本"),
        SAME_NAME_AUTHOR("名字和作者相同，可能是同一模型的其他版本");

        final String text;

        Reason(String text) {
            this.text = text;
        }
    }

    record Fingerprint(String modelId, ModelLibrary.Kind source, String displayName, String name, Set<String> authors,
                       String contentSha, String geometrySha, Set<String> textureHashes, long size, long modified) {
    }

    record Match(Fingerprint model, Reason reason) {
    }

    private volatile List<Fingerprint> entries = List.of();

    void set(List<Fingerprint> models) {
        entries = models;
    }

    /** A fingerprint is kept as long as its model exists, and in a file any of these may be millions of letters long. */
    private static final int MAX_KEPT_LENGTH = 128;
    private static final int MAX_KEPT = 64;

    private static String kept(String text) {
        return (text.length() <= MAX_KEPT_LENGTH ? text : text.substring(0, MAX_KEPT_LENGTH)).strip();
    }

    static Fingerprint of(String modelId, ModelLibrary.Kind source, RawYsmModel raw, String fallbackName, long size, long modified) {
        String rawName = raw.metadata != null && raw.metadata.name != null ? kept(raw.metadata.name) : "";
        String displayName = localizedName(raw, rawName);
        if (displayName.isBlank()) {
            displayName = fallbackName;
        }
        displayName = ModelUploadService.cleanText(displayName, 60); // it goes into chat messages, and a file can say anything
        Set<String> authors = new HashSet<>();
        if (raw.metadata != null && raw.metadata.authors != null) {
            for (RawYsmModel.RawMetadata.Author author : raw.metadata.authors) {
                if (authors.size() >= MAX_KEPT) {
                    break;
                }
                String name = author == null || author.name == null ? null : normalize(kept(author.name));
                if (name != null && !name.isEmpty()) {
                    authors.add(name);
                }
            }
        }
        Set<String> textures = new HashSet<>();
        String geometry = "";
        if (raw.mainEntity != null) {
            if (raw.mainEntity.mainModel != null && raw.mainEntity.mainModel.sha256 != null) {
                geometry = kept(raw.mainEntity.mainModel.sha256).toLowerCase(Locale.ROOT);
            }
            if (raw.mainEntity.textures != null) {
                for (RawYsmModel.RawTexture texture : raw.mainEntity.textures.values()) {
                    if (textures.size() < MAX_KEPT && texture != null && texture.hash != null && !kept(texture.hash).isEmpty()) {
                        textures.add(kept(texture.hash).toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
        String content = raw.properties == null || raw.properties.sha256 == null ? "" : kept(raw.properties.sha256).toLowerCase(Locale.ROOT);
        return new Fingerprint(modelId, source, displayName, normalize(rawName.isEmpty() ? displayName : rawName), Set.copyOf(authors), content, geometry,
                Set.copyOf(textures), size, modified);
    }

    /** Models that look like {@code upload}, the strongest match per model, strongest first. */
    List<Match> find(Fingerprint upload) {
        List<Match> matches = new ArrayList<>();
        for (Fingerprint model : entries) {
            Reason reason = compare(upload, model);
            if (reason != null) {
                matches.add(new Match(model, reason));
            }
        }
        matches.sort(Comparator.comparing(Match::reason));
        return matches;
    }

    private static Reason compare(Fingerprint a, Fingerprint b) {
        if (!a.contentSha().isEmpty() && a.contentSha().equals(b.contentSha())) {
            return Reason.IDENTICAL;
        }
        if (!a.geometrySha().isEmpty() && a.geometrySha().equals(b.geometrySha())) {
            return Reason.SAME_GEOMETRY;
        }
        for (String texture : a.textureHashes()) {
            if (b.textureHashes().contains(texture)) {
                return Reason.SAME_TEXTURE;
            }
        }
        if (!a.name().isEmpty() && a.name().equals(b.name()) && !a.authors().isEmpty()) {
            for (String author : a.authors()) {
                if (b.authors().contains(author)) {
                    return Reason.SAME_NAME_AUTHOR;
                }
            }
        }
        return null;
    }

    /**
     * The model's name as a zh_cn client shows it: the model's own lang entry "metadata.name" for zh_cn, else for
     * en_us, else metadata.name (same rule as ModelMetadataPresenter.getLocalizedModelStringForLocale).
     */
    private static String localizedName(RawYsmModel raw, String rawName) {
        if (raw.languageFiles == null || raw.languageFiles.isEmpty()) {
            return rawName;
        }
        RawYsmModel.RawLanguageFile lang = raw.languageFiles.get("zh_cn");
        if (lang == null) {
            lang = raw.languageFiles.get("en_us");
        }
        if (lang == null || lang.data == null) {
            return rawName;
        }
        String name = lang.data.getOrDefault("metadata.name", rawName);
        return name == null ? rawName : name.strip();
    }

    private static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return text.strip().toLowerCase(Locale.ROOT).replaceAll("[\\s_\\-·・.。]+", "");
    }
}
