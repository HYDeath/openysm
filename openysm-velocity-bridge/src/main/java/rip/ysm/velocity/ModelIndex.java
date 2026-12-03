package rip.ysm.velocity;

import com.elfmcys.yesstevemodel.resource.YSMBinaryDeserializer;
import com.elfmcys.yesstevemodel.resource.YSMBinarySerializer;
import com.elfmcys.yesstevemodel.resource.YSMFolderDeserializer;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import rip.ysm.security.YSMByteBuf;
import rip.ysm.security.YsmCrypt;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import java.util.logging.Logger;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Loads and caches the OpenYSM server model index from {@code <dataRoot>/config/yes_steve_model}.
 * This is a port of the model-index / cache-generation logic from the Folia bridge, with all
 * Bukkit dependencies removed so it can run inside the Velocity proxy.
 *
 * <p><b>Reload is incremental.</b> Parsing a model (decrypt + deserialize, tens of MB of garbage) is by
 * far the most expensive thing this class does, and it used to be repeated for every model on every
 * reload (about 22 s for 283 models on the live proxy). Now each source file's result (model hashes,
 * animation catalog, size and mtime of the generated cache file) is remembered, both in memory and in
 * {@code cache/server_catalog.json}, and a reload only parses files whose size or modification time
 * changed. A folder-style model is fingerprinted by every file in its folder, not just
 * {@code ysm.json}.</p>
 */
final class ModelIndex {

    /** Bump when the remembered data (hashes, catalog contents) would be computed differently. */
    private static final int MEMO_SCHEMA = 4;
    private static final long PARSE_PAUSE_MILLIS = 2L;

    record ServerModelEntry(String modelId, long hash1, long hash2, boolean customSkin, boolean auth) {
    }

    record PackEntry(String path, byte[] iconData, int iconWidth, int iconHeight,
                     String name, String description, Map<String, Map<String, String>> lang) {
    }

    /** One finished reload, for logging and {@code /ysmbridge status}. */
    record ReloadReport(long totalMillis, long packsMillis, long scanMillis, int sources, int parsed, int reused,
                        int generatedCaches, int failedNow, int failedUnchanged, int indexed, int added, int removed,
                        boolean indexChanged, boolean packsChanged, List<String> newFailures) {
        String summary() {
            return "reload " + totalMillis + " ms (packs " + packsMillis + " ms, scan " + scanMillis + " ms): "
                    + sources + " sources, " + parsed + " parsed, " + reused + " reused, " + generatedCaches
                    + " caches written, " + indexed + " indexed (+" + added + "/-" + removed + "), "
                    + (failedNow + failedUnchanged) + " unusable, index " + (indexChanged ? "CHANGED" : "unchanged")
                    + ", packs " + (packsChanged ? "CHANGED" : "unchanged");
        }
    }

    /** Resolves an index-based animation request (category + index) to an animation name. */
    static final class AnimationCatalog {
        final List<String> defaultAnimations = new ArrayList<>();
        final Map<String, List<String>> classifiedAnimations = new HashMap<>();
        /** animation name -> YSM loop mode (0 once, 1 loop, 2 default, 3 hold on last frame), when known */
        final Map<String, Integer> loopModes = new HashMap<>();
        /** animation name -> length in seconds, when known */
        final Map<String, Float> lengths = new HashMap<>();

        /** Length in seconds, or null when unknown. */
        Float length(String animation) {
            return lengths.get(animation);
        }

        String resolve(String category, int index) {
            List<String> list = classifiedAnimations.get(category);
            if (list == null || list.isEmpty()) {
                list = defaultAnimations;
            }
            return index >= 0 && index < list.size() ? list.get(index) : null;
        }

        /** TRUE: keeps playing until stopped. FALSE: one-shot. null: not known. */
        Boolean isLooping(String animation) {
            Integer mode = loopModes.get(animation);
            if (mode == null) {
                return null;
            }
            return mode == 1 || mode == 3;
        }
    }

    private record SourceFile(Path baseDir, Path path, boolean auth, long mtime, long size) {
    }

    /** What is remembered about one source file between reloads. */
    private record Remembered(long mtime, long size, long hash1, long hash2, long cacheSize, long cacheMtime,
                              AnimationCatalog catalog) {
    }

    private record Failure(long mtime, long size, String reason) {
    }

    private final Logger logger;
    private final Path ysmRoot;       // <dataRoot>/config/yes_steve_model
    private final Path cacheServerDir; // .../cache/server

    private volatile byte[] serverKey = new byte[56];
    private volatile List<ServerModelEntry> serverModels = List.of();
    private volatile Map<String, ServerModelEntry> serverModelById = Map.of();
    private volatile List<PackEntry> modelPacks = List.of();
    private volatile Map<String, AnimationCatalog> animationsByModel = Map.of();
    private volatile long modelIndexHash;
    private volatile long modelPacksHash;
    private volatile ReloadReport lastReport;
    private volatile List<String> failureSummaries = List.of();
    private volatile boolean ready;

