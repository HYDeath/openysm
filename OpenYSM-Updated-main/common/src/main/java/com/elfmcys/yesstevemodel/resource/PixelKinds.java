package com.elfmcys.yesstevemodel.resource;

import java.awt.image.BufferedImage;

/**
 * Tells what kinds of pixels are in a rectangle of a picture. Every face of a model asks this, and many faces cover the same
 * part: what a tile of 32 x 32 pixels holds is remembered, so a large face looks at its tiles and not at each pixel again.
 */
final class PixelKinds {

    static final int VISIBLE = 1;      // alpha > 0
    static final int TRANSPARENT = 2;  // alpha < 255
    static final int HALF = 4;         // both
    private static final int ALL = VISIBLE | TRANSPARENT | HALF;
    private static final int KNOWN = 8;

    private static final int SHIFT = 5;
    private static final int SIDE = 1 << SHIFT;

    private final BufferedImage image;
    private final int columns;
    private final byte[] tiles;
    private final int[] buffer = new int[SIDE * SIDE];

    PixelKinds(BufferedImage image) {
        this.image = image;
        this.columns = (image.getWidth() + SIDE - 1) >> SHIFT;
        this.tiles = new byte[this.columns * ((image.getHeight() + SIDE - 1) >> SHIFT)];
    }

    /** The kinds in this rectangle, both ends included, which must lie in the picture. */
    int in(int x0, int y0, int x1, int y1) {
        int seen = 0;
        for (int row = y0 >> SHIFT; row <= y1 >> SHIFT; row++) {
            for (int column = x0 >> SHIFT; column <= x1 >> SHIFT; column++) {
                int left = column << SHIFT;
                int top = row << SHIFT;
                int right = Math.min(left + SIDE, this.image.getWidth()) - 1;
                int bottom = Math.min(top + SIDE, this.image.getHeight()) - 1;
                boolean whole = x0 <= left && y0 <= top && right <= x1 && bottom <= y1;
                int index = row * this.columns + column;
                int tile = this.tiles[index];
                if (whole && tile == 0) {
                    tile = read(left, top, right, bottom) | KNOWN;
                    this.tiles[index] = (byte) tile;
                }
                if (whole) {
                    seen |= tile & ALL;
                } else if (tile == 0 || (tile & ALL & ~seen) != 0) { // else there is nothing new in it
                    seen |= read(Math.max(x0, left), Math.max(y0, top), Math.min(x1, right), Math.min(y1, bottom));
                }
                if (seen == ALL) {
                    return seen;
                }
            }
        }
        return seen;
    }

    private int read(int x0, int y0, int x1, int y1) {
        int width = x1 - x0 + 1;
        int height = y1 - y0 + 1;
        this.image.getRGB(x0, y0, width, height, this.buffer, 0, width);
        int seen = 0;
        for (int i = 0; i < width * height && seen != ALL; i++) {
            int alpha = this.buffer[i] >>> 24;
            seen |= alpha == 255 ? VISIBLE : alpha == 0 ? TRANSPARENT : ALL;
        }
        return seen;
    }
}
