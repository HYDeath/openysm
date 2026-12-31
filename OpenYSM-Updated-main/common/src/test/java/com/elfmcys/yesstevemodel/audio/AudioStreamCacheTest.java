package com.elfmcys.yesstevemodel.audio;

import org.gagravarr.ogg.OggFile;
import org.gagravarr.opus.OpusAudioData;
import org.gagravarr.opus.OpusFile;
import org.gagravarr.opus.OpusInfo;
import org.gagravarr.opus.OpusTags;
import org.junit.jupiter.api.Test;

import io.netty.buffer.PooledByteBufAllocator;

import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.*;

/** C1 of the orders of 2026-12-29: sounds that are stopped early, and files that lie about their length. */
class AudioStreamCacheTest {

    private static long used() {
        var metric = PooledByteBufAllocator.DEFAULT.metric();
        long bytes = 0;
        for (var arena : metric.directArenas()) bytes += arena.numActiveBytes();
        for (var arena : metric.heapArenas()) bytes += arena.numActiveBytes();
        return bytes;
    }

    /** Silence: every packet is one frame of 20 ms. */
    static byte[] opus(int packets) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        OpusInfo info = new OpusInfo();
        info.setNumChannels(1);
        info.setSampleRate(48000);
        OpusFile file = new OpusFile(out, info, new OpusTags());
        for (int i = 0; i < packets; i++) {
            OpusAudioData data = new OpusAudioData(new byte[]{(byte) 0xF8, (byte) 0xFF, (byte) 0xFE});
            data.setGranulePosition((i + 1) * 960L);
            file.writeAudioData(data);
        }
        file.close();
        return out.toByteArray();
    }

    private static AudioTrackData track(byte[] file, int rate, long samples) {
        return new AudioTrackData(ByteBuffer.allocateDirect(file.length).put(file).flip(), AudioCodec.OPUS.ordinal(), rate, samples);
    }

    @Test
    void soundsThatAreStoppedEarlyGiveTheirMemoryBack() throws Exception {
        var provider = new AudioStreamCache.CachedAudioStreamProvider();
        AudioTrackData track = track(opus(1250), 48000, 48000 * 25L);
        long before = used();
        for (int i = 0; i < 40; i++) {
            var stream = provider.createAudioStream(track);
            assertTrue(stream.read(9600).hasRemaining());
            stream.close();
        }
        assertTrue(used() - before < 1 << 20, "still held: " + (used() - before));
    }

    @Test
    void soundsThatNobodyClosesDoNotHoldPooledMemory() throws Exception {
        var provider = new AudioStreamCache.CachedAudioStreamProvider();
        AudioTrackData track = track(opus(1250), 48000, 48000 * 25L);
        long before = used();
        for (int i = 0; i < 20; i++) provider.createAudioStream(track);
        assertTrue(used() - before < 1 << 20, "still held: " + (used() - before));
    }

    @Test
    void aSoundPlayedToItsEndIsKeptAndPlaysTheSameAgain() throws Exception {
        var provider = new AudioStreamCache.CachedAudioStreamProvider();
        AudioTrackData track = track(opus(100), 48000, 96000);
        var first = provider.createAudioStream(track);
        assertInstanceOf(OggOpusAudioStream.class, first);
        int bytes = drain(first);
        var again = provider.createAudioStream(track);
        assertInstanceOf(SeekableAudioStream.class, again);
        assertEquals(48000f, again.getFormat().getSampleRate());
        assertEquals(bytes, drain(again));
        assertEquals(96000 * 2, bytes);
    }

    @Test
    void afterAStopTheNextFullPlayIsKept() throws Exception {
        var provider = new AudioStreamCache.CachedAudioStreamProvider();
        AudioTrackData track = track(opus(100), 48000, 96000);
        var stopped = provider.createAudioStream(track);
        stopped.read(9600);
        stopped.close();
        drain(provider.createAudioStream(track));
        assertInstanceOf(SeekableAudioStream.class, provider.createAudioStream(track));
    }

    @Test
    void whileOnePlaysASecondOneDoesNotCollectTheSameSound() throws Exception {
        var provider = new AudioStreamCache.CachedAudioStreamProvider();
        AudioTrackData track = track(opus(100), 48000, 96000);
        var first = provider.createAudioStream(track);
        var second = provider.createAudioStream(track);
        first.read(9600);
        second.read(9600);
        second.close();
        drain(first);
        assertInstanceOf(SeekableAudioStream.class, provider.createAudioStream(track));
    }

    @Test
    void whoCameSecondDoesNotKeepTheEndForTheWhole() throws Exception {
        var provider = new AudioStreamCache.CachedAudioStreamProvider();
        AudioTrackData track = track(opus(100), 48000, 96000);
        var first = provider.createAudioStream(track);
        var second = provider.createAudioStream(track); // two players start the same sound in one tick
        first.read(9600);
        for (int i = 0; i < 5; i++) second.read(9600);
        first.close(); // stopped, and the second one goes on to the end
        drain(second);
        assertEquals(96000 * 2, drain(provider.createAudioStream(track)));
        assertEquals(96000 * 2, drain(provider.createAudioStream(track)));
    }

    @Test
    void theLengthThatAFileClaimsReservesNothing() throws Exception {
        var provider = new AudioStreamCache.CachedAudioStreamProvider();
        long before = used();
        assertThrows(UnsupportedAudioFileException.class, () -> provider.createAudioStream(track(opus(10), 48_000_000, 500_000_000L)));
        var stream = provider.createAudioStream(track(opus(10), 192_000, 192_000 * 30L));
        stream.read(9600);
        assertTrue(used() - before < 1 << 20);
        stream.close();
    }

    @Test
    void aRateOfZeroIsNoSound() throws Exception {
        var provider = new AudioStreamCache.CachedAudioStreamProvider();
        assertThrows(UnsupportedAudioFileException.class, () -> provider.createAudioStream(track(opus(10), 0, 5)));
    }

    @Test
    void aFileThatIsNoSoundLeavesNothingBehind() {
        var provider = new AudioStreamCache.CachedAudioStreamProvider();
        long before = used();
        for (int i = 0; i < 40; i++) {
            assertThrows(UnsupportedAudioFileException.class, () -> provider.createAudioStream(track(new byte[64], 48000, 48000)));
        }
        assertTrue(used() - before < 1 << 20);
    }

    @Test
    void aLoopClosesTheStreamOfEveryRound() throws Exception {
        var provider = new AudioStreamCache.CachedAudioStreamProvider();
        AudioTrackData track = track(opus(2000), 48000, 48000 * 40L); // too long to be kept: every round opens the file again
        long before = used();
        var loop = new AudioStreamWrapper(() -> provider.createAudioStream(track));
        for (int i = 0; i < 40 * 20; i++) assertTrue(loop.read(96000 * 2).hasRemaining());
        loop.close();
        assertTrue(used() - before < 1 << 20, "still held: " + (used() - before));
    }

    private static int drain(IAudioStreamSupport stream) throws Exception {
        int bytes = 0, part;
        while ((part = stream.read(9600).remaining()) > 0) bytes += part;
        stream.close();
        return bytes;
    }
}
