package rip.ysm.zstd;

import org.junit.jupiter.api.Test;
import rip.ysm.algorithms.YsmZstd;
import rip.ysm.legacy.DeflateUtil;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** C9: sizes that a file only claims, and streams that end in the middle. */
class UnpackLimitTest {

    /** A frame head and nothing else, one segment, with the size in four bytes. */
    private static byte[] claims(int size) {
        byte[] frame = new byte[16];
        ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).putInt(0xFD2FB528).put((byte) 0xA0).putInt(size);
        return frame;
    }

    private static long allocated(Runnable what) {
        var threads = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long before = threads.getCurrentThreadAllocatedBytes();
        what.run();
        return threads.getCurrentThreadAllocatedBytes() - before;
    }

    @Test
    void whatIsPackedComesBack() throws Exception {
        byte[] data = new byte[3_000_000];
        for (int i = 0; i < data.length; i++) data[i] = (byte) (i % 97 * (i % 7));
        assertArrayEquals(data, YsmZstd.decompress(YsmZstd.compress(data)));
        assertArrayEquals(new byte[5_000_000], YsmZstd.decompress(YsmZstd.compress(new byte[5_000_000])));
        assertArrayEquals(new byte[0], YsmZstd.decompress(YsmZstd.compress(new byte[0])));
    }

    @Test
    void aSizeWithoutTheBytesForItReservesNothing() {
        for (int size : new int[]{Integer.MAX_VALUE, 200_000_000, -1}) {
            long bytes = allocated(() -> {
                Throwable error = assertThrows(Throwable.class, () -> ZstdUtil.decompress(claims(size)));
                assertInstanceOf(Exception.class, error);
            });
            assertTrue(bytes < 8_000_000, size + " reserved " + bytes);
        }
    }

    @Test
    void moreThanTheLimitIsRefused() throws Exception {
        byte[] bomb = ZstdUtil.compress(new byte[ZstdUtil.MAX_UNPACKED + 1], 3);
        assertTrue(bomb.length < 1 << 20);
        assertInstanceOf(Exception.class, assertThrows(Throwable.class, () -> ZstdUtil.decompress(bomb)));

        ByteArrayOutputStream out = new ByteArrayOutputStream(); // the same without a size in its head
        try (ZstdOutputStream zstd = new ZstdOutputStream(out)) {
            byte[] part = new byte[1 << 20];
            for (int i = 0; i <= ZstdUtil.MAX_UNPACKED >> 20; i++) zstd.write(part);
        }
        byte[] open = out.toByteArray();
        open[4] &= (byte) 0xFB; // the files of this mod carry no checksum
        assertTrue(open.length < 1 << 20);
        Throwable error = assertThrows(Throwable.class, () -> ZstdUtil.decompress(open));
        assertTrue(error.getMessage().contains("more than"), error.toString());
    }

    @Test
    void aCutOffOldFileEnds() throws Exception {
        byte[] data = new byte[5000];
        new Random(1).nextBytes(data);
        byte[] packed = DeflateUtil.compressBytes(data);
        assertArrayEquals(data, DeflateUtil.decompressBytes(packed));
        for (int length : new int[]{1, 2, packed.length / 2, packed.length - 1}) {
            assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThrows(java.util.zip.DataFormatException.class,
                    () -> DeflateUtil.decompressBytes(Arrays.copyOf(packed, length))));
        }
    }

    @Test
    void anOldFileThatWantsADictionaryEnds() throws Exception {
        java.util.zip.Deflater deflater = new java.util.zip.Deflater();
        deflater.setDictionary("some words".getBytes());
        deflater.setInput("some words and more".getBytes());
        deflater.finish();
        byte[] packed = Arrays.copyOf(new byte[200], 200);
        int length = deflater.deflate(packed);
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThrows(java.util.zip.DataFormatException.class,
                () -> DeflateUtil.decompressBytes(Arrays.copyOf(packed, length))));
    }

    @Test
    void anOldFileOverTheLimitIsRefused() {
        byte[] packed = DeflateUtil.compressBytes(new byte[ZstdUtil.MAX_UNPACKED + 1]);
        assertInstanceOf(java.util.zip.DataFormatException.class, assertThrows(Throwable.class, () -> DeflateUtil.decompressBytes(packed)));
    }
}
