package rip.ysm.velocity;

import com.elfmcys.yesstevemodel.resource.ModelLimits;
import com.elfmcys.yesstevemodel.resource.ModelLimits.Limits;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import rip.ysm.library.CacheFolder;
import rip.ysm.library.ModelFiles;
import rip.ysm.library.ModelFolder;
import rip.ysm.library.ServerKey;
import rip.ysm.security.YsmCrypt;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;
import java.util.stream.Stream;
import java.util.zip.CRC32;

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
    private static final int MEMO_SCHEMA = 6;
    private static final long PARSE_PAUSE_MILLIS = 2L;

    record ServerModelEntry(String modelId, long hash1, long hash2, boolean customSkin, boolean auth) {
    }

    record PackEntry(String path, byte[] iconData, int iconWidth, int iconHeight,
                     String name, String description, Map<String, Map<String, String>> lang, boolean auth) {
        /** A folder of private models is nobody's business who gets none of them: its name and its cover say whose they are. */
        boolean isFor(List<ServerModelEntry> allowed) {
            return !auth || allowed.stream().anyMatch(model -> model.modelId().startsWith(path));
        }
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

        /** Null also for a name that is too long: every player on the server would be sent it, and clients take 32,767 characters at most. */
        String resolve(String category, int index) {
            List<String> list = classifiedAnimations.get(category);
            if (list == null || list.isEmpty()) {
                list = defaultAnimations;
            }
            String name = index >= 0 && index < list.size() ? list.get(index) : null;
            return name == null || name.length() > OpenYSMVelocityBridge.MAX_ANIMATION_NAME_LENGTH ? null : name;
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
                              String sum, AnimationCatalog catalog) {
    }

    private record Failure(long mtime, long size, String reason) {
    }

    /**
     * The models of the last reload, and what was wrong with it. Whoever asks for both must look at the same one: in between, a model
     * that comes back would be neither in the list nor missing.
     *
     * @param missing         models whose files are there, but could not be used
     * @param complete        false: not all of the folders could be seen
     * @param missingPrivate  those of {@code missing} that are private
     * @param privateComplete false: not all of the private folders could be seen
     */
    record Listed(Map<String, ServerModelEntry> byId, Set<String> missing, boolean complete, Set<String> missingPrivate, boolean privateComplete) {
        /** True as well while the list is empty (it is not read yet, or the folders cannot be read), and for the model that is part of the mod. */
        boolean has(String id) {
            return byId.isEmpty() || byId.containsKey(id) || id.equals("default");
        }

        /** This model is not in the list, but that does not mean that somebody took it away. */
        boolean isMissingForNow(String id) {
            return !complete || missing.contains(id);
        }
    }

    private final Logger logger;
    private final Path ysmRoot;       // <dataRoot>/config/yes_steve_model
    private final Path cacheServerDir; // .../cache/server

    private volatile byte[] serverKey = new byte[56];
    private boolean hasServerKey;
    private volatile List<ServerModelEntry> serverModels = List.of();
    private volatile Listed listed = new Listed(Map.of(), Set.of(), true, Set.of(), true);
    private volatile List<PackEntry> modelPacks = List.of();
    private volatile Map<String, AnimationCatalog> animationsByModel = Map.of();
    private volatile long modelIndexHash;
    private volatile long modelPacksHash;
    private volatile ReloadReport lastReport;
    private volatile List<String> failureSummaries = List.of();
    /** Cache file name -> the model it is made from. */
    private volatile Map<String, SourceFile> sourceByCache = Map.of();
    /** Cache file name -> SHA-256 of what is in it, as a client reads it. */
    private volatile Map<String, byte[]> sumByCache = Map.of();
    /** Cache files that could not be written again, so that each is reported once. */
    private final Set<String> reportedMissing = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile boolean ready;
    /** Cache files that a player is still to get. */
    private volatile java.util.function.Predicate<String> inUse = name -> false;

    // Reload-to-reload memory. Only touched inside the synchronized methods below.
    private Map<String, Remembered> memo = new HashMap<>();
    private Map<String, Failure> failed = new HashMap<>();
    private boolean memoLoaded;
    private String memoKey = "";

    ModelIndex(Logger logger, Path ysmRoot) {
        this.logger = logger;
        this.ysmRoot = ysmRoot;
        this.cacheServerDir = ysmRoot.resolve("cache").resolve("server");
    }

    void setInUse(java.util.function.Predicate<String> inUse) {
        this.inUse = inUse;
    }

    /** SHA-256 of what this model is once it is on a client, or null when that is not known. */
    byte[] contentSum(ServerModelEntry entry) {
        return sumByCache.get(cacheName(entry.hash1(), entry.hash2()));
    }

    byte[] serverKey() {
        return serverKey;
    }

    List<ServerModelEntry> serverModels() {
        return serverModels;
    }

    Map<String, ServerModelEntry> serverModelById() {
        return listed.byId();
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

    Listed listed() {
        return listed;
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
            memoKey = keyFingerprint;
        }
        long previousPacksHash = modelPacksHash;
        long previousIndexHash = modelIndexHash;
        Set<String> previousIds = new HashSet<>(listed.byId().keySet());
        long t1 = System.nanoTime();
        reloadModelPacks();
        modelPacksHash = calculatePacksHash(modelPacks);
        long t2 = System.nanoTime();

        List<SourceFile> sources = new ArrayList<>();
        boolean allSeen = collectSources(ysmRoot.resolve("built"), false, sources)
                & collectSources(ysmRoot.resolve("custom"), false, sources);
        boolean allPrivateSeen = collectSources(ysmRoot.resolve("auth"), true, sources);
        allSeen &= allPrivateSeen;

        Map<String, Remembered> newMemo = new HashMap<>();
        Map<String, Failure> newFailed = new HashMap<>();
        List<ServerModelEntry> loaded = new ArrayList<>();
        Map<String, ServerModelEntry> loadedById = new HashMap<>();
        Map<String, AnimationCatalog> loadedAnimations = new HashMap<>();
        Map<String, SourceFile> loadedSources = new HashMap<>();
        Map<String, byte[]> loadedSums = new HashMap<>();
        Properties manifest = new Properties();
        List<String> newFailures = new ArrayList<>();
        Set<String> nowMissing = new HashSet<>();
        Set<String> nowMissingPrivate = new HashSet<>();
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
                nowMissing.add(modelIdFor(source.baseDir(), source.path()));
                if (source.auth()) {
                    nowMissingPrivate.add(modelIdFor(source.baseDir(), source.path()));
                }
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
                CopyOnWriteArrayList<String> without = new CopyOnWriteArrayList<>();
                try {
                    RawYsmModel raw = ModelFiles.read(source.path(), Limits.OWN, without);
                    long[] hashes = YsmCrypt.calculateModelHashes(raw.properties.sha256, serverKey);
                    Path cacheFile = cacheFile(hashes[0], hashes[1]);
                    byte[] content = ModelFiles.contentOf(raw, Limits.OWN);
                    byte[] sum = ModelFiles.sha256(content);
                    // the hashes come from a text in the file that may be a lie: a file must not take the place of another one
                    byte[] same = loadedSums.get(cacheName(hashes[0], hashes[1]));
                    if (same != null && !Arrays.equals(same, sum)) {
                        logger.info("[OpenYSM] The model " + key + " says that it is the same as "
                                + sourceKey(loadedSources.get(cacheName(hashes[0], hashes[1])).path()) + ", but there is something else in it; it is kept apart");
                    }
                    // A file of a player never gets the name that it claims: a released client that has it would take it for the real one later.
                    if (same == null ? source.auth() : !Arrays.equals(same, sum)) {
                        hashes = YsmCrypt.calculateModelHashes(raw.properties.sha256 + HexFormat.of().formatHex(sum), serverKey);
                        cacheFile = cacheFile(hashes[0], hashes[1]);
                    }
                    if (!Arrays.equals(sum, sumOfCache(cacheFile, hashes))) {
                        CacheFolder.write(cacheFile, ModelFiles.makeCache(content, serverKey, hashes[0], hashes[1], Limits.OWN).file());
                        generated++;
                    }
                    BasicFileAttributes attrs = Files.readAttributes(cacheFile, BasicFileAttributes.class);
                    // no file has the time or the size -1: the next reload reads the model again, whatever its files look like then
                    entry = new Remembered(without.isEmpty() ? source.mtime() : -1L, without.isEmpty() ? source.size() : -1L, hashes[0], hashes[1], attrs.size(),
                            attrs.lastModifiedTime().toMillis(), HexFormat.of().formatHex(sum), buildCatalog(raw));
                    parsed++;
                    if (!without.isEmpty()) {
                        logger.warning("[OpenYSM] The model " + key + " is used without a part of its files: " + ModelFiles.list(without));
                    }
                    if (raw.mainEntity != null && raw.mainEntity.textures.keySet().stream().anyMatch(name -> name.length() > ModelSwitchPacer.MAX_NAME_LENGTH)) {
                        logger.warning("[OpenYSM] Model " + key + " has a texture name longer than " + ModelSwitchPacer.MAX_NAME_LENGTH + " characters; players cannot pick that texture");
                    }
                } catch (InterruptedException e) {
                    throw new IllegalStateException("the reload was stopped");
                } catch (Throwable e) { // this file costs only itself
                    String reason = ModelLimits.reason(e) + (without.isEmpty() ? "" : "; " + ModelFiles.list(without));
                    if (ModelFiles.isFaultOfTheFile(e) && without.isEmpty()) {
                        newFailed.put(key, new Failure(source.mtime(), source.size(), reason));
                    } // else the next reload tries again
                    nowMissing.add(modelIdFor(source.baseDir(), source.path()));
                    if (source.auth()) {
                        nowMissingPrivate.add(modelIdFor(source.baseDir(), source.path()));
                    }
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
            loadedSources.putIfAbsent(cacheName(entry.hash1(), entry.hash2()), source);
            loadedSums.putIfAbsent(cacheName(entry.hash1(), entry.hash2()), HexFormat.of().parseHex(entry.sum()));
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
        sourceByCache = Map.copyOf(loadedSources);
        sumByCache = Map.copyOf(loadedSums);
        reportedMissing.clear();
        serverModels = newModels;
        listed = new Listed(Map.copyOf(loadedById), Set.copyOf(nowMissing), allSeen, Set.copyOf(nowMissingPrivate), allPrivateSeen);
        animationsByModel = Map.copyOf(loadedAnimations);
        modelIndexHash = newIndexHash;
        failureSummaries = List.copyOf(summaries);
        saveServerCacheManifest(manifest);
        savePersistedMemo();
        ready = true;
        if (allSeen && !newModels.isEmpty()) { // else a folder may only be out of reach for now
            long[] removedFiles = cleanOrphanCaches();
            if (removedFiles[0] > 0L) {
                logger.info("[OpenYSM] Removed " + removedFiles[0] + " cache files of models that are not here any more (" + removedFiles[1] + " KB)");
            }
        }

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

    static String cacheName(long hash1, long hash2) {
        return CacheFolder.fileName(hash1, hash2);
    }

    private Path cacheFile(long hash1, long hash2) {
        return cacheServerDir.resolve(cacheName(hash1, hash2));
    }

    /**
     * Writes the cache file of a listed model again after somebody deleted it: whoever asked for it would wait for it for good.
     * Does not wait for a running reload. Logs once per file why it is not possible.
     */
    boolean restoreCache(String name) {
        SourceFile source = sourceByCache.get(name);
        String reason;
        if (source == null) {
            reason = "it belongs to no model in the list";
        } else {
            try {
                ModelFiles.Cache cache = ModelFiles.makeCache(ModelFiles.read(source.path(), Limits.OWN), serverKey,
                        Long.parseUnsignedLong(name.substring(0, 16), 16), Long.parseUnsignedLong(name.substring(16), 16), Limits.OWN);
                if (Arrays.equals(cache.sum(), sumByCache.get(name))) {
                    CacheFolder.write(cacheServerDir.resolve(name), cache.file());
                    logger.info("[OpenYSM] The cache file of model " + sourceKey(source.path()) + " was missing or could not be read, and is there again");
                    return true;
                }
                reason = "the model was changed since the last reload";
            } catch (Throwable e) {
                reason = e.toString();
            }
        }
        if (reportedMissing.add(name)) {
            logger.warning("[OpenYSM] The cache file " + name + (source == null ? "" : " of model " + sourceKey(source.path()))
                    + " is missing and cannot be written again: " + reason);
        }
        return false;
    }

    /** The names of the textures of a model in the list, its default one first. Reads the file; empty when that is not possible. */
    List<String> texturesOf(String modelId) {
        ServerModelEntry entry = listed.byId().get(modelId);
        SourceFile source = entry == null ? null : sourceByCache.get(cacheName(entry.hash1(), entry.hash2()));
        if (source == null) {
            return List.of();
        }
        try {
            RawYsmModel raw = ModelFiles.read(source.path(), Limits.OWN);
            List<String> names = new ArrayList<>(raw.mainEntity.textures.keySet());
            if (names.remove(raw.properties.defaultTexture)) {
                names.add(0, raw.properties.defaultTexture);
            }
            return names;
        } catch (Throwable e) {
            logger.warning("[OpenYSM] The textures of the model " + modelId + " cannot be read: " + ModelLimits.reason(e));
            return List.of();
        }
    }

    /** The cache file for a remembered entry exists and has the size/mtime it had when it was generated and verified. */
    private boolean cacheIntact(Remembered r) {
        Path file = cacheFile(r.hash1(), r.hash2());
        try {
            BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);
            return attrs.isRegularFile() && attrs.size() == r.cacheSize() && attrs.lastModifiedTime().toMillis() == r.cacheMtime();
        } catch (IOException e) {
            return false;
        }
    }

    /** Null when there is no such file or it cannot be used, so that it has to be made. */
    private byte[] sumOfCache(Path file, long[] hashes) throws InterruptedException {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            return ModelFiles.openCache(Files.readAllBytes(file), serverKey, hashes[0], hashes[1], Limits.OWN).sum();
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            return null;
        }
    }

    private void loadServerKey() {
        serverKey = ServerKey.load(ysmRoot.resolve("cache").resolve("server_index"), hasServerKey ? serverKey : null, logger);
        hasServerKey = true;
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

    /** Adds every model source below {@code baseDir}. False: not all could be seen; what was known there and still has its file is kept then. */
    private boolean collectSources(Path baseDir, boolean auth, List<SourceFile> out) {
        ModelFolder.Scan scan = ModelFolder.scan(baseDir, logger);
        List<SourceFile> sources = new ArrayList<>();
        Set<Path> found = new HashSet<>();
        for (ModelFolder.Found model : scan.models()) {
            found.add(model.path());
            Remembered before = model.whole() ? null : memo.get(sourceKey(model.path()));
            sources.add(before == null ? new SourceFile(baseDir, model.path(), auth, model.modified(), model.size())
                    : new SourceFile(baseDir, model.path(), auth, before.mtime(), before.size()));
        }
        if (!scan.complete()) {
            for (Map.Entry<String, Remembered> entry : memo.entrySet()) {
                Path path = ysmRoot.resolve(entry.getKey());
                if (path.startsWith(baseDir) && !found.contains(path) && !Files.notExists(path)) {
                    sources.add(new SourceFile(baseDir, path, auth, entry.getValue().mtime(), entry.getValue().size()));
                }
            }
        }
        sources.sort(Comparator.comparing(source -> baseDir.relativize(source.path()).toString().replace('\\', '/')));
        out.addAll(sources);
        return scan.complete();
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

    /**
     * Deletes the files in {@code cache/server} that belong to no model in the index (left behind when a model changed or was
     * removed), and what an interrupted write left there an hour ago or more. A file that a player is still to get stays until
     * the next time. Other names are not touched.
     *
     * @return {fileCount, kilobytes}
     */
    synchronized long[] cleanOrphanCaches() {
        Set<String> listed = sumByCache.keySet();
        long[] removed = CacheFolder.clean(cacheServerDir, name -> listed.contains(name) || inUse.test(name), logger);
        return new long[]{removed[0], removed[1] / 1024L};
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
                        o.get("cacheSize").getAsLong(), o.get("cacheMtime").getAsLong(), o.get("sum").getAsString(), catalog));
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
                o.addProperty("sum", r.sum());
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
            CacheFolder.write(memoFile(), new GsonBuilder().create().toJson(root).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            logger.warning("[OpenYSM] Failed to save " + memoFile().getFileName() + ": " + e.getMessage());
        }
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
        loadPackEntries(ysmRoot.resolve("built"), false, loaded);
        loadPackEntries(ysmRoot.resolve("custom"), false, loaded);
        loadPackEntries(ysmRoot.resolve("auth"), true, loaded);
        modelPacks = List.copyOf(loaded);
        logger.info("[OpenYSM] Loaded " + modelPacks.size() + " model pack(s) (folder icons/translations)");
    }

    /** Scan a model root for per-folder ysm-pack.png / ysm-pack.json (folder cover + translations). */
    private void loadPackEntries(Path baseDir, boolean auth, List<PackEntry> loadedPacks) {
        ModelFolder.foldersIn(baseDir).forEach(path -> {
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
            loadedPacks.add(new PackEntry(packPath, iconData, width, height, name, description, lang, auth));
        });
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
