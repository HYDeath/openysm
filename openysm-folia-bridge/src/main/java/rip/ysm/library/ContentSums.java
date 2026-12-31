package rip.ysm.library;

import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * The end of the model list for clients: the SHA-256 of what is really in each model, so that a client notices a file which another
 * server has put into its cache. It comes after the 0 that ends the list; clients before 2026-12-29 do not read on there.
 */
public final class ContentSums {

    private static final byte[] MARKER = {0x59, 0x53, 0x4D, 0x48}; // YSMH
    private static final int VERSION = 1;
    private static final int LENGTH = 32;
    /** A plugin message to a client holds 1 MiB; the encryption and the head of the packet need some of it. */
    static final int MAX_LIST = (1 << 20) - 4096;

    private ContentSums() {
    }

    /** {@code sums} in the order of the list; null for a model whose content is not known. False: left out, there is no room for it. */
    public static boolean append(ByteArrayOutputStream list, List<byte[]> sums) {
        if (list.size() + MARKER.length + 6L + (long) sums.size() * LENGTH > MAX_LIST) {
            return false;
        }
        list.writeBytes(MARKER);
        list.write(VERSION);
        int count = sums.size();
        for (; (count & ~127) != 0; count >>>= 7) {
            list.write(count & 127 | 128);
        }
        list.write(count);
        for (byte[] sum : sums) {
            list.writeBytes(sum != null && sum.length == LENGTH ? sum : new byte[LENGTH]);
        }
        return true;
    }
}
