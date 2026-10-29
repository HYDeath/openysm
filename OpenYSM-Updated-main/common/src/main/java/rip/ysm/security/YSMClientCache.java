package rip.ysm.security;

import rip.ysm.algorithms.CityHash;
import rip.ysm.algorithms.MT19937;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class YSMClientCache {

    /** What was learned about one cache file the last time it was read: the file's stamp and calculatedHash ^ storedHash. */
    private record Facts(long size, long lastModified, long xor) {
    }

    private static final Map<String, Facts> FACTS = new ConcurrentHashMap<>();

    public static String generateCacheFileName(long hash1, long hash2, byte[] rtKey) {
        if (rtKey == null || rtKey.length != 56) return null;
        int seed = 114514; // todo: 换成真随机数

        MT19937 mt = new MT19937(Integer.toUnsignedLong(seed));
        long m1 = hash1 ^ mt.extract_number();
        long m2 = hash2 ^ mt.extract_number();

        ByteBuffer buf = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(seed);
        buf.putLong(m1);
        buf.putLong(m2);
        byte[] bufArray = buf.array();

        for (int i = 0; i < bufArray.length; i++) {
            bufArray[i] ^= rtKey[i % rtKey.length];
        }

        StringBuilder sb = new StringBuilder(40);
        for (byte b : bufArray) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    public static boolean verifyFileContent(File cacheFile, long hash1, long hash2) {
        if (cacheFile == null || !cacheFile.exists() || cacheFile.length() <= 8) {
            return false;
        }

        try {
            byte[] fileData = Files.readAllBytes(cacheFile.toPath());
            int payloadLen = fileData.length - 8;

            long realHash = ByteBuffer.wrap(fileData, payloadLen, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();

            CityHash ch = new CityHash();
            long calculatedHash = ch.hash64WithSeed(fileData, 0, payloadLen, YsmCrypt.SEED_CACHE_VERIFICATION);

            long verif = calculatedHash ^ hash1 ^ hash2;
            return verif == realHash;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * {@code calculatedHash ^ storedHash} of a cache file, or null when it is missing, too short or unreadable.
     *
     * <p>{@link #verifyFileContent} accepts a file for the model (hash1, hash2) exactly when this value equals
     * {@code hash1 ^ hash2}, so it is all a check needs. The value is remembered per (path, size, modified time):
     * a file that has not changed is read and hashed once per session instead of once per check. A model index
     * sync used to read every cached model twice (and the whole cache once more for each model it did not have),
     * which is what made the game stutter when a server added a model or a player changed server.</p>
     */
    public static Long contentXor(File cacheFile) {
        if (cacheFile == null) {
            return null;
        }
        Path path = cacheFile.toPath();
        long size;
        long modified;
        try {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
            if (!attrs.isRegularFile()) {
                return null;
            }
            size = attrs.size();
            modified = attrs.lastModifiedTime().toMillis();
        } catch (IOException e) {
            return null;
        }
        if (size <= 8) {
            return null;
        }
        String key = cacheFile.getAbsolutePath();
        Facts known = FACTS.get(key);
        if (known != null && known.size() == size && known.lastModified() == modified) {
            return known.xor();
        }
        try {
            byte[] fileData = Files.readAllBytes(path);
            if (fileData.length <= 8) {
                return null;
            }
            int payloadLen = fileData.length - 8;
            long realHash = ByteBuffer.wrap(fileData, payloadLen, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
            long calculatedHash = new CityHash().hash64WithSeed(fileData, 0, payloadLen, YsmCrypt.SEED_CACHE_VERIFICATION);
            long xor = calculatedHash ^ realHash;
            // The stamp taken before reading: if the file changed meanwhile, the next call sees a different stamp.
            FACTS.put(key, new Facts(size, modified, xor));
            return xor;
        } catch (Exception e) {
            return null;
        }
    }

    /** Same answer as {@link #verifyFileContent}, without reading a file that has not changed since it was last checked. */
    public static boolean verifyFileContentCached(File cacheFile, long hash1, long hash2) {
        Long xor = contentXor(cacheFile);
        return xor != null && xor == (hash1 ^ hash2);
    }

    public static void trimClientCache(Path root, long maxBytes) {
        if (root == null || maxBytes <= 0) {
            return;
        }
        File dir = root.toFile();
        if (!dir.isDirectory()) {
            return;
        }
        List<File> files = new ArrayList<>();
        collectCacheFiles(dir, files);
        files.sort(Comparator.comparingLong(File::lastModified));
        long total = 0L;
        for (File file : files) {
            total += file.length();
        }
        for (File file : files) {
            if (total <= maxBytes) {
                return;
            }
            if (file.getName().endsWith(".properties")) {
                continue;
            }
            long length = file.length();
            if (file.delete()) {
                total -= length;
                FACTS.remove(file.getAbsolutePath());
            }
        }
    }

    private static void collectCacheFiles(File dir, List<File> out) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory()) {
                collectCacheFiles(child, out);
            } else {
                out.add(child);
            }
        }
    }

    public static UUID getModelUUIDFromFileName(String fileName, byte[] rtKey) {
        if (fileName == null || fileName.length() != 40 || rtKey == null || rtKey.length != 56) {
            return null;
        }

        try {
            byte[] buf = new byte[20];
            for (int i = 0; i < 20; i++) {
                int high = Character.digit(fileName.charAt(i * 2), 16);
                int low = Character.digit(fileName.charAt(i * 2 + 1), 16);
                if (high == -1 || low == -1) return null;
                buf[i] = (byte) ((high << 4) | low);
            }

            for (int i = 0; i < buf.length; i++) {
                buf[i] ^= rtKey[i % rtKey.length];
            }

            ByteBuffer byteBuf = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
            int seed = byteBuf.getInt();
            long m1 = byteBuf.getLong();
            long m2 = byteBuf.getLong();

            MT19937 mt = new MT19937(Integer.toUnsignedLong(seed));
            long hash1 = m1 ^ mt.extract_number();
            long hash2 = m2 ^ mt.extract_number();

            return new UUID(hash1, hash2);
        } catch (Exception e) {
            return null;
        }
    }

    public static Map<UUID, File> buildCacheIndex(File cacheDir, byte[] rtKey) {
        Map<UUID, File> cacheIndex = new HashMap<>();

        if (!cacheDir.exists() || !cacheDir.isDirectory()) {
            return cacheIndex;
        }

        File[] files = cacheDir.listFiles();
        if (files == null) return cacheIndex;

        for (File file : files) {
            if (file.isFile()) {
                UUID realModelUuid = getModelUUIDFromFileName(file.getName(), rtKey);
                if (realModelUuid != null) {
                    cacheIndex.put(realModelUuid, file);
                }
            }
        }
        return cacheIndex;
    }
}
