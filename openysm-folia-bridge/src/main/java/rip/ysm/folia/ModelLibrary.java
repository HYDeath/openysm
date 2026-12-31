package rip.ysm.folia;

import com.elfmcys.yesstevemodel.resource.ModelLimits;
import com.elfmcys.yesstevemodel.resource.ModelLimits.Limits;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;
import rip.ysm.library.CacheFolder;
import rip.ysm.library.ModelFiles;
import rip.ysm.library.ModelFolder;
import rip.ysm.security.YsmCrypt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * The models in the folders of the server and the files that clients download for them. What was found out about a model is
 * remembered as long as its files do not change, so a reload reads only what is new.
 */
final class ModelLibrary {

    enum Kind { PUBLIC, PRIVATE, PENDING }

    /** @param sum SHA-256 of what a client reads out of the cache file */
    record Model(String id, Path source, Kind kind, long hash1, long hash2, byte[] sum, AnimationCatalog animations,
                 Set<String> longTextureNames, ModelSimilarityIndex.Fingerprint fingerprint) {
        String cacheName() {
            return CacheFolder.fileName(hash1, hash2);
        }
    }

    /** The files of a model: the time of the last change and all sizes together. */
    private record State(long modified, long size) {
    }

    /** No file is like this: the next reload reads the model again, whatever its files look like then. */
    private static final State READ_AGAIN = new State(-1L, -1L);

    private record Known(State files, State cache, Model model) {
    }

    private record Failure(State files) {
    }

    /**
     * @param missing         models whose files are there, but could not be used
     * @param complete        false: not all of the folders could be seen
     * @param missingPrivate  those of {@code missing} that are private
     * @param privateComplete false: not all of the private folders could be seen
     */
    record Gaps(Set<String> missing, boolean complete, Set<String> missingPrivate, boolean privateComplete) {
        static final Gaps NONE = new Gaps(Set.of(), true, Set.of(), true);

        /** For a model that is not in the list: that does not mean that somebody took it away. */
        boolean isMissingForNow(String id) {
            return !complete || missing.contains(id);
        }
    }

    private record Source(Path base, Path path, Kind kind, State files) {
        String key() {
            return base.getFileName() + "/" + base.relativize(path).toString().replace('\\', '/');
        }
    }

    private final Path root;
    private final Logger logger;
    private final Predicate<String> inUse;
    private Map<String, Known> known = new HashMap<>();
    private Map<String, Failure> failed = new HashMap<>();
    private byte[] key = new byte[0];
    private volatile List<Model> models = List.of();
    private volatile Gaps gaps = Gaps.NONE;
    /** Cache files that could not be written again, so that each is reported once. */
    private final Set<String> reportedMissing = ConcurrentHashMap.newKeySet();

    /** @param inUse cache files that a player is still to get */
    ModelLibrary(Path root, Logger logger, Predicate<String> inUse) {
        this.root = root;
        this.logger = logger;
        this.inUse = inUse;
    }

    Path cacheFolder() {
        return root.resolve("cache").resolve("server");
    }

    List<Model> models() {
        return models;
    }

    /** What the last reload could not see or use. */
    Gaps gaps() {
        return gaps;
    }

