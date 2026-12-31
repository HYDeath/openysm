package com.elfmcys.yesstevemodel.resource;

import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.util.HashMap;
import java.util.Map;

/**
 * What a model may ask for. Anybody can upload one, and everybody near its wearer loads it: it must not be able to end or freeze
 * a server or a game. The numbers in capitals are those of the client class of the same name; a server may be stricter, never
 * looser. The largest of the models known on 2026-12-29: 526 bones, 27 levels, 2048 pixels a side, 96,000 parts, 7 MB unpacked.
 */
public final class ModelLimits {

    public static final int MAX_BONES = 4096;

    public static final int MAX_BONE_DEPTH = 512;

    public static final int MAX_PICTURE_SIDE = 8192;

    /** Of all pictures of a model together, with its arrows and vehicles, for many of them are in memory at once: 32 of 2048 x 2048. */
    public static final long MAX_PIXELS = 1L << 27;

    /** Bones, cubes, faces, key frames, texts and all other list entries of a file together. */
    public static final int MAX_PARTS = 2_000_000;

    /** Of one model on its way from the server. */
    public static final int MAX_TRANSFER = 128 << 20;

    public static final int MAX_UNPACKED = 256 << 20;

    private static final int MAX_JSON_DEPTH = 256;

    private ModelLimits() {
    }

    /** Thrown for a model that is refused; the message is all that the log needs. */
    public static class RefusedException extends IllegalArgumentException {
        public RefusedException(String message) {
            super(message);
        }
    }

    /** Refused for a reason that says nothing about the file: time, memory, or too much else to do. Another try may work. */
    public static final class NotNowException extends RefusedException {
        public NotNowException(String message) {
            super(message);
        }
    }

    /**
     * @param unpackedBytes of all files in it together, of what they refer to, and of what a client gets
     * @param parts like {@link #MAX_PARTS}
     * @param decodedPixels of one JPEG, WebP or AVIF picture: those can only be looked at by decoding all of it
     * @param seconds how long it may take to read it
     * @param sender the player it comes from: also see whether the pictures can be decoded; null for the owner's files
     */
    public record Limits(long unpackedBytes, int parts, long decodedPixels, int seconds, Object sender) {

        boolean stranger() {
            return sender != null;
        }

        /** For a file whose pictures were tried before. */
        public Limits withoutDecoding() {
            return new Limits(unpackedBytes, parts, decodedPixels, seconds, null);
        }

        public Limits from(Object otherSender) {
            return new Limits(unpackedBytes, parts, decodedPixels, seconds, otherSender);
        }

        /** For the files that the owner of the server put into the folders: what clients can take. */
        public static final Limits OWN = new Limits(MAX_UNPACKED, MAX_PARTS, (long) MAX_PICTURE_SIDE * MAX_PICTURE_SIDE, 120, null);

        public static Limits upload(long unpackedBytes, int seconds) {
            return new Limits(Math.min(unpackedBytes, MAX_UNPACKED), 500_000, 4096L * 4096L, seconds, "a player");
        }
    }

    /** What the thread that reads a model has used so far. */
    private static final class Use {
        private final Limits limits;
        private long unpacked;
        private long referred;
        private long parts;
        private long marks;

        private Use(Limits limits) {
            this.limits = limits;
        }
    }

    private static final ThreadLocal<Use> USE = new ThreadLocal<>();

    /** From now on this thread reads one model and counts what it uses. */
    public static void begin(Limits limits) {
        USE.set(new Use(limits));
    }

    public static void end() {
        USE.remove();
    }

    static Limits limits() {
        Use use = USE.get();
        return use == null ? Limits.OWN : use.limits;
    }

    /** Somebody gave up waiting for this model. */
    static void stopIfAsked() {
        if (Thread.currentThread().isInterrupted()) {
            throw new NotNowException("reading it was stopped");
        }
    }

    /** How many bytes may still be unpacked. */
    public static long unpackedLeft() {
        stopIfAsked();
        Use use = USE.get();
        return use == null ? MAX_UNPACKED : use.limits.unpackedBytes - use.unpacked;
    }

