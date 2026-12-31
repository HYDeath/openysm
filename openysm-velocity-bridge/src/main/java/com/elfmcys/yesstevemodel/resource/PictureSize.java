package com.elfmcys.yesstevemodel.resource;

import com.elfmcys.yesstevemodel.resource.ModelLimits.RefusedException;
import rip.ysm.imagestream.avif.AvifDecoder;
import rip.ysm.imagestream.webp.WebpDecoder;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Rectangle;
import java.io.ByteArrayInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;

/**
 * Width and height that a picture file will have when it is decoded, before anything is. Where the file tells them more than
 * once, the largest counts: what stands in front may be a lie. The client of 2026-12-29 reads them in the same way.
 */
public final class PictureSize {

    /** A progressive JPEG has about 10. */
    private static final int MAX_SCANS = 100;

    private PictureSize() {
    }

    /** Null for anything whose size is not known; such a picture is not decoded. */
    public static int[] of(byte[] data) {
        if (data == null) {
            return null;
        }
        try {
            return switch (YSMFolderDeserializer.detectFormat(data)) {
                case 1 -> bmp(data);
                case 2 -> new int[]{int32(data, 16), int32(data, 20)};
                case 3 -> jpeg(data);
                case 4 -> webp(data);
                case 5 -> avif(data);
                default -> null;
            };
        } catch (Exception e) {
            return null;
        }
    }

    /** Refuses a picture that clients cannot show or that is too large for them. {@code format}: -1 for bare pixels. Returns its pixels. */
    static long check(String name, byte[] data, int format, int width, int height) {
        if (data == null || data.length == 0) {
            return 0L; // the client shows none
        }
        String what = what(name);
        if (format == -1) {
            if (!ModelLimits.pictureFits(width, height) || data.length < (long) width * height * 4L) {
                throw new RefusedException(what + " of " + width + " x " + height + " with " + data.length + " bytes");
            }
            return (long) width * height;
        }
        int[] size = checkedSize(what, data);
        return (long) size[0] * size[1];
    }

    private static String what(String name) {
        return "picture \"" + ModelLimits.shortened(name) + "\"";
    }

    static int[] checkedSize(String what, byte[] data) {
        int[] size = of(data);
        if (size == null) {
            throw new RefusedException(what + " is none of BMP, PNG, JPEG, WebP and AVIF, or is damaged");
        }
        if (!ModelLimits.pictureFits(size[0], size[1])) {
            throw new RefusedException(what + " of " + size[0] + " x " + size[1] + " pixels, at most " + ModelLimits.MAX_PICTURE_SIDE + " a side");
        }
        int kind = YSMFolderDeserializer.detectFormat(data);
        if (kind >= 3 && (long) size[0] * size[1] > ModelLimits.limits().decodedPixels()) {
            throw new RefusedException(what + " of " + size[0] + " x " + size[1] + " pixels is too large for a JPEG, WebP or AVIF");
        }
        return size;
    }

    /** For a picture that went through {@link #check}. */
    static void tryToDecode(String name, byte[] data, int format) {
        if (data == null || data.length == 0 || format == -1) {
            return;
        }
        boolean readable;
        String why = "";
        try {
            readable = switch (YSMFolderDeserializer.detectFormat(data)) {
                case 4 -> new WebpDecoder().read(data) != null;
                case 5 -> new AvifDecoder().read(data) != null;
                default -> read(data);
            };
        } catch (UnsatisfiedLinkError | NoClassDefFoundError e) {
            return; // a Java without the parts for pictures; the head was in order
        } catch (Exception | StackOverflowError | AssertionError e) {
            readable = false;
            why = ": " + ModelLimits.shortened(e.toString());
        }
        if (!readable) {
            throw new RefusedException(what(name) + " cannot be decoded" + why);
        }
    }

    /** Every row of it is decoded, but only a small copy is kept. */
    private static boolean read(byte[] data) throws Exception {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            ImageReader reader = null;
            for (Iterator<ImageReader> readers = ImageIO.getImageReaders(in); readers.hasNext(); ) {
                ImageReader one = readers.next();
                // the one of Java, if there is a choice: the JPEG reader of ImageStream knows no progressive pictures
                if (reader == null || "java.desktop".equals(one.getClass().getModule().getName())) {
                    reader = one;
                }
            }
            if (reader == null) {
                return false;
            }
            try {
                reader.setInput(in, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                ImageReadParam small = reader.getDefaultReadParam();
                int step = Math.max(1, Math.max(width, height) / 256);
                small.setSourceSubsampling(Math.min(step, width), Math.min(step, height), 0, 0);
                reader.read(0, small);
                return true;
            } finally {
                reader.dispose();
            }
        }
    }

    private static int[] bmp(byte[] d) {
        if (little(d, 14, 4) == 12) {
            return new int[]{little(d, 18, 2), little(d, 20, 2)};
        }
        int kind = little(d, 30, 4); // 4 and 5: a whole JPEG or PNG inside, with a size of its own
        return kind == 4 || kind == 5 ? null : new int[]{little(d, 18, 4), Math.abs(little(d, 22, 4))};
    }