    synchronized List<Model> reload(byte[] serverKey) {
        if (!Arrays.equals(key, serverKey)) { // the names of all cache files come from it
            key = serverKey.clone();
            known = new HashMap<>();
            failed = new HashMap<>();
        }
        List<Source> sources = new ArrayList<>();
        boolean allSeen = scan(root.resolve("built"), Kind.PUBLIC, sources)
                & scan(root.resolve("custom"), Kind.PUBLIC, sources);
        boolean allPrivateSeen = scan(root.resolve("auth"), Kind.PRIVATE, sources);
        allSeen &= allPrivateSeen & scan(root.resolve("review"), Kind.PENDING, sources);
        Properties before = readManifest();
        Properties manifest = new Properties();
        Map<String, Known> nowKnown = new HashMap<>();
        Map<String, Failure> nowFailed = new HashMap<>();
        List<Model> loaded = new ArrayList<>();
        Map<String, Model> byCache = new HashMap<>();
        Set<String> nowMissing = new HashSet<>();
        Set<String> nowMissingPrivate = new HashSet<>();
        List<String> stillLeftOut = new ArrayList<>();
        int read = 0;
        int written = 0;
        for (Source source : sources) {
            String name = source.key();
            Failure failure = failed.get(name);
            if (failure != null && failure.files().equals(source.files())) {
                nowFailed.put(name, failure); // why was in the log when it was new
                nowMissing.add(idOf(source));
                if (source.kind() == Kind.PRIVATE) {
                    nowMissingPrivate.add(idOf(source));
                }
                stillLeftOut.add(name);
                continue;
            }
            Known entry = known.get(name);
            if (entry == null || !entry.files().equals(source.files()) || !entry.cache().equals(stateOf(cacheFolder().resolve(entry.model().cacheName())))) {
                CopyOnWriteArrayList<String> without = new CopyOnWriteArrayList<>();
                try {
                    read++;
                    RawYsmModel raw = ModelFiles.read(source.path(), Limits.OWN, without);
                    long[] hashes = YsmCrypt.calculateModelHashes(raw.properties.sha256, serverKey);
                    String cacheName = CacheFolder.fileName(hashes[0], hashes[1]);
                    String notedName = before.getProperty(name + ".cache", "").split(";")[0];
                    byte[] sum = notedSum(notedName, source, before);
                    if (sum != null && !notedName.equals(cacheName)) { // the name comes from the files, for a model kept apart from the sum too
                        long[] own = YsmCrypt.calculateModelHashes(raw.properties.sha256 + HexFormat.of().formatHex(sum), serverKey);
                        if (!notedName.equals(CacheFolder.fileName(own[0], own[1]))) {
                            sum = null; // it was noted for other files, although they have the same size and time
                        }
                    }
                    byte[] content = null;
                    if (sum == null) {
                        content = ModelFiles.contentOf(raw, Limits.OWN);
                        sum = ModelFiles.sha256(content);
                    }
                    // the hashes come from a text in the file that may be a lie: a file must not take the place of another one
                    Model same = byCache.get(cacheName);
                    if (same != null && !Arrays.equals(same.sum(), sum)) {
                        logger.info("The model " + name + " says that it is the same as " + same.id() + ", but there is something else in it; it is kept apart");
                    }
                    // A file of a player never gets the name that it claims: a released client that has it would take it for the real one
                    // later. (So everybody downloads the private models once more after the update to this plugin.)
                    boolean apart = same == null ? source.kind() != Kind.PUBLIC : !Arrays.equals(same.sum(), sum);
                    if (apart) {
                        hashes = YsmCrypt.calculateModelHashes(raw.properties.sha256 + HexFormat.of().formatHex(sum), serverKey);
                        cacheName = CacheFolder.fileName(hashes[0], hashes[1]);
                    }
                    if (content == null && !cacheName.equals(notedName)) { // there is no such file yet, or nobody knows what is in it
                        content = ModelFiles.contentOf(raw, Limits.OWN);
                    }
                    if (content != null && !Arrays.equals(sum, sumOfCache(cacheName, hashes))) {
                        CacheFolder.write(cacheFolder().resolve(cacheName), ModelFiles.makeCache(content, serverKey, hashes[0], hashes[1], Limits.OWN).file());
                        written++;
                    }
                    String id = idOf(source);
                    Model model = new Model(id, source.path(), source.kind(), hashes[0], hashes[1], sum, AnimationCatalog.of(raw), longTextureNames(raw),
                            ModelSimilarityIndex.of(id, source.kind(), raw, stemOf(source.path()), source.files().size(), source.files().modified()));
                    entry = new Known(without.isEmpty() ? source.files() : READ_AGAIN, stateOf(cacheFolder().resolve(cacheName)), model);
                    if (!without.isEmpty()) {
                        logger.warning("The model " + name + " is used without a part of its files: " + ModelFiles.list(without));
                    }
                } catch (InterruptedException e) {
                    throw new IllegalStateException("the reload was stopped");
                } catch (Throwable e) { // this file costs only itself
                    if (ModelFiles.isFaultOfTheFile(e) && without.isEmpty()) {
                        nowFailed.put(name, new Failure(source.files()));
                    } // else the next reload tries again
                    nowMissing.add(idOf(source));
                    if (source.kind() == Kind.PRIVATE) {
                        nowMissingPrivate.add(idOf(source));
                    }
                    logger.warning("Left out the model " + name + ": " + ModelLimits.reason(e) + (without.isEmpty() ? "" : "; " + ModelFiles.list(without)));
                    continue;
                }
            }
            nowKnown.put(name, entry);
            loaded.add(entry.model());
            byCache.putIfAbsent(entry.model().cacheName(), entry.model());
            remember(manifest, name, entry);
        }
        known = nowKnown;
        failed = nowFailed;
        reportedMissing.clear();
        gaps = new Gaps(Set.copyOf(nowMissing), allSeen, Set.copyOf(nowMissingPrivate), allPrivateSeen);
        models = List.copyOf(loaded);
        writeManifest(manifest);
        logger.info("Model library: " + loaded.size() + " models, " + read + " read, " + written + " cache files written, " + nowMissing.size() + " left out");
        if (!stillLeftOut.isEmpty()) {
            logger.info("Still left out, because their files did not change: " + String.join(", ", stillLeftOut.subList(0, Math.min(10, stillLeftOut.size())))
                    + (stillLeftOut.size() > 10 ? ", …" : ""));
        }
        if (allSeen && !loaded.isEmpty()) { // else a folder may only be out of reach for now
            Set<String> listed = new HashSet<>();
            loaded.forEach(model -> listed.add(model.cacheName()));
            long[] removed = CacheFolder.clean(cacheFolder(), file -> listed.contains(file) || inUse.test(file), logger);
            if (removed[0] > 0L) {
                logger.info("Removed " + removed[0] + " cache files of models that are not here any more (" + removed[1] / 1024L + " KB)");
            }
        }
        return models;
    }

