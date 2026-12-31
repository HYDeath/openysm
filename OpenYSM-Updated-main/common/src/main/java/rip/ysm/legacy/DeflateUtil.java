package rip.ysm.legacy;

import rip.ysm.zstd.ZstdUtil;

import java.io.ByteArrayOutputStream;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

public final class DeflateUtil {
    public static byte[] compressBytes(final byte[] input) {
        if (input.length == 0) {
            return new byte[]{};
        }
        final ByteArrayOutputStream stream = new ByteArrayOutputStream();
        final byte[] buf = new byte[1024];
        final Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        deflater.setInput(input);
        deflater.finish();
        while (!deflater.finished()) {
            final int compressedDataLength = deflater.deflate(buf);
            stream.write(buf, 0, compressedDataLength);
        }
        deflater.end();
        return stream.toByteArray();
    }

    public static byte[] decompressBytes(final byte[] input) throws DataFormatException {
        if (input.length == 0) {
            return new byte[]{};
        }
        final ByteArrayOutputStream stream = new ByteArrayOutputStream();
        final byte[] buf = new byte[1024];
        final Inflater inflater = new Inflater();
        try {
            inflater.setInput(input, 0, input.length);
            while (!inflater.finished()) {
                final int resultLength = inflater.inflate(buf);
                if (resultLength == 0 && !inflater.finished()) {
                    throw new DataFormatException(inflater.needsDictionary() ? "a dictionary is needed" : "the data end too early");
                }
                if (stream.size() + (long) resultLength > ZstdUtil.MAX_UNPACKED) {
                    throw new DataFormatException(input.length + " bytes unpack to more than " + ZstdUtil.MAX_UNPACKED);
                }
                stream.write(buf, 0, resultLength);
            }
        } finally {
            inflater.end();
        }
        return stream.toByteArray();
    }
}