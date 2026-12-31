package com.elfmcys.yesstevemodel.client.gui;

import com.elfmcys.yesstevemodel.client.gui.button.FlatColorButton;
import com.elfmcys.yesstevemodel.client.upload.ModelReviewState;
import com.elfmcys.yesstevemodel.client.upload.ModelUploadSession;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import rip.ysm.gui.components.buttons.FooterButton;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Model upload: drop a .ysm file, fill in public/private, game and character, confirm the no-18+
 * rule, submit. The server keeps the model for admin review (see the OpenYSM Folia bridge).
 */
public class ModelUploadScreen extends Screen implements ModelUploadSession.Listener {
    private static final String OTHER = "其他";
    private static final int FORM_W_MAX = 320;
    private static final int LABEL_W = 56;
    private static final int ROW_H = 20;
    private static final int PANEL = 0xF0303030;
    private static final int PANEL_EDGE = 0xFF4A4A4A;
    private static final int TEXT = 0xFFFFFFFF;
    private static final int SUB = 0xFFAAAAAA;
    private static final int MUTED = 0xFF777777;
    private static final int WARN = 0xFFFF7A7A;
    private static final int OK = 0xFF7BD88F;
    private static final int GOLD = 0xFFFFC107;

    private final Screen parentScreen;
    private final Runnable reviewListener = this::onReviewStateChanged;
    private long lastFlashTime = 0L;
    private String error = "";
    private float displayedProgress = 0f;
    private float prevProgressTarget = -1f;
    private boolean infoLoaded;

    // Form state survives widget rebuilds.
    private byte[] fileData;
    private String fileName = "";
    private String nameValue = "";
    private boolean isPrivate;
    private int categoryIndex;
    private String otherGameValue = "";
    private String characterValue = "";
    private boolean noAdultContent;
    /** Y of the checkbox row and of the submit buttons, set by initForm, used by renderForm. */
    private int checkboxY;
    private int buttonsY;

    private static Component text(String key) {
        return Component.translatable("gui.yes_steve_model.upload." + key);
    }

    private static String tr(String key, Object... values) {
        return ModelUploadSession.tr(key, values);
    }

    public ModelUploadScreen(Screen parent) {
        super(Component.literal("upload"));
        this.parentScreen = parent;
    }

    private static void drawBorder(GuiGraphicsExtractor g, int x1, int y1, int x2, int y2, int w, int color) {
        g.fill(x1, y1, x2, y1 + w, color);
        g.fill(x1, y2 - w, x2, y2, color);
        g.fill(x1, y1, x1 + w, y2, color);
        g.fill(x2 - w, y1, x2, y2, color);
    }

    @Override
    public void init() {
        clearWidgets();
        // init() runs again after every form change; keep a single registration.
        ModelUploadSession.removeListener(this);
        ModelUploadSession.addListener(this);
        ModelReviewState.removeListener(reviewListener);
        ModelReviewState.addListener(reviewListener);
        if (!infoLoaded) {
            infoLoaded = ModelReviewState.info() != null;
            ModelReviewState.requestInfo();
        }
        // Above the panel (which starts at y >= 21) so it never covers the panel's corner on a short window.
        addRenderableWidget(new FlatColorButton(this.width - 70, 3, 60, 16, text("back"),
                button -> rip.ysm.compat.mc.McClient.setScreen(Minecraft.getInstance(), this.parentScreen)));
        ModelUploadSession session = ModelUploadSession.getInstance();
        if (session != null) {
            if (session.isTerminal()) {
                int cx = this.width / 2;
                addRenderableWidget(new FooterButton(cx - 50, this.height / 2 + 50, 100, 18, text("again"), () -> {
                    ModelUploadSession.clearIfTerminal();
                    if (session.getState() == ModelUploadSession.State.COMPLETED) {
                        clearFile();
                    }
                    init();
                }));
            }
            return;
        }
        if (fileData != null) {
            initForm();
        }
    }

