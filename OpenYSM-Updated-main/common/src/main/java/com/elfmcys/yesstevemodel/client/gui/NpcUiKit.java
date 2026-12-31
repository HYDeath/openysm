package com.elfmcys.yesstevemodel.client.gui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Shared look for the two NPC admin screens. It follows the mod's "modern" option screens
 * (translucent black panels, white accent stripe) so the NPC tools no longer look like a separate mod.
 */
final class NpcUiKit {
    static final int BACKDROP = 0xE00E0F12;
    static final int PANEL = 0x90000000;
    static final int HEADER = 0xC0000000;
    static final int ROW = 0x40000000;
    static final int ROW_HOVER = 0x26FFFFFF;
    static final int ROW_SELECTED = 0x40FFFFFF;
    static final int ACCENT = 0xFFFFFFFF;
    static final int TEXT = 0xFFFFFFFF;
    static final int SUB = 0xFFB4B4B4;
    static final int MUTED = 0xFF7A7A7A;
    static final int DIRTY = 0xFFFFC857;
    static final int OK = 0xFF7BD88F;
    static final int ERROR = 0xFFFF7A7A;
    static final int INFO = 0xFFA9D2F5;
    static final int CHIP = 0xA0202020;
    static final int CHIP_HOVER = 0xC0404040;
    static final int DANGER = 0xC0802020;

    private static final Pattern FORMATTING = Pattern.compile("(?i)[§&][0-9a-fk-orx]|<[^>]{1,32}>");

    private NpcUiKit() {
    }

    /** Draws {@code value} cut to {@code maxWidth}, ending with an ellipsis when it had to be cut. */
    static void text(GuiGraphicsExtractor g, Font font, String value, int x, int y, int maxWidth, int color) {
        if (maxWidth <= 0 || value == null || value.isEmpty()) return;
        g.text(font, fit(font, value, maxWidth), x, y, color, false);
    }

    static void textRight(GuiGraphicsExtractor g, Font font, String value, int right, int y, int maxWidth, int color) {
        if (maxWidth <= 0 || value == null || value.isEmpty()) return;
        String v = fit(font, value, maxWidth);
        g.text(font, v, right - font.width(v), y, color, false);
    }

    static String fit(Font font, String value, int maxWidth) {
        if (font.width(value) <= maxWidth) return value;
        int ellipsis = font.width("…");
        if (maxWidth <= ellipsis) return font.plainSubstrByWidth(value, maxWidth);
        return font.plainSubstrByWidth(value, maxWidth - ellipsis) + "…";
    }

    /**
     * The status line. An answer of the server that is too long for it takes two lines, and as many as it needs while the mouse is on it.
     * {@code y} is where a single line stands.
     */
    static void status(GuiGraphicsExtractor g, Font font, String value, int x, int y, int maxWidth, int color, int mx, int my) {
        if (maxWidth <= 0 || value == null || value.isEmpty()) return;
        int ellipsis = font.width("…");
        List<String> lines = NpcPageLogic.lines(value, 2, maxWidth, ellipsis, font::plainSubstrByWidth);
        if (lines.size() == 1) { g.text(font, lines.getFirst(), x, y, color, false); return; }
        if (inside(mx, my, x, y - 5, maxWidth, 20)) lines = NpcPageLogic.lines(value, 12, maxWidth, ellipsis, font::plainSubstrByWidth);
        int top = y + 5 - 10 * (lines.size() - 1);
        if (lines.size() > 2) g.fill(x - 3, top - 3, x + maxWidth + 3, y + 15, 0xF0141414);
        for (int i = 0; i < lines.size(); i++) g.text(font, lines.get(i), x, top + 10 * i, color, false);
    }

    /** A titled panel. {@code note} is drawn right-aligned in the title strip (e.g. a count). */
    static void panel(GuiGraphicsExtractor g, Font font, int x, int y, int right, int bottom, String title, String note) {
        g.fill(x, y, right, bottom, PANEL);
        g.fill(x, y, right, y + 16, HEADER);
        g.fill(x, y, x + 2, y + 16, ACCENT);
        int noteWidth = note == null || note.isEmpty() ? 0 : Math.min(font.width(note), (right - x) / 2);
        text(g, font, title, x + 6, y + 4, right - x - 12 - noteWidth, TEXT);
        if (noteWidth > 0) textRight(g, font, note, right - 5, y + 4, noteWidth, SUB);
    }

    /** A thin scrollbar, drawn only when the content is longer than the viewport. */
    static void scrollbar(GuiGraphicsExtractor g, int x, int top, int bottom, int total, int visible, int offset) {
        if (total <= visible || bottom - top < 8) return;
        int track = bottom - top;
        int thumb = Math.max(12, track * visible / Math.max(1, total));
        int max = Math.max(1, total - visible);
        int y = top + (track - thumb) * Math.min(offset, max) / max;
        g.fill(x, top, x + 2, bottom, 0x30FFFFFF);
        g.fill(x, y, x + 2, y + thumb, 0xFFB0B0B0);
    }

    /** A small inline button drawn inside a row; the caller does the hit test. */
    static void chip(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h, String label, boolean hover, int base) {
        g.fill(x, y, x + w, y + h, hover ? CHIP_HOVER : base);
        String v = fit(font, label, w - 4);
        g.text(font, v, x + (w - font.width(v)) / 2, y + (h - 8) / 2, TEXT, false);
    }

    static boolean inside(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    /** Removes legacy colour codes and MiniMessage tags so names stay readable in a list. */
    static String plain(String value) {
        return value == null ? "" : FORMATTING.matcher(value).replaceAll("");
    }
}