    // Reload-to-reload memory. Only touched inside the synchronized methods below.
    private Map<String, Remembered> memo = new HashMap<>();
    private Map<String, Failure> failed = new HashMap<>();
    private final Map<String, long[]> verifiedCaches = new HashMap<>();
    private boolean memoLoaded;
    private String memoKey = "";

    ModelIndex(Logger logger, Path ysmRoot) {
        this.logger = logger;
        this.ysmRoot = ysmRoot;
        this.cacheServerDir = ysmRoot.resolve("cache").resolve("server");
    }

    byte[] serverKey() {
        return serverKey;
    }

    List<ServerModelEntry> serverModels() {
        return serverModels;
    }

    Map<String, ServerModelEntry> serverModelById() {
        return serverModelById;
    }

    /** Per-model animation catalog (modelId -> default + classified animation names). */
    AnimationCatalog animationCatalog(String modelId) {
        return animationsByModel.get(modelId);
    }

    List<PackEntry> modelPacks() {
        return modelPacks;
    }

    long modelIndexHash() {
        return modelIndexHash;
    }

    long modelPacksHash() {
        return modelPacksHash;
    }

    Path cacheServerDir() {
        return cacheServerDir;
    }

    /** True once the first reload has finished (before that the index is empty). */
    boolean isReady() {
        return ready;
    }

    ReloadReport lastReport() {
        return lastReport;
    }

    /** One line per model that cannot be served (parse errors), for the status command. */
    List<String> failureSummaries() {
        return failureSummaries;
    }