    /** Call it before the memory for them is taken. */
    public static void unpack(long bytes) {
        if (bytes > unpackedLeft()) {
            throw new RefusedException("more than " + limits().unpackedBytes + " bytes unpacked");
        }
        Use use = USE.get();
        if (use != null) {
            use.unpacked += bytes;
        }
    }

    /** A file is used once more: every use of it ends up in the model again. */
    static void refer(long bytes) {
        stopIfAsked();
        Use use = USE.get();
        if (use != null && (use.referred += bytes) > use.limits.unpackedBytes) {
            throw new RefusedException("its files are used so often that they are more than " + use.limits.unpackedBytes + " bytes");
        }
    }

    static void parts(long more) {
        stopIfAsked();
        Use use = USE.get();
        if (use != null && (use.parts += more) > use.limits.parts) {
            throw new RefusedException("more than " + use.limits.parts + " parts");
        }
    }

    /**
     * Values in a JSON file need many times the memory of their text, so they are counted before. This is done with the reader that
     * is used afterwards: what it takes for a comment, a separator or a text is its own affair (it is not strict, and real models
     * need that).
     */
    static JsonElement json(byte[] data) {
        String text = new String(data, StandardCharsets.UTF_8);
        countValues(text);
        stopIfAsked();
        try {
            return JsonParser.parseString(text);
        } catch (JsonParseException e) {
            if (e.getCause() instanceof OutOfMemoryError) { // it says then that the text is wrong
                throw new NotNowException("not enough memory to read it");
            }
            throw e;
        }
    }

    static JsonObject jsonObject(byte[] data) {
        JsonElement json = json(data);
        if (!json.isJsonObject()) { // asking for the object anyway would put all of it into a message
            throw new IllegalStateException("a JSON file that is no object");
        }
        return json.getAsJsonObject();
    }

