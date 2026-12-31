package com.elfmcys.yesstevemodel.audio;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import org.lwjgl.BufferUtils;

import javax.sound.sampled.AudioFormat;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Collects what one stream decodes, so that the next play need not decode again. The memory grows with what was
 * really decoded (never with the length that the file claims) and is ordinary heap: a stream that is stopped early,
 * or that nobody ever closes, holds nothing back.
 */
public class AudioCacheBuilder {

    private static final int FIRST_SIZE = 1 << 16;

    private final AudioStreamCache.CachedAudioStreamProvider cacheProvider;

    private final AudioTrackData trackData;

    private final int limit;

    private final IntArrayList chunkSizes = new IntArrayList(5);

    private byte[] audio = {};

    private int size;

    private boolean isClosed = false;

    public AudioCacheBuilder(AudioStreamCache.CachedAudioStreamProvider cacheProvider, AudioTrackData trackData) {
        this.cacheProvider = cacheProvider;
        this.trackData = trackData;
        this.limit = Math.toIntExact(Math.max(0L, trackData.getDuration()) * 2L);
    }

    public synchronized void appendAudio(ByteBuffer byteBuffer) {
        if (this.isClosed || this.size >= this.limit) {
            return;
        }
        if (!this.cacheProvider.claim(this.trackData, this)) {
            this.isClosed = true; // another stream collects this sound; what comes from here on would be a sound without its beginning
            return;
        }
        int length = Math.min(this.limit - this.size, byteBuffer.remaining());
        if (this.size + length > this.audio.length) {
            this.audio = Arrays.copyOf(this.audio, (int) Math.min(this.limit, Math.max(this.size + length, Math.max(FIRST_SIZE, this.audio.length * 2L))));
        }
        byteBuffer.get(this.audio, this.size, length);
        this.size += length;
        this.chunkSizes.add(length);
    }

    /** The sound was decoded to its end. */
    public synchronized void flushToCache(AudioFormat format) {
        if (this.isClosed) {
            return;
        }
        if (this.size > 0) {
            ByteBuffer byteBuffer = BufferUtils.createByteBuffer(this.size);
            byteBuffer.duplicate().put(this.audio, 0, this.size);
            this.cacheProvider.cacheAudioData(this.trackData, byteBuffer, format, this.chunkSizes);
        }
        discard();
    }

    /** The sound was stopped, or its end has been handed over. */
    public synchronized void discard() {
        this.isClosed = true;
        this.audio = new byte[0];
        this.cacheProvider.unclaim(this.trackData, this);
    }
}
