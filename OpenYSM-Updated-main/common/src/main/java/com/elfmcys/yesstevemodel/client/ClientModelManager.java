package com.elfmcys.yesstevemodel.client;

import com.elfmcys.yesstevemodel.NativeLibLoader;
import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.gui.IGuiWidget;
import com.elfmcys.yesstevemodel.client.model.ModelAssembly;
import com.elfmcys.yesstevemodel.client.model.ModelAssemblyFactory;
import com.elfmcys.yesstevemodel.client.model.ProjectileModelBundle;
import com.elfmcys.yesstevemodel.client.model.VehicleModelBundle;
import com.elfmcys.yesstevemodel.client.texture.OuterFileTexture;
import com.elfmcys.yesstevemodel.client.upload.IResourceLocatable;
import com.elfmcys.yesstevemodel.client.upload.ModelUploadSession;
import com.elfmcys.yesstevemodel.client.upload.UploadManager;
import com.elfmcys.yesstevemodel.capability.PlayerCapability;
import com.elfmcys.yesstevemodel.capability.ProjectileCapability;
import com.elfmcys.yesstevemodel.capability.VehicleCapability;
import com.elfmcys.yesstevemodel.client.gui.PlayerModelScreen;
import com.elfmcys.yesstevemodel.client.gui.ShowsModels;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel;
import com.elfmcys.yesstevemodel.model.ServerModelManager;
import com.elfmcys.yesstevemodel.network.ContentSums;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.network.message.C2SModelSyncPayload;
import com.elfmcys.yesstevemodel.network.message.C2SRequestModelResyncPacket;
import com.elfmcys.yesstevemodel.network.message.C2SRequestSwitchModelPacket;
import com.elfmcys.yesstevemodel.network.message.S2CSetModelAndTexturePacket;
import com.elfmcys.yesstevemodel.resource.ModelLimits;
import com.elfmcys.yesstevemodel.resource.YSMBinaryDeserializer;
import com.elfmcys.yesstevemodel.resource.YSMClientMapper;
import com.elfmcys.yesstevemodel.resource.YSMFolderDeserializer;
import com.elfmcys.yesstevemodel.resource.models.ModelPackData;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;
import com.elfmcys.yesstevemodel.util.DigestUtil;
import com.elfmcys.yesstevemodel.util.FileTypeUtil;
import com.elfmcys.yesstevemodel.util.YSMThreadPool;
import com.elfmcys.yesstevemodel.util.data.OrderedStringMap;
import com.google.common.collect.Range;
import com.google.common.collect.RangeSet;
import com.google.common.collect.TreeRangeSet;
import com.mojang.blaze3d.systems.RenderSystem;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.objects.Object2ReferenceMaps;
import it.unimi.dsi.fastutil.objects.Object2ReferenceOpenHashMap;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.jetbrains.annotations.Nullable;
import rip.ysm.security.YSMByteBuf;
import rip.ysm.security.YSMClientCache;
import rip.ysm.security.YsmCrypt;

import java.io.File;
import java.io.FileOutputStream;
import java.net.URI;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

@Environment(EnvType.CLIENT)
public class ClientModelManager {
    private static volatile int syncStep = 1;

    /** One handshake with a server. What still runs for an older one must not touch the state of the one after it. */
    private static final class SyncRound {
        final AtomicInteger missing = new AtomicInteger();
        /** When something was last asked for or came. */
        volatile long lastNews = System.nanoTime();
        /** The screens were told that it is over. */
        volatile boolean over;
        /** This client asked for it, which a server may refuse without telling the client. */
        volatile boolean asked;
    }

    /** After so long without a first packet the server has refused. */
    private static final long ANSWER_NANOS = 15_000_000_000L;

    /** After so long without a piece nobody waits any longer; what comes later is taken all the same. */
    private static final long STALL_NANOS = 60_000_000_000L;

