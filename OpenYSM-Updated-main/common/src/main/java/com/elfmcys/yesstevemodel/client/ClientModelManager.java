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
import com.elfmcys.yesstevemodel.client.upload.UploadManager;
import com.elfmcys.yesstevemodel.capability.PlayerCapability;
import com.elfmcys.yesstevemodel.capability.ProjectileCapability;
import com.elfmcys.yesstevemodel.capability.VehicleCapability;
import com.elfmcys.yesstevemodel.client.gui.PlayerModelScreen;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel;
import com.elfmcys.yesstevemodel.model.ServerModelManager;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.network.message.C2SModelSyncPayload;
import com.elfmcys.yesstevemodel.network.message.C2SRequestModelResyncPacket;
import com.elfmcys.yesstevemodel.network.message.C2SRequestSwitchModelPacket;
import com.elfmcys.yesstevemodel.resource.YSMBinaryDeserializer;
import com.elfmcys.yesstevemodel.resource.YSMClientMapper;
import com.elfmcys.yesstevemodel.resource.YSMFolderDeserializer;
import com.elfmcys.yesstevemodel.resource.models.ModelPackData;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;
import com.elfmcys.yesstevemodel.util.FileTypeUtil;
import com.elfmcys.yesstevemodel.util.YSMThreadPool;
import com.elfmcys.yesstevemodel.util.data.OrderedStringMap;
import com.mojang.blaze3d.systems.RenderSystem;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.objects.Object2ReferenceMaps;
import it.unimi.dsi.fastutil.objects.Object2ReferenceOpenHashMap;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.logging.log4j.message.StringFormattedMessage;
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
    private static int syncStep = 1;
    /** Model chunk bytes received in the current sync, acked to OpenYSM servers (packet 77). */
    private static long syncBytesReceived = 0L;
    private static byte[] key1;
    private static byte[] lastKey;
    private static byte[] serverKey;
    private static byte[] clientKey;
    private static String currentCacheFolderName;
    private static final AtomicInteger pendingModelsCount = new AtomicInteger(0);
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

    private static final Set<String> loadingCachedModels = ConcurrentHashMap.newKeySet();

    private static final Map<String, CopyOnWriteArrayList<Runnable>> pendingCachedModelCallbacks = new ConcurrentHashMap<>();

    private static final Queue<String> fullCatalogLoadQueue = new ConcurrentLinkedQueue<>();

    private static final Set<String> queuedFullCatalogModels = ConcurrentHashMap.newKeySet();

    private static final AtomicInteger activeFullCatalogLoads = new AtomicInteger(0);

    private static final long FULL_CATALOG_LOAD_PACE_MILLIS = 350L;

    /** Ceiling for the startup parse budget. Smaller heaps use a lower count. */
    private static final int WARMUP_CEILING = 60;

    private static volatile boolean startupPreviewWarmupQueued;
    private static volatile boolean memoryBudgetLogged;
    private static final Map<String, Long> modelLastUsed = new ConcurrentHashMap<>();

    private static final java.security.SecureRandom SECURE_RANDOM = new java.security.SecureRandom();
    private static volatile ModelAssembly localModelContext;
    private static volatile Runnable pendingModelCallback;
    private static IResourceLocatable defaultTexture;
    private static volatile Connection serverConnection;

    private static volatile Map<String, ModelAssembly> modelAssemblyMap = Object2ReferenceMaps.emptyMap();
    private static volatile Map<String, ModelPackData> modelPackMap = new Object2ReferenceOpenHashMap<>();

    private static final ConcurrentLinkedQueue<Pair<ModelAssembly, String>> pendingModelQueue = new ConcurrentLinkedQueue<>();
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

        public byte[] fileBuffer;
        public int totalSize;
        public int bytesReceived;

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

    private record CachedModelFile(File file, boolean isAuth) {
    }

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


                onModelDataReceived(parsedBundle, "default", true, false);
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
        try {
            if (!data.hasRemaining() && data.position() > 0) {
                data.flip();
            }
            if (!data.hasRemaining()) return;

            byte[] packetBytes = new byte[data.remaining()];
            data.get(packetBytes);

            byte[] decrypted;
            if (syncStep == 1) {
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
        } catch (Exception e) {
            YesSteveModel.LOGGER.error("[YSM] Sync Error at step {}: {}", syncStep, e.getMessage());
            if (syncStep == 2) {
                YesSteveModel.LOGGER.warn("[YSM] Ignoring invalid model index packet. This usually means the server/proxy sent a corrupted or out-of-session YSM payload.");
                syncStep = 1;
                onSyncProgress(-1);
            } else {
                YesSteveModel.LOGGER.debug("[YSM] Sync error detail", e);
            }
        }
    }

    private static void handlePacket01(byte[] decryptedBuffer) throws Exception {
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
        long folderHash = buf.readVarLong();
        currentCacheFolderName = Long.toHexString(folderHash);

        serverKey = new byte[56];
        buf.getRawBuf().readBytes(serverKey);

        clientKey = new byte[56];
        buf.getRawBuf().readBytes(clientKey);

        cachedModelHashes.clear();
        serverModels.clear();
        serverModelsByHash.clear();
        deferCachedModelParsingUntilMillis = 0L;

        int unkSize = buf.readVarInt();
        onSyncProgress(unkSize);

        // Parse the model index synchronously (cheap, just reads the decrypted buffer), but defer the
        // expensive per-model disk verification to a background thread.
        List<ParsedModelEntry> parsedModels = new ArrayList<>(unkSize);
        Set<String> validServerModelIds = new HashSet<>();

        for (int i = 0; i < unkSize; i++) {
            long hash1 = buf.readVarLong();
            long hash2 = buf.readVarLong();
            cachedModelHashes.add(new ModelHash(hash1, hash2));

            String modelId = buf.readString();
            boolean isAuth = buf.readVarInt() == 1;// isAuth
            int isCustomSkinModel = buf.readVarInt();// is misc/2_steve misc/1_alex
            int version = buf.readVarInt(); // 对于文件夹未加密的模型，为65535

            ServerModelContext ctx = new ServerModelContext(hash1, hash2, modelId, isAuth, isCustomSkinModel, version);
            serverModels.put(ctx.uuid, ctx);
            serverModelsByHash.computeIfAbsent(ctx.uuid, key -> new CopyOnWriteArrayList<>()).add(ctx);
            validServerModelIds.add(modelId);

            parsedModels.add(new ParsedModelEntry(hash1, hash2, modelId, isAuth, isCustomSkinModel, version));
        }

        int unkSize2 = buf.readVarInt();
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
            int languageSize = buf.readVarInt();
            for (int j = 0; j < languageSize; j++) {
                String languageType = buf.readString();
                int translateKeySize = buf.readVarInt();
                Map<String, String> translationMap = new HashMap<>();
                for (int k = 0; k < translateKeySize; k++) {
                    translationMap.put(buf.readString(), buf.readString());
                }
                languageData.put(languageType, translationMap);
            }
            parsedPacks.add(new PendingModelPack(folderPath, folderName, folderDesc, iconBytes, imageFormat, textureWidth, textureHeight, languageData));
        }

        // Capture the keys for the background task (fields may be overwritten by a later sync).
        byte[] taskServerKey = serverKey;
        byte[] taskClientKey = clientKey;
        String taskFolderName = currentCacheFolderName;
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
            verifyModelIndexAndRequest(parsedModels, validServerModelIds, taskFolderName, taskClientKey, taskServerKey);
        });
    }

    private static void verifyModelIndexAndRequest(List<ParsedModelEntry> parsedModels, Set<String> validServerModelIds,
                                                   String folderName, byte[] taskClientKey, byte[] taskServerKey) {
        try {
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

                File cachedFile = findReusableCachedFile(cacheDir, reusableCacheMap.get(uuid), manifestCacheMap.get(uuid), ctx, taskClientKey, contentIndex);
                boolean isFileValid = YSMClientCache.verifyFileContentCached(cachedFile, entry.hash1(), entry.hash2());

                boolean alreadyInMemory = modelAssemblyMap != null && modelAssemblyMap.containsKey(entry.modelId());

                if (isFileValid) {
                    rememberCacheFile(uuid, cachedFile);
                    cachedModelFilesById.put(entry.modelId(), new CachedModelFile(cachedFile, entry.isAuth()));
                    if (alreadyInMemory) {
                        previousModelIds.add(entry.modelId());
                        updatedModelIds.add(entry.modelId());
                        isModelReadyList.add(entry.isAuth());
                    }
                } else {
                    if (requestedHashes.add(uuid)) {
                        YesSteveModel.LOGGER.debug("[YSM] Cache MISS or Invalid: {} -> Requesting...", uuid);
                        modelsToRequest.add(new ModelHash(entry.hash1(), entry.hash2()));
                    }
                }
            }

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
                    } else if (modelsToRequest.stream().anyMatch(h -> serverModels.containsKey(new UUID(h.hash1, h.hash2)) && serverModels.get(new UUID(h.hash1, h.hash2)).modelId.equals(loadedId))) {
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

            pendingModelsCount.set(modelsToRequest.size());
            if (!modelsToRequest.isEmpty()) {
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

                YsmCrypt.EncryptedPacket result = YsmCrypt.encrypt(outBuf.toArray(), key1, false);
                byte[] payload = result.data();
                Minecraft.getInstance().execute(() -> sendModelFile(ByteBuffer.wrap(payload)));
            }

            if (pendingModelsCount.get() == 0) {
                YesSteveModel.LOGGER.info("[YSM] All required models are available in local cache. Handshake complete; cached parsing is deferred.");
                onSyncComplete();
            }
        } catch (Exception e) {
            YesSteveModel.LOGGER.error("[YSM] Failed to verify model index off-thread: " + e.getMessage(), e);
        }
    }

    private static void handlePacket05(YSMByteBuf buf) throws Exception {
        buf.skipGarbageHeader();
        int type = buf.readVarInt();
        if (type != 5) return;

        long hash1 = buf.readVarLong();
        long hash2 = buf.readVarLong();
        UUID uuid = new UUID(hash1, hash2);

        ServerModelContext ctx = serverModels.get(uuid);
        if (ctx == null) {
            YesSteveModel.LOGGER.warn("[YSM] Received unexpected file chunk for model: " + uuid);
            return;
        }

        int totalSize = buf.readVarInt();
        int chunkOffset = buf.readVarInt();
        int chunkLength = buf.readVarInt();

        // 首次接收时初始化缓冲区
        if (ctx.fileBuffer == null) {
            ctx.fileBuffer = new byte[totalSize];
            ctx.totalSize = totalSize;
            ctx.bytesReceived = 0;
        }

        buf.getRawBuf().readBytes(ctx.fileBuffer, chunkOffset, chunkLength);
        ctx.bytesReceived += chunkLength;
        syncBytesReceived += chunkLength;
        if (isOysmServer) {
            long acked = syncBytesReceived;
            Minecraft.getInstance().execute(() -> NetworkHandler.sendToServer(
                    com.elfmcys.yesstevemodel.network.message.C2SModelSyncAckPacket.progress(acked)));
        }

        if (ctx.bytesReceived >= totalSize) {
            byte[] fileBuffer = ctx.fileBuffer;

            modelPhraseExecutor.submit(() -> {
                if (clientKey == null) return;
                try {
                    String folder = currentCacheFolderName != null ? currentCacheFolderName : "default_cache";
                    File cacheDir = ServerModelManager.CACHE_CLIENT.resolve(folder).toFile();
                    if (!cacheDir.exists()) cacheDir.mkdirs();

                    byte[] cachedFileData = YsmCrypt.transcodeServerDataToClientCache(fileBuffer, serverKey, clientKey, hash1, hash2);

                    String legitFileName = YSMClientCache.generateCacheFileName(hash1, hash2, clientKey);
                    File outFile = new File(cacheDir, legitFileName);

                    writeCacheFileAtomically(outFile.toPath(), cachedFileData);

                    YesSteveModel.LOGGER.info("[YSM] Downloaded & Cached: " + outFile.getAbsolutePath());
                    rememberCacheFile(uuid, outFile);
                    byte[] decompressed = YsmCrypt.read(cachedFileData, clientKey);

                    List<ServerModelContext> contexts = serverModelsByHash.getOrDefault(uuid, List.of(ctx));
                    for (ServerModelContext context : contexts) {
                        parseAndLoadModel(decompressed, context.modelId, context.isAuth);
                    }
                } catch (Exception e) {
                    YesSteveModel.LOGGER.error("[YSM] Failed to save/parse downloaded model: " + ctx.modelId, e);
                } finally {
                    paceBackgroundModelParsing();
                    if (pendingModelsCount.decrementAndGet() <= 0) {
                        YesSteveModel.LOGGER.info("[YSM] All missing models downloaded and loaded successfully!");
                        onSyncComplete();
                    }
                }
            });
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


    private static void parseAndLoadModel(byte[] decompressed, String modelId, boolean isAuth) {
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

                // 组装到客户端模型
                ClientModelInfo parsedBundle = YSMClientMapper.buildParsedBundle(rawModel, modelId);
                onModelDataReceived(parsedBundle, modelId, false, isAuth);
            }
        } catch (Exception e) {
            YesSteveModel.LOGGER.error("[YSM] Failed to parse and load model: " + modelId, e);
        }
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

        modelPhraseExecutor.getQueue().clear();

        currentCacheFolderName = null;
        pendingModelsCount.set(0);
        cachedModelHashes.clear();

        serverModels.clear();
        serverModelsByHash.clear();
        cachedModelFilesById.clear();
        loadingCachedModels.clear();
        pendingCachedModelCallbacks.clear();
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
        if (StringUtils.isBlank(modelId) || modelAssemblyMap.containsKey(modelId)) {
            if (afterLoaded != null) {
                Minecraft.getInstance().execute(afterLoaded);
            }
            return;
        }
        CachedModelFile cached = cachedModelFilesById.get(modelId);
        byte[] key = clientKey;
        if (cached == null || key == null) {
            return;
        }
        if (afterLoaded != null) {
            pendingCachedModelCallbacks.computeIfAbsent(modelId, ignored -> new CopyOnWriteArrayList<>()).add(afterLoaded);
        }
        if (!loadingCachedModels.add(modelId)) {
            return;
        }
        // Models needed to render a visible player/entity go on the priority executor with no
        // throttling; warmup/full-catalog parsing stays on the paced background executor.
        ExecutorService executor = previewPriority ? modelPhraseExecutor : priorityModelExecutor;
        executor.submit(() -> {
            try {
                byte[] fileBytes = Files.readAllBytes(cached.file().toPath());
                byte[] decompressed = YsmCrypt.read(fileBytes, key);
                parseAndLoadModel(decompressed, modelId, cached.isAuth());
                CopyOnWriteArrayList<Runnable> callbacks = pendingCachedModelCallbacks.remove(modelId);
                if (callbacks != null && !callbacks.isEmpty()) {
                    Minecraft.getInstance().execute(() -> callbacks.forEach(Runnable::run));
                }
            } catch (Exception e) {
                YesSteveModel.LOGGER.error("[YSM] Failed to parse on-demand cached model: " + modelId, e);
                CopyOnWriteArrayList<Runnable> callbacks = pendingCachedModelCallbacks.remove(modelId);
                if (callbacks != null && !callbacks.isEmpty()) {
                    Minecraft.getInstance().execute(() -> callbacks.forEach(Runnable::run));
                }
            } finally {
                loadingCachedModels.remove(modelId);
                if (previewPriority) {
                    paceBackgroundModelParsing();
                }
            }
        });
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
        isOysmServer = false;
        allowUpload = false;
        com.elfmcys.yesstevemodel.client.upload.ModelReviewState.reset();
        processServerData(null);
        NetworkHandler.resetClientHandshake();
        Minecraft.getInstance().execute(() -> {
            syncState.setState(SyncState.WAITING);
        });
    }

    public static void requestServerModelResync() {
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
        if (Minecraft.getInstance().player != null) {
            try {
                NetworkHandler.sendToServer(new C2SModelSyncPayload(byteBuffer));
                return;
            } catch (Exception e) {
                YesSteveModel.LOGGER.error("[YSM] Failed to send model sync payload", e);
                return;
            }
        }
        Connection connection = serverConnection;
        if (!connection.isConnected()) {
            return;
        }
        try {
            connection.send(NetworkHandler.toServerboundPacket(new C2SModelSyncPayload(byteBuffer)));
        } catch (Exception e2) {
            YesSteveModel.LOGGER.error("[YSM] Failed to send model sync payload", e2);
        }
    }

    public static void startSync(Connection connection, ByteBuffer byteBuffer) {
        serverConnection = connection;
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

    private static void onModelDataReceived(@Nullable ClientModelInfo parsedBundle, String modelId, boolean isPrimary, boolean isAuth) throws Exception {
        if (isPrimary) {
            pendingModelCallback = () -> {
                processModelData(parsedBundle, modelId, true, false);
            };
        } else {
            runPendingModelCallback();
            processModelData(parsedBundle, modelId, false, isAuth);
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

    public static void processModelData(@Nullable ClientModelInfo parsedBundle, String modelId, boolean isPrimary, boolean isAuth) {
        if (parsedBundle != null) {
            try {
                ModelAssembly runtimeModel = ModelAssemblyFactory.buildAssembly(parsedBundle, isPrimary, isAuth);
                pendingModelQueue.add(Pair.of(runtimeModel, modelId));
                if (isPrimary) {
                    localModelContext = runtimeModel;

                    Minecraft.getInstance().execute(() -> {
                        defaultTexture = UploadManager.getOrCreateLocatable(runtimeModel.getAnimationBundle().getTextures().getValueAt(0), true);
                    });
                    return;
                }
            } catch (Exception e) {
                if (isPrimary) throw e;
                YesSteveModel.LOGGER.error(
                        new StringFormattedMessage("Failed to process {}", modelId), e);
                return;
            }
        }
        Minecraft.getInstance().execute(() -> {
            if (syncState.currentState == SyncState.SYNCING) {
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

    private static void onSyncComplete() {
        syncStep = 1;
        serverModels.clear();
        serverModelsByHash.clear();
        cachedModelHashes.clear();

        Minecraft.getInstance().execute(() -> {
            syncState.setState(SyncState.IDLE);
            syncLocalPlayerModelSelection();
            requestStartupPreviewWarmup();
            forEachGuiWidget(IGuiWidget::onSyncComplete);
        });
    }

    private static void syncLocalPlayerModelSelection() {
        if (!NetworkHandler.isClientConnected() || Minecraft.getInstance().player == null) {
            return;
        }
        PlayerCapability.get(Minecraft.getInstance().player).ifPresent(cap -> {
            if (cap.isModelActive()) {
                NetworkHandler.sendToServer(new C2SRequestSwitchModelPacket(cap.getModelId(), cap.getCurrentTextureName()));
            }
        });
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
        boolean hasPending = !pendingModelQueue.isEmpty();
        int cap = RenderSystem.isOnRenderThread() ? resolveResidentCap() : Integer.MAX_VALUE;
        boolean overCap = modelAssemblyMap.size() > cap;
        if (!hasPending && !overCap) {
            return;
        }

        Object2ReferenceOpenHashMap<String, ModelAssembly> object2ReferenceOpenHashMap = new Object2ReferenceOpenHashMap<>(modelAssemblyMap);
        if (hasPending) {
            int merged = 0;
            while (merged < 4) {
                Pair<ModelAssembly, String> pairPoll = pendingModelQueue.poll();
                if (pairPoll == null) {
                    break;
                }
                object2ReferenceOpenHashMap.put(pairPoll.getRight(), pairPoll.getLeft());
                modelLastUsed.put(pairPoll.getRight(), System.nanoTime());
                merged++;
            }
        }
        if (overCap) {
            evictOverCap(object2ReferenceOpenHashMap, cap);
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

    private static void evictOverCap(Object2ReferenceOpenHashMap<String, ModelAssembly> map, int cap) {
        int overflow = map.size() - cap;
        if (overflow <= 0) {
            return;
        }
        Set<String> pinned = pinnedModelIds();
        List<String> candidates = new ArrayList<>();
        for (String id : map.keySet()) {
            if (!pinned.contains(id)) {
                candidates.add(id);
            }
        }
        candidates.sort(Comparator.comparingLong(id -> modelLastUsed.getOrDefault(id, 0L)));
        for (String id : candidates) {
            if (overflow <= 0) {
                break;
            }
            ModelAssembly removed = map.remove(id);
            modelLastUsed.remove(id);
            releaseAssembly(removed);
            overflow--;
        }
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
        if (minecraft != null && rip.ysm.compat.mc.McClient.screen(minecraft) instanceof PlayerModelScreen screen) {
            screen.collectPreviewModelIds(pinned);
        }
        return pinned;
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
                com.elfmcys.yesstevemodel.audio.AudioStreamCache.discard(entry.getValue());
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
                        callback.accept(new ExportResult(false, Component.literal("未连接到服务器或尚未完成握手同步，无法获取客户端解密密钥。"), "", "", 0));
                    }
                    return;
                }

                String folder = currentCacheFolderName != null ? currentCacheFolderName : "default_cache";
                File cacheDir = ServerModelManager.CACHE_CLIENT.resolve(folder).toFile();

                if (!cacheDir.exists() || !cacheDir.isDirectory()) {
                    if (callback != null) {
                        callback.accept(new ExportResult(false, Component.literal("尚未生成任何缓存或缓存文件夹不存在: " + folder), "", "", 0));
                    }
                    return;
                }

                File[] files = cacheDir.listFiles();
                if (files == null || files.length == 0) {
                    if (callback != null) {
                        callback.accept(new ExportResult(false, Component.literal("缓存文件夹中没有任何模型可供导出。"), "", "", 0));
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
                        callback.accept(new ExportResult(false, Component.literal("导出完成，但没有成功导出任何模型。可能是缓存已损坏。"), "", "", 0));
                    }
                }
            } catch (Exception e) {
                YesSteveModel.LOGGER.error("[YSM] Error during batch export", e);
                if (callback != null) {
                    callback.accept(new ExportResult(false, Component.literal("批量导出过程发生严重错误: " + e.getMessage()), "", "", 0));
                }
            }
        });
    }
}
