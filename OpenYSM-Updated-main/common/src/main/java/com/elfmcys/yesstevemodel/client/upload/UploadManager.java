package com.elfmcys.yesstevemodel.client.upload;

import com.elfmcys.yesstevemodel.ResourceCleanupHelper;
import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.texture.ITextureMap;
import com.elfmcys.yesstevemodel.client.texture.OuterFileTexture;
import com.google.common.collect.Queues;
import com.mojang.blaze3d.systems.RenderSystem;
import it.unimi.dsi.fastutil.Pair;
import it.unimi.dsi.fastutil.objects.ReferenceIntMutablePair;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.apache.commons.lang3.time.StopWatch;

import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public class UploadManager {

    private static final int UPLOAD_TIME_LIMIT_MS = 20;

    /** Decoded pictures lie in native memory until they are uploaded, up to 16 MB for 2048 x 2048. */
    private static final int MAX_DECODING = 2;

    private static final Executor decoder = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "YSM-Picture-Thread");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });

    private static long textureCounter = 0;

    private static final IdentityHashMap<AbstractTexture, WeakReference<TextureLocatable>> textureCache = new IdentityHashMap<>();

    private static final Queue<Pair<TextureLocatable, AbstractTexture>> pendingUploads = Queues.newArrayDeque();

    private static final ConcurrentHashMap<AbstractTexture, ReferenceIntMutablePair<Identifier>> expiredTextures = new ConcurrentHashMap<>();

    private static final Queue<Release> pendingReleases = Queues.newArrayDeque();

    private record Release(Identifier identifier, AbstractTexture texture) {
    }

    public static IResourceLocatable getOrCreateLocatable(AbstractTexture texture, boolean register) {
        return getOrCreateLocatableWithSize(texture, register, 200);
    }

    public static IResourceLocatable getOrCreateLocatableWithSize(AbstractTexture texture, boolean register, int sizeHint) {
        RenderSystem.assertOnRenderThread();
        WeakReference<TextureLocatable> weakReference = textureCache.get(texture);
        if (weakReference != null) {
            TextureLocatable locatable = weakReference.get();
            if (locatable != null) {
                if (register && !locatable.registered) {
                    registerTexture(texture, locatable);
                }
                return locatable;
            }
            textureCache.remove(texture);
        }
        ReferenceIntMutablePair<Identifier> removed = expiredTextures.remove(texture);
        TextureLocatable locatable;
        if (removed != null) {
            locatable = new TextureLocatable(removed.first(), sizeHint);
        } else {
            locatable = new TextureLocatable(sizeHint);
        }
        if (texture instanceof ITextureMap) {
            for (AbstractTexture suffixTexture : ((ITextureMap) texture).getSuffixTextures().values()) {
                if (locatable.suffixTextures == null)
                    locatable.suffixTextures = new ArrayList<>(2);

                locatable.suffixTextures.add(getOrCreateLocatableWithSize(suffixTexture, register, sizeHint));
            }
        }
        textureCache.put(texture, new WeakReference<>(locatable));
        if (register) {
            registerTexture(texture, locatable);
        } else {
            pendingUploads.add(Pair.of(locatable, texture));
        }
        return locatable;
    }

    public static void removeTexture(AbstractTexture abstractTexture) {
        RenderSystem.assertOnRenderThread();
        WeakReference<TextureLocatable> reference = textureCache.remove(abstractTexture);
        TextureLocatable locatable = reference == null ? null : reference.get();
        if (locatable != null && locatable.registered) {
            pendingReleases.add(new Release(locatable.identifier, abstractTexture));
        }
    }

    public static void processPendingUploads() {
        RenderSystem.assertOnRenderThread();
        if (!expiredTextures.isEmpty()) {
            Iterator<Map.Entry<AbstractTexture, ReferenceIntMutablePair<Identifier>>> it = expiredTextures.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<AbstractTexture, ReferenceIntMutablePair<Identifier>> next = it.next();
                int iSecondInt = next.getValue().secondInt();
                if (iSecondInt <= 0) {
                    pendingReleases.add(new Release(next.getValue().first(), next.getKey()));
                    it.remove();
                } else {
                    next.getValue().second(iSecondInt - 1);
                }
            }
        }
        StopWatch stopWatchCreateStarted = StopWatch.createStarted();
        do {
            Pair<TextureLocatable, AbstractTexture> pairPoll = pollDecoded();
            if (pairPoll != null) {
                registerTexture(pairPoll.right(), pairPoll.left());
            } else {
                TextureManager textureManager = Minecraft.getInstance().getTextureManager();
                do {
                    Release release = pendingReleases.poll();
                    if (release != null) {
                        textureManager.release(release.identifier());
                        reloadIfShown(release.texture());
                    } else {
                        return;
                    }
                } while (stopWatchCreateStarted.getTime() < UPLOAD_TIME_LIMIT_MS);
                return;
            }
        } while (stopWatchCreateStarted.getTime() < UPLOAD_TIME_LIMIT_MS);
    }

    /** The next one that the card can have at once. Those in front of it are decoded on another thread meanwhile. */
    private static Pair<TextureLocatable, AbstractTexture> pollDecoded() {
        int decoding = 0;
        for (Iterator<Pair<TextureLocatable, AbstractTexture>> it = pendingUploads.iterator(); it.hasNext() && decoding < MAX_DECODING; ) {
            Pair<TextureLocatable, AbstractTexture> next = it.next();
            if (next.left().registered) { // by somebody who did not want to wait; a picture decoded for it now would never be closed
                it.remove();
            } else if (next.right() instanceof OuterFileTexture outer && !outer.isDecoded()) {
                outer.decodeAhead(decoder);
                decoding++;
            } else {
                it.remove();
                return next;
            }
        }
        return null;
    }

    /** Releasing a name closes the texture; meanwhile it may have come back into use under a new one. */
    private static void reloadIfShown(AbstractTexture texture) {
        WeakReference<TextureLocatable> reference = textureCache.get(texture);
        TextureLocatable locatable = reference == null ? null : reference.get();
        if (locatable != null && locatable.registered && texture instanceof OuterFileTexture outer) {
            outer.load();
        }
    }

    private static void registerTexture(AbstractTexture texture, TextureLocatable locatable) {
        if (!locatable.registered) {
            Minecraft.getInstance().getTextureManager().register(locatable.identifier, texture);

            if (texture instanceof OuterFileTexture oft) {
                oft.load();
            }

            ResourceCleanupHelper.registerBiCleanup(locatable, locatable.identifier, locatable.resolution, (id, num) -> {
                expiredTextures.put(texture, ReferenceIntMutablePair.of(id, num));
            });
            locatable.markRegistered();
        }
    }

    private static class TextureLocatable implements IResourceLocatable {

        private final Identifier identifier;

        private final int resolution;

        private List<IResourceLocatable> suffixTextures;

        private volatile boolean registered;

        public TextureLocatable(Identifier identifier, int resolution) {
            this.identifier = identifier;
            this.resolution = resolution;
        }

        TextureLocatable(int resolution) {
            this.identifier = Identifier.fromNamespaceAndPath(YesSteveModel.MOD_ID, "textures/" + ++textureCounter);
            this.resolution = resolution;
            this.registered = false;
        }

        @Override
        public Optional<Identifier> getResourceLocation() {
            return this.registered ? Optional.of(this.identifier) : Optional.empty();
        }

        public void markRegistered() {
            this.registered = true;
        }
    }
}