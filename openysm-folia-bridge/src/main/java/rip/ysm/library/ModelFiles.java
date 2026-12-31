package rip.ysm.library;

import com.elfmcys.yesstevemodel.resource.ModelLimits;
import com.elfmcys.yesstevemodel.resource.ModelLimits.Limits;
import com.elfmcys.yesstevemodel.resource.ModelLimits.NotNowException;
import com.elfmcys.yesstevemodel.resource.ModelLimits.RefusedException;
import com.elfmcys.yesstevemodel.resource.YSMBinaryDeserializer;
import com.elfmcys.yesstevemodel.resource.YSMBinarySerializer;
import com.elfmcys.yesstevemodel.resource.YSMFolderDeserializer;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;
import rip.ysm.security.YSMByteBuf;
import rip.ysm.security.YsmCrypt;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

/**
 * Reads model files of every kind and makes the files that clients download. A file may come from anybody. Whatever is in it, the
 * caller gets the model or an exception within the time that the {@link Limits} give, and the other models are not affected.
 */
public final class ModelFiles {

    private static final int MAX_FILES = 10_000;
    /** Threads whose file took too long and that have not ended yet, and who sent the file. */
    private static final Map<Thread, Object> LATE = new ConcurrentHashMap<>();
    /** More processor cores than this are not left to files that take too long. */
    private static final int MAX_LATE = 3;

    /** See {@link ModelLimits#used}; for {@link CheckModels}, which reads one file after the other. */
    static volatile long[] lastUse = new long[3];

    private ModelFiles() {
    }

    /**
     * What a client downloads for a model.
     *
     * @param content the model as a client reads it, not packed and not encrypted
     */
    public record Cache(byte[] file, byte[] content) {

        public byte[] sum() {
            return sha256(content);
        }
    }

    /** @param path a .ysm or .zip file, or the ysm.json in a folder */
    public static RawYsmModel read(Path path, Limits limits) throws Exception {
        return read(path, limits, new CopyOnWriteArrayList<>());
    }

    /**
     * @param without gets a sentence for every file that the model names and that is not in its folder, also when it cannot be used
     *                for that reason. Such a model has to be read again at the next reload: when somebody puts the file back in the
     *                place of a link, the folder can have the same size and the same time as before.
     */
    public static RawYsmModel read(Path path, Limits limits, CopyOnWriteArrayList<String> without) throws Exception {
        return inTime(limits, () -> readAndCheck(path, without));
    }

    /** For the log. */
    public static String list(List<String> without) {
        return String.join(", ", without.subList(0, Math.min(5, without.size()))) + (without.size() > 5 ? " and " + (without.size() - 5) + " more" : "");
    }

    /** Reads it, and makes what clients would download to see whether that works: all in the time of the limits. */
    public static RawYsmModel tryOut(Path path, byte[] serverKey, Limits limits) throws Exception {
        return inTime(limits, () -> {
            RawYsmModel model = readAndCheck(path, new CopyOnWriteArrayList<>());
            long[] hashes = YsmCrypt.calculateModelHashes(model.properties.sha256, serverKey);
            pack(serialize(model, limits), serverKey, hashes[0], hashes[1]);
            return model;
        });
    }

    private static RawYsmModel readAndCheck(Path path, List<String> without) throws Exception {
        RawYsmModel model = read(path, without);
        if (model == null || model.properties == null || model.properties.sha256 == null || model.properties.sha256.isEmpty()) {
            throw new RefusedException("empty, or not a model file");
        }
        ModelLimits.check(model); // before it is written anew: that converts pictures
        if (!without.isEmpty() && (model.mainEntity.mainModel == null || model.mainEntity.textures.isEmpty())) { // the others it can do without
            throw new RefusedException("the player has no " + (model.mainEntity.mainModel == null ? "model" : "texture"));
        }
        return model;
    }

    /** The model as clients read it, after it was read like a client does. */
    public static byte[] contentOf(RawYsmModel model, Limits limits) throws Exception {
        return inTime(limits, () -> serialize(model, limits));
    }

    private static byte[] serialize(RawYsmModel model, Limits limits) throws Exception {
        byte[] content;
        try (YSMByteBuf serialized = YSMBinarySerializer.serialize(model, 32, true)) {
            content = serialized.toArray();
        }
        checkContent(content, limits);
        return content;
    }

    /** The file for clients. */
    public static Cache makeCache(RawYsmModel model, byte[] serverKey, long hash1, long hash2, Limits limits) throws Exception {
        return makeCache(contentOf(model, limits), serverKey, hash1, hash2, limits);
    }

    public static Cache makeCache(byte[] content, byte[] serverKey, long hash1, long hash2, Limits limits) throws Exception {
        return inTime(limits, () -> new Cache(pack(content, serverKey, hash1, hash2), content));
    }