    /** The names of the textures of a model in the list. Reads the file; empty when that is not possible. */
    List<String> texturesOf(String id) {
        for (Model model : models) {
            if (model.id().equals(id)) {
                try {
                    return List.copyOf(ModelFiles.read(model.source(), Limits.OWN).mainEntity.textures.keySet());
                } catch (Throwable e) {
                    logger.warning("The textures of the model " + id + " cannot be read: " + ModelLimits.reason(e));
                }
            }
        }
        return List.of();
    }

    /**
     * Writes the cache file of a listed model again after somebody deleted it: whoever asked for it would wait for it for good.
     * Does not wait for a reload. Logs once per file why it is not possible.
     */
    boolean restore(String cacheName, byte[] serverKey) {
        String reason = "it belongs to no model in the list";
        String id = null;
        for (Model model : models) {
            if (!cacheName.equals(model.cacheName())) {
                continue;
            }
            id = model.id();
            try {
                ModelFiles.Cache cache = ModelFiles.makeCache(ModelFiles.read(model.source(), Limits.OWN), serverKey, model.hash1(), model.hash2(), Limits.OWN);
                if (Arrays.equals(cache.sum(), model.sum())) {
                    CacheFolder.write(cacheFolder().resolve(cacheName), cache.file());
                    logger.info("The cache file of model " + id + " was missing or could not be read, and is there again");
                    return true;
                }
                reason = "the model was changed since the last reload";
            } catch (Throwable e) {
                reason = e.toString();
            }
        }
        if (reportedMissing.add(cacheName)) {
            logger.warning("The cache file " + cacheName + (id == null ? "" : " of model " + id) + " is missing and cannot be written again: " + reason);
        }
        return false;
    }