    /** Full reload: key, packs, incremental scan, index. Heavy IO on a cold start, cheap afterwards. Call from a background thread. */
    synchronized ReloadReport reload() {
        int previousPriority = Thread.currentThread().getPriority();
        try {
            Thread.currentThread().setPriority(Thread.MIN_PRIORITY);
        } catch (RuntimeException ignored) {
        }
        try {
            return doReload();
        } finally {
            try {
                Thread.currentThread().setPriority(previousPriority);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private ReloadReport doReload() {
        long t0 = System.nanoTime();
        loadServerKey();
        if (!memoLoaded) {
            memoLoaded = true;
            loadPersistedMemo();
        }
        String keyFingerprint = serverKeyFingerprint();
        if (!keyFingerprint.equals(memoKey)) {
            // every model hash depends on the server key: nothing remembered under another key is valid
            memo.clear();
            failed.clear();
            verifiedCaches.clear();
            memoKey = keyFingerprint;
        }
        long previousPacksHash = modelPacksHash;
        long previousIndexHash = modelIndexHash;
        Set<String> previousIds = new HashSet<>(serverModelById.keySet());
        long t1 = System.nanoTime();
        reloadModelPacks();
        modelPacksHash = calculatePacksHash(modelPacks);
        long t2 = System.nanoTime();

        List<SourceFile> sources = new ArrayList<>();
        collectSources(ysmRoot.resolve("built"), false, sources);
        collectSources(ysmRoot.resolve("custom"), false, sources);
        collectSources(ysmRoot.resolve("auth"), true, sources);

        Map<String, Remembered> newMemo = new HashMap<>();
        Map<String, Failure> newFailed = new HashMap<>();
        List<ServerModelEntry> loaded = new ArrayList<>();
        Map<String, ServerModelEntry> loadedById = new HashMap<>();
        Map<String, AnimationCatalog> loadedAnimations = new HashMap<>();
        Properties manifest = new Properties();
        List<String> newFailures = new ArrayList<>();
        List<String> summaries = new ArrayList<>();
        int parsed = 0;
        int reused = 0;
        int generated = 0;
        int failedNow = 0;
        int failedUnchanged = 0;

        for (SourceFile source : sources) {
            String key = sourceKey(source.path());
            Failure knownFailure = failed.get(key);
            if (knownFailure != null && knownFailure.mtime() == source.mtime() && knownFailure.size() == source.size()) {
                newFailed.put(key, knownFailure);
                summaries.add(key + ": " + knownFailure.reason());
                failedUnchanged++;
                continue;
            }
            Remembered entry = null;
            Remembered old = memo.get(key);
            if (old != null && old.mtime() == source.mtime() && old.size() == source.size() && cacheIntact(old)) {
                entry = old;
                reused++;
            }
            if (entry == null) {
                try {
                    RawYsmModel raw = readRawModel(source.path());
                    if (raw == null || raw.properties == null || raw.properties.sha256 == null || raw.properties.sha256.isEmpty()) {
                        Failure f = new Failure(source.mtime(), source.size(), "no model hash (empty or unsupported file)");
                        newFailed.put(key, f);
                        summaries.add(key + ": " + f.reason());
                        failedNow++;
                        continue;
                    }
                    long[] hashes = YsmCrypt.calculateModelHashes(raw.properties.sha256, serverKey);
                    Path cacheFile = cacheFile(hashes[0], hashes[1]);
                    if (!(Files.isRegularFile(cacheFile) && verifyCacheFile(cacheFile, hashes[0], hashes[1]))) {
                        writeAtomically(cacheFile, serializeCache(raw, hashes[0], hashes[1]));
                        generated++;
                    }
                    BasicFileAttributes attrs = Files.readAttributes(cacheFile, BasicFileAttributes.class);
                    verifiedCaches.put(cacheFile.getFileName().toString(), new long[]{attrs.size(), attrs.lastModifiedTime().toMillis()});
                    entry = new Remembered(source.mtime(), source.size(), hashes[0], hashes[1], attrs.size(),
                            attrs.lastModifiedTime().toMillis(), buildCatalog(raw));
                    parsed++;
                } catch (Exception e) {
                    String reason = String.valueOf(e.getMessage());
                    Failure f = new Failure(source.mtime(), source.size(), reason);
                    newFailed.put(key, f);
                    summaries.add(key + ": " + reason);
                    failedNow++;
                    String line = "Failed to index model " + key + ": " + reason;
                    newFailures.add(line);
                    logger.warning("[OpenYSM] " + line);
                    continue;
                } finally {
                    pauseBetweenParses();
                }
            }
            newMemo.put(key, entry);
            manifest.setProperty(key, entry.mtime() + ";" + String.format("%016x", entry.hash1()) + ";" + String.format("%016x", entry.hash2()));
            String id = modelIdFor(source.baseDir(), source.path());
            ServerModelEntry serverEntry = new ServerModelEntry(id, entry.hash1(), entry.hash2(),
                    id.equals("misc/1_alex") || id.equals("misc/2_steve"), source.auth());
            loaded.add(serverEntry);
            loadedById.put(id, serverEntry);
            if (entry.catalog() != null) {
                loadedAnimations.put(id, entry.catalog());
            }
        }
        long t3 = System.nanoTime();

        List<ServerModelEntry> newModels = List.copyOf(loaded);
        long newIndexHash = calculateModelIndexHash(newModels);
        Set<String> currentIds = new HashSet<>(loadedById.keySet());
        int added = 0;
        for (String id : currentIds) {
            if (!previousIds.contains(id)) {
                added++;
            }
        }
        int removed = 0;
        for (String id : previousIds) {
            if (!currentIds.contains(id)) {
                removed++;
            }
        }

        memo = newMemo;
        failed = newFailed;
        serverModels = newModels;
        serverModelById = Map.copyOf(loadedById);
        animationsByModel = Map.copyOf(loadedAnimations);
        modelIndexHash = newIndexHash;
        failureSummaries = List.copyOf(summaries);
        saveServerCacheManifest(manifest);
        savePersistedMemo();
        ready = true;

        boolean indexChanged = newIndexHash != previousIndexHash;
        boolean packsChanged = modelPacksHash != previousPacksHash;
        ReloadReport report = new ReloadReport((System.nanoTime() - t0) / 1_000_000L, (t2 - t1) / 1_000_000L, (t3 - t2) / 1_000_000L,
                sources.size(), parsed, reused, generated, failedNow, failedUnchanged, newModels.size(), added, removed,
                indexChanged, packsChanged, List.copyOf(newFailures));
        lastReport = report;
        logger.info("[OpenYSM] Indexed " + newModels.size() + " server model cache entries, " + loadedAnimations.size() + " animation catalogs");
        logger.info("[OpenYSM] " + report.summary());
        return report;
    }

    private static void pauseBetweenParses() {
        try {
            Thread.sleep(PARSE_PAUSE_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String sourceKey(Path path) {
        return ysmRoot.relativize(path).toString().replace('\\', '/');
    }

    private Path cacheFile(long hash1, long hash2) {
        return cacheServerDir.resolve(String.format("%016x%016x", hash1, hash2));
    }

    /** The cache file for a remembered entry exists and has the size/mtime it had when it was generated and verified. */
    private boolean cacheIntact(Remembered r) {
        Path file = cacheFile(r.hash1(), r.hash2());
        try {
            BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);
            if (!attrs.isRegularFile() || attrs.size() != r.cacheSize() || attrs.lastModifiedTime().toMillis() != r.cacheMtime()) {
                return false;
            }
            verifiedCaches.put(file.getFileName().toString(), new long[]{attrs.size(), attrs.lastModifiedTime().toMillis()});
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private boolean verifyCacheFile(Path file, long hash1, long hash2) throws IOException {
        BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);
        long[] known = verifiedCaches.get(file.getFileName().toString());
        if (known != null && known[0] == attrs.size() && known[1] == attrs.lastModifiedTime().toMillis()) {
            return true;
        }
        return YsmCrypt.verifyServerCache(Files.readAllBytes(file), hash1, hash2);
    }

    private byte[] serializeCache(RawYsmModel raw, long hash1, long hash2) throws Exception {
        try (YSMByteBuf serialized = YSMBinarySerializer.serialize(raw, 32, true)) {
            io.netty.buffer.ByteBuf buf = serialized.getRawBuf();
            if (buf.hasArray()) {
                return YsmCrypt.encryptServerCache(buf.array(),
                        buf.arrayOffset() + buf.readerIndex(), buf.readableBytes(), serverKey, hash1, hash2);
            }
            return YsmCrypt.encryptServerCache(serialized.toArray(), serverKey, hash1, hash2);
        }
    }

    /** A crash in the middle of a write must never leave a truncated cache file that clients would download. */
    private static void writeAtomically(Path target, byte[] data) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.write(tmp, data);
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void loadServerKey() {
        Path index = ysmRoot.resolve("cache").resolve("server_index");
        try {
            JsonObject json = JsonParser.parseString(Files.readString(index, StandardCharsets.UTF_8)).getAsJsonObject();
            byte[] key = Base64.getDecoder().decode(json.get("server_key").getAsString());
            if (key.length == 56) {
                serverKey = key;
                return;
            }
        } catch (NoSuchFileException e) {
            logger.info("[OpenYSM] No server key yet, generating one");
        } catch (Exception e) {
            logger.warning("[OpenYSM] Failed to read server key, generating a stable replacement: " + e.getMessage());
        }
        try {
            byte[] key = new byte[56];
            new SecureRandom().nextBytes(key);
            JsonObject json = new JsonObject();
            json.addProperty("server_key", Base64.getEncoder().encodeToString(key));
            Files.createDirectories(index.getParent());
            Files.writeString(index, new GsonBuilder().setPrettyPrinting().create().toJson(json), StandardCharsets.UTF_8);
            serverKey = key;
        } catch (Exception e) {
            logger.warning("[OpenYSM] Failed to write generated server key: " + e.getMessage());
        }
    }

    private long calculateModelIndexHash(List<ServerModelEntry> entries) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(serverKey);
            for (ServerModelEntry entry : entries) {
                digest.update(entry.modelId().getBytes(StandardCharsets.UTF_8));
                ByteBuffer buf = ByteBuffer.allocate(17).order(ByteOrder.LITTLE_ENDIAN);
                buf.putLong(entry.hash1());
                buf.putLong(entry.hash2());
                buf.put((byte) (entry.auth() ? 1 : 0));
                digest.update(buf.array());
            }
            byte[] hash = digest.digest();
            long value = ByteBuffer.wrap(hash, 0, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
            return value == 0L ? 1L : value;
        } catch (Exception e) {
            return System.currentTimeMillis();
        }
    }

    private static long calculatePacksHash(List<PackEntry> packs) {
        long h = 1125899906842597L;
        for (PackEntry pack : packs) {
            h = 31L * h + pack.path().hashCode();
            h = 31L * h + pack.name().hashCode();
            h = 31L * h + pack.description().hashCode();
            h = 31L * h + pack.lang().hashCode();
            if (pack.iconData() != null) {
                CRC32 crc = new CRC32();
                crc.update(pack.iconData());
                h = 31L * h + crc.getValue();
            }
        }
        return h;
    }

    /** Lists every model source below {@code baseDir}, sorted by relative path, with a change fingerprint. */
    private void collectSources(Path baseDir, boolean auth, List<SourceFile> out) {
        if (!Files.isDirectory(baseDir)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(baseDir)) {
            List<Path> paths = stream.filter(this::isModelSource)
                    .sorted(Comparator.comparing(p -> baseDir.relativize(p).toString().replace('\\', '/')))
                    .toList();
            for (Path path : paths) {
                try {
                    long[] fingerprint = path.getFileName().toString().equals("ysm.json")
                            ? folderFingerprint(path.getParent())
                            : fileFingerprint(path);
                    out.add(new SourceFile(baseDir, path, auth, fingerprint[0], fingerprint[1]));
                } catch (IOException e) {
                    logger.warning("[OpenYSM] Cannot stat model source " + path + ": " + e.getMessage());
                }
            }
        } catch (IOException e) {
            logger.warning("[OpenYSM] Failed to scan models in " + baseDir + ": " + e.getMessage());
        }
    }

    private static long[] fileFingerprint(Path path) throws IOException {
        BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
        return new long[]{attrs.lastModifiedTime().toMillis(), attrs.size()};
    }

    /** A folder-style model changes when ANY file in its folder changes, so fingerprint the whole folder. */
    private static long[] folderFingerprint(Path dir) throws IOException {
        long[] result = {0L, 0L};
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                BasicFileAttributes attrs = Files.readAttributes(p, BasicFileAttributes.class);
                if (attrs.isRegularFile()) {
                    result[0] = Math.max(result[0], attrs.lastModifiedTime().toMillis());
                    result[1] += attrs.size();
                }
            }
        }
        return result;
    }

    /**
     * Build the per-model animation catalog from a parsed model, mirroring the Folia bridge logic so
     * index-based {@code C2S_PLAY_ANIMATION} packets can be resolved to animation names on the proxy.
     */
    private AnimationCatalog buildCatalog(RawYsmModel raw) {
        if (raw == null || raw.properties == null) {
            return null;
        }
        AnimationCatalog catalog = new AnimationCatalog();
        catalog.defaultAnimations.addAll(raw.properties.extraAnimations.keySet());
        if (catalog.defaultAnimations.isEmpty() && raw.mainEntity != null) {
            RawYsmModel.RawAnimationFile extraFile = raw.mainEntity.animationFiles.get("extra");
            if (extraFile != null) {
                catalog.defaultAnimations.addAll(extraFile.animations.keySet());
            }
        }
        if (catalog.defaultAnimations.isEmpty() && raw.mainEntity != null) {
            RawYsmModel.RawAnimationFile mainFile = raw.mainEntity.animationFiles.get("main");
            if (mainFile != null) {
                String[] preferred = {"jump", "sit", "sleep", "swing_hand", "swing_offhand", "use_mainhand", "use_offhand", "sneak", "swim", "death"};
                for (String animationName : preferred) {
                    if (mainFile.animations.containsKey(animationName)) {
                        catalog.defaultAnimations.add(animationName);
                    }
                }
            }
        }
        for (RawYsmModel.ExtraAnimationClassify classify : raw.properties.extraAnimationClassifies) {
            if (classify.id == null || classify.id.isEmpty() || classify.extras == null || classify.extras.isEmpty()) {
                continue;
            }
            catalog.classifiedAnimations.put(classify.id, new ArrayList<>(classify.extras.keySet()));
        }
        if (catalog.defaultAnimations.isEmpty() && catalog.classifiedAnimations.isEmpty()) {
            return null;
        }
        fillLoopModes(catalog, raw);
        return catalog;
    }

    private static void fillLoopModes(AnimationCatalog catalog, RawYsmModel raw) {
        if (raw.mainEntity == null) {
            return;
        }
        // Every animation of the model, not only the ones the wheel lists: an NPC click or idle can name any of them
        // (old models keep extra0..extra7 in the files without listing them). "extra" wins over "main" for the same name.
        for (String file : new String[]{"main", "extra"}) {
            RawYsmModel.RawAnimationFile animations = raw.mainEntity.animationFiles.get(file);
            if (animations == null || animations.animations == null) {
                continue;
            }
            for (Map.Entry<String, RawYsmModel.RawAnimation> entry : animations.animations.entrySet()) {
                RawYsmModel.RawAnimation animation = entry.getValue();
                // Item/mod/state variants (tac:…, use_mainhand:eat, …$mod:item) are never wheel or click animations, and
                // a big library has hundreds of them per model; keep the remembered catalog small.
                if (animation == null || entry.getKey().indexOf(':') >= 0 || entry.getKey().indexOf('$') >= 0) {
                    continue;
                }
                catalog.loopModes.put(entry.getKey(), animation.loopMode);
                if (animation.length > 0.0f && Float.isFinite(animation.length)) {
                    catalog.lengths.put(entry.getKey(), animation.length);
                } else {
                    catalog.lengths.remove(entry.getKey());
                }
            }
        }
    }

    private String modelIdFor(Path baseDir, Path path) {
        if (path.getFileName().toString().equals("ysm.json")) {
            return baseDir.relativize(path.getParent()).toString().replace('\\', '/');
        }
        String rel = baseDir.relativize(path).toString().replace('\\', '/');
        if (rel.endsWith(".ysm")) {
            rel = rel.substring(0, rel.length() - 4);
        }
        return rel;
    }

    private boolean isModelSource(Path path) {
        String name = path.getFileName().toString();
        if (name.equals("ysm.json")) {
            return true;
        }
        return Files.isRegularFile(path) && name.endsWith(".ysm");
    }

    /**
     * Deletes server cache files that no model in the current index refers to (left behind when a
     * model changed or was removed). Cache files are regenerated on demand, so this is always safe.
     *
     * @return {fileCount, kilobytes}
     */
    synchronized long[] cleanOrphanCaches() {
        Set<String> keep = new HashSet<>();
        for (ServerModelEntry entry : serverModels) {
            keep.add(String.format("%016x%016x", entry.hash1(), entry.hash2()));
        }
        long count = 0L;
        long bytes = 0L;
        if (Files.isDirectory(cacheServerDir)) {
            try (Stream<Path> stream = Files.list(cacheServerDir)) {
                for (Path p : (Iterable<Path>) stream::iterator) {
                    String name = p.getFileName().toString();
                    if (!Files.isRegularFile(p) || keep.contains(name) || !name.matches("[0-9a-f]{32}")) {
                        continue;
                    }
                    try {
                        long size = Files.size(p);
                        Files.delete(p);
                        verifiedCaches.remove(name);
                        count++;
                        bytes += size;
                    } catch (IOException e) {
                        logger.warning("[OpenYSM] Could not delete orphan cache " + name + ": " + e.getMessage());
                    }
                }
            } catch (IOException e) {
                logger.warning("[OpenYSM] Could not list " + cacheServerDir + ": " + e.getMessage());
            }
        }
        return new long[]{count, bytes / 1024L};
    }

    // ---- reload-to-reload memory on disk ----

    private Path memoFile() {
        return ysmRoot.resolve("cache").resolve("server_catalog.json");
    }

    private String serverKeyFingerprint() {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(serverKey);
            return Base64.getEncoder().encodeToString(Arrays.copyOf(hash, 12));
        } catch (Exception e) {
            return "";
        }
    }

    private void loadPersistedMemo() {
        Path file = memoFile();
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            if (root.get("schema").getAsInt() != MEMO_SCHEMA || !serverKeyFingerprint().equals(root.get("key").getAsString())) {
                return;
            }
            Map<String, Remembered> loadedMemo = new HashMap<>();
            for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("entries").entrySet()) {
                JsonObject o = e.getValue().getAsJsonObject();
                AnimationCatalog catalog = null;
                if (o.has("catalog") && !o.get("catalog").isJsonNull()) {
                    JsonObject c = o.getAsJsonObject("catalog");
                    catalog = new AnimationCatalog();
                    for (JsonElement el : c.getAsJsonArray("defaults")) {
                        catalog.defaultAnimations.add(el.getAsString());
                    }
                    for (Map.Entry<String, JsonElement> cl : c.getAsJsonObject("classified").entrySet()) {
                        List<String> names = new ArrayList<>();
                        for (JsonElement el : cl.getValue().getAsJsonArray()) {
                            names.add(el.getAsString());
                        }
                        catalog.classifiedAnimations.put(cl.getKey(), names);
                    }
                    for (Map.Entry<String, JsonElement> lm : c.getAsJsonObject("loops").entrySet()) {
                        catalog.loopModes.put(lm.getKey(), lm.getValue().getAsInt());
                    }
                    if (c.has("lengths")) {
                        for (Map.Entry<String, JsonElement> len : c.getAsJsonObject("lengths").entrySet()) {
                            catalog.lengths.put(len.getKey(), len.getValue().getAsFloat());
                        }
                    }
                }
                loadedMemo.put(e.getKey(), new Remembered(o.get("mtime").getAsLong(), o.get("size").getAsLong(),
                        Long.parseUnsignedLong(o.get("h1").getAsString(), 16), Long.parseUnsignedLong(o.get("h2").getAsString(), 16),
                        o.get("cacheSize").getAsLong(), o.get("cacheMtime").getAsLong(), catalog));
            }
            memo = loadedMemo;
            memoKey = serverKeyFingerprint();
            logger.info("[OpenYSM] Restored " + loadedMemo.size() + " remembered model entries from " + file.getFileName());
        } catch (Exception e) {
            logger.warning("[OpenYSM] Ignoring unreadable " + file.getFileName() + ": " + e.getMessage());
        }
    }

