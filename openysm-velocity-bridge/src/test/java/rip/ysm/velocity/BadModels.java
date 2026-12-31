package rip.ysm.velocity;

import com.elfmcys.yesstevemodel.resource.ModelLimits.Limits;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import rip.ysm.security.YSMByteBuf;
import rip.ysm.security.YsmCrypt;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/** Model files that somebody could make to harm a server or its players: small ones of the first .ysm format, for which no secret is needed. */
final class BadModels {

    private BadModels() {
    }

    /** The files of a small real model, by name. */
    static Map<String, byte[]> goodFiles() throws Exception {
        Path from = Path.of(BadModels.class.getResource("/model/ysm.json").toURI()).getParent();
        Map<String, byte[]> files = new LinkedHashMap<>();
        try (var all = Files.walk(from)) {
            for (Path file : all.filter(Files::isRegularFile).sorted().toList()) {
                files.put(from.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
            }
        }
        return files;
    }

    /** A good file. {@code number} makes it another model. */
    static byte[] good(int number) throws Exception {
        return changed("models/main.json", json -> json.addProperty("number", number));
    }

    /** Unpacking it never comes to an end when the missing dictionary is not noticed. */
    static byte[] wantsDictionary() throws Exception {
        return ysm(Map.of("ysm.json", deflated("{}".getBytes(StandardCharsets.UTF_8), "dictionary".getBytes(StandardCharsets.UTF_8))));
    }

    /** Says that 2 GB follow. */
    static byte[] claimsTwoGigabytes() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(1);
        out.write('x');
        out.writeInt(2_000_000_000);
        out.write(new byte[32]);
        return withHead(bytes.toByteArray());
    }

    /**
     * About 700 KB that unpack to {@code megabytes}. One packed megabyte is written that many times: to pack them all takes four times as
     * long as the reader needs to refuse them, and the test has only so many seconds.
     */
    static byte[] bomb(int megabytes) throws Exception {
        Deflater deflater = new Deflater(9);
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        java.util.zip.Adler32 sum = new java.util.zip.Adler32();
        byte[] zeros = new byte[1 << 20];
        byte[] buffer = new byte[1 << 16];
        int length = 0;
        for (int i = 0; i < megabytes; i++) {
            if (i < 2) { // the first one has the head before it, all others are alike
                deflater.setInput(zeros);
                length = deflater.deflate(buffer, 0, buffer.length, Deflater.FULL_FLUSH);
            }
            packed.write(buffer, 0, length);
            sum.update(zeros);
        }
        deflater.end();
        packed.write(new byte[]{3, 0}); // the last block, with nothing in it
        new DataOutputStream(packed).writeInt((int) sum.getValue());
        return ysm(Map.of("ysm.json", packed.toByteArray()));
    }

    /** One picture of a megabyte that {@code count} authors have as their avatar. */
    static byte[] oneAvatarForMany(int count) throws Exception {
        byte[] picture = new byte[1 << 20];
        System.arraycopy(png(16, 16), 0, picture, 0, png(16, 16).length);
        return avatarOf(count, picture);
    }

    /** 24 KB: a small file with a large picture that so many authors have as their avatar. */
    static byte[] largeAvatarForMany(int count) throws Exception {
        return avatarOf(count, png(8_192, 8_192));
    }

    static byte[] avatarOf(int count, byte[] picture) throws Exception {
        Map<String, byte[]> files = goodFiles();
        files.put("a.png", picture);
        change(files, "ysm.json", json -> {
            JsonArray authors = new JsonArray();
            for (int i = 0; i < count; i++) {
                JsonObject author = new JsonObject();
                author.addProperty("name", "n" + i);
                author.addProperty("avatar", "a.png");
                authors.add(author);
            }
            json.getAsJsonObject("metadata").add("authors", authors);
        });
        return packed(files);
    }