    private void initForm() {
        int left = (this.width - formW()) / 2;
        int field = left + LABEL_W;
        int fieldW = formW() - LABEL_W;
        int y = formTop() + 16;

        EditBox name = new EditBox(this.font, field, y, fieldW, 16, text("name"));
        name.setMaxLength(80); // server keeps 40 whole characters; 40 UTF-16 units could split an emoji
        name.setValue(nameValue);
        name.setResponder(v -> nameValue = v);
        addRenderableWidget(name);
        y += ROW_H;

        int half = (fieldW - 4) / 2;
        addRenderableWidget(new FooterButton(field, y, half, 16, Component.literal((isPrivate ? "○ " : "● ") + tr("public")), () -> {
            isPrivate = false;
            init();
        }));
        addRenderableWidget(new FooterButton(field + half + 4, y, half, 16, Component.literal((isPrivate ? "● " : "○ ") + tr("private")), () -> {
            isPrivate = true;
            init();
        }));
        y += ROW_H;

        if (!isPrivate) {
            List<String> options = categoryOptions();
            categoryIndex = Math.floorMod(categoryIndex, options.size());
            addRenderableWidget(new FooterButton(field, y, 18, 16, Component.literal("◀"), () -> {
                categoryIndex = Math.floorMod(categoryIndex - 1, categoryOptions().size());
                init();
            }));
            addRenderableWidget(new FooterButton(field + 20, y, fieldW - 40, 16, Component.literal(isOtherSelected() ? tr("other") : options.get(categoryIndex)), () -> {
                categoryIndex = Math.floorMod(categoryIndex + 1, categoryOptions().size());
                init();
            }));
            addRenderableWidget(new FooterButton(field + fieldW - 18, y, 18, 16, Component.literal("▶"), () -> {
                categoryIndex = Math.floorMod(categoryIndex + 1, categoryOptions().size());
                init();
            }));
            y += ROW_H;
            if (isOtherSelected()) {
                EditBox other = new EditBox(this.font, field, y, fieldW, 16, text("game_name"));
                other.setHint(text("game_name.hint"));
                other.setMaxLength(80); // server keeps 40 whole characters; 40 UTF-16 units could split an emoji
                other.setValue(otherGameValue);
                other.setResponder(v -> otherGameValue = v);
                addRenderableWidget(other);
                y += ROW_H;
            }
            EditBox character = new EditBox(this.font, field, y, fieldW, 16, text("character"));
            character.setHint(text("character.hint"));
            character.setMaxLength(80); // server keeps 40 whole characters; 40 UTF-16 units could split an emoji
            character.setValue(characterValue);
            character.setResponder(v -> characterValue = v);
            addRenderableWidget(character);
            y += ROW_H;
        } else {
            y += ROW_H;
        }

        checkboxY = y;
        addRenderableWidget(Checkbox.builder(text("no_adult"), this.font)
                .pos(left, y)
                .selected(noAdultContent)
                .onValueChange((cb, value) -> noAdultContent = value)
                .build());
        // two text lines (rules, then hint or error) sit between the checkbox and the buttons
        y += ROW_H + 26;
        buttonsY = y;

        int bw = (formW() - 8) / 2;
        addRenderableWidget(new FooterButton(left, y, bw, 18, text("submit"), this::submit));
        addRenderableWidget(new FooterButton(left + bw + 8, y, bw, 18, text("choose_again"), () -> {
            clearFile();
            init();
        }));
    }

    /** Up to 320 wide; on a narrow GUI (320 px) it leaves room for the panel frame instead of running off both edges. */
    private int formW() {
        return Math.min(FORM_W_MAX, this.width - 28);
    }

    private int formTop() {
        // Fits a 240 px tall GUI (small window or large GUI scale) with every row shown.
        return Math.max(30, this.height / 2 - 100);
    }

    private List<String> categoryOptions() {
        List<String> options = new ArrayList<>();
        ModelReviewState.Info info = ModelReviewState.info();
        if (info != null) {
            options.addAll(info.categories());
        }
        options.remove(OTHER);
        options.add(OTHER);
        return options;
    }

    private boolean isOtherSelected() {
        List<String> options = categoryOptions();
        return options.get(Math.floorMod(categoryIndex, options.size())).equals(OTHER);
    }

    private void submit() {
        this.error = "";
        String name = nameValue.strip();
        if (name.isEmpty()) {
            this.error = tr("need.name");
            return;
        }
        String game = "";
        String character = "";
        if (!isPrivate) {
            List<String> options = categoryOptions();
            game = isOtherSelected() ? otherGameValue.strip() : options.get(Math.floorMod(categoryIndex, options.size()));
            character = characterValue.strip();
            if (game.isEmpty()) {
                this.error = tr("need.game");
                return;
            }
            if (character.isEmpty()) {
                this.error = tr("need.character");
                return;
            }
        }
        if (!noAdultContent) {
            this.error = tr("need.no_adult");
            return;
        }
        String err = ModelUploadSession.start(name, fileData, isPrivate ? 1 : 0, game, character, true);
        if (err != null) {
            this.error = err;
            return;
        }
        init();
    }

    private void clearFile() {
        fileData = null;
        fileName = "";
        nameValue = "";
        characterValue = "";
        otherGameValue = "";
        noAdultContent = false;
        error = "";
    }

