package com.elfmcys.yesstevemodel.resource;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.time.Duration;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** C15: the same answer as looking at every pixel, without doing so for every face. */
class PixelKindsTest {

    private static int slow(BufferedImage image, int x0, int y0, int x1, int y1) {
        int seen = 0;
        for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) {
            int alpha = image.getRGB(x, y) >>> 24;
            if (alpha > 0) seen |= PixelKinds.VISIBLE;
            if (alpha < 255) seen |= PixelKinds.TRANSPARENT;
            if (alpha > 0 && alpha < 255) seen |= PixelKinds.HALF;
        }
        return seen;
    }

    @Test
    void sameAsLookingAtEveryPixel() {
        Random random = new Random(3);
        for (int round = 0; round < 40; round++) {
            BufferedImage image = new BufferedImage(1 + random.nextInt(150), 1 + random.nextInt(150), round % 2 == 0 ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_4BYTE_ABGR);
            for (int patch = 0; patch < 12; patch++) { // patches of one kind, so that all answers occur
                int argb = new int[]{0, 0xFF123456, 0x80123456}[random.nextInt(3)];
                int px = random.nextInt(image.getWidth()), py = random.nextInt(image.getHeight());
                for (int x = px; x < Math.min(px + 60, image.getWidth()); x++) for (int y = py; y < Math.min(py + 60, image.getHeight()); y++) image.setRGB(x, y, argb);
            }
            PixelKinds kinds = new PixelKinds(image);
            for (int i = 0; i < 300; i++) {
                int x0 = random.nextInt(image.getWidth()), y0 = random.nextInt(image.getHeight());
                int x1 = x0 + random.nextInt(image.getWidth() - x0), y1 = y0 + random.nextInt(image.getHeight() - y0);
                assertEquals(slow(image, x0, y0, x1, y1), kinds.in(x0, y0, x1, y1));
            }
        }
    }

    @Test
    void aThousandLargeFacesTakeNoTime() {
        BufferedImage image = new BufferedImage(4096, 4096, BufferedImage.TYPE_INT_RGB); // opaque: nothing ever ends the search early
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            PixelKinds kinds = new PixelKinds(image);
            for (int i = 0; i < 1000; i++) {
                assertEquals(PixelKinds.VISIBLE, kinds.in(i % 7, i % 5, 4095, 4095));
            }
        });
    }
}