    /** Every text that is kept as long as the model exists has {@code letters} letters, and there are many of them. */
    static JsonObject longNames(JsonObject json, int letters, int count) {
        JsonObject metadata = json.getAsJsonObject("metadata");
        metadata.addProperty("name", "N".repeat(letters));
        JsonArray authors = new JsonArray();
        JsonObject wheel = new JsonObject();
        for (int i = 0; i < count; i++) {
            JsonObject author = new JsonObject();
            author.addProperty("name", i + "a".repeat(i == 0 ? letters : 100));
            authors.add(author);
            wheel.addProperty(i == 0 ? "w".repeat(letters) : "wave" + i, "x");
        }
        metadata.add("authors", authors);
        json.getAsJsonObject("properties").add("extra_animation", wheel);
        return json;
    }

    /** {@code count} more bones; {@code chain}: each one hangs on the one before. */
    static byte[] bones(int count, boolean chain) throws Exception {
        return changed("models/main.json", json -> {
            JsonArray bones = json.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject().getAsJsonArray("bones");
            for (int i = 0; i < count; i++) {
                JsonObject bone = new JsonObject();
                bone.addProperty("name", "more" + i);
                bone.addProperty("parent", chain && i > 0 ? "more" + (i - 1) : "Root");
                bones.add(bone);
            }
        });
    }

    /** Two bones that hang on each other. */
    static byte[] boneLoop() throws Exception {
        return changed("models/main.json", json -> {
            JsonArray bones = json.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject().getAsJsonArray("bones");
            for (int i = 0; i < 2; i++) {
                JsonObject bone = new JsonObject();
                bone.addProperty("name", "loop" + i);
                bone.addProperty("parent", "loop" + (1 - i));
                bones.add(bone);
            }
        });
    }

    static byte[] picture(byte[] picture) throws Exception {
        Map<String, byte[]> files = goodFiles();
        files.put("textures/gsl.png", picture);
        return packed(files);
    }

    /** Lists in lists, {@code levels} deep: enough to end a thread that reads them with one call per level. */
    static byte[] deepJson(int levels) throws Exception {
        Map<String, byte[]> files = goodFiles();
        files.put("models/main.json", ("[".repeat(levels) + "]".repeat(levels)).getBytes(StandardCharsets.UTF_8));
        return packed(files);
    }

    /** The text of a file in it that a reader of JSON takes. */
    static byte[] json(String text) throws Exception {
        Map<String, byte[]> files = goodFiles();
        files.put("models/main.json", text.getBytes(StandardCharsets.UTF_8));
        return packed(files);
    }

