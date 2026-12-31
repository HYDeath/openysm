package com.elfmcys.yesstevemodel.audio;

import com.elfmcys.yesstevemodel.client.model.ModelAssembly;
import com.mojang.blaze3d.systems.RenderSystem;
import it.unimi.dsi.fastutil.ints.IntArrayList;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

public class AudioStreamCache {

    private static final int MAX_AUTO_CACHE_SECONDS = 30;

    /** What a file may claim as its rate; more is no sound that anybody can play. */
    private static final int MAX_SAMPLE_RATE = 192_000;

    /** Holds neither the model nor its sounds: the sounds live as long as somebody who wears the model has the provider. */
    private static final Map<ModelAssembly, WeakReference<CachedAudioStreamProvider>> providerCache = new WeakHashMap<>();

    public static IAudioStreamProvider getOrCreateProvider(ModelAssembly renderContext) {
        CachedAudioStreamProvider existingProvider;
        RenderSystem.assertOnRenderThread();
        WeakReference<CachedAudioStreamProvider> weakReference = providerCache.get(renderContext);
        if (weakReference != null && (existingProvider = weakReference.get()) != null) {
            return existingProvider;
        }
        CachedAudioStreamProvider newProvider = new CachedAudioStreamProvider();
        providerCache.put(renderContext, new WeakReference<>(newProvider));
        return newProvider;
    }

    public static class CachedAudioStreamProvider implements IAudioStreamProvider {

        private final ConcurrentHashMap<AudioTrackData, CachedAudioEntry> cachedEntries = new ConcurrentHashMap<>();

        /** Sounds that a stream is collecting right now. */
        private final ConcurrentHashMap<AudioTrackData, AudioCacheBuilder> pendingTracks = new ConcurrentHashMap<>();

        CachedAudioStreamProvider() {
        }

        public void cacheAudioData(AudioTrackData trackData, ByteBuffer byteBuffer, AudioFormat format, IntArrayList intArrayList) {
            this.cachedEntries.put(trackData, new CachedAudioEntry(byteBuffer, format, intArrayList));
        }

        /** True when this builder is the one that collects the sound. */
        boolean claim(AudioTrackData trackData, AudioCacheBuilder builder) {
            AudioCacheBuilder other = this.pendingTracks.putIfAbsent(trackData, builder);
            return other == null || other == builder;
        }

        void unclaim(AudioTrackData trackData, AudioCacheBuilder builder) {
            this.pendingTracks.remove(trackData, builder);
        }

        @Override
        public IAudioStreamSupport createAudioStream(AudioTrackData trackData) throws UnsupportedAudioFileException, IOException {
            CachedAudioEntry audioEntry = this.cachedEntries.get(trackData);
            if (audioEntry != null) {
                return new SeekableAudioStream(audioEntry.audioData.duplicate(), audioEntry.seekPositions, audioEntry.audioFormat);
            }
            int rate = trackData.getSampleRate();
            if (rate <= 0 || rate > MAX_SAMPLE_RATE) {
                throw new UnsupportedAudioFileException("Sample rate " + rate);
            }
            long duration = trackData.getDuration();
            AudioCacheBuilder cacheBuilder = null;
            if (duration > 0 && duration / rate <= MAX_AUTO_CACHE_SECONDS && !this.pendingTracks.containsKey(trackData)) {
                cacheBuilder = new AudioCacheBuilder(this, trackData);
            }
            return switch (trackData.getCodec()) {
                case VORBIS -> new OggVorbisAudioStream(trackData.getData(), cacheBuilder);
                case OPUS -> new OggOpusAudioStream(trackData.getData(), cacheBuilder);
                default -> throw new UnsupportedAudioFileException();
            };
        }

        private record CachedAudioEntry(ByteBuffer audioData, AudioFormat audioFormat, IntArrayList seekPositions) {
        }
    }
}