    private void onReviewStateChanged() {
        boolean loaded = ModelReviewState.info() != null;
        if (loaded != infoLoaded) {
            infoLoaded = loaded;
            // Categories just arrived; rebuild so the game picker shows them.
            Minecraft.getInstance().execute(this::init);
        }
    }

    @Override
    public void removed() {
        ModelUploadSession.removeListener(this);
        ModelReviewState.removeListener(reviewListener);
        ModelUploadSession.clearIfTerminal();
    }

    @Override
    public void onSessionUpdate(ModelUploadSession session) {
        // Terminal states add the "继续上传" button.
        if (session != null && session.isTerminal()) {
            Minecraft.getInstance().execute(this::init);
        }
    }

    @Override
    public void onFilesDrop(List<Path> paths) {
        if (paths.isEmpty()) {
            return;
        }
        ModelUploadSession existing = ModelUploadSession.getInstance();
        if (existing != null && !existing.isTerminal()) {
            this.error = tr("error.running");
            return;
        }
        this.error = "";
        this.lastFlashTime = Util.getMillis();
        Path path = paths.get(0);
        String name = path.getFileName().toString();
        if (!name.toLowerCase().endsWith(".ysm")) {
            this.error = tr("error.only_ysm");
            return;
        }
        ModelReviewState.Info info = ModelReviewState.info();
        try {
            long size = Files.size(path);
            int limit = info != null ? info.maxBytes() : ModelUploadSession.getLastMaxTotalBytes();
            if (size > limit) {
                this.error = tr("error.too_large", ModelUploadSession.formatBytes(limit));
                return;
            }
            this.fileData = Files.readAllBytes(path);
        } catch (IOException e) {
            this.error = tr("error.read", e.getMessage());
            return;
        }
        ModelUploadSession.clearIfTerminal();
        this.fileName = name;
        this.nameValue = name.substring(0, name.length() - 4);
        init();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, this.width, this.height, 0xC0000000);

        long sinceFlash = Util.getMillis() - this.lastFlashTime;
        int borderColor;
        int borderWidth;
        if (sinceFlash < 900) {
            float t = 1f - (float) sinceFlash / 900;
            int alpha = Math.min(255, Math.max(0, (int) (255 * t)));
            borderColor = (alpha << 24) | 0x00FFC107;
            borderWidth = 4;
        } else {
            borderColor = 0x66808080;
            borderWidth = 2;
        }
        drawBorder(g, 0, 0, this.width, this.height, borderWidth, borderColor);

        ModelUploadSession session = ModelUploadSession.getInstance();
        if (session != null) {
            renderSessionState(g, session);
        } else if (fileData != null) {
            renderForm(g);
        } else {
            renderEmptyState(g);
        }

        // In the form the error replaces the hint line (renderForm); elsewhere it goes near the bottom.
        if (!this.error.isEmpty() && !(session == null && fileData != null)) {
            centered(g, this.error, this.height - 40, WARN);
        }

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    private void centered(GuiGraphicsExtractor g, String text, int y, int color) {
        g.text(this.font, text, (this.width - this.font.width(text)) / 2, y, color, false);
    }

    private void renderEmptyState(GuiGraphicsExtractor g) {
        String main = tr("drop");
        int cx = this.width / 2;
        int cy = this.height / 2;
        g.pose().pushMatrix();
        g.pose().translate(cx, cy - 30);
        g.pose().scale(2.0f, 2.0f);
        g.text(this.font, main, -this.font.width(main) / 2, 0, TEXT, false);
        g.pose().popMatrix();
        String accept = tr("accepted"), review = tr("reviewed");
        int extra = 0;
        if (this.font.width(accept + review) > this.width - 16) {
            // Narrow GUI (e.g. 320 wide): one line would run past both edges.
            centered(g, accept.trim(), cy + 2, SUB); // the English one ends with a space, both can stand on one line
            centered(g, review, cy + 13, SUB);
            extra = 11;
        } else {
            centered(g, accept + review, cy + 2, SUB);
        }
        centered(g, tr("rule"), cy + 16 + extra, WARN);
        renderQuota(g, cy + 34 + extra);
    }

    private void renderQuota(GuiGraphicsExtractor g, int y) {
        ModelReviewState.Info info = ModelReviewState.info();
        if (info == null) {
            if (ModelUploadSession.hasServerLimits()) {
                centered(g, tr("limit", ModelUploadSession.formatBytes(ModelUploadSession.getLastMaxTotalBytes())), y, MUTED);
            }
            return;
        }
        String line = tr("quota", info.myPending(), info.maxPending(), info.myPrivate(), info.maxPrivate(), ModelUploadSession.formatBytes(info.maxBytes()));
        centered(g, line, y, info.myPending() >= info.maxPending() ? WARN : MUTED);
    }