    private static byte[] pack(byte[] content, byte[] serverKey, long hash1, long hash2) throws Exception {
        byte[] file = YsmCrypt.encryptServerCache(content, serverKey, hash1, hash2);
        if (file.length > ModelLimits.MAX_TRANSFER) {
            throw new RefusedException(file.length + " bytes to download, at most " + ModelLimits.MAX_TRANSFER);
        }
        return file;
    }

    /** Opens a file made before, maybe by an older plugin. Fails when it is damaged or not good for clients. */
    public static Cache openCache(byte[] file, byte[] serverKey, long hash1, long hash2, Limits limits) throws Exception {
        if (!YsmCrypt.verifyServerCache(file, hash1, hash2)) {
            throw new IOException("the cache file is damaged");
        }
        return inTime(limits, () -> {
            byte[] content = YsmCrypt.read(file, serverKey);
            checkContent(content, limits);
            return new Cache(file, content);
        });
    }

    private static void checkContent(byte[] content, Limits limits) throws Exception {
        if (content.length > limits.unpackedBytes()) {
            throw new RefusedException("more than " + limits.unpackedBytes() + " bytes for clients");
        }
        ModelLimits.begin(limits.withoutDecoding()); // its pictures were tried before
        try (YSMBinaryDeserializer reader = new YSMBinaryDeserializer(content, 32)) {
            ModelLimits.check(reader.deserializeKeepOpen());
        }
    }

    /**
     * Whether the same bytes would fail again: then the file does not have to be read before it changes. Not so when it could not be
     * reached, or when there was no time or memory for it.
     */
    public static boolean isFaultOfTheFile(Throwable e) {
        return e instanceof RuntimeException && !(e instanceof NotNowException) && !(e instanceof UncheckedIOException)
                || e instanceof GeneralSecurityException || e instanceof DataFormatException || e instanceof ZipException || e instanceof EOFException;
    }