    /** What is in the cache file, when it is noted that it was made from this source as it is now. */
    private byte[] notedSum(String cacheName, Source source, Properties manifest) {
        String name = source.key();
        State cache = stateOf(cacheFolder().resolve(cacheName));
        String noted = manifest.getProperty(name + ".sum", "");
        return cache != null && noted.matches("[0-9a-f]{64}")
                && (cacheName + ";" + cache.modified() + ";" + cache.size()).equals(manifest.getProperty(name + ".cache"))
                && Long.toString(source.files().size()).equals(manifest.getProperty(name + ".size"))
                && Long.toString(source.files().modified()).equals(manifest.getProperty(name + ".modified")) ? HexFormat.of().parseHex(noted) : null;
    }

    /** Null when there is no such file or it cannot be used. */
    private byte[] sumOfCache(String cacheName, long[] hashes) throws InterruptedException {
        Path file = cacheFolder().resolve(cacheName);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            return ModelFiles.openCache(Files.readAllBytes(file), key, hashes[0], hashes[1], Limits.OWN).sum();
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ the folders

    /** False: not all of it could be seen. What was known there before and still has its file is kept then. */
    private boolean scan(Path base, Kind kind, List<Source> out) {
        ModelFolder.Scan scan = ModelFolder.scan(base, logger);
        List<Source> sources = new ArrayList<>();
        Set<Path> found = new HashSet<>();
        for (ModelFolder.Found model : scan.models()) {
            found.add(model.path());
            // of the folder "review" only the uploads that wait
            if (kind != Kind.PENDING || base.relativize(model.path()).startsWith(ModelUploadService.PENDING_FOLDER)) {
                Source source = new Source(base, model.path(), kind, new State(model.modified(), model.size()));
                Known before = model.whole() ? null : known.get(source.key());
                sources.add(before == null ? source : new Source(base, model.path(), kind, before.files()));
            }
        }
        if (!scan.complete()) {
            for (Known entry : known.values()) {
                Model model = entry.model();
                if (model.source().startsWith(base) && !found.contains(model.source()) && !Files.notExists(model.source())) {
                    sources.add(new Source(base, model.source(), kind, entry.files()));
                }
            }
        }
        sources.sort(Comparator.comparing(source -> base.relativize(source.path()).toString().replace('\\', '/')));
        out.addAll(sources);
        return scan.complete();
    }

    private static State stateOf(Path file) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
            return attributes.isRegularFile() ? new State(attributes.lastModifiedTime().toMillis(), attributes.size()) : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static String idOf(Source source) {
        String path = source.base().relativize(source.path()).toString().replace('\\', '/');
        return path.endsWith("ysm.json") && source.path().getFileName().toString().equals("ysm.json")
                ? path.substring(0, Math.max(0, path.length() - "ysm.json".length() - 1)) : path;
    }

    private static String stemOf(Path path) {
        String name = path.getFileName().toString();
        return name.equals("ysm.json") ? path.getParent().getFileName().toString() : name.substring(0, name.length() - ".ysm".length());
    }

    /** These are kept as long as the model exists, and a file can have millions of letters in a name. */
    private static final int MAX_LONG_NAME_LENGTH = 1_024;
    private static final int MAX_LONG_NAMES = 128;

    private static Set<String> longTextureNames(RawYsmModel raw) {
        Set<String> names = new HashSet<>();
        for (String name : raw.mainEntity.textures.keySet()) {
            if (name.length() > ModelSwitchPacer.MAX_NAME_LENGTH && name.length() <= MAX_LONG_NAME_LENGTH && names.size() < MAX_LONG_NAMES) {
                names.add(name);
                names.add(name.replaceFirst("(?i)\\.png$", ""));
            }
        }
        return Set.copyOf(names);
    }

    // ------------------------------------------------------------------ the notes for the next start

    private Path manifestFile() {
        return root.resolve("cache").resolve("server_manifest.properties");
    }

    private Properties readManifest() {
        Properties manifest = new Properties();
        if (known.isEmpty() && Files.isRegularFile(manifestFile())) {
            try (var reader = Files.newBufferedReader(manifestFile(), StandardCharsets.UTF_8)) {
                manifest.load(reader);
            } catch (IOException | IllegalArgumentException e) {
                logger.warning("Failed to read " + manifestFile() + ", all cache files are read again: " + e.getMessage());
            }
        }
        return manifest;
    }

    private static void remember(Properties manifest, String name, Known entry) {
        Model model = entry.model();
        manifest.setProperty(name + ".size", Long.toString(entry.files().size()));
        manifest.setProperty(name + ".modified", Long.toString(entry.files().modified()));
        manifest.setProperty(name + ".hash1", Long.toUnsignedString(model.hash1(), 16));
        manifest.setProperty(name + ".hash2", Long.toUnsignedString(model.hash2(), 16));
        if (entry.cache() != null) {
            manifest.setProperty(name + ".cache", model.cacheName() + ";" + entry.cache().modified() + ";" + entry.cache().size());
            manifest.setProperty(name + ".sum", HexFormat.of().formatHex(model.sum()));
        }
    }

    private void writeManifest(Properties manifest) {
        try {
            var out = new java.io.StringWriter();
            manifest.store(out, "OpenYSM server cache manifest");
            CacheFolder.write(manifestFile(), out.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            logger.warning("Failed to write " + manifestFile() + ": " + e.getMessage());
        }
    }

    /** The animations of the wheel, which clients name by their number. */
    static final class AnimationCatalog {
        /** In all lists together; real models have up to 65. */
        private static final int MAX_NAMES = 4_096;
        /** A name that is too long to be sent is null, so that the others keep their number. */
        private final List<String> defaultAnimations = new ArrayList<>();
        private final Map<String, List<String>> classifiedAnimations = new HashMap<>();
        private int names;

        /** Null when the model has none. */
        static AnimationCatalog of(RawYsmModel raw) {
            AnimationCatalog catalog = new AnimationCatalog();
            catalog.add(catalog.defaultAnimations, raw.properties.extraAnimations.keySet());
            RawYsmModel.RawAnimationFile extra = raw.mainEntity.animationFiles.get("extra");
            if (catalog.defaultAnimations.isEmpty() && extra != null) {
                catalog.add(catalog.defaultAnimations, extra.animations.keySet());
            }
            RawYsmModel.RawAnimationFile main = raw.mainEntity.animationFiles.get("main");
            if (catalog.defaultAnimations.isEmpty() && main != null) {
                for (String name : List.of("jump", "sit", "sleep", "swing_hand", "swing_offhand", "use_mainhand", "use_offhand", "sneak", "swim", "death")) {
                    if (main.animations.containsKey(name)) {
                        catalog.defaultAnimations.add(name);
                    }
                }
            }
            for (RawYsmModel.ExtraAnimationClassify classify : raw.properties.extraAnimationClassifies) {
                if (classify.id != null && !classify.id.isEmpty() && classify.extras != null && !classify.extras.isEmpty()
                        && classify.id.length() <= ClientPackets.MAX_ANIMATION_NAME_LENGTH && catalog.names < MAX_NAMES) {
                    List<String> animations = new ArrayList<>();
                    catalog.add(animations, classify.extras.keySet());
                    catalog.classifiedAnimations.put(classify.id, animations);
                }
            }
            return catalog.defaultAnimations.isEmpty() && catalog.classifiedAnimations.isEmpty() ? null : catalog;
        }

        private void add(List<String> list, java.util.Collection<String> animations) {
            for (String name : animations) {
                if (++names > MAX_NAMES) {
                    return;
                }
                list.add(name == null || name.length() > ClientPackets.MAX_ANIMATION_NAME_LENGTH ? null : name);
            }
        }

        /** Null when there is none, or when it is none that may be sent to others. */
        String resolve(String category, int index) {
            List<String> list = classifiedAnimations.get(category);
            if (list == null || list.isEmpty()) {
                list = defaultAnimations;
            }
            return index >= 0 && index < list.size() ? list.get(index) : null;
        }
    }
}