    @SuppressWarnings("deprecation") // the other way to say it is not in the Gson of every server
    private static void countValues(String text) {
        Use use = USE.get();
        long most = use == null ? 4L * MAX_PARTS : 4L * use.limits.parts;
        long marks = use == null ? 0L : use.marks;
        int depth = 0;
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setLenient(true);
            do {
                JsonToken next = reader.peek();
                switch (next) {
                    case BEGIN_OBJECT, BEGIN_ARRAY -> {
                        if (++depth >= MAX_JSON_DEPTH) {
                            throw new RefusedException("a JSON file with more than " + (MAX_JSON_DEPTH - 1) + " levels");
                        }
                        marks++;
                        if (next == JsonToken.BEGIN_OBJECT) {
                            reader.beginObject();
                        } else {
                            reader.beginArray();
                        }
                    }
                    case END_OBJECT -> {
                        depth--;
                        reader.endObject();
                    }
                    case END_ARRAY -> {
                        depth--;
                        reader.endArray();
                    }
                    case NAME -> reader.nextName();
                    case END_DOCUMENT -> depth = 0;
                    default -> {
                        marks++;
                        reader.skipValue();
                    }
                }
                if (marks > most) {
                    throw new RefusedException("more than " + most + " values in its JSON files");
                }
                if ((marks & 0xFFF) == 0) {
                    stopIfAsked();
                }
            } while (depth > 0);
        } catch (IOException | IllegalStateException e) {
            throw new IllegalStateException("a JSON file with a mistake: " + shortened(e.getMessage()));
        }
        if (use != null) {
            use.marks = marks;
        }
    }

    /** Bytes unpacked, parts, JSON values: what the model that this thread reads has used. */
    public static long[] used() {
        Use use = USE.get();
        return use == null ? new long[3] : new long[]{Math.max(use.unpacked, use.referred), use.parts, use.marks};
    }

    public static boolean pictureFits(long width, long height) {
        return width > 0 && height > 0 && width <= MAX_PICTURE_SIDE && height <= MAX_PICTURE_SIDE;
    }

    /** Refuses what would hurt the clients of everybody near the wearer. */
    public static void check(RawYsmModel model) {
        check(model.mainEntity.mainModel);
        check(model.mainEntity.armModel);
        for (Map<String, RawYsmModel.RawSubEntity> subs : java.util.List.of(model.projectiles, model.vehicles)) {
            for (RawYsmModel.RawSubEntity sub : subs.values()) {
                check(sub.model);
                if (sub.model == null || sub.textures.isEmpty()) { // clients get both with every arrow and vehicle, there is no way to write none
                    String name = sub.matchIds != null && sub.matchIds.length > 0 ? sub.matchIds[0] : sub.identifier;
                    throw new RefusedException("the " + (subs == model.vehicles ? "vehicle" : "projectile") + " \"" + shortened(name) + "\" has no "
                            + (sub.model == null ? "model" : "texture"));
                }
            }
        }
        // All of them together, from what their heads say, before the first one is decoded: a small file can be used as thousands of pictures.
        long[] pixels = {0L};
        forEachPicture(model, (name, data, format, width, height) -> {
            pixels[0] += PictureSize.check(name, data, format, width, height);
            if (pixels[0] > MAX_PIXELS) {
                throw new RefusedException("pictures with more than " + MAX_PIXELS + " pixels together");
            }
        });
        if (limits().stranger()) {
            forEachPicture(model, (name, data, format, width, height) -> PictureSize.tryToDecode(name, data, format));
        }
    }

    private interface Picture {
        /** @param format -1 for bare pixels */
        void take(String name, byte[] data, int format, int width, int height);
    }

    private static void forEachPicture(RawYsmModel model, Picture use) {
        textures(model.mainEntity.textures, use);
        model.projectiles.values().forEach(sub -> textures(sub.textures, use));
        model.vehicles.values().forEach(sub -> textures(sub.textures, use));
        for (RawYsmModel.RawMetadata.Author author : model.metadata.authors) {
            image(author.avatarImage, use);
        }
        model.metadata.extraAvatars.forEach(avatar -> image(avatar, use));
        model.properties.backgroundImages.forEach(background -> image(background, use));
    }

    private static void image(RawYsmModel.RawImage image, Picture use) {
        if (image != null) {
            stopIfAsked();
            use.take(image.name, image.data, image.format, image.width, image.height);
        }
    }

    private static void textures(Map<String, RawYsmModel.RawTexture> textures, Picture use) {
        for (RawYsmModel.RawTexture texture : textures.values()) {
            stopIfAsked();
            use.take(texture.name, texture.data, texture.imageFormat, texture.width, texture.height);
            for (RawYsmModel.RawTexture.SubTexture sub : texture.subTextures) {
                stopIfAsked();
                use.take(texture.name, sub.data, sub.imageFormat, sub.width, sub.height);
            }
        }
    }

    /** Bones are joined by name; the last one of a name counts, as in the client. */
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
                    throw new RefusedException("bone \"" + shortened(name) + "\" is above itself");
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

    /** A name out of a file, for the log: short and on one line. */
    static String shortened(String name) {
        return shortened(name, 60);
    }

    /** For the log and for messages: without control characters. */
    public static String shortened(String text, int length) {
        String all = String.valueOf(text);
        String clean = (all.length() <= length ? all : all.substring(0, length)).replaceAll("\\p{Cntrl}", "?");
        return all.length() <= length ? clean : clean + "…";
    }

    /** Why a file is left out, in one line whatever the file made of it. */
    public static String reason(Throwable e) {
        String message = e.getMessage() == null || e instanceof FileSystemException ? e.toString() : e.getMessage();
        if (e.getMessage() == null) { // the name of an exception alone tells nobody anything
            for (StackTraceElement line : e.getStackTrace()) {
                if (line.getClassName().startsWith("rip.ysm.") || line.getClassName().startsWith("com.elfmcys.")) {
                    message += " at " + line.getFileName() + ":" + line.getLineNumber();
                    break;
                }
            }
        }
        return shortened(message, 200);
    }
}