    private static <T> T inTime(Limits limits, Callable<T> work) throws Exception {
        LATE.keySet().removeIf(thread -> !thread.isAlive());
        if (limits.sender() != null) { // one who sends such files does not keep the others waiting
            if (LATE.containsValue(limits.sender())) {
                throw new NotNowException("the server is still busy with your file from before, please try again later");
            }
            if (LATE.size() >= MAX_LATE) {
                throw new NotNowException("the server is still busy with " + LATE.size() + " files of others, please try again later");
            }
        }
        FutureTask<T> task = new FutureTask<>(() -> {
            ModelLimits.begin(limits);
            try {
                return work.call();
            } finally {
                lastUse = ModelLimits.used();
                ModelLimits.end();
            }
        });
        Thread thread = new Thread(task, "OpenYSM-Model-File");
        thread.setDaemon(true);
        thread.start();
        try {
            return task.get(limits.seconds(), TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            LATE.put(thread, limits.sender() == null ? thread : limits.sender());
            thread.interrupt();
            throw new NotNowException("reading it takes longer than " + limits.seconds() + " s");
        } catch (InterruptedException e) {
            thread.interrupt();
            Thread.currentThread().interrupt();
            throw e;
        } catch (ExecutionException e) {
            throw switch (e.getCause()) {
                case OutOfMemoryError ignored -> new NotNowException("not enough memory to read it");
                case StackOverflowError ignored -> new RefusedException("too many things inside each other");
                case IOException cause -> cause;
                case UncheckedIOException cause -> cause; // not a fault of the file, however long its path is
                case Exception cause when cause.getMessage() != null && cause.getMessage().length() > 300 -> new IllegalArgumentException(ModelLimits.reason(cause));
                case Exception cause -> cause;
                case Throwable cause -> new IOException(cause);
            };
        }
    }

    // ------------------------------------------------------------------ the kinds of files

    private static RawYsmModel read(Path path, List<String> without) throws Exception {
        if (path.getFileName().toString().equals("ysm.json")) {
            try (YSMFolderDeserializer reader = new YSMFolderDeserializer(path.getParent())) {
                try {
                    return reader.deserialize();
                } finally {
                    without.addAll(reader.notRead());
                }
            }
        }
        if (Files.size(path) > ModelLimits.MAX_UNPACKED) {
            throw new RefusedException("a file of " + Files.size(path) + " bytes");
        }
        byte[] data = Files.readAllBytes(path);
        int version = version(data);
        if (version == 3) {
            byte[] content = YsmCrypt.decryptYsmFile(data);
            try (YSMBinaryDeserializer reader = new YSMBinaryDeserializer(content)) {
                RawYsmModel model = reader.deserializeKeepOpen();
                reader.parseYSMFooter(model);
                return model;
            }
        }
        try (YSMFolderDeserializer reader = new YSMFolderDeserializer(version < 0 ? unzip(data) : legacy(data, version))) {
            return reader.deserialize();
        }
    }

    /** 1 to 3 for the formats of a .ysm file, -1 for a zip or something else. */
    private static int version(byte[] data) {
        if (data.length >= 8 && data[0] == (byte) 0xEF && data[1] == (byte) 0xBB && data[2] == (byte) 0xBF
                && data[3] == 0x59 && data[4] == 0x53 && data[5] == 0x47 && data[6] == 0x50) {
            return 3;
        }
        if (data.length >= 8 && data[0] == 0x59 && data[1] == 0x53 && data[2] == 0x47 && data[3] == 0x50) {
            int version = new Reader(data, 4).number();
            if (version == 1 || version == 2) {
                return version;
            }
        }
        return -1;
    }

    private static Map<String, byte[]> unzip(byte[] data) throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry entry;
            for (int i = 0; (entry = zip.getNextEntry()) != null; i++) {
                if (i >= MAX_FILES) {
                    throw new RefusedException("more than " + MAX_FILES + " files in it");
                }
                if (!entry.isDirectory()) {
                    files.put(entry.getName().replace('\\', '/'), readAll(zip));
                }
                zip.closeEntry();
            }
        }
        if (files.isEmpty()) {
            throw new RefusedException("neither a .ysm nor a .zip file");
        }
        return files;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int read; (read = in.read(buffer)) >= 0; ) {
            ModelLimits.unpack(read);
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static Map<String, byte[]> legacy(byte[] data, int version) throws Exception {
        if (data.length < 24) {
            throw new RefusedException("the file ends too early");
        }
        MessageDigest md5 = MessageDigest.getInstance("MD5");
        md5.update(data, 24, data.length - 24);
        if (!Arrays.equals(Arrays.copyOfRange(data, 8, 24), md5.digest())) {
            throw new RefusedException("the file is damaged: its checksum is wrong");
        }
        Map<String, byte[]> files = new HashMap<>();
        Reader in = new Reader(data, 24);
        for (int i = 0; in.left() > 0; i++) {
            if (i >= MAX_FILES) {
                throw new RefusedException("more than " + MAX_FILES + " files in it");
            }
            String name;
            byte[] key;
            byte[] iv;
            byte[] encrypted;
            if (version == 1) {
                name = new String(in.bytes(in.number()), StandardCharsets.UTF_8);
                int size = in.number();
                key = in.bytes(16);
                iv = in.bytes(16);
                encrypted = in.bytes(size);
            } else {
                name = new String(Base64.getDecoder().decode(in.bytes(in.number())), StandardCharsets.UTF_8);
                int size = in.number();
                byte[] encryptedKey = in.bytes(in.number());
                iv = in.bytes(16);
                encrypted = in.bytes(size);
                byte[] fromSum = new byte[16];
                new Random(new Reader(md5.digest(encrypted), 8).longNumber()).nextBytes(fromSum);
                key = decrypt(fromSum, iv, encryptedKey);
            }
            files.put(name.replace('\\', '/'), inflate(decrypt(key, iv, encrypted)));
        }
        return files;
    }

    private static byte[] decrypt(byte[] key, byte[] iv, byte[] data) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return cipher.doFinal(data);
    }

    static byte[] inflate(byte[] data) throws DataFormatException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(data);
            while (!inflater.finished()) {
                int read = inflater.inflate(buffer);
                if (read == 0 && !inflater.finished()) {
                    throw new DataFormatException(inflater.needsDictionary() ? "the data want a dictionary" : "the data end too early");
                }
                ModelLimits.unpack(read);
                out.write(buffer, 0, read);
            }
        } finally {
            inflater.end();
        }
        return out.toByteArray();
    }

    /** Numbers with the highest byte first; nothing is taken from the file that is not there. */
    private static final class Reader {
        private final byte[] data;
        private int at;

        private Reader(byte[] data, int at) {
            this.data = data;
            this.at = at;
        }

        private int left() {
            return data.length - at;
        }

        private byte[] bytes(int count) {
            if (count < 0 || count > left()) {
                throw new RefusedException("a part of " + count + " bytes with " + left() + " left");
            }
            at += count;
            return Arrays.copyOfRange(data, at - count, at);
        }

        private int number() {
            byte[] b = bytes(4);
            return (b[0] & 0xFF) << 24 | (b[1] & 0xFF) << 16 | (b[2] & 0xFF) << 8 | b[3] & 0xFF;
        }

        private long longNumber() {
            return (long) number() << 32 | number() & 0xFFFFFFFFL;
        }
    }

    public static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