    /** A WebP picture with a part whose length, as a signed number, leads back to where the part begins. */
    static byte[] endlessWebp() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeBytes("RIFF");
        out.writeInt(0x50000000);
        out.writeBytes("WEBPJUNK");
        out.writeInt(0xF8FFFFFF);
        out.write(new byte[64]);
        return bytes.toByteArray();
    }

    /** A real JPEG that draws its picture {@code times} times. */
    static byte[] jpegDrawnOften(int times) throws Exception {
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_RGB), "jpg", file);
        byte[] data = file.toByteArray();
        int scan = data.length - 2;
        while (data[scan] != (byte) 0xFF || data[scan + 1] != (byte) 0xDA) {
            scan--;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(data, 0, scan);
        for (int i = 0; i < times; i++) {
            out.write(data, scan, data.length - 2 - scan);
        }
        out.write(data, data.length - 2, 2);
        return out.toByteArray();
    }

    /** An old format with a table of {@code count} hashes for {@code count} files that all have another name. */
    static byte[] tableWithoutItsFiles(int count) throws Exception {
        try (YSMByteBuf out = new YSMByteBuf(io.netty.buffer.Unpooled.buffer())) {
            out.writeDword(12);
            for (int i = 0; i < 3; i++) {
                out.writeVarInt(0);
            }
            out.writeVarInt(count);
            for (int i = 0; i < 2 * count; i++) {
                out.writeVarInt(0);
            }
            out.writeVarInt(count);
            for (int i = 0; i < count; i++) {
                out.writeString("legacy_controller_9999x");
                out.writeString("");
            }
            for (int i = 0; i < 7; i++) {
                out.writeVarInt(0);
            }
            out.writeString("abc");
            out.writeVarInt(0);
            return YsmCrypt.encryptYsmFile(out.toArray());
        }
    }

    /** Another model that says it has the same hash as the good one in this folder. */
    static byte[] sameHash(Path folder) throws Exception {
        var raw = rip.ysm.library.ModelFiles.read(folder.resolve("ysm.json"), Limits.OWN);
        raw.metadata.name = "a changeling";
        try (YSMByteBuf out = new YSMByteBuf(io.netty.buffer.Unpooled.buffer()); YSMByteBuf content = com.elfmcys.yesstevemodel.resource.YSMBinarySerializer.serialize(raw, 32, true)) {
            out.writeDword(32);
            ByteArrayOutputStream file = new ByteArrayOutputStream();
            file.writeBytes(out.toArray());
            file.writeBytes(content.toArray());
            file.writeBytes(new byte[8]); // what follows the model: nothing of interest
            return YsmCrypt.encryptYsmFile(file.toByteArray());
        }
    }

    /** A picture that is what its head says, all of one colour. */
    static byte[] png(int width, int height) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeLong(0x89504E470D0A1A0AL);
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        DataOutputStream size = new DataOutputStream(head);
        size.writeInt(width);
        size.writeInt(height);
        size.write(new byte[]{1, 0, 0, 0, 0}); // one bit a pixel, grey
        chunk(out, "IHDR", head.toByteArray());
        chunk(out, "IDAT", deflated(new byte[height * (1 + (width + 7) / 8)], null));
        chunk(out, "IEND", new byte[0]);
        return bytes.toByteArray();
    }

    private static void chunk(DataOutputStream out, String type, byte[] data) throws Exception {
        CRC32 sum = new CRC32();
        sum.update(type.getBytes(StandardCharsets.US_ASCII));
        sum.update(data);
        out.writeInt(data.length);
        out.write(type.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.writeInt((int) sum.getValue());
    }

    static byte[] changed(String file, Consumer<JsonObject> change) throws Exception {
        Map<String, byte[]> files = goodFiles();
        change(files, file, change);
        return packed(files);
    }

    private static void change(Map<String, byte[]> files, String file, Consumer<JsonObject> change) {
        JsonObject json = JsonParser.parseString(new String(files.get(file), StandardCharsets.UTF_8)).getAsJsonObject();
        change.accept(json);
        files.put(file, json.toString().getBytes(StandardCharsets.UTF_8));
    }

    static byte[] packed(Map<String, byte[]> files) throws Exception {
        Map<String, byte[]> packed = new LinkedHashMap<>();
        files.forEach((name, data) -> packed.put(name, deflated(data, null)));
        return ysm(packed);
    }

    private static byte[] ysm(Map<String, byte[]> packed) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(new byte[16], "AES"), new IvParameterSpec(new byte[16]));
        for (Map.Entry<String, byte[]> file : packed.entrySet()) {
            byte[] name = file.getKey().getBytes(StandardCharsets.UTF_8);
            byte[] data = cipher.doFinal(file.getValue());
            out.writeInt(name.length);
            out.write(name);
            out.writeInt(data.length);
            out.write(new byte[32]); // the key and the start value
            out.write(data);
        }
        return withHead(bytes.toByteArray());
    }

    private static byte[] withHead(byte[] content) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeBytes("YSGP");
        out.writeInt(1);
        out.write(MessageDigest.getInstance("MD5").digest(content));
        out.write(content);
        return bytes.toByteArray();
    }

    private static byte[] deflated(byte[] data, byte[] dictionary) {
        Deflater deflater = new Deflater(9);
        if (dictionary != null) {
            deflater.setDictionary(dictionary);
        }
        deflater.setInput(data);
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1 << 16];
        while (!deflater.finished()) {
            out.write(buffer, 0, deflater.deflate(buffer));
        }
        deflater.end();
        return out.toByteArray();
    }
}