    /** The readers of ImageIO are no help: the one of ImageStream decodes the whole picture to tell its width. */
    private static int[] jpeg(byte[] d) {
        int[] size = null;
        int scans = 0;
        for (int at = 2; at + 9 <= d.length; ) {
            int marker = d[at + 1] & 0xFF;
            if ((d[at] & 0xFF) != 0xFF || marker == 0 || marker == 0xFF || marker == 1 || marker >= 0xD0 && marker <= 0xD8) {
                at++; // pixels, filling, or a mark without a length
            } else if (marker == 0xD9) {
                break;
            } else {
                if (marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                    size = larger(size, int16(d, at + 7), int16(d, at + 5));
                }
                if (marker == 0xDA && ++scans > MAX_SCANS) {
                    return null; // each one goes over the whole picture again
                }
                at += 2 + int16(d, at + 2);
            }
        }
        return size;
    }

    private static int[] webp(byte[] d) throws Exception {
        for (long at = 12; at + 8 < d.length; ) { // the way of the decoder, which goes back when a length is wrong, and never ends
            String part = new String(d, (int) at, 4, StandardCharsets.ISO_8859_1);
            long length = little(d, (int) at + 4, 4) & 0xFFFFFFFFL;
            if (length > d.length - at - 8) {
                return null;
            }
            if (part.equals("VP8 ") || part.equals("VP8L")) {
                break; // it stops at the first picture
            }
            at += 8 + (part.equals("ANMF") ? 16 : length + (length & 1));
        }
        Rectangle inside = new WebpDecoder().readDimension(d); // walks through the parts in the same way as the decoder
        if (inside == null || inside.isEmpty()) {
            return null;
        }
        boolean head = d.length >= 30 && d[12] == 'V' && d[13] == 'P' && d[14] == '8' && d[15] == 'X';
        return larger(head ? new int[]{1 + little(d, 24, 3), 1 + little(d, 27, 3)} : null, inside.width, inside.height);
    }

    /** What the decoder goes by is in the pictures themselves (one for the colours, one for the alpha), not in the boxes around them. */
    private static int[] avif(byte[] d) throws Exception {
        Method parse = AvifDecoder.class.getDeclaredMethod("parseIsoBmff", byte[].class);
        parse.setAccessible(true);
        Object items = parse.invoke(null, (Object) d);
        int[] size = null;
        for (String name : new String[]{"color", "alpha"}) {
            Field field = items.getClass().getDeclaredField(name);
            field.setAccessible(true);
            byte[] picture = (byte[]) field.get(items);
            size = picture == null ? size : av1(picture, size);
        }
        return size;
    }

    /** The largest "sequence header" of an AV1 picture (AV1 specification, 5.5.1). */
    private static int[] av1(byte[] d, int[] size) {
        for (int at = 0; at < d.length; ) {
            int head = d[at] & 0xFF;
            at += (head & 4) != 0 ? 2 : 1;
            long length = d.length - at;
            if ((head & 2) != 0) {
                length = 0;
                for (int i = 0; i < 8; i++) {
                    int next = d[at++] & 0xFF;
                    length |= (long) (next & 0x7F) << 7 * i;
                    if (next < 0x80) break;
                }
            }
            if ((head >> 3 & 15) == 1) {
                size = sequenceHeader(new Bits(d, at * 8L), size);
            }
            if (length > d.length - at) {
                break;
            }
            at += (int) length;
        }
        return size;
    }

    private static int[] sequenceHeader(Bits in, int[] size) {
        in.read(4); // profile, still picture
        if (in.read(1) == 1) {
            in.read(5);
        } else {
            int delayBits = 0;
            boolean timing = in.read(1) == 1, model = false;
            if (timing) {
                in.read(32);
                in.read(32);
                if (in.read(1) == 1) {
                    int zeros = 0;
                    while (in.read(1) == 0) zeros++;
                    if (zeros > 31) throw new IllegalArgumentException("no length");
                    in.read(zeros);
                }
                model = in.read(1) == 1;
                if (model) {
                    delayBits = in.read(5) + 1;
                    in.read(32);
                    in.read(10);
                }
            }
            boolean display = in.read(1) == 1;
            for (int points = in.read(5) + 1; points > 0; points--) {
                in.read(12);
                if (in.read(5) > 7) in.read(1);
                if (model && in.read(1) == 1) {
                    in.read(delayBits);
                    in.read(delayBits);
                    in.read(1);
                }
                if (display && in.read(1) == 1) in.read(4);
            }
        }
        int widthBits = in.read(4) + 1, heightBits = in.read(4) + 1;
        return larger(size, in.read(widthBits) + 1, in.read(heightBits) + 1);
    }

    private static final class Bits {
        private final byte[] data;
        private long at;

        private Bits(byte[] data, long at) {
            this.data = data;
            this.at = at;
        }

        private int read(int count) {
            int value = 0;
            for (; count > 0; count--, at++) value = value << 1 | data[(int) (at >> 3)] >> (int) (7 - (at & 7)) & 1;
            return value;
        }
    }

    private static int[] larger(int[] size, int width, int height) {
        return size == null ? new int[]{width, height} : new int[]{Math.max(size[0], width), Math.max(size[1], height)};
    }

    private static int int16(byte[] d, int at) {
        return (d[at] & 0xFF) << 8 | d[at + 1] & 0xFF;
    }

    private static int int32(byte[] d, int at) {
        return int16(d, at) << 16 | int16(d, at + 2);
    }

    private static int little(byte[] d, int at, int bytes) {
        int value = 0;
        for (int i = bytes - 1; i >= 0; i--) value = value << 8 | d[at + i] & 0xFF;
        return value;
    }
}
