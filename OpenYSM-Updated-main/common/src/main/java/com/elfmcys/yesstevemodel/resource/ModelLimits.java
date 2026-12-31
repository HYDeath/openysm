package com.elfmcys.yesstevemodel.resource;

import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What a model may ask for. Anybody can upload one, and everybody near its wearer loads it: it must not be able to end
 * or freeze a game. The largest of the models known on 2026-12-29: 526 bones, 27 levels, 2048 pixels a side,
 * 96,000 parts, 5 MB unpacked.
 */
public final class ModelLimits {

    public static final int MAX_BONES = 4096;

    public static final int MAX_BONE_DEPTH = 512;

    public static final int MAX_PICTURE_SIDE = 8192;

    /**
     * Of all pictures of a model together, 32 of 2048 x 2048: the skins with those of its arrows and vehicles, for many of them
     * are in memory at once, and those of the authors and backgrounds, for a small file can name one of them thousands of times.
     */
    public static final long MAX_PIXELS = 1L << 27;

    /** A model with more is read while no other one of this size is. */
    public static final long PIXELS_READ_ALONE = 1L << 25;

    /** Bones, cubes, faces, key frames, texts and all other list entries of a file together. */
    public static final int MAX_PARTS = 2_000_000;

    /** Of one model on its way from the server. */
    public static final int MAX_TRANSFER = 128 << 20;

    private ModelLimits() {
    }

    /** Thrown for a model that is refused; the message is all that the log needs. */
    public static final class RefusedException extends IllegalArgumentException {
        public RefusedException(String message) {
            super(message);
        }
    }

    public static boolean pictureFits(long width, long height) {
        return width > 0 && height > 0 && width <= MAX_PICTURE_SIDE && height <= MAX_PICTURE_SIDE;
    }

    /** The pixels of all its pictures together, told by their heads: nothing is decoded before. */
    static long check(RawYsmModel model) {
        check(model.mainEntity.mainModel);
        check(model.mainEntity.armModel);
        long pixels = pixels(0L, model.mainEntity.textures);
        for (RawYsmModel.RawSubEntity sub : model.projectiles.values()) pixels = pixels(pixels, sub.textures);
        for (RawYsmModel.RawSubEntity sub : model.vehicles.values()) pixels = pixels(pixels, sub.textures);
        for (RawYsmModel.RawMetadata.Author author : model.metadata.authors) pixels = pixels(pixels, author.avatarImage);
        for (RawYsmModel.RawImage background : model.properties.backgroundImages) pixels = pixels(pixels, background);
        for (RawYsmModel.RawSubEntity sub : model.projectiles.values()) check(sub.model);
        for (RawYsmModel.RawSubEntity sub : model.vehicles.values()) check(sub.model);
        return pixels;
    }

    /**
     * Right before a model is written for the clients: they get a model and a texture with every arrow and vehicle, there is no way
     * to write none. Not in {@link #check}: a model that comes without them is shown without them.
     */
    public static void checkBeforeWriting(RawYsmModel model) {
        for (Map<String, RawYsmModel.RawSubEntity> subs : List.of(model.projectiles, model.vehicles)) {
            for (RawYsmModel.RawSubEntity sub : subs.values()) {
                if (sub.model == null || sub.textures.isEmpty()) {
                    String name = sub.matchIds != null && sub.matchIds.length > 0 ? sub.matchIds[0] : sub.identifier;
                    throw new RefusedException("the " + (subs == model.vehicles ? "vehicle" : "projectile") + " \"" + shortened(name, 60) + "\" has no "
                            + (sub.model == null ? "model" : "texture"));
                }
            }
        }
    }

    /** For the log and for messages: without control characters. */
    public static String shortened(String text, int length) {
        String all = String.valueOf(text);
        String clean = (all.length() <= length ? all : all.substring(0, length)).replaceAll("\\p{Cntrl}", "?");
        return all.length() <= length ? clean : clean + "…";
    }

    private static long pixels(long before, Map<String, RawYsmModel.RawTexture> textures) {
        for (RawYsmModel.RawTexture texture : textures.values()) {
            before = add(before, texture.data, texture.imageFormat, texture.width, texture.height);
            for (RawYsmModel.RawTexture.SubTexture sub : texture.subTextures) {
                before = add(before, sub.data, sub.imageFormat, sub.width, sub.height);
            }
        }
        return before;
    }

    private static long pixels(long before, RawYsmModel.RawImage image) {
        return image == null ? before : add(before, image.data, image.format, image.width, image.height);
    }

    private static long add(long before, byte[] data, int format, int width, int height) {
        // Raw pixels are taken by the size beside them. One that is too large by itself, or of unknown size, is not decoded at all.
        int[] size = data == null || data.length == 0 ? null : format == -1 ? new int[]{width, height} : PictureSize.of(data);
        long pixels = before + (size != null && pictureFits(size[0], size[1]) ? (long) size[0] * size[1] : 0);
        if (pixels > MAX_PIXELS) {
            throw new RefusedException("pictures with " + pixels + " pixels or more together, at most " + MAX_PIXELS);
        }
        return pixels;
    }

    /** Bones are joined by name; the last one of a name counts, as in the rest of the mapper. */
    private static void check(RawYsmModel.RawGeometry geometry) {
        if (geometry == null) {
            return;
        }
        if (geometry.bones.size() > MAX_BONES) {
            throw new RefusedException(geometry.bones.size() + " bones, at most " + MAX_BONES);
        }
        Map<String, String> parents = new HashMap<>();
        for (RawYsmModel.RawBone bone : geometry.bones) {
            parents.put(bone.name, bone.parentName);
        }
        Map<String, Integer> depths = new HashMap<>();
        for (String name : parents.keySet()) {
            int steps = 0;
            String current = name;
            while (current != null && !current.isEmpty() && !depths.containsKey(current)) {
                if (++steps > parents.size() + 1) {
                    throw new RefusedException("bone \"" + name + "\" is above itself");
                }
                current = parents.get(current);
            }
            int depth = steps + (current == null || current.isEmpty() ? 0 : depths.get(current));
            if (depth > MAX_BONE_DEPTH) {
                throw new RefusedException("bones " + depth + " levels deep, at most " + MAX_BONE_DEPTH);
            }
            current = name;
            while (current != null && !current.isEmpty() && !depths.containsKey(current)) {
                depths.put(current, depth--);
                current = parents.get(current);
            }
        }
    }
}