    private void savePersistedMemo() {
        try {
            JsonObject root = new JsonObject();
            root.addProperty("schema", MEMO_SCHEMA);
            root.addProperty("key", serverKeyFingerprint());
            JsonObject entries = new JsonObject();
            for (Map.Entry<String, Remembered> e : memo.entrySet()) {
                Remembered r = e.getValue();
                JsonObject o = new JsonObject();
                o.addProperty("mtime", r.mtime());
                o.addProperty("size", r.size());
                o.addProperty("h1", String.format("%016x", r.hash1()));
                o.addProperty("h2", String.format("%016x", r.hash2()));
                o.addProperty("cacheSize", r.cacheSize());
                o.addProperty("cacheMtime", r.cacheMtime());
                if (r.catalog() != null) {
                    JsonObject c = new JsonObject();
                    JsonArray defaults = new JsonArray();
                    r.catalog().defaultAnimations.forEach(defaults::add);
                    c.add("defaults", defaults);
                    JsonObject classified = new JsonObject();
                    for (Map.Entry<String, List<String>> cl : r.catalog().classifiedAnimations.entrySet()) {
                        JsonArray names = new JsonArray();
                        cl.getValue().forEach(names::add);
                        classified.add(cl.getKey(), names);
                    }
                    c.add("classified", classified);
                    JsonObject loops = new JsonObject();
                    for (Map.Entry<String, Integer> lm : r.catalog().loopModes.entrySet()) {
                        loops.addProperty(lm.getKey(), lm.getValue());
                    }
                    c.add("loops", loops);
                    JsonObject lengths = new JsonObject();
                    for (Map.Entry<String, Float> len : r.catalog().lengths.entrySet()) {
                        lengths.addProperty(len.getKey(), len.getValue());
                    }
                    c.add("lengths", lengths);
                    o.add("catalog", c);
                }
                entries.add(e.getKey(), o);
            }
            root.add("entries", entries);
            writeAtomically(memoFile(), new GsonBuilder().create().toJson(root).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            logger.warning("[OpenYSM] Failed to save " + memoFile().getFileName() + ": " + e.getMessage());
        }
    }

    // ---- model source parsing ----

    private RawYsmModel readRawModel(Path path) throws Exception {
        if (path.getFileName().toString().equals("ysm.json")) {
            try (YSMFolderDeserializer deserializer = new YSMFolderDeserializer(path.getParent())) {
                return deserializer.deserialize();
            }
        }
        byte[] raw = Files.readAllBytes(path);
        int ysmCryptoVersion = ysmCryptoVersion(raw);
        if (ysmCryptoVersion == 1 || ysmCryptoVersion == 2) {
            try (YSMFolderDeserializer deserializer = new YSMFolderDeserializer(readLegacyYsmFiles(raw, ysmCryptoVersion))) {
                return deserializer.deserialize();
            }
        }
        if (ysmCryptoVersion == 3) {
            byte[] decrypted = YsmCrypt.decryptYsmFile(raw);
            try (YSMBinaryDeserializer deserializer = new YSMBinaryDeserializer(decrypted)) {
                RawYsmModel model = deserializer.deserializeKeepOpen();
                deserializer.parseYSMFooter(model);
                return model;
            }
        }
        try (YSMFolderDeserializer deserializer = new YSMFolderDeserializer(readZipFiles(raw))) {
            return deserializer.deserialize();
        }
    }

    private int ysmCryptoVersion(byte[] data) {
        if (data.length >= 8 && data[0] == (byte) 0xEF && data[1] == (byte) 0xBB && data[2] == (byte) 0xBF
                && data[3] == 0x59 && data[4] == 0x53 && data[5] == 0x47 && data[6] == 0x50) {
            return 3;
        }
        if (data.length >= 8 && data[0] == 0x59 && data[1] == 0x53 && data[2] == 0x47 && data[3] == 0x50) {
            int version = readBigEndianInt(data, 4);
            if (version == 1 || version == 2) {
                return version;
            }
        }
        return -1;
    }

    private Map<String, byte[]> readZipFiles(byte[] raw) throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(raw))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!entry.isDirectory()) {
                    files.put(entry.getName().replace('\\', '/'), zip.readAllBytes());
                }
                zip.closeEntry();
            }
        }
        return files;
    }

    // ---- legacy (v1/v2) .ysm parsing, ported verbatim from the Folia bridge ----

    private Map<String, byte[]> readLegacyYsmFiles(byte[] data, int version) throws Exception {
        if (data.length < 24) {
            return Map.of();
        }
        byte[] expectedMd5 = Arrays.copyOfRange(data, 8, 24);
        byte[] payload = Arrays.copyOfRange(data, 24, data.length);
        if (!Arrays.equals(expectedMd5, MessageDigest.getInstance("MD5").digest(payload))) {
            return Map.of();
        }
        Map<String, byte[]> files = new HashMap<>();
        int[] offset = {0};
        while (offset[0] < payload.length) {
            LegacyFile file = version == 1 ? readLegacyFileV1(payload, offset) : readLegacyFileV2(payload, offset);
            files.put(file.name().replace('\\', '/'), file.data());
        }
        return files;
    }

    private LegacyFile readLegacyFileV1(byte[] payload, int[] offset) throws Exception {
        String name = readLegacyString(payload, offset);
        int size = readLegacyInt(payload, offset);
        byte[] key = readLegacyBytes(payload, offset, 16);
        byte[] iv = readLegacyBytes(payload, offset, 16);
        byte[] encrypted = readLegacyBytes(payload, offset, size);
        return new LegacyFile(name, inflate(aesDecrypt(new SecretKeySpec(key, "AES"), new IvParameterSpec(iv), encrypted)));
    }

    private LegacyFile readLegacyFileV2(byte[] payload, int[] offset) throws Exception {
        String name = new String(Base64.getDecoder().decode(readLegacyBytes(payload, offset, readLegacyInt(payload, offset))), StandardCharsets.UTF_8);
        int fileSize = readLegacyInt(payload, offset);
        int keySize = readLegacyInt(payload, offset);
        byte[] encryptedKey = readLegacyBytes(payload, offset, keySize);
        byte[] iv = readLegacyBytes(payload, offset, 16);
        byte[] encrypted = readLegacyBytes(payload, offset, fileSize);
        byte[] md5 = MessageDigest.getInstance("MD5").digest(encrypted);
        Random random = new Random(toLong(md5));
        byte[] keyFromMd5 = new byte[16];
        random.nextBytes(keyFromMd5);
        byte[] key = aesDecrypt(new SecretKeySpec(keyFromMd5, "AES"), new IvParameterSpec(iv), encryptedKey);
        return new LegacyFile(name, inflate(aesDecrypt(new SecretKeySpec(key, "AES"), new IvParameterSpec(iv), encrypted)));
    }

    private byte[] aesDecrypt(SecretKey key, IvParameterSpec iv, byte[] encrypted) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, key, iv);
        return cipher.doFinal(encrypted);
    }

    private byte[] inflate(byte[] input) throws DataFormatException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        Inflater inflater = new Inflater();
        inflater.setInput(input);
        while (!inflater.finished()) {
            int read = inflater.inflate(buffer);
            if (read == 0 && inflater.needsInput()) {
                break;
            }
            out.write(buffer, 0, read);
        }
        inflater.end();
        return out.toByteArray();
    }

    private String readLegacyString(byte[] payload, int[] offset) {
        return new String(readLegacyBytes(payload, offset, readLegacyInt(payload, offset)), StandardCharsets.UTF_8);
    }

    private byte[] readLegacyBytes(byte[] payload, int[] offset, int length) {
        byte[] bytes = Arrays.copyOfRange(payload, offset[0], offset[0] + length);
        offset[0] += length;
        return bytes;
    }

    private int readLegacyInt(byte[] payload, int[] offset) {
        int value = readBigEndianInt(payload, offset[0]);
        offset[0] += 4;
        return value;
    }

    private int readBigEndianInt(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 24) | ((data[offset + 1] & 0xFF) << 16) | ((data[offset + 2] & 0xFF) << 8) | (data[offset + 3] & 0xFF);
    }

    private long toLong(byte[] bytes) {
        long value = 0L;
        for (byte b : bytes) {
            value = (value << 8) + (b & 0xFFL);
        }
        return value;
    }

    private record LegacyFile(String name, byte[] data) {
    }

    // ---- manifest (kept for compatibility with older bridge jars; only current sources are listed) ----

    private void saveServerCacheManifest(Properties manifest) {
        Path file = ysmRoot.resolve("cache").resolve("server_manifest.properties");
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (var writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                manifest.store(writer, "OpenYSM server cache manifest");
            }
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            logger.warning("[OpenYSM] Failed to save server cache manifest: " + e.getMessage());
        }
    }

    // ---- model packs (icons / translations) ----

    private void reloadModelPacks() {
        List<PackEntry> loaded = new ArrayList<>();
        loadPackEntries(ysmRoot.resolve("built"), loaded);
        loadPackEntries(ysmRoot.resolve("custom"), loaded);
        loadPackEntries(ysmRoot.resolve("auth"), loaded);
        modelPacks = List.copyOf(loaded);
        logger.info("[OpenYSM] Loaded " + modelPacks.size() + " model pack(s) (folder icons/translations)");
    }

    /** Scan a model root for per-folder ysm-pack.png / ysm-pack.json (folder cover + translations). */
    private void loadPackEntries(Path baseDir, List<PackEntry> loadedPacks) {
        if (!Files.isDirectory(baseDir)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(baseDir)) {
            stream.filter(Files::isDirectory).filter(path -> !path.equals(baseDir)).forEach(path -> {
                Path icon = path.resolve("ysm-pack.png");
                Path json = path.resolve("ysm-pack.json");
                if (!Files.isRegularFile(icon) && !Files.isRegularFile(json)) {
                    return;
                }
                String packPath = baseDir.relativize(path).toString().replace('\\', '/') + "/";
                byte[] iconData = null;
                int width = 0;
                int height = 0;
                String name = "";
                String description = "";
                Map<String, Map<String, String>> lang = new HashMap<>();
                try {
                    if (Files.isRegularFile(json)) {
                        JsonObject root = JsonParser.parseString(Files.readString(json, StandardCharsets.UTF_8)).getAsJsonObject();
                        if (root.has("name")) name = root.get("name").getAsString();
                        if (root.has("description")) description = root.get("description").getAsString();
                        com.google.gson.JsonElement langEl = root.get("lang");
                        if (langEl != null && langEl.isJsonObject()) {
                            for (Map.Entry<String, com.google.gson.JsonElement> le : langEl.getAsJsonObject().entrySet()) {
                                if (!le.getValue().isJsonObject()) continue;
                                Map<String, String> translations = new HashMap<>();
                                for (Map.Entry<String, com.google.gson.JsonElement> t : le.getValue().getAsJsonObject().entrySet()) {
                                    translations.put(t.getKey(), t.getValue().getAsString());
                                }
                                lang.put(le.getKey(), translations);
                            }
                        }
                    }
                    if (Files.isRegularFile(icon)) {
                        iconData = Files.readAllBytes(icon);
                        int[] size = pngSize(iconData);
                        width = size[0];
                        height = size[1];
                    }
                } catch (Exception ignored) {
                }
                loadedPacks.add(new PackEntry(packPath, iconData, width, height, name, description, lang));
            });
        } catch (IOException ignored) {
        }
    }

    private static int[] pngSize(byte[] data) {
        if (data == null || data.length < 24 || (data[0] & 0xFF) != 0x89 || data[1] != 0x50 || data[2] != 0x4E || data[3] != 0x47) {
            return new int[]{0, 0};
        }
        int width = ((data[16] & 0xFF) << 24) | ((data[17] & 0xFF) << 16) | ((data[18] & 0xFF) << 8) | (data[19] & 0xFF);
        int height = ((data[20] & 0xFF) << 24) | ((data[21] & 0xFF) << 16) | ((data[22] & 0xFF) << 8) | (data[23] & 0xFF);
        return new int[]{width, height};
    }
}
