package rip.ysm.velocity;

import com.elfmcys.yesstevemodel.resource.PictureSize;
import org.junit.jupiter.api.Test;
import rip.ysm.imagestream.avif.AvifEncoder;
import rip.ysm.imagestream.webp.WebpEncoder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P8: the size of a picture is known before it is decoded, whatever the file says about itself in front. */
class PictureSizeTest {

    private static BufferedImage picture() {
        BufferedImage image = new BufferedImage(320, 192, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 320; x++) {
            image.setRGB(x, x % 192, 0xFF8040 ^ x);
        }
        return image;
    }

    private static byte[] file(String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        switch (format) {
            case "webp" -> new WebpEncoder().write(picture(), out);
            case "avif" -> new AvifEncoder().write(picture(), out);
            default -> assertTrue(ImageIO.write(picture(), format, out), format);
        }
        return out.toByteArray();
    }

    @Test
    void realPictures() throws IOException {
        for (String format : new String[]{"png", "jpg", "bmp", "webp", "avif"}) {
            assertArrayEquals(new int[]{320, 192}, PictureSize.of(file(format)), format);
        }
    }

    @Test
    void aSmallJpegThatSaysItIsHugeCostsNothing() throws IOException {
        byte[] file = file("jpg");
        for (int i = 2; ; i += 2 + ((file[i + 2] & 0xFF) << 8 | file[i + 3] & 0xFF)) {
            if (file[i + 1] == (byte) 0xC0 || file[i + 1] == (byte) 0xC2) {
                for (int at : new int[]{i + 5, i + 7}) {
                    file[at] = (byte) (20_000 >> 8);
                    file[at + 1] = (byte) 20_000;
                }
                break;
            }
        }
        var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long before = threads.getCurrentThreadAllocatedBytes();
        int[] size = PictureSize.of(file);
        long used = threads.getCurrentThreadAllocatedBytes() - before;
        assertArrayEquals(new int[]{20_000, 20_000}, size);
        assertTrue(used < 4_000_000L, used + " bytes");
    }

    @Test
    void anAvifWhoseBoxSaysLessThanThePicture() throws IOException {
        byte[] file = file("avif");
        for (int i = 0; i + 16 <= file.length; i++) {
            if (file[i] == 'i' && file[i + 1] == 's' && file[i + 2] == 'p' && file[i + 3] == 'e') {
                for (int at : new int[]{i + 10, i + 14}) {
                    file[at] = 0;
                    file[at + 1] = 16;
                }
            }
        }
        assertArrayEquals(new int[]{320, 192}, PictureSize.of(file));
    }
}