    private void renderForm(GuiGraphicsExtractor g) {
        int left = (this.width - formW()) / 2;
        int top = formTop();
        int bottom = buttonsY + 18 + 6;
        g.fill(left - 11, top - 9, left + formW() + 11, bottom + 1, PANEL_EDGE);
        g.fill(left - 10, top - 8, left + formW() + 10, bottom, PANEL);
        String title = tr("title", fileName, ModelUploadSession.formatBytes(fileData.length));
        g.text(this.font, title, left, top, GOLD, false);
        int y = top + 16 + 4;
        g.text(this.font, tr("name"), left, y, TEXT, false);
        y += ROW_H;
        g.text(this.font, tr("kind"), left, y, TEXT, false);
        y += ROW_H;
        if (!isPrivate) {
            g.text(this.font, tr("game"), left, y, TEXT, false);
            y += ROW_H;
            if (isOtherSelected()) {
                g.text(this.font, tr("game_name"), left, y, TEXT, false);
                y += ROW_H;
            }
            g.text(this.font, tr("character"), left, y, TEXT, false);
        } else {
            g.text(this.font, tr("private.note"), left, y, SUB, false);
        }
        int notes = checkboxY + ROW_H + 4;
        g.text(this.font, tr("rules"), left, notes, WARN, false);
        if (!this.error.isEmpty()) {
            g.text(this.font, this.error, left, notes + 12, WARN, false);
        } else if (!isPrivate) {
            g.text(this.font, tr("sorted"), left, notes + 12, MUTED, false);
        }
        renderQuota(g, Math.min(this.height - 10, bottom + 4));
    }

    private void renderSessionState(GuiGraphicsExtractor g, ModelUploadSession session) {
        int cx = this.width / 2;
        int cy = this.height / 2;
        int color = switch (session.getState()) {
            case COMPLETED -> OK;
            case FAILED -> WARN;
            default -> GOLD;
        };
        centered(g, session.getMessage(), cy - 32, color);
        centered(g, session.getModelId(), cy - 16, SUB);

        int barW = 320;
        int barH = 14;
        int barX = cx - barW / 2;
        int barY = cy + 4;
        float target = session.getProgress();
        if (target < prevProgressTarget) {
            displayedProgress = target;
        }
        prevProgressTarget = target;
        displayedProgress += (target - displayedProgress) * 0.18f;
        if (Math.abs(target - displayedProgress) < 0.001f) {
            displayedProgress = target;
        }
        int fillW = (int) (barW * displayedProgress);
        int fillColor;
        if (session.getState() == ModelUploadSession.State.FAILED) {
            fillColor = 0xFFD23232;
        } else if (session.getState() == ModelUploadSession.State.COMPLETED) {
            fillColor = 0xFF4CAF50;
        } else {
            fillColor = 0xFFFFC107;
        }
        g.fill(barX, barY, barX + barW, barY + barH, 0xFF2A2A2A);
        if (fillW > 0) {
            g.fill(barX, barY, barX + fillW, barY + barH, fillColor);
        }
        if (session.getState() == ModelUploadSession.State.UPLOADING && fillW > 4) {
            long now = Util.getMillis();
            int period = 1400;
            int travel = fillW + 40;
            int shimmerX = (int) (((now % period) / (float) period) * travel) - 20;
            int shimmerW = 24;
            int left = barX + Math.max(0, shimmerX);
            int right = barX + Math.min(fillW, shimmerX + shimmerW);
            if (right > left) {
                g.fill(left, barY + 1, right, barY + barH - 1, 0x55FFFFFF);
            }
        }
        g.fill(barX, barY, barX + barW, barY + 1, -1);
        g.fill(barX, barY + barH - 1, barX + barW, barY + barH, -1);
        g.fill(barX, barY, barX + 1, barY + barH, -1);
        g.fill(barX + barW - 1, barY, barX + barW, barY + barH, -1);

        String stat = ModelUploadSession.formatBytes(session.getSentBytes()) + " / " + ModelUploadSession.formatBytes(session.getTotalBytes());
        centered(g, stat, barY + barH + 6, SUB);
        if (session.getState() == ModelUploadSession.State.COMPLETED) {
            centered(g, tr("done.note"), barY + barH + 20, MUTED);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        rip.ysm.compat.mc.McClient.setScreen(Minecraft.getInstance(), this.parentScreen);
    }
}