    private static volatile SyncRound syncRound = new SyncRound();
    private static final ServerVisit visit = new ServerVisit();
    /** Model chunk bytes received in the current sync, acked to OpenYSM servers (packet 77). */
    private static long syncBytesReceived = 0L;
    private static byte[] key1;
    private static byte[] lastKey;
    private static byte[] serverKey;
    private static byte[] clientKey;
    private static String currentCacheFolderName;
    private static volatile long deferCachedModelParsingUntilMillis;
    private static final Object cacheManifestLock = new Object();
    private static final Path cacheManifestPath = ServerModelManager.CACHE_CLIENT.resolve("cache-index.properties");
    private static final Map<UUID, String> cacheManifestEntries = new ConcurrentHashMap<>();
    private static volatile boolean cacheManifestLoaded = false;
    private static final AtomicInteger cacheManifestDirty = new AtomicInteger(0);
    private static volatile boolean cacheManifestSaveScheduled = false;
    private static final ScheduledExecutorService cacheManifestExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "YSM-Cache-Manifest");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    private static final ThreadPoolExecutor modelPhraseExecutor = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(),
            r -> {
                Thread t = new Thread(r, "YSM-Model-Parse-Thread");
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            }
    );

    // Dedicated executor for models that are required RIGHT NOW to render a visible player/entity.
    // Kept separate from the background warmup/full-catalog executor so a nearby player's model is
    // never stuck behind dozens of low-priority warmup tasks (which caused remote players to show
    // the default model until their parse finally ran).
    private static final long DOWNLOAD_NEWS_NANOS = 1_000_000_000L;
    private static long lastDownloadNews = System.nanoTime() - DOWNLOAD_NEWS_NANOS;

    /** Writes downloads to the cache; apart from the parsing, so that neither waits for the other. */
    private static final ExecutorService downloadExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "YSM-Model-Download-Thread");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });

    private static final ThreadPoolExecutor priorityModelExecutor = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(),
            r -> {
                Thread t = new Thread(r, "YSM-Model-Priority-Thread");
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY);
                return t;
            }
    );

    private static final Map<UUID, ServerModelContext> serverModels = new ConcurrentHashMap<>();

    private static final Map<UUID, List<ServerModelContext>> serverModelsByHash = new ConcurrentHashMap<>();

    private static final Map<String, CachedModelFile> cachedModelFilesById = new ConcurrentHashMap<>();

    /** What is being read, by its hash: a newer file of the same name does not wait for the older one. */
    private static final Map<String, UUID> loadingCachedModels = new ConcurrentHashMap<>();

    /** The hash that a loaded model had. After a reload on the server there may be another model under the name. */
    private static final Map<String, UUID> loadedFrom = new ConcurrentHashMap<>();

    /** Models that failed for a reason that says nothing about their file, with the time from which they are tried again. */
    private static final Map<String, Long> tryAgainAt = new ConcurrentHashMap<>();
    private static final long TRY_AGAIN_NANOS = 30_000_000_000L;

    private static final Map<String, CopyOnWriteArrayList<Runnable>> pendingCachedModelCallbacks = new ConcurrentHashMap<>();

    private static final Queue<String> fullCatalogLoadQueue = new ConcurrentLinkedQueue<>();

    private static final Set<String> queuedFullCatalogModels = ConcurrentHashMap.newKeySet();

    private static final AtomicInteger activeFullCatalogLoads = new AtomicInteger(0);

    private static final long FULL_CATALOG_LOAD_PACE_MILLIS = 350L;

    /** Ceiling for the startup parse budget. Smaller heaps use a lower count. */
    private static final int WARMUP_CEILING = 60;

    private static final int FIRST_DOWNLOAD_BUFFER = 256 << 10;

    /** Models whose file cannot be used, with that file: asked for again and again by whoever wants to show them, read once. */
    private static final Map<String, File> unusableModels = new ConcurrentHashMap<>();

    /** By content, so that it holds on the next server too; the models themselves are put away again. */
    private static final Map<UUID, ModelWords> modelWords = new ConcurrentHashMap<>();
    private static final AtomicInteger wordReaders = new AtomicInteger(0);

    private static volatile boolean startupPreviewWarmupQueued;
    private static volatile boolean memoryBudgetLogged;
    private static final Map<String, Long> modelLastUsed = new ConcurrentHashMap<>();

    private static final java.security.SecureRandom SECURE_RANDOM = new java.security.SecureRandom();
    private static volatile ModelAssembly localModelContext;
    private static volatile Runnable pendingModelCallback;
    private static IResourceLocatable defaultTexture;

    private static volatile Map<String, ModelAssembly> modelAssemblyMap = Object2ReferenceMaps.emptyMap();
    private static volatile Map<String, ModelPackData> modelPackMap = new Object2ReferenceOpenHashMap<>();

    private record PendingModel(ModelAssembly assembly, String modelId, @Nullable UUID uuid) {
    }

    private static final ConcurrentLinkedQueue<PendingModel> pendingModelQueue = new ConcurrentLinkedQueue<>();
    /** Models that a newer one of the same name has replaced; who still wears one changes over before its parts are freed. */
    private static final ConcurrentLinkedQueue<Pair<ModelAssembly, Long>> replacedAssemblies = new ConcurrentLinkedQueue<>();
    private static final long REPLACED_MODEL_GRACE_NANOS = 5_000_000_000L;
    private static final WeakHashMap<IGuiWidget, Object> guiWidgets = new WeakHashMap<>();
    private static final SyncStatus syncState = new SyncStatus();
    private static boolean isOysmServer = false;
    private static boolean allowUpload = false;

    public enum SyncState {
        WAITING, LOADING, IDLE, PREPARING, SYNCING
    }

    public static class ServerModelContext {
        public final UUID uuid;
        public final long hash1;
        public final long hash2;
        public final String modelId;
        public final boolean isAuth;
        public final int isCustomSkinModel;
        public final int version;

        /** Of a download that is under way. */
        public byte[] fileBuffer;
        public final RangeSet<Integer> parts = TreeRangeSet.create();
        public boolean handedOver;

        public ServerModelContext(long hash1, long hash2, String modelId, boolean isAuth, int isCustomSkinModel, int version) {
            this.uuid = new UUID(hash1, hash2);
            this.hash1 = hash1;
            this.hash2 = hash2;
            this.modelId = modelId;
            this.isAuth = isAuth;
            this.isCustomSkinModel = isCustomSkinModel;
            this.version = version;
        }
    }

    private record CachedModelFile(UUID uuid, File file, boolean isAuth) {
    }

    /** SHA-256 of what the server has under a hash. Empty for servers that do not tell. */
    private static volatile Map<UUID, byte[]> contentSums = Map.of();

    private static final MissingContents missingContents = new MissingContents();

    /** Models whose file in the cache held something else, in this session. */
    private static final Set<UUID> foreignContents = ConcurrentHashMap.newKeySet();

    /** What was downloaded in this session, with the sum that its server told for it: another server may tell another one. */
    private static final Map<UUID, byte[]> downloadedHere = new ConcurrentHashMap<>();

    /** The key of a server that sent a model and a wrong sum for it. Its other sums are no better: nobody shall wait for each model anew. */
    private static volatile byte[] wrongSumsFrom;

    public static void loadDefaultModel() {
        logMemoryBudget();
        YesSteveModel.LOGGER.info("[YSM] Loading builtin default model...");
        try {
            String resourcePath = "/assets/yes_steve_model/builtin/default";
            URL resourceUrl = YesSteveModel.class.getResource(resourcePath);
            if (resourceUrl == null) {
                YesSteveModel.LOGGER.error("[YSM] Builtin default model not found in classpath: " + resourcePath);
                return;
            }
            URI uri = resourceUrl.toURI();
            Path defaultPath;
            FileSystem jarFs = null;
            if ("jar".equals(uri.getScheme())) {
                try {
                    jarFs = FileSystems.getFileSystem(uri);
                } catch (FileSystemNotFoundException e) {
                    jarFs = FileSystems.newFileSystem(uri, Collections.emptyMap());
                }
                defaultPath = jarFs.getPath(resourcePath);
            } else {
                defaultPath = Paths.get(uri);
            }

            try (YSMFolderDeserializer deserializer = new YSMFolderDeserializer(defaultPath)) {
                RawYsmModel rawModel = deserializer.deserialize();

                ClientModelInfo parsedBundle = YSMClientMapper.buildParsedBundle(rawModel, "default");


                onModelDataReceived(parsedBundle, "default", null, true, false);
                YesSteveModel.LOGGER.info("[YSM] Successfully pushed Default Model to render queue.");
            } catch (Exception e) {
                YesSteveModel.LOGGER.error("[YSM] Failed to dispatch Default Model", e);
            }
        } catch (Exception e) {
            YesSteveModel.LOGGER.error("[YSM] Failed to load builtin default model", e);
        }
    }

    private static void processServerData(ByteBuffer data) {
        if (data == null) {
            resetClientState();
            return;
        }
        byte[] decrypted = null;
        try {
            if (!data.hasRemaining() && data.position() > 0) {
                data.flip();
            }
            if (!data.hasRemaining()) return;

            byte[] packetBytes = new byte[data.remaining()];
            data.get(packetBytes);

            byte[] hello = helloOf(packetBytes);
            if (hello != null) {
                if (syncStep != 1) {
                    // The player went on to another server of the network, or the server starts over: nothing more comes of the old round.
                    YesSteveModel.LOGGER.info("[YSM] The server starts a new round at step {}.", syncStep);
                }
                handlePacket01(hello);
            } else if (syncStep == 1) {
                if (packetBytes.length > MAX_HELLO) return; // a late piece of the round before
                decrypted = YsmCrypt.decrypt(packetBytes, YsmCrypt.publicKey);
                if (decrypted != null) handlePacket01(decrypted);
            } else if (syncStep == 2) {
                decrypted = YsmCrypt.decrypt(packetBytes, lastKey);
                if (decrypted != null) {
                    try (YSMByteBuf buf = new YSMByteBuf(Unpooled.wrappedBuffer(decrypted))) {
                        handlePacket03(buf);
                    }
                }
            } else if (syncStep == 3) {
                decrypted = YsmCrypt.decrypt(packetBytes, key1);
                if (decrypted != null) {
                    try (YSMByteBuf buf = new YSMByteBuf(Unpooled.wrappedBuffer(decrypted))) {
                        handlePacket05(buf);
                    }
                }
            }
        } catch (Throwable e) {
            // Nothing is lost by going on: a new hello is taken at any step.
            boolean readable = decrypted != null && decrypted.length > 1 && (decrypted[0] & 0x80) != 0 && decrypted[1] == 0;
            if (readable) {
                YesSteveModel.LOGGER.error("[YSM] Ignored a broken packet at step {}: {}", syncStep, e.toString());
            } else { // what is left of the round before, read with the key of this one
                YesSteveModel.LOGGER.debug("[YSM] Ignored a packet at step {}", syncStep, e);
            }
        }
    }

    private static final int HELLO_KEY = 56;
    /** For servers whose hello looks a little different from ours. */
    private static final int MAX_HELLO = 1024;

    /** The first packet of a round (random bytes, a 1, the next key), or null. Any other one, read with this key, is noise. */
    static byte @Nullable [] helloOf(byte[] packet) throws Exception {
        if (packet.length > 2 + 0x7F + 1 + HELLO_KEY + 8) {
            return null;
        }
        byte[] text = YsmCrypt.decrypt(packet, YsmCrypt.publicKey);
        int garbage = text[0] & 0x7F;
        boolean hello = (text[0] & 0x80) != 0 && text[1] == 0 && text.length == 2 + garbage + 1 + HELLO_KEY && text[2 + garbage] == 1;
        return hello ? text : null;
    }

    private static void handlePacket01(byte[] decryptedBuffer) throws Exception {
        syncRound = new SyncRound();
        key1 = new byte[56];
        System.arraycopy(decryptedBuffer, decryptedBuffer.length - 56, key1, 0, 56);
        syncStep = 2;

        YesSteveModel.LOGGER.info("[YSM] Exchanged Key1. Preparing to send Packet 02.");
        onSyncProgress(-1); // Preparing GUI stage

        int garbageLen = 16 + SECURE_RANDOM.nextInt(48);
        byte[] garbage = new byte[garbageLen];
        SECURE_RANDOM.nextBytes(garbage);

        try (YSMByteBuf outBuf = new YSMByteBuf(Unpooled.buffer())) {
            outBuf.writeGarbageHeader(garbageLen, garbage);
            outBuf.getRawBuf().writeByte(0x02);
            outBuf.getRawBuf().writeByte(0x00);

            YsmCrypt.EncryptedPacket result = YsmCrypt.encrypt(outBuf.toArray(), key1, true);
            lastKey = result.nextKey();

            sendModelFile(ByteBuffer.wrap(result.data()));
        }
    }

    private record ModelHash(long hash1, long hash2) {
    }

    private record ParsedModelEntry(long hash1, long hash2, String modelId, boolean isAuth, int isCustomSkinModel, int version) {
    }

    // Single-thread executor that performs the heavy cache verification / file IO for the model
    // index off the render thread, so joining a server or reloading no longer freezes the client
    // while ~140 cached models are each read from disk and hashed.
    private static final ExecutorService modelIndexExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "YSM-Model-Index-Thread");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });

    private static final List<ModelHash> cachedModelHashes = new ArrayList<>();

    private static void handlePacket03(YSMByteBuf buf) throws Exception {
        buf.skipGarbageHeader();
        int type = buf.readVarInt(); // expect 3
        if (type != 3) {
            throw new IllegalStateException("Unexpected packet type " + type + " while reading model index");
        }
        // Everything is read before anything is changed: this may be noise from the round before.
        String taskFolderName = Long.toHexString(buf.readVarLong());
        byte[] taskServerKey = new byte[56];
        buf.getRawBuf().readBytes(taskServerKey);
        byte[] taskClientKey = new byte[56];
        buf.getRawBuf().readBytes(taskClientKey);
        int unkSize = readCount(buf);

        // Parse the model index synchronously (cheap, just reads the decrypted buffer), but defer the
        // expensive per-model disk verification to a background thread.
        List<ParsedModelEntry> parsedModels = new ArrayList<>(unkSize);
        Set<String> validServerModelIds = new HashSet<>();

        for (int i = 0; i < unkSize; i++) {
            long hash1 = buf.readVarLong();
            long hash2 = buf.readVarLong();

            String modelId = buf.readString();
            boolean isAuth = buf.readVarInt() == 1;// isAuth
            int isCustomSkinModel = buf.readVarInt();// is misc/2_steve misc/1_alex
            int version = buf.readVarInt(); // 对于文件夹未加密的模型，为65535

            validServerModelIds.add(modelId);
            parsedModels.add(new ParsedModelEntry(hash1, hash2, modelId, isAuth, isCustomSkinModel, version));
        }

        int unkSize2 = readCount(buf);
        List<PendingModelPack> parsedPacks = new ArrayList<>();

        for (int i = 0; i < unkSize2; i++) {
            String folderPath = buf.readString();

            byte[] iconBytes = null;
            int textureWidth = 0;
            int textureHeight = 0;
            int imageFormat = 0;
            if (buf.readVarInt() != 0) {
                iconBytes = buf.readByteArray();
                textureWidth = buf.readVarInt();
                textureHeight = buf.readVarInt();
                imageFormat = buf.readVarInt();
                buf.readVarInt();
            }

            String folderName = "";
            String folderDesc = "";
            int hasYSMPackInfo = buf.readVarInt();
            if (hasYSMPackInfo != 0) {
                folderName = buf.readString();
                folderDesc = buf.readString();
            }

            Map<String, Map<String, String>> languageData = new HashMap<>();
            int languageSize = readCount(buf);
            for (int j = 0; j < languageSize; j++) {
                String languageType = buf.readString();
                int translateKeySize = readCount(buf);
                Map<String, String> translationMap = new HashMap<>();
                for (int k = 0; k < translateKeySize; k++) {
                    translationMap.put(buf.readString(), buf.readString());
                }
                languageData.put(languageType, translationMap);
            }
            parsedPacks.add(new PendingModelPack(folderPath, folderName, folderDesc, iconBytes, imageFormat, textureWidth, textureHeight, languageData));
        }

        List<byte[]> sums = ContentSums.read(buf, unkSize);

        serverKey = taskServerKey;
        clientKey = taskClientKey;
        currentCacheFolderName = taskFolderName;
        cachedModelHashes.clear();
        serverModels.clear();
        serverModelsByHash.clear();
        deferCachedModelParsingUntilMillis = 0L;
        Map<UUID, byte[]> contents = new HashMap<>();
        for (int i = 0; i < unkSize; i++) {
            ParsedModelEntry entry = parsedModels.get(i);
            ServerModelContext ctx = new ServerModelContext(entry.hash1(), entry.hash2(), entry.modelId(), entry.isAuth(), entry.isCustomSkinModel(), entry.version());
            cachedModelHashes.add(new ModelHash(entry.hash1(), entry.hash2()));
            serverModels.put(ctx.uuid, ctx);
            serverModelsByHash.computeIfAbsent(ctx.uuid, key -> new CopyOnWriteArrayList<>()).add(ctx);
            if (!sums.isEmpty() && sums.get(i) != null) {
                contents.put(ctx.uuid, sums.get(i));
            }
        }
        contentSums = contents;
        onSyncProgress(unkSize);

        byte[] taskKey = key1;
        SyncRound round = syncRound;
        syncStep = 3;
        syncBytesReceived = 0L;

        modelIndexExecutor.submit(() -> {
            if (!parsedPacks.isEmpty()) {
                ModelPackData[] packs = new ModelPackData[parsedPacks.size()];
                for (int i = 0; i < parsedPacks.size(); i++) {
                    packs[i] = parsedPacks.get(i).decode();
                }
                Minecraft.getInstance().execute(() -> onModelPacksReceived(packs));
            }
            verifyModelIndexAndRequest(round, parsedModels, validServerModelIds, taskFolderName, taskClientKey, taskKey);
        });
    }

    /** The length of a list in a packet: never more than the bytes that are left. */
    private static int readCount(YSMByteBuf buf) {
        int count = buf.readVarInt();
        if (count < 0 || count > buf.getRawBuf().readableBytes()) {
            throw new IllegalStateException("a list of " + count + " entries with " + buf.getRawBuf().readableBytes() + " bytes left");
        }
        return count;
    }

    private static void verifyModelIndexAndRequest(SyncRound round, List<ParsedModelEntry> parsedModels, Set<String> validServerModelIds,
                                                   String folderName, byte[] taskClientKey, byte[] taskKey) {
        try {
            if (round != syncRound) return;
            File cacheDir = ServerModelManager.CACHE_CLIENT.resolve(folderName).toFile();
            if (!cacheDir.exists()) cacheDir.mkdirs();

            Map<UUID, File> localCacheMap = YSMClientCache.buildCacheIndex(cacheDir, taskClientKey);
            Map<UUID, File> reusableCacheMap = buildReusableCacheIndex(cacheDir, localCacheMap, taskClientKey);
            Map<UUID, File> manifestCacheMap = loadCacheManifest();

            List<ModelHash> modelsToRequest = new ArrayList<>();
            Set<UUID> requestedHashes = new HashSet<>();
            List<String> previousModelIds = new ArrayList<>();
            List<String> updatedModelIds = new ArrayList<>();
            List<Boolean> isModelReadyList = new ArrayList<>();
            // Files are read and hashed once per session (see YSMClientCache.contentXor), and the search for a
            // cache file by content happens through one index built on first use, not once per missing model.
            ContentIndex contentIndex = new ContentIndex();

            for (ParsedModelEntry entry : parsedModels) {
                UUID uuid = new UUID(entry.hash1(), entry.hash2());
                ServerModelContext ctx = serverModels.get(uuid);
                if (ctx == null) {
                    continue;
                }

                if (round != syncRound) {
                    return;
                }
                // Once wrong, only a file that was downloaded since: the other folders may hold the wrong one too.
                File cachedFile = foreignContents.contains(uuid) ? localCacheMap.get(uuid)
                        : findReusableCachedFile(cacheDir, reusableCacheMap.get(uuid), manifestCacheMap.get(uuid), ctx, taskClientKey, contentIndex);
                boolean isFileValid = YSMClientCache.verifyFileContentCached(cachedFile, entry.hash1(), entry.hash2());

                boolean alreadyInMemory = modelAssemblyMap.containsKey(entry.modelId());

                if (isFileValid) {
                    rememberCacheFile(uuid, cachedFile);
                    cachedModelFilesById.put(entry.modelId(), new CachedModelFile(uuid, cachedFile, entry.isAuth()));
                    if (alreadyInMemory) {
                        previousModelIds.add(entry.modelId());
                        updatedModelIds.add(entry.modelId());
                        isModelReadyList.add(entry.isAuth());
                    }
                } else {
                    // Under this name there may be another file from before. It is not read any more; who wears it keeps it until the new one is here.
                    cachedModelFilesById.remove(entry.modelId());
                    if (requestedHashes.add(uuid)) {
                        YesSteveModel.LOGGER.debug("[YSM] Cache MISS or Invalid: {} -> Requesting...", uuid);
                        modelsToRequest.add(new ModelHash(entry.hash1(), entry.hash2()));
                    }
                }
            }

            if (round != syncRound) return;
            // Models the server no longer lists (deleted, or no longer allowed for this player) must leave the
            // known-model list too, not only memory: the model screen and the startup warmup read this list.
            boolean prunedKnownModels = false;
            for (Iterator<String> it = cachedModelFilesById.keySet().iterator(); it.hasNext(); ) {
                if (!validServerModelIds.contains(it.next())) {
                    it.remove();
                    prunedKnownModels = true;
                }
            }
            if (prunedKnownModels) {
                Minecraft.getInstance().execute(() -> forEachGuiWidget(guiWidget -> guiWidget.onModelsLoaded(modelAssemblyMap)));
            }

            List<String> modelsToRemove = new ArrayList<>();
            if (modelAssemblyMap != null) {
                for (String loadedId : modelAssemblyMap.keySet()) {
                    if ("default".equals(loadedId)) continue;

                    if (!validServerModelIds.contains(loadedId)) {
                        modelsToRemove.add(loadedId);
                    }
                }
            }

            if (!modelsToRemove.isEmpty() || !previousModelIds.isEmpty()) {
                boolean[] readyArr = new boolean[isModelReadyList.size()];
                for (int j = 0; j < isModelReadyList.size(); j++) {
                    readyArr[j] = isModelReadyList.get(j);
                }

                onModelContextsUpdated(
                        modelsToRemove.isEmpty() ? null : modelsToRemove.toArray(new String[0]),
                        previousModelIds.isEmpty() ? null : previousModelIds.toArray(new String[0]),
                        updatedModelIds.isEmpty() ? null : updatedModelIds.toArray(new String[0]),
                        readyArr
                );
                YesSteveModel.LOGGER.info("[YSM] Cleaned up {} outdated models and updated {} existing models during sync.", modelsToRemove.size(), previousModelIds.size());
            }

            round.missing.set(modelsToRequest.size());
            round.lastNews = System.nanoTime();
            if (!modelsToRequest.isEmpty()) {
                onSyncProgress(modelsToRequest.size()); // what is counted from here on are the downloads
                YesSteveModel.LOGGER.info("[YSM] Requesting {} missing models", modelsToRequest.size());
            }

            int garbageLen = 16 + SECURE_RANDOM.nextInt(48);
            byte[] garbage = new byte[garbageLen];
            SECURE_RANDOM.nextBytes(garbage);

            try (YSMByteBuf outBuf = new YSMByteBuf(Unpooled.buffer())) {
                outBuf.writeGarbageHeader(garbageLen, garbage);
                outBuf.getRawBuf().writeByte(0x04);

                outBuf.writeVarInt(modelsToRequest.size());
                for (ModelHash h : modelsToRequest) {
                    outBuf.writeVarLong(h.hash1);
                    outBuf.writeVarLong(h.hash2);
                }

                YsmCrypt.EncryptedPacket result = YsmCrypt.encrypt(outBuf.toArray(), taskKey, false);
                byte[] payload = result.data();
                Minecraft.getInstance().execute(() -> {
                    if (round == syncRound) sendModelFile(ByteBuffer.wrap(payload));
                });
            }

            if (modelsToRequest.isEmpty()) {
                YesSteveModel.LOGGER.info("[YSM] All required models are available in local cache. Handshake complete; cached parsing is deferred.");
                onSyncComplete(round);
            }
        } catch (Throwable e) {
            YesSteveModel.LOGGER.error("[YSM] Failed to verify model index off-thread: " + e.getMessage(), e);
            onSyncComplete(round); // nothing was asked for, so nothing would ever end it
        }
    }

    private static void handlePacket05(YSMByteBuf buf) throws Exception {
        buf.skipGarbageHeader();
        int type = buf.readVarInt();
        if (type != 5) return;

        long hash1 = buf.readVarLong();
        long hash2 = buf.readVarLong();
        UUID uuid = new UUID(hash1, hash2);

        int totalSize = buf.readVarInt();
        int chunkOffset = buf.readVarInt();
        int chunkLength = buf.readVarInt();
        if (chunkLength < 0 || chunkLength > buf.getRawBuf().readableBytes()) {
            throw new IllegalStateException("a piece of " + chunkLength + " bytes with " + buf.getRawBuf().readableBytes() + " left");
        }

        // Every piece that can be read, also one that is of no use here: the server waits for the sum of what it sent.
        syncBytesReceived += chunkLength;
        syncRound.lastNews = System.nanoTime();
        if (isOysmServer) {
            long acked = syncBytesReceived;
            Minecraft.getInstance().execute(() -> NetworkHandler.sendToServer(
                    com.elfmcys.yesstevemodel.network.message.C2SModelSyncAckPacket.progress(acked)));
        }

        ServerModelContext ctx = serverModels.get(uuid);
        if (ctx == null) {
            YesSteveModel.LOGGER.debug("[YSM] Received unexpected file chunk for model: {}", uuid);
            return;
        }
        if (ctx.handedOver) {
            return;
        }
        if (totalSize < 0 || totalSize > ModelLimits.MAX_TRANSFER || chunkOffset < 0 || (long) chunkOffset + chunkLength > totalSize) {
            YesSteveModel.LOGGER.error("[YSM] The model {} is refused: {} bytes at {} of {}, at most {} per model", ctx.modelId, chunkLength, chunkOffset, totalSize, ModelLimits.MAX_TRANSFER);
            ctx.fileBuffer = null;
            ctx.handedOver = true;
            downloadDone(syncRound);
            return;
        }
        // Grows with what arrives, not with the size that the packet names.
        int end = chunkOffset + chunkLength;
        if (ctx.fileBuffer == null) {
            ctx.fileBuffer = new byte[Math.min(totalSize, Math.max(end, FIRST_DOWNLOAD_BUFFER))];
        } else if (ctx.fileBuffer.length < end) {
            ctx.fileBuffer = Arrays.copyOf(ctx.fileBuffer, (int) Math.min(totalSize, Math.max(end, ctx.fileBuffer.length * 2L)));
        }

        buf.getRawBuf().readBytes(ctx.fileBuffer, chunkOffset, chunkLength);
        ctx.parts.add(Range.closedOpen(chunkOffset, end)); // a server may send a part again

        if (totalSize == 0 || ctx.parts.encloses(Range.closedOpen(0, totalSize))) {
            byte[] fileBuffer = ctx.fileBuffer.length == totalSize ? ctx.fileBuffer : Arrays.copyOf(ctx.fileBuffer, totalSize);
            ctx.fileBuffer = null; // the list of models lives until the last download is done
            ctx.handedOver = true;

            SyncRound round = syncRound;
            byte[] taskServerKey = serverKey;
            byte[] taskClientKey = clientKey;
            String folder = currentCacheFolderName != null ? currentCacheFolderName : "default_cache";
            List<ServerModelContext> contexts = List.copyOf(serverModelsByHash.getOrDefault(uuid, List.of(ctx)));

            downloadExecutor.submit(() -> {
                try {
                    File cacheDir = ServerModelManager.CACHE_CLIENT.resolve(folder).toFile();
                    byte[] cachedFileData = YsmCrypt.transcodeServerDataToClientCache(fileBuffer, taskServerKey, taskClientKey, hash1, hash2);
                    File outFile = new File(cacheDir, YSMClientCache.generateCacheFileName(hash1, hash2, taskClientKey));
                    writeCacheFileAtomically(outFile.toPath(), cachedFileData);
                    YesSteveModel.LOGGER.info("[YSM] Downloaded & Cached: " + outFile.getAbsolutePath());
                    rememberCacheFile(uuid, outFile);
                    Minecraft.getInstance().execute(() -> onModelDownloaded(round, uuid, outFile, contexts));
                } catch (Throwable e) {
                    YesSteveModel.LOGGER.error("[YSM] Failed to save the downloaded model: " + ctx.modelId, e);
                } finally {
                    downloadDone(round);
                }
            });
        }
    }

    private static void downloadDone(SyncRound round) {
        if (round == syncRound) {
            countSyncedModel(round);
            if (round.missing.decrementAndGet() <= 0) {
                YesSteveModel.LOGGER.info("[YSM] All missing models are downloaded.");
                onSyncComplete(round);
            }
        }
    }

    /** Reads those that somebody in view wears or the model screen shows; the others wait until then. */
    private static void onModelDownloaded(SyncRound round, UUID uuid, File file, List<ServerModelContext> contexts) {
        if (round != syncRound) {
            return; // it is in the cache for the next time
        }
        byte[] sum = contentSums.get(uuid);
        if (sum != null) {
            downloadedHere.put(uuid, sum);
        }
        for (ServerModelContext context : contexts) {
            // Known from now on, like a model found in the cache at join, and like that one read when somebody needs it.
            unusableModels.remove(context.modelId);
            tryAgainAt.remove(context.modelId);
            cachedModelFilesById.put(context.modelId, new CachedModelFile(uuid, file, context.isAuth));
        }
        Set<String> needed = pinnedModelIds();
        for (ServerModelContext context : contexts) {
            if (needed.contains(context.modelId)) {
                loadCachedModelOnDemand(context.modelId, null);
            }
        }
        long now = System.nanoTime();
        if (now - lastDownloadNews > DOWNLOAD_NEWS_NANOS) { // the end of the round tells it once more
            lastDownloadNews = now;
            forEachGuiWidget(guiWidget -> guiWidget.onModelsLoaded(modelAssemblyMap));
        }
    }

    private static void waitForDeferredCachedModelParsing() throws InterruptedException {
        long waitMillis = deferCachedModelParsingUntilMillis - System.currentTimeMillis();
        if (waitMillis > 0L) {
            Thread.sleep(waitMillis);
        }
    }

    private static void paceBackgroundModelParsing() {
        try {
            Thread.sleep(120L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }


    /** False when the file is not a model that can be used; its wearers then show the default model. */
    private static boolean parseAndLoadModel(byte[] decompressed, String modelId, UUID uuid, boolean isAuth) {
        try {
//            if (true) return;
            // IR

            try (YSMBinaryDeserializer deserializer = new YSMBinaryDeserializer(decompressed, 32)) {
                RawYsmModel rawModel = deserializer.deserializeKeepOpen();
                YSMByteBuf reader = deserializer.getReader();

                // 读取版本号
                rawModel.footer.version = reader.readVarInt();// 65535 或 32

                rawModel.footer.unkInt1 = reader.readVarInt(); // 待分析
                if (rawModel.footer.unkInt1 != 0) {
                    rawModel.footer.rand = reader.readString();
                }

                rawModel.footer.time = reader.readVarLong();

                if (rawModel.footer.unkInt1 != 0) {
                    rawModel.footer.extra = reader.readString();
                    rawModel.footer.unkInt2 = reader.readVarInt();
                }

                modelWords.put(uuid, ModelWords.of(rawModel));

                // 组装到客户端模型
                ClientModelInfo parsedBundle = YSMClientMapper.buildParsedBundle(rawModel, modelId);
                onModelDataReceived(parsedBundle, modelId, uuid, false, isAuth);
            }
            return true;
        } catch (ModelLimits.RefusedException e) {
            YesSteveModel.LOGGER.error("[YSM] The model {} is refused: {}", modelId, e.getMessage());
        } catch (Throwable e) {
            YesSteveModel.LOGGER.error("[YSM] Failed to parse and load model: " + modelId, e);
            if (e instanceof OutOfMemoryError) {
                tryAgainAt.put(modelId, System.nanoTime() + TRY_AGAIN_NANOS);
                return true; // says nothing about the file
            }
        }
        return false;
    }

    private static File findReusableCachedFile(File currentCacheDir, File indexedFile, File manifestFile, ServerModelContext ctx, byte[] cacheKey, ContentIndex contentIndex) {
        if (YSMClientCache.verifyFileContentCached(indexedFile, ctx.hash1, ctx.hash2)) {
            return copyCacheIntoCurrentFolder(currentCacheDir, indexedFile, ctx, cacheKey);
        }
        if (YSMClientCache.verifyFileContentCached(manifestFile, ctx.hash1, ctx.hash2)) {
            return copyCacheIntoCurrentFolder(currentCacheDir, manifestFile, ctx, cacheKey);
        }
        File scannedFile = contentIndex.find(ctx);
        if (YSMClientCache.verifyFileContentCached(scannedFile, ctx.hash1, ctx.hash2)) {
            rememberCacheFile(ctx.uuid, scannedFile);
            return copyCacheIntoCurrentFolder(currentCacheDir, scannedFile, ctx, cacheKey);
        }
        return null;
    }

    private static Map<UUID, File> loadCacheManifest() {
        ensureCacheManifestLoaded();
        Map<UUID, File> result = new HashMap<>();
        for (Map.Entry<UUID, String> entry : cacheManifestEntries.entrySet()) {
            try {
                Path path = Paths.get(entry.getValue());
                if (Files.isRegularFile(path)) {
                    result.put(entry.getKey(), path.toFile());
                }
            } catch (Exception ignored) {
            }
        }
        return result;
    }

    private static void ensureCacheManifestLoaded() {
        if (cacheManifestLoaded) {
            return;
        }
        synchronized (cacheManifestLock) {
            if (cacheManifestLoaded) {
                return;
            }
            cacheManifestEntries.clear();
            if (Files.isRegularFile(cacheManifestPath)) {
                Properties properties = new Properties();
                boolean parsed = false;
                // Prefer UTF-8, but fall back to ISO-8859-1 so legacy/corrupted manifests don't spam errors.
                for (java.nio.charset.Charset charset : new java.nio.charset.Charset[]{StandardCharsets.UTF_8, StandardCharsets.ISO_8859_1}) {
                    properties.clear();
                    try (var reader = Files.newBufferedReader(cacheManifestPath, charset)) {
                        properties.load(reader);
                        parsed = true;
                        break;
                    } catch (Exception ignored) {
                    }
                }
                if (!parsed) {
                    YesSteveModel.LOGGER.warn("[YSM] Cache manifest unreadable; rebuilding it.");
                } else {
                    for (String key : properties.stringPropertyNames()) {
                        try {
                            UUID uuid = UUID.fromString(key);
                            cacheManifestEntries.put(uuid, properties.getProperty(key));
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
            cacheManifestLoaded = true;
        }
    }

    private static void rememberCacheFile(UUID uuid, File file) {
        if (uuid == null || file == null || !file.isFile()) {
            return;
        }
        ensureCacheManifestLoaded();
        String normalized = file.getAbsoluteFile().toPath().normalize().toString();
        String previous = cacheManifestEntries.put(uuid, normalized);
        if (!normalized.equals(previous)) {
            scheduleCacheManifestSave();
        }
    }

    private static void scheduleCacheManifestSave() {
        cacheManifestDirty.incrementAndGet();
        if (cacheManifestSaveScheduled) {
            return;
        }
        synchronized (cacheManifestLock) {
            if (cacheManifestSaveScheduled) {
                return;
            }
            cacheManifestSaveScheduled = true;
        }
        cacheManifestExecutor.schedule(ClientModelManager::flushCacheManifest, 1500L, TimeUnit.MILLISECONDS);
    }

    private static void flushCacheManifest() {
        int snapshot;
        Properties properties = new Properties();
        synchronized (cacheManifestLock) {
            cacheManifestSaveScheduled = false;
            snapshot = cacheManifestDirty.get();
            for (Map.Entry<UUID, String> entry : cacheManifestEntries.entrySet()) {
                properties.setProperty(entry.getKey().toString(), entry.getValue());
            }
        }
        try {
            Files.createDirectories(cacheManifestPath.getParent());
            Path tmp = cacheManifestPath.resolveSibling(cacheManifestPath.getFileName() + ".tmp");
            try (var writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                properties.store(writer, "OpenYSM client cache index");
            }
            try {
                Files.move(tmp, cacheManifestPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception atomicFailure) {
                Files.move(tmp, cacheManifestPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            YesSteveModel.LOGGER.warn("[YSM] Failed to update cache manifest: " + e.getMessage());
        }
        // If more changes arrived while we were writing, schedule another flush.
        if (cacheManifestDirty.get() != snapshot) {
            scheduleCacheManifestSave();
        }
    }

    /**
     * Finds a cache file by what is inside it, for a model that is not found by name. Built on first use, once per
     * index sync: every cache file of every folder, keyed by calculatedHash ^ storedHash, which for the model
     * (hash1, hash2) equals hash1 ^ hash2. This replaces a loop that read and hashed EVERY cache file again for
     * EVERY missing model (missing models x cached files whole-file reads; one 136-model first join took over a
     * minute before the first download request left).
     */
    private static final class ContentIndex {
        private Map<Long, File> byXor;

        File find(ServerModelContext ctx) {
            if (byXor == null) {
                Map<Long, File> index = new HashMap<>();
                File[] folders = ServerModelManager.CACHE_CLIENT.toFile().listFiles(File::isDirectory);
                if (folders != null) {
                    for (File folder : folders) {
                        File[] files = folder.listFiles(File::isFile);
                        if (files == null) {
                            continue;
                        }
                        for (File file : files) {
                            if (file.getName().length() != 40) {
                                continue;
                            }
                            Long xor = YSMClientCache.contentXor(file);
                            if (xor != null) {
                                index.putIfAbsent(xor, file);
                            }
                        }
                    }
                }
                byXor = index;
            }
            return byXor.get(ctx.hash1 ^ ctx.hash2);
        }
    }

    private static Map<UUID, File> buildReusableCacheIndex(File currentCacheDir, Map<UUID, File> currentCacheMap, byte[] cacheKey) {
        Map<UUID, File> result = new HashMap<>(currentCacheMap);
        if (cacheKey == null) {
            return result;
        }
        File root = ServerModelManager.CACHE_CLIENT.toFile();
        File[] folders = root.listFiles(File::isDirectory);
        if (folders == null) {
            return result;
        }
        for (File folder : folders) {
            File[] files = folder.listFiles(File::isFile);
            if (files == null) {
                continue;
            }
            boolean currentFolder = folder.equals(currentCacheDir);
            for (File file : files) {
                UUID uuid = YSMClientCache.getModelUUIDFromFileName(file.getName(), cacheKey);
                if (uuid != null && (currentFolder || !result.containsKey(uuid))) {
                    result.put(uuid, file);
                }
            }
        }
        return result;
    }

    private static File copyCacheIntoCurrentFolder(File currentCacheDir, File source, ServerModelContext ctx, byte[] cacheKey) {
        if (source == null || cacheKey == null) {
            return source;
        }
        try {
            if (!currentCacheDir.exists()) currentCacheDir.mkdirs();
            String fileName = YSMClientCache.generateCacheFileName(ctx.hash1, ctx.hash2, cacheKey);
            if (fileName == null) {
                return source;
            }
            File target = new File(currentCacheDir, fileName);
            if (!target.equals(source) && !target.exists()) {
                copyCacheFileAtomically(source.toPath(), target.toPath());
                return target;
            }
            return target.exists() ? target : source;
        } catch (Exception ignored) {
            return source;
        }
    }

    private static void writeCacheFileAtomically(Path target, byte[] data) throws Exception {
        Files.createDirectories(target.getParent());
        Path temp = target.resolveSibling(target.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            Files.write(temp, data, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void copyCacheFileAtomically(Path source, Path target) throws Exception {
        Files.createDirectories(target.getParent());
        Path temp = target.resolveSibling(target.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            Files.copy(source, temp, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static OrderedStringMap<String, OuterFileTexture> toOrderedTextureMap(Map<String, OuterFileTexture> textures) {
        if (textures == null || textures.isEmpty()) {
            return new OrderedStringMap<>(new String[0], new OuterFileTexture[0]);
        }
        return new OrderedStringMap<>(
                textures.keySet().toArray(new String[0]),
                textures.values().toArray(new OuterFileTexture[0])
        );
    }

    private static void resetClientState() {
        syncStep = 1;
        key1 = null;
        lastKey = null;
        serverKey = null;
        clientKey = null;

        syncRound = new SyncRound();
        modelPhraseExecutor.getQueue().clear();

        currentCacheFolderName = null;
        cachedModelHashes.clear();

        serverModels.clear();
        serverModelsByHash.clear();
        cachedModelFilesById.clear();
        loadingCachedModels.clear();
        pendingCachedModelCallbacks.clear();
        unusableModels.clear();
        contentSums = Map.of();
        foreignContents.clear();
        missingContents.clear();
        downloadedHere.clear();
        wrongSumsFrom = null;
        loadedFrom.clear();
        tryAgainAt.clear();
        fullCatalogLoadQueue.clear();
        queuedFullCatalogModels.clear();
        activeFullCatalogLoads.set(0);
        startupPreviewWarmupQueued = false;

        Map<String, ModelPackData> oldPreviews = modelPackMap;
        if (oldPreviews != null && !oldPreviews.isEmpty()) {
            for (ModelPackData preview : oldPreviews.values()) {
                if (preview.getTexture() != null) {
                    Identifier loc = FileTypeUtil.getPackIconLocation(preview.getPath());
                    Minecraft.getInstance().execute(() -> {
                        Minecraft.getInstance().getTextureManager().release(loc);
                    });
                }
            }
        }

        modelPackMap = new Object2ReferenceOpenHashMap<>();
        localModelContext = null;
        defaultTexture = null;
        pendingModelCallback = null;
        pendingModelQueue.clear();
        releaseNonDefaultAssemblies();
        long cacheCapBytes = resolveClientCacheCapBytes();
        YSMThreadPool.submit(() -> YSMClientCache.trimClientCache(ServerModelManager.CACHE_CLIENT, cacheCapBytes));
        loadDefaultModel();

        forEachGuiWidget(l -> {
            try {
                l.onSyncBegin();
            } catch (Throwable t) {
                YesSteveModel.LOGGER.error("[YSM] GUI sync callback failed", t);
            }
        });
    }

    /** The disk cache limit from the config (default 1 GB). It used to be a fixed 512 MB, which the model set already filled. */
    private static long resolveClientCacheCapBytes() {
        int megabytes = 1024;
        if (GeneralConfig.CLIENT_CACHE_MAX_MB != null) {
            try {
                megabytes = GeneralConfig.CLIENT_CACHE_MAX_MB.get();
            } catch (Throwable ignored) {
                megabytes = 1024;
            }
        }
        return Math.max(128, megabytes) * 1024L * 1024L;
    }

    public static SyncStatus getSyncStatus() {
        RenderSystem.assertOnRenderThread();
        return syncState;
    }

    public static Map<String, ModelAssembly> getModelAssemblyMap() {
        return modelAssemblyMap;
    }

    public static Set<String> getKnownModelIds() {
        Set<String> ids = new HashSet<>(cachedModelFilesById.keySet());
        ids.addAll(modelAssemblyMap.keySet());
        return ids;
    }

    /** The names of a model that need not be loaded; null while nobody has read them, see {@link #readMissingWords}. */
    @Nullable
    public static ModelWords wordsOf(String modelId) {
        CachedModelFile cached = cachedModelFilesById.get(modelId);
        return cached == null ? null : modelWords.get(cached.uuid());
    }

    /** How many names are known: whoever keeps a list made with them makes it again when this has changed. */
    public static int knownWords() {
        return modelWords.size();
    }

    /**
     * For whoever searches: only a part of the models is loaded, and the names stand in the files. One slow thread reads those that
     * are missing, and the pages hear of it once a second and at the end.
     */
    public static void readMissingWords() {
        if (missingWords().isEmpty() || !wordReaders.compareAndSet(0, 1)) {
            return;
        }
        try {
            Thread reader = new Thread(ClientModelManager::readAllMissingWords, "YSM-Model-Names-Thread");
            reader.setDaemon(true);
            reader.setPriority(Thread.MIN_PRIORITY);
            reader.start();
        } catch (Throwable e) { // no memory for a thread: the next search tries again
            wordReaders.set(0);
            YesSteveModel.LOGGER.warn("[YSM] The names of the models cannot be read now: {}", e.toString());
        }
    }

    private static void readAllMissingWords() {
        try {
            long told = System.nanoTime();
            int known = knownWords();
            for (Map.Entry<String, CachedModelFile> model : missingWords()) {
                byte[] key = clientKey;
                if (key == null || !model.getValue().equals(cachedModelFilesById.get(model.getKey()))) {
                    continue; // left the server, or it has another file by now
                }
                if (!readWords(model.getKey(), model.getValue(), key)) {
                    break;
                }
                if (System.nanoTime() - told > 1_000_000_000L) {
                    told = System.nanoTime();
                    tellOfWords();
                }
            }
            if (knownWords() != known) {
                tellOfWords();
            }
        } finally {
            wordReaders.set(0);
        }
    }

    private static List<Map.Entry<String, CachedModelFile>> missingWords() {
        return cachedModelFilesById.entrySet().stream().filter(model -> !modelWords.containsKey(model.getValue().uuid()) && mayBeRead(model.getKey(), model.getValue()))
                .map(model -> Map.entry(model.getKey(), model.getValue())).toList();
    }

    /** @return false when there is no memory for it: that says nothing about the file, and the next search tries again */
    private static boolean readWords(String modelId, CachedModelFile cached, byte[] key) {
        if (modelWords.containsKey(cached.uuid())) {
            return true; // loaded in the meantime, or the same content under another name
        }
        try {
            byte[] unpacked = YsmCrypt.read(Files.readAllBytes(cached.file().toPath()), key);
            if (isForeign(modelId, cached.uuid(), unpacked)) {
                dropForeignContent(modelId, cached, key);
            } else {
                modelWords.put(cached.uuid(), ModelWords.read(unpacked));
            }
        } catch (Throwable e) {
            YesSteveModel.LOGGER.warn("[YSM] The names of the model {} cannot be read: {}", modelId, e.toString());
            if (e instanceof OutOfMemoryError) {
                return false;
            }
            modelWords.putIfAbsent(cached.uuid(), ModelWords.NONE); // not again with every letter; whoever loads the model puts them right
        }
        return true;
    }

    private static void tellOfWords() {
        Minecraft.getInstance().execute(() -> forEachGuiWidget(guiWidget -> guiWidget.onModelsUpdated(modelAssemblyMap)));
    }

    /** Whether the server named this model as one that only some players may wear; also for a model that is not loaded. */
    public static boolean needsAuth(String modelId) {
        CachedModelFile cached = cachedModelFilesById.get(modelId);
        return cached != null && cached.isAuth();
    }

    public static Map<String, ModelPackData> getModelPackMap() {
        return modelPackMap;
    }

    public static Optional<ModelAssembly> getModelContext(String str) {
        if (str != null) {
            modelLastUsed.put(str, System.nanoTime());
        }
        return Optional.ofNullable(modelAssemblyMap.get(str));
    }

    public static void loadCachedModelOnDemand(String modelId, @Nullable Runnable afterLoaded) {
        loadCachedModelOnDemand(modelId, afterLoaded, false);
    }

    public static void loadCachedModelForPreview(String modelId) {
        loadCachedModelOnDemand(modelId, null, true);
    }

    private static void loadCachedModelOnDemand(String modelId, @Nullable Runnable afterLoaded, boolean previewPriority) {
        if (StringUtils.isBlank(modelId) || isLoaded(modelId)) {
            if (afterLoaded != null) {
                Minecraft.getInstance().execute(afterLoaded);
            }
            return;
        }
        CachedModelFile cached = cachedModelFilesById.get(modelId);
        byte[] key = clientKey;
        if (cached == null || key == null || !mayBeRead(modelId, cached)) {
            if (afterLoaded != null && previewPriority) { // the next one of the catalog waits for this
                Minecraft.getInstance().execute(afterLoaded);
            }
            return;
        }
        if (afterLoaded != null) {
            pendingCachedModelCallbacks.computeIfAbsent(modelId, ignored -> new CopyOnWriteArrayList<>()).add(afterLoaded);
        }
        if (cached.uuid().equals(loadingCachedModels.put(modelId, cached.uuid()))) {
            return;
        }
        // Models needed to render a visible player/entity go on the priority executor with no
        // throttling; warmup/full-catalog parsing stays on the paced background executor.
        ExecutorService executor = previewPriority ? modelPhraseExecutor : priorityModelExecutor;
        executor.submit(() -> {
            try {
                byte[] fileBytes = Files.readAllBytes(cached.file().toPath());
                byte[] decompressed = YsmCrypt.read(fileBytes, key);
                if (isForeign(modelId, cached.uuid(), decompressed)) {
                    dropForeignContent(modelId, cached, key);
                } else if (!parseAndLoadModel(decompressed, modelId, cached.uuid(), cached.isAuth())) {
                    unusableModels.put(modelId, cached.file());
                }
            } catch (Throwable e) {
                YesSteveModel.LOGGER.error("[YSM] Failed to parse on-demand cached model: " + modelId, e);
                tryAgainAt.put(modelId, System.nanoTime() + TRY_AGAIN_NANOS);
            } finally {
                // In this order: who asks in between starts a new load instead of waiting for one that is over.
                loadingCachedModels.remove(modelId, cached.uuid());
                CopyOnWriteArrayList<Runnable> callbacks = pendingCachedModelCallbacks.remove(modelId);
                if (callbacks != null && !callbacks.isEmpty()) {
                    Minecraft.getInstance().execute(() -> callbacks.forEach(Runnable::run));
                }
                if (previewPriority) {
                    paceBackgroundModelParsing();
                }
            }
        });
    }

    /** Whether what the server has under this name is loaded, and not an older model that had the name before. */
    public static boolean isLoaded(String modelId) {
        if (!modelAssemblyMap.containsKey(modelId)) {
            return false;
        }
        CachedModelFile known = cachedModelFilesById.get(modelId);
        UUID from = loadedFrom.get(modelId);
        return known == null || from == null || from.equals(known.uuid());
    }

    private static boolean mayBeRead(String modelId, CachedModelFile cached) {
        Long again = tryAgainAt.get(modelId);
        return !cached.file().equals(unusableModels.get(modelId)) && (again == null || System.nanoTime() - again >= 0);
    }

    /** Whether there is a file for this model that nobody has read yet and that is worth it. */
    static boolean isWaiting(String modelId) {
        CachedModelFile cached = cachedModelFilesById.get(modelId);
        return cached != null && clientKey != null && !isLoaded(modelId) && !cached.uuid().equals(loadingCachedModels.get(modelId)) && !isReadAlready(modelId, cached.uuid()) && mayBeRead(modelId, cached);
    }

    /** Read, and taken over with the next tick. To be asked after loadingCachedModels: the reading thread writes here first and takes its name away there afterwards. */
    private static boolean isReadAlready(String modelId, UUID uuid) {
        return pendingModelQueue.stream().anyMatch(model -> modelId.equals(model.modelId()) && uuid.equals(model.uuid()));
    }

    static List<String> missingOf(List<String> shown) {
        return named(shown).stream().filter(ClientModelManager::isWaiting).toList();
    }

    /** Whatever a page says: this runs in every tick, and a page without a model must not end the game. */
    private static List<String> named(@Nullable List<String> shown) {
        return shown == null ? List.of() : shown.stream().filter(id -> id != null && !id.isBlank()).toList();
    }

    /**
     * Whoever wears a model in range gets it, whatever kept it from them: put away while they were far off, no memory, a list of
     * models that came after them, a newer file. The same for the models of the page that is open: nobody else asks again for one whose reading
     * failed, or that came in and went while the page was turned. And a round whose last models never come ends all the same.
     */
    public static void everySecond() {
        SyncRound round = syncRound;
        long quiet = System.nanoTime() - round.lastNews;
        if (syncStep == 3 && !round.over && round.missing.get() > 0 && quiet > STALL_NANOS) {
            YesSteveModel.LOGGER.warn("[YSM] The server did not send {} of the models that were asked for", round.missing.get());
            tellThatItIsOver(round);
        } else if (syncStep == 1 && !round.over && round.asked && quiet > ANSWER_NANOS) {
            tellThatItIsOver(round); // nobody waits for it on the screen
        }
        if (Minecraft.getInstance().level == null) {
            return;
        }
        if (visit.listIsHere()) {
            S2CSetModelAndTexturePacket.dropUnconfirmed(Minecraft.getInstance().level.players());
        }
        if (missingContents.askNow(System.nanoTime(), syncStep != 1 && !round.over, ClientModelManager::hasFile)) {
            requestServerModelResync();
        }
        Set<String> inRange = null;
        for (Player player : Minecraft.getInstance().level.players()) {
            PlayerCapability cap = PlayerCapability.get(player).orElse(null);
            if (cap == null || !cap.isModelActive() || !isWaiting(cap.getModelId())) {
                continue;
            }
            inRange = inRange == null ? pinnedModelIds() : inRange;
            if (inRange.contains(cap.getModelId())) {
                loadCachedModelOnDemand(cap.getModelId(), null);
            }
        }
        if (rip.ysm.compat.mc.McClient.screen(Minecraft.getInstance()) instanceof ShowsModels page) {
            missingOf(page.shownModels()).forEach(ClientModelManager::loadCachedModelForPreview);
        }
    }

    private static boolean hasFile(UUID uuid) {
        return cachedModelFilesById.values().stream().anyMatch(cached -> cached.uuid().equals(uuid) && cached.file().isFile());
    }

    /** Whether the content is not what the server has. What this server sent itself is used in any case: then its sum is wrong. */
    static boolean isForeign(String modelId, UUID uuid, byte[] unpacked) {
        byte[] expected = contentSums.get(uuid);
        byte[] server = serverKey;
        if (expected == null || server != null && Arrays.equals(server, wrongSumsFrom) || Arrays.equals(expected, DigestUtil.sha256(unpacked))) {
            return false;
        }
        if (!Arrays.equals(expected, downloadedHere.get(uuid))) {
            return true;
        }
        wrongSumsFrom = server;
        YesSteveModel.LOGGER.warn("[YSM] The server sent the model {} and another checksum for it. The model is used, the checksums of this server are not", modelId);
        return false;
    }

    /**
     * The file under the hash of this model holds something else than the server has: put there by another server, or damaged.
     * It goes, wherever it lies in the cache, and the model is asked for once more.
     */
    private static synchronized void dropForeignContent(String modelId, CachedModelFile cached, byte[] key) {
        if (!cachedModelFilesById.containsValue(cached)) {
            return; // the same file under two names, read at the same time
        }
        UUID uuid = cached.uuid();
        foreignContents.add(uuid);
        YesSteveModel.LOGGER.warn("[YSM] The cached file of the model {} does not hold what the server has: deleted, asking the server again", modelId);
        cachedModelFilesById.values().removeIf(file -> file.uuid().equals(uuid));
        cacheManifestEntries.remove(uuid);
        scheduleCacheManifestSave();
        File[] folders = ServerModelManager.CACHE_CLIENT.toFile().listFiles(File::isDirectory);
        String name = YSMClientCache.generateCacheFileName(uuid.getMostSignificantBits(), uuid.getLeastSignificantBits(), key);
        cached.file().delete();
        for (File folder : folders == null ? new File[0] : folders) {
            new File(folder, name).delete();
        }
        missingContents.add(uuid, System.nanoTime());
    }

    public static void requestFullModelCatalogLoad() {
        List<String> modelIds = new ArrayList<>(cachedModelFilesById.keySet());
        Collections.sort(modelIds);
        for (String modelId : modelIds) {
            if (!modelAssemblyMap.containsKey(modelId) && queuedFullCatalogModels.add(modelId)) {
                fullCatalogLoadQueue.add(modelId);
            }
        }
        submitNextFullCatalogLoad();
    }

    public static void requestStartupPreviewWarmup() {
        if (startupPreviewWarmupQueued || cachedModelFilesById.isEmpty()) {
            return;
        }
        int budget = resolveWarmupCount();
        startupPreviewWarmupQueued = true;
        if (budget <= 0) {
            return;
        }
        modelPhraseExecutor.submit(() -> {
            try {
                Thread.sleep(2500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            List<String> modelIds = new ArrayList<>(cachedModelFilesById.keySet());
            Collections.sort(modelIds);
            int queued = 0;
            for (String modelId : modelIds) {
                if (queued >= budget) {
                    break;
                }
                if (!modelAssemblyMap.containsKey(modelId) && queuedFullCatalogModels.add(modelId)) {
                    fullCatalogLoadQueue.add(modelId);
                    queued++;
                }
            }
            submitNextFullCatalogLoad();
        });
    }

    private static void submitNextFullCatalogLoad() {
        if (!activeFullCatalogLoads.compareAndSet(0, 1)) {
            return;
        }
        String modelId;
        while ((modelId = fullCatalogLoadQueue.poll()) != null) {
            queuedFullCatalogModels.remove(modelId);
            if (!modelAssemblyMap.containsKey(modelId)) {
                loadCachedModelOnDemand(modelId, () -> {
                    modelPhraseExecutor.submit(() -> {
                        paceFullCatalogModelParsing();
                        activeFullCatalogLoads.set(0);
                        submitNextFullCatalogLoad();
                    });
                }, true);
                return;
            }
        }
        activeFullCatalogLoads.set(0);
    }

    private static void paceFullCatalogModelParsing() {
        try {
            Thread.sleep(FULL_CATALOG_LOAD_PACE_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public static ModelAssembly getLocalModelContext() {
        runPendingModelCallback();
        flushPendingModels();

        ModelAssembly model = localModelContext;
        if (model != null) return model;

        // 触发预加载
        loadDefaultModel();
        model = localModelContext;
        if (model != null) return model;

        Map<String, ModelAssembly> reg = modelAssemblyMap;
        if (reg != null && !reg.isEmpty()) {
            model = reg.get("default");
            if (model == null) {
                for (ModelAssembly v : reg.values()) {
                    if (v != null) {
                        model = v;
                        break;
                    }
                }
            }
            if (model != null) {
                localModelContext = model;
                return model;
            }
        }
        return null;
    }

    public static Identifier getDefaultTexture() {
        return defaultTexture.getResourceLocation().get();
    }

    public static <T extends IGuiWidget> T registerGuiWidget(T t) {
        guiWidgets.put(t, null);
        return t;
    }

    public static void unregisterGuiWidget(IGuiWidget guiWidget) {
        guiWidgets.remove(guiWidget, null);
    }

    private static void forEachGuiWidget(Consumer<IGuiWidget> consumer) {
        Iterator<IGuiWidget> it = guiWidgets.keySet().iterator();
        while (it.hasNext()) {
            try {
                consumer.accept(it.next());
            } catch (Throwable th) {
                YesSteveModel.LOGGER.error("[YSM] GUI widget callback failed", th);
            }
        }
    }

    public static void resetSync() {
        uploadCut = false; // a real disconnect: there is no next server
        isOysmServer = false;
        allowUpload = false;
        com.elfmcys.yesstevemodel.client.upload.ModelReviewState.reset();
        processServerData(null);
        NetworkHandler.resetClientHandshake();
        Minecraft.getInstance().execute(() -> {
            syncState.setState(SyncState.WAITING);
        });
    }

    private static boolean uploadCut;

    /** The player leaves a server, also when a proxy moves them to another one: that one has not told anything yet. */
    public static void leaveServer() {
        visit.leave(syncRound);
        S2CSetModelAndTexturePacket.serverChanged();
        uploadCut |= ModelUploadSession.leaveServer();
    }

    /** The page of an upload closes when the player leaves the server, so a notice says that it was cut off. The game throws all notices away right after leaveServer, so it comes with the first tick of the player on the next server. */
    public static void tellOfCutUpload() {
        if (uploadCut) {
            uploadCut = false;
            SystemToast.add(rip.ysm.compat.mc.McClient.toasts(Minecraft.getInstance()), new SystemToast.SystemToastId(), Component.translatable("gui.yes_steve_model.upload.cut"), Component.translatable("gui.yes_steve_model.upload.cut.desc"));
        }
    }

    /** Tells the server which model the player picked in a menu. */
    public static void sendPick(String modelId, String textureId) {
        visit.picked(modelId, textureId);
        NetworkHandler.sendToServer(new C2SRequestSwitchModelPacket(modelId, textureId));
    }

    public static void requestServerModelResync() {
        SyncRound round = new SyncRound();
        round.asked = true;
        syncRound = round;
        syncStep = 1;
        serverModels.clear();
        serverModelsByHash.clear();
        cachedModelHashes.clear();
        Minecraft.getInstance().execute(() -> {
            syncState.setState(SyncState.WAITING);
            forEachGuiWidget(IGuiWidget::onSyncBegin);
        });
        NetworkHandler.sendToServerUnchecked(new C2SRequestModelResyncPacket());
    }

    public static boolean isAllowUpload() {
        return allowUpload;
    }

    public static boolean isOysmServer() {
        return isOysmServer;
    }

    private static void sendModelFile(ByteBuffer byteBuffer) {
        try {
            NetworkHandler.sendToServer(new C2SModelSyncPayload(byteBuffer));
        } catch (Exception e) {
            YesSteveModel.LOGGER.error("[YSM] Failed to send model sync payload", e);
        }
    }

    public static void startSync(ByteBuffer byteBuffer) {
        processServerData(byteBuffer);
    }

    public static void onSyncConnected() {
        if (Minecraft.getInstance().isLocalServer()) {
            syncState.setState(SyncState.LOADING);
        } else {
            syncState.setState(SyncState.IDLE);
        }
        forEachGuiWidget(IGuiWidget::onSyncBegin);
    }

    private static void onSyncProgress(int totalModels) {
        if (totalModels == -1) {
            Minecraft.getInstance().execute(() -> {
                syncState.setState(SyncState.PREPARING);
                forEachGuiWidget(IGuiWidget::onSyncError);
            });
        } else {
            Minecraft.getInstance().execute(() -> {
                if (totalModels > 0) {
                    syncState.startSyncing(totalModels);
                } else {
                    syncState.setState(SyncState.IDLE);
                }
                forEachGuiWidget(guiWidget -> guiWidget.onSyncProgress(totalModels, 0));
            });
        }
    }

    private static void onModelPacksReceived(ModelPackData[] packDataArr) {
        Object2ReferenceOpenHashMap<String, ModelPackData> newPackMap = new Object2ReferenceOpenHashMap<>();

        for (ModelPackData packData : packDataArr) {
            if (StringUtils.isBlank(packData.getName())) {
                packData = new ModelPackData(packData.getPath(), FileTypeUtil.getFinalPathSegment(packData.getPath()), packData.getDescription(), packData.getTexture(), packData.getTranslations());
            }
            newPackMap.put(packData.getPath(), packData);
            OuterFileTexture iconTexture = packData.getTexture();
            if (iconTexture != null) {
                Identifier location2 = FileTypeUtil.getPackIconLocation(packData.getPath());
                Minecraft.getInstance().submit(() -> {
                    Minecraft.getInstance().getTextureManager().register(location2, iconTexture);
                    iconTexture.load();
                });
            }
        }

        for (ModelPackData packData : modelPackMap.values()) {
            if (!newPackMap.containsKey(packData.getPath()) && packData.getTexture() != null) {
                Identifier location = FileTypeUtil.getPackIconLocation(packData.getPath());
                Minecraft.getInstance().submit(() -> Minecraft.getInstance().getTextureManager().release(location));
            }
        }
        modelPackMap = newPackMap;
    }

    private static void onModelContextsUpdated(String[] removedModelIds, String[] previousModelIds, String[] updatedModelIds, boolean[] isModelReady) {
        Minecraft.getInstance().execute(() -> {
            Object2ReferenceOpenHashMap<String, ModelAssembly> map = new Object2ReferenceOpenHashMap<>(modelAssemblyMap);
            if (removedModelIds != null) {
                ArrayList<ModelAssembly> removed = new ArrayList<>(removedModelIds.length);
                for (String str : removedModelIds) {
                    ModelAssembly assembly = map.remove(str);
                    modelLastUsed.remove(str);
                    if (assembly != null) {
                        removed.add(assembly);
                    }
                }
                Minecraft.getInstance().execute(() -> {
                    for (ModelAssembly assembly : removed) {
                        releaseAssembly(assembly);
                    }
                });
            }
            if (previousModelIds != null) {
                ModelAssembly[] modelAssemblies = new ModelAssembly[previousModelIds.length];
                for (int i = 0; i < previousModelIds.length; i++) {
                    modelAssemblies[i] = map.remove(previousModelIds[i]);
                }
                for (int i = 0; i < modelAssemblies.length; i++) {
                    ModelAssembly modelAssembly = modelAssemblies[i];
                    if (modelAssembly != null) {
                        modelAssembly.getTextureRegistry().setAuthModel(isModelReady[i]);
                        map.put(updatedModelIds[i], modelAssembly);
                    }
                }
            }
            modelAssemblyMap = map;
            if ((removedModelIds != null && removedModelIds.length > 0) || (previousModelIds != null && previousModelIds.length > 0)) {
                forEachGuiWidget(guiWidget -> {
                    guiWidget.onModelsLoaded(map);
                });
            }
        });
    }

    private static void onModelDataReceived(@Nullable ClientModelInfo parsedBundle, String modelId, @Nullable UUID uuid, boolean isPrimary, boolean isAuth) throws Exception {
        if (isPrimary) {
            pendingModelCallback = () -> {
                processModelData(parsedBundle, modelId, uuid, true, false);
            };
        } else {
            runPendingModelCallback();
            processModelData(parsedBundle, modelId, uuid, false, isAuth);
        }
    }

    public static void runPendingModelCallback() {
        Runnable runnable = pendingModelCallback;
        if (runnable != null) {
            synchronized (runnable) {
                Runnable runnable2 = pendingModelCallback;
                if (runnable2 != null) {
                    runnable2.run();
                    pendingModelCallback = null;
                }
            }
        }
    }

    private static void processModelData(@Nullable ClientModelInfo parsedBundle, String modelId, @Nullable UUID uuid, boolean isPrimary, boolean isAuth) {
        if (parsedBundle != null) {
            try {
                ModelAssembly runtimeModel = ModelAssemblyFactory.buildAssembly(parsedBundle, isPrimary, isAuth);
                pendingModelQueue.add(new PendingModel(runtimeModel, modelId, uuid));
                if (isPrimary) {
                    localModelContext = runtimeModel;

                    Minecraft.getInstance().execute(() -> {
                        defaultTexture = UploadManager.getOrCreateLocatable(runtimeModel.getAnimationBundle().getTextures().getValueAt(0), true);
                    });
                    return;
                }
            } catch (RuntimeException e) {
                throw isPrimary ? e : new IllegalStateException("Failed to process " + modelId, e);
            }
        }
    }

    private static void countSyncedModel(SyncRound round) {
        Minecraft.getInstance().execute(() -> {
            if (round == syncRound && syncState.currentState == SyncState.SYNCING) {
                syncState.syncedModels++;
                int loaded = syncState.syncedModels;
                if (loaded == syncState.totalModels) {
                    syncState.setState(SyncState.IDLE);
                }
                forEachGuiWidget(guiWidget -> {
                    guiWidget.onSyncProgress(syncState.getTotalModels(), loaded);
                });
            }
        });
    }

    private static void onSyncComplete(SyncRound round) {
        // On the thread that also takes the packets: a new round cannot begin between the look and the change.
        Minecraft.getInstance().execute(() -> {
            if (round != syncRound) {
                return;
            }
            syncStep = 1;
            serverModels.clear();
            serverModelsByHash.clear();
            cachedModelHashes.clear();
            if (!round.over) {
                tellThatItIsOver(round);
            }
        });
    }

    private static void tellThatItIsOver(SyncRound round) {
        round.over = true;
        syncState.setState(SyncState.IDLE);
        visit.roundIsOver(round, !round.asked); // the first packet of a list begins a round of its own
        syncLocalPlayerModelSelection();
        applyModelsOfOtherPlayers();
        requestStartupPreviewWarmup();
        forEachGuiWidget(IGuiWidget::onSyncComplete);
    }

    private static void syncLocalPlayerModelSelection() {
        if (!NetworkHandler.isClientConnected() || Minecraft.getInstance().player == null) {
            return;
        }
        PlayerCapability.get(Minecraft.getInstance().player).ifPresent(cap -> {
            if (cap.isModelActive()) {
                NetworkHandler.sendToServer(new C2SRequestSwitchModelPacket(cap.getModelId(), cap.getWantedTextureName()));
            }
        });
        ServerVisit.Pick pick = visit.takePick();
        if (pick != null) {
            NetworkHandler.sendToServer(new C2SRequestSwitchModelPacket(pick.modelId(), pick.textureId()));
        }
    }

    /** What the players in view wear may have been told before the list of models was here, and could not be loaded then. */
    private static void applyModelsOfOtherPlayers() {
        if (Minecraft.getInstance().level == null) {
            return;
        }
        for (Player player : Minecraft.getInstance().level.players()) {
            PlayerCapability.get(player).filter(cap -> !cap.isModelReady()).ifPresent(cap -> S2CSetModelAndTexturePacket.applyCachedState(player, cap));
        }
    }

    public static void setAllowUpload(boolean allowUpload) {
        ClientModelManager.allowUpload = allowUpload;
    }

    public static void setOysmServer(boolean isOysmServer) {
        ClientModelManager.isOysmServer = isOysmServer;
    }

    private static void onSyncError(@Nullable Object obj) {
        Minecraft.getInstance().execute(() -> {
            syncState.setState(SyncState.IDLE);
            forEachGuiWidget(guiWidget -> {
                guiWidget.onSyncMessage(obj == null ? null : (Component) obj);
            });
            if (obj instanceof Component component) {
                if (Minecraft.getInstance().player != null) {
                    Minecraft.getInstance().player.sendSystemMessage(component);
                }
                YesSteveModel.LOGGER.error(component.getString(256));
            }
        });
    }

    public static void flushPendingModels() {
        Pair<ModelAssembly, Long> replacedFirst;
        while ((replacedFirst = replacedAssemblies.peek()) != null && System.nanoTime() - replacedFirst.getRight() > REPLACED_MODEL_GRACE_NANOS && RenderSystem.isOnRenderThread()) {
            releaseAssembly(replacedAssemblies.poll().getLeft());
        }
        boolean hasPending = !pendingModelQueue.isEmpty();
        int cap = RenderSystem.isOnRenderThread() ? resolveResidentCap() : Integer.MAX_VALUE;
        // Over the cap with nothing that may go (all are in sight or on the page of the model screen) is no change.
        List<String> surplus = modelAssemblyMap.size() > cap ? surplusModels(modelAssemblyMap.keySet(), cap, pinnedModelIds()) : List.of();
        if (!hasPending && surplus.isEmpty()) {
            return;
        }

        Object2ReferenceOpenHashMap<String, ModelAssembly> object2ReferenceOpenHashMap = new Object2ReferenceOpenHashMap<>(modelAssemblyMap);
        if (hasPending) {
            int merged = 0;
            while (merged < 4) {
                PendingModel next = pendingModelQueue.poll();
                if (next == null) {
                    break;
                }
                CachedModelFile known = next.uuid() == null ? null : cachedModelFilesById.get(next.modelId());
                if (known != null && !known.uuid().equals(next.uuid())) { // while it was read, a newer one came
                    replacedAssemblies.add(Pair.of(next.assembly(), System.nanoTime()));
                    continue;
                }
                ModelAssembly replaced = object2ReferenceOpenHashMap.put(next.modelId(), next.assembly());
                if (replaced != null) {
                    replacedAssemblies.add(Pair.of(replaced, System.nanoTime()));
                }
                if (next.uuid() == null) {
                    loadedFrom.remove(next.modelId());
                } else {
                    loadedFrom.put(next.modelId(), next.uuid());
                }
                modelLastUsed.put(next.modelId(), System.nanoTime());
                merged++;
            }
        }
        for (String id : surplus) {
            ModelAssembly removed = object2ReferenceOpenHashMap.remove(id);
            modelLastUsed.remove(id);
            releaseAssembly(removed);
        }
        modelAssemblyMap = object2ReferenceOpenHashMap;
        forEachGuiWidget(guiWidget -> guiWidget.onModelsUpdated(object2ReferenceOpenHashMap));
    }

    public static int getPendingModelCount() {
        return pendingModelQueue.size();
    }

    private static void logMemoryBudget() {
        if (memoryBudgetLogged) {
            return;
        }
        memoryBudgetLogged = true;
        long mb = Runtime.getRuntime().maxMemory() / (1024L * 1024L);
        YesSteveModel.LOGGER.info("[YSM] Heap {}MB -> warmup {}, resident cap {}", mb, resolveWarmupCount(), resolveResidentCap());
    }

    /** 0 when the heap is small, up to {@link #WARMUP_CEILING}. Config -1 selects this automatically. */
    private static int resolveWarmupCount() {
        int configured = -1;
        if (GeneralConfig.STARTUP_WARMUP_MODELS != null) {
            try {
                configured = GeneralConfig.STARTUP_WARMUP_MODELS.get();
            } catch (Throwable ignored) {
                configured = -1;
            }
        }
        if (configured >= 0) {
            return Math.min(WARMUP_CEILING, configured);
        }
        return warmupForHeap(Runtime.getRuntime().maxMemory());
    }

    static int warmupForHeap(long maxBytes) {
        long mb = maxBytes / (1024L * 1024L);
        if (mb < 4096L) return 0;
        if (mb < 5120L) return 20;
        if (mb < 7168L) return 32;
        if (mb < 10240L) return 48;
        return WARMUP_CEILING;
    }

    /** Soft cap. Pinned models may push the live count above this. Config 0 selects the warmup-based cap. */
    private static int resolveResidentCap() {
        int configured = 0;
        if (GeneralConfig.MAX_RESIDENT_MODELS != null) {
            try {
                configured = GeneralConfig.MAX_RESIDENT_MODELS.get();
            } catch (Throwable ignored) {
                configured = 0;
            }
        }
        if (configured > 0) {
            return configured;
        }
        long heapMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L);
        int fromWarmup = Math.max(8, (int) Math.round(resolveWarmupCount() * 1.5d));
        int fromOffHeap = (int) Math.max(8L, heapMb / 48L);
        return Math.min(fromWarmup, fromOffHeap);
    }

    /** The models that have to go, those that nobody has used for the longest time first; never a pinned one. */
    static List<String> surplusModels(Set<String> loaded, int cap, Set<String> pinned) {
        int overflow = loaded.size() - cap;
        if (overflow <= 0) {
            return List.of();
        }
        return loaded.stream().filter(id -> !pinned.contains(id))
                .sorted(Comparator.comparingLong(id -> modelLastUsed.getOrDefault(id, 0L))).limit(overflow).toList();
    }

    private static Set<String> pinnedModelIds() {
        Set<String> pinned = new HashSet<>();
        pinned.add("default");
        try {
            PlayerCapability.collectActiveModelIds(pinned);
            VehicleCapability.collectActiveModelIds(pinned);
            ProjectileCapability.collectActiveModelIds(pinned);
        } catch (Throwable ignored) {
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null) {
            pinShown(rip.ysm.compat.mc.McClient.screen(minecraft), pinned);
        }
        return pinned;
    }

    static void pinShown(@Nullable Object screen, Set<String> pinned) {
        if (screen instanceof PlayerModelScreen page) {
            page.collectPreviewModelIds(pinned); // and the first ones of the next page
        } else if (screen instanceof ShowsModels page) {
            pinned.addAll(named(page.shownModels()));
        }
    }

    private static void releaseNonDefaultAssemblies() {
        Runnable release = () -> {
            Map<String, ModelAssembly> previous = modelAssemblyMap;
            if (previous == null || previous.isEmpty()) {
                return;
            }
            Object2ReferenceOpenHashMap<String, ModelAssembly> kept = new Object2ReferenceOpenHashMap<>();
            ModelAssembly defaults = previous.get("default");
            if (defaults != null) {
                kept.put("default", defaults);
            }
            modelAssemblyMap = kept;
            for (Map.Entry<String, ModelAssembly> entry : previous.entrySet()) {
                if ("default".equals(entry.getKey())) {
                    continue;
                }
                modelLastUsed.remove(entry.getKey());
                releaseAssembly(entry.getValue());
            }
        };
        if (RenderSystem.isOnRenderThread()) {
            release.run();
        } else {
            Minecraft.getInstance().execute(release);
        }
    }

    private static void releaseAssembly(ModelAssembly assembly) {
        if (assembly == null) {
            return;
        }
        List<AbstractTexture> textures = assembly.getTextures();
        if (textures != null) {
            for (AbstractTexture tex : textures) {
                if (tex != null) {
                    UploadManager.removeTexture(tex);
                }
            }
        }
        if (!NativeLibLoader.isLoaded()) {
            return;
        }
        if (assembly.getProjectileModels() != null) {
            for (ProjectileModelBundle bundle : assembly.getProjectileModels().values()) {
                freeGeo(bundle == null ? null : bundle.getModel());
            }
        }
        if (assembly.getVehicleModels() != null) {
            for (VehicleModelBundle bundle : assembly.getVehicleModels().values()) {
                freeGeo(bundle == null ? null : bundle.getModel());
            }
        }
        if (assembly.getAnimationBundle() != null) {
            freeGeo(assembly.getAnimationBundle().getMainModel());
            freeGeo(assembly.getAnimationBundle().getArmModel());
        }
    }

    private static void freeGeo(GeoModel model) {
        if (model != null) {
            model.freeNativeCache();
        }
    }

    private static final class PendingModelPack {
        private final String path;
        private final String name;
        private final String description;
        private final byte[] iconBytes;
        private final int imageFormat;
        private final int width;
        private final int height;
        private final Map<String, Map<String, String>> translations;

        private PendingModelPack(String path, String name, String description, byte[] iconBytes, int imageFormat, int width, int height, Map<String, Map<String, String>> translations) {
            this.path = path;
            this.name = name;
            this.description = description;
            this.iconBytes = iconBytes;
            this.imageFormat = imageFormat;
            this.width = width;
            this.height = height;
            this.translations = translations;
        }

        private ModelPackData decode() {
            OuterFileTexture texture = null;
            if (this.iconBytes != null) {
                texture = new OuterFileTexture(YSMClientMapper.toPng(this.iconBytes, this.imageFormat, this.width, this.height));
            }
            return new ModelPackData(this.path, this.name, this.description, texture, this.translations);
        }
    }

    public static class SyncStatus {
        private SyncState currentState = SyncState.WAITING;

        private int totalModels = -1;

        private int syncedModels = -1;

        public SyncState getCurrentState() {
            return this.currentState;
        }

        public int getSyncedModels() {
            return this.syncedModels;
        }

        public int getTotalModels() {
            return this.totalModels;
        }

        public void setState(SyncState syncState) {
            this.currentState = syncState;
            this.totalModels = -1;
            this.syncedModels = -1;
        }

        public void startSyncing(int totalModels) {
            this.currentState = SyncState.SYNCING;
            this.totalModels = totalModels;
            this.syncedModels = 0;
        }
    }

    public static void exportAllCachedModels(@Nullable String extra, @Nullable Consumer<ExportResult> callback) {
        YSMThreadPool.submit(() -> {
            try {
                if (clientKey == null) {
                    if (callback != null) {
                        callback.accept(new ExportResult(false, Component.translatable("commands.yes_steve_model.cache_dump.no_key"), "", "", 0));
                    }
                    return;
                }

                String folder = currentCacheFolderName != null ? currentCacheFolderName : "default_cache";
                File cacheDir = ServerModelManager.CACHE_CLIENT.resolve(folder).toFile();

                if (!cacheDir.exists() || !cacheDir.isDirectory()) {
                    if (callback != null) {
                        callback.accept(new ExportResult(false, Component.translatable("commands.yes_steve_model.cache_dump.no_folder", String.valueOf(folder)), "", "", 0));
                    }
                    return;
                }

                File[] files = cacheDir.listFiles();
                if (files == null || files.length == 0) {
                    if (callback != null) {
                        callback.accept(new ExportResult(false, Component.translatable("commands.yes_steve_model.cache_dump.empty"), "", "", 0));
                    }
                    return;
                }

                int successCount = 0;
                for (File file : files) {
                    if (!file.isFile()) continue;

                    try {
                        byte[] fileBytes = Files.readAllBytes(file.toPath());
                        byte[] clearText = YsmCrypt.read(fileBytes, clientKey);

                        int coreDataLength;
                        String exportName = file.getName(); // Fallback name

                        try (YSMBinaryDeserializer deserializer = new YSMBinaryDeserializer(clearText, 32)) {
                            RawYsmModel rawModel = deserializer.deserializeKeepOpen();
                            coreDataLength = deserializer.getReader().getRawBuf().readerIndex();

                            if (rawModel.metadata != null && rawModel.metadata.name != null && !rawModel.metadata.name.trim().isEmpty()) {
                                exportName = rawModel.metadata.name.trim();
                            } else if (rawModel.properties != null && rawModel.properties.sha256 != null && !rawModel.properties.sha256.isEmpty()) {
                                exportName = rawModel.properties.sha256;
                            }
                        }

                        exportName = exportName.replaceAll("[\\\\/:*?\"<>|]", "_");

                        try (YSMByteBuf outBuf = new YSMByteBuf(Unpooled.buffer())) {
                            outBuf.writeDword(32);

                            outBuf.getRawBuf().writeBytes(clearText, 0, coreDataLength);

                            outBuf.writeVarInt(32); // Version
                            outBuf.writeVarInt(1);

                            byte[] randBytes = new byte[8];
                            SECURE_RANDOM.nextBytes(randBytes);
                            StringBuilder sb = new StringBuilder(16);
                            for (byte b : randBytes) {
                                sb.append(String.format("%02x", b));
                            }
                            outBuf.writeString(sb.toString()); // rand hash

                            outBuf.writeVarLong(java.time.Instant.now().getEpochSecond()); // time
                            outBuf.writeString(extra != null ? extra : ""); // extra info
                            outBuf.writeVarInt(0); // padding

                            byte[] rawBytes = new byte[outBuf.getRawBuf().readableBytes()];
                            outBuf.getRawBuf().readBytes(rawBytes);

                            byte[] finalEncrypted = YsmCrypt.encryptYsmFile(rawBytes);

                            Path exportPath = ServerModelManager.EXPORT.resolve(exportName + ".ysm");
                            Files.createDirectories(exportPath.getParent());
                            Files.write(exportPath, finalEncrypted);

                            successCount++;
                            YesSteveModel.LOGGER.info("[YSM] Successfully exported cached model to: " + exportPath);
                        }
                    } catch (Exception e) {
                        YesSteveModel.LOGGER.error("[YSM] Failed to export cached model: " + file.getName(), e);
                    }
                }

                if (callback != null) {
                    String displayPath = Paths.get("export").toString();
                    if (successCount > 0) {
                        callback.accept(new ExportResult(true, null, displayPath, "", 0));
                    } else {
                        callback.accept(new ExportResult(false, Component.translatable("commands.yes_steve_model.cache_dump.none"), "", "", 0));
                    }
                }
            } catch (Exception e) {
                YesSteveModel.LOGGER.error("[YSM] Error during batch export", e);
                if (callback != null) {
                    callback.accept(new ExportResult(false, Component.translatable("commands.yes_steve_model.cache_dump.failed", String.valueOf(e.getMessage())), "", "", 0));
                }
            }
        });
    }
}
