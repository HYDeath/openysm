package com.elfmcys.yesstevemodel.client.gui;

import com.elfmcys.yesstevemodel.client.upload.ModelReviewState;
import com.elfmcys.yesstevemodel.client.upload.ModelUploadSession;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import rip.ysm.compat.mc.McClient;
import rip.ysm.gui.components.buttons.FooterButton;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import static com.elfmcys.yesstevemodel.client.gui.NpcUiKit.*;

/**
 * Admin review of player-uploaded models. Pending models are already synced to reviewers in the
 * {@value #PENDING_FOLDER} folder of the model screen, so "试穿" just opens that folder.
 */
public final class ModelReviewScreen extends Screen {
    private static final String PENDING_FOLDER = "待审核";
    private static final String OTHER = "其他";
    private static final int ROW_H = 24;
    private static final int BTN_H = 16;
    /** The screen is a fixed frame, centered, so it neither overflows small windows nor stretches on big ones. */
    private static final int FRAME_W = 680;
    private static final int FRAME_H = 240;
    /** Detail text block height; the actions start right below it. Sized so everything fits a 240 px GUI. */
    private static final int DETAIL_H = 62;
    private static final int STEP = BTN_H + 2;

    private final Screen parent;
    private final Runnable listener = () -> Minecraft.getInstance().execute(this::onStateChanged);
    private List<ModelReviewState.Entry> entries = List.of();
    private String selectedId = "";
    private int scroll;
    private int categoryIndex;
    private String otherGame = "";
    private String character = "";
    private String reason = "";
    private boolean confirmReject;

    public ModelReviewScreen(Screen parent) {
        super(Component.translatable("gui.yes_steve_model.review.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        clearWidgets();
        ModelReviewState.removeListener(listener);
        ModelReviewState.addListener(listener);
        entries = ModelReviewState.entries();
        if (!entries.isEmpty() && selected() == null) {
            select(entries.get(0));
        }
        addRenderableWidget(new FooterButton(frameRight() - 128, frameTop() + 6, 60, BTN_H, Component.translatable("gui.yes_steve_model.review.refresh"), () -> {
            ModelReviewState.clearLastResult();
            ModelReviewState.requestList();
        }));
        addRenderableWidget(new FooterButton(frameRight() - 64, frameTop() + 6, 58, BTN_H, Component.translatable("gui.yes_steve_model.review.back"), this::onClose));

        ModelReviewState.Entry e = selected();
        if (e == null) {
            return;
        }
        int x = detailLeft() + 8;
        int w = frameRight() - x - 10;
        int y = actionsTop();
        addRenderableWidget(new FooterButton(x, y, w, BTN_H, Component.translatable("gui.yes_steve_model.review.try", PENDING_FOLDER), this::openInModelScreen));
        y += STEP;

        if (!e.isPrivate()) {
            int labelW = 40;
            int fx = x + labelW;
            int fw = w - labelW;
            List<String> options = categoryOptions();
            categoryIndex = Math.floorMod(categoryIndex, options.size());
            addRenderableWidget(new FooterButton(fx, y, 18, BTN_H, Component.literal("◀"), () -> cycleCategory(-1)));
            addRenderableWidget(new FooterButton(fx + 20, y, fw - 40, BTN_H, isOtherSelected() ? Component.translatable("gui.yes_steve_model.upload.other") : Component.literal(options.get(categoryIndex)), () -> cycleCategory(1)));
            addRenderableWidget(new FooterButton(fx + fw - 18, y, 18, BTN_H, Component.literal("▶"), () -> cycleCategory(1)));
            y += STEP;
            if (isOtherSelected()) {
                EditBox other = new EditBox(font, fx, y, fw, BTN_H, Component.translatable("gui.yes_steve_model.review.game_name"));
                other.setHint(Component.translatable("gui.yes_steve_model.review.game_name.hint"));
                other.setMaxLength(80); // server keeps 40 whole characters; 40 UTF-16 units could split an emoji
                other.setValue(otherGame);
                other.setResponder(v -> otherGame = v);
                addRenderableWidget(other);
                y += STEP;
            }
            EditBox characterBox = new EditBox(font, fx, y, fw, BTN_H, Component.translatable("gui.yes_steve_model.review.character"));
            characterBox.setMaxLength(80); // server keeps 40 whole characters; 40 UTF-16 units could split an emoji
            characterBox.setValue(character);
            characterBox.setResponder(v -> character = v);
            addRenderableWidget(characterBox);
            y += STEP + 2;
        }
        EditBox reasonBox = new EditBox(font, x, y, w, BTN_H, Component.translatable("gui.yes_steve_model.review.reason"));
        reasonBox.setHint(Component.translatable("gui.yes_steve_model.review.reason.hint"));
        reasonBox.setMaxLength(120);
        reasonBox.setValue(reason);
        reasonBox.setResponder(v -> reason = v);
        addRenderableWidget(reasonBox);
        y += STEP;
        int half = (w - 4) / 2;
        addRenderableWidget(new FooterButton(x, y, half, BTN_H + 2, Component.translatable("gui.yes_steve_model.review.approve"), this::approve));
        addRenderableWidget(new FooterButton(x + half + 4, y, w - half - 4, BTN_H + 2,
                Component.translatable(confirmReject ? "gui.yes_steve_model.review.reject.again" : "gui.yes_steve_model.review.reject"), this::reject));
    }

    private static String tr(String key, Object... values) {
        return Component.translatable("gui.yes_steve_model.review." + key, values).getString();
    }

    private static String kind(ModelReviewState.Entry e) {
        return Component.translatable(e.isPrivate() ? "gui.yes_steve_model.upload.private" : "gui.yes_steve_model.upload.public").getString();
    }

    private int actionsTop() {
        return top() + 18 + DETAIL_H;
    }

    private void onStateChanged() {
        if (McClient.screen(Minecraft.getInstance()) != this) {
            return;
        }
        String keep = selectedId;
        init();
        if (!keep.equals(selectedId)) {
            confirmReject = false;
        }
    }

    // ------------------------------------------------------------------ actions

    private void select(ModelReviewState.Entry e) {
        selectedId = e.id();
        confirmReject = false;
        reason = "";
        character = e.character();
        otherGame = "";
        List<String> options = categoryOptions();
        int index = options.indexOf(e.game());
        if (index >= 0) {
            categoryIndex = index;
        } else {
            categoryIndex = options.size() - 1;
            otherGame = e.game();
        }
    }

    private ModelReviewState.Entry selected() {
        for (ModelReviewState.Entry e : entries) {
            if (e.id().equals(selectedId)) {
                return e;
            }
        }
        return null;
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

    private void cycleCategory(int step) {
        categoryIndex = Math.floorMod(categoryIndex + step, categoryOptions().size());
        init();
    }

    private void openInModelScreen() {
        PlayerModelScreen.openAtFolder(PENDING_FOLDER + "/");
        McClient.setScreen(Minecraft.getInstance(), new PlayerModelScreen());
    }

    private void approve() {
        ModelReviewState.Entry e = selected();
        if (e == null) {
            return;
        }
        String game = "";
        if (!e.isPrivate()) {
            List<String> options = categoryOptions();
            game = isOtherSelected() ? otherGame.strip() : options.get(Math.floorMod(categoryIndex, options.size()));
            if (game.isEmpty()) {
                ModelReviewState.onResult(false, tr("need.game"));
                return;
            }
        }
        ModelReviewState.approve(e.id(), game, character.strip());
    }

    private void reject() {
        ModelReviewState.Entry e = selected();
        if (e == null) {
            return;
        }
        if (!confirmReject) {
            confirmReject = true;
            init();
            return;
        }
        confirmReject = false;
        ModelReviewState.reject(e.id(), reason.strip());
    }

    // ------------------------------------------------------------------ layout & rendering

    private int frameLeft() {
        return Math.max(0, (width - FRAME_W) / 2);
    }

    private int frameRight() {
        return Math.min(width, frameLeft() + FRAME_W);
    }

    private int frameTop() {
        return Math.max(0, (height - FRAME_H) / 2);
    }

    private int frameBottom() {
        return Math.min(height, frameTop() + FRAME_H);
    }

    private int top() {
        return frameTop() + 26;
    }

    private int listLeft() {
        return frameLeft() + 6;
    }

    private int listRight() {
        return frameLeft() + Math.max(160, Math.min(260, (frameRight() - frameLeft()) * 2 / 5));
    }

    private int detailLeft() {
        return listRight() + 6;
    }

    private int visibleRows() {
        return Math.max(1, (frameBottom() - top() - 26 - 18) / ROW_H);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float partial) {
        g.fill(0, 0, width, height, BACKDROP);
        text(g, font, tr("title"), frameLeft() + 8, frameTop() + 10, 200, TEXT);
        ModelReviewState.Info info = ModelReviewState.info();

        int left = listLeft();
        int right = listRight();
        int bottom = frameBottom() - 24;
        panel(g, font, left, top(), right, bottom, tr("pending"), tr("count", entries.size()));
        int top = top() + 18;
        int rows = visibleRows();
        scroll = Math.max(0, Math.min(scroll, Math.max(0, entries.size() - rows)));
        if (entries.isEmpty()) {
            text(g, font, tr("none"), left + 8, top + 6, right - left - 16, MUTED);
        }
        for (int i = 0; i < rows && scroll + i < entries.size(); i++) {
            ModelReviewState.Entry e = entries.get(scroll + i);
            int y = top + i * ROW_H;
            boolean hover = inside(mx, my, left, y, right - left, ROW_H);
            boolean sel = e.id().equals(selectedId);
            g.fill(left + 2, y, right - 4, y + ROW_H - 2, sel ? ROW_SELECTED : hover ? ROW_HOVER : ROW);
            text(g, font, e.name(), left + 6, y + 3, right - left - 60, TEXT);
            textRight(g, font, kind(e), right - 8, y + 3, 50, e.isPrivate() ? INFO : DIRTY);
            String sub = e.uploader() + (e.isPrivate() ? "" : " · " + e.game() + " · " + e.character());
            text(g, font, sub, left + 6, y + 13, right - left - 14, SUB);
        }
        scrollbar(g, right - 3, top, top + rows * ROW_H, entries.size(), rows, scroll);

        int dl = detailLeft();
        panel(g, font, dl, top(), frameRight() - 6, bottom, tr("details"), "");
        ModelReviewState.Entry e = selected();
        if (e != null) {
            int x = dl + 8;
            int w = frameRight() - x - 10;
            int y = top() + 21;
            text(g, font, e.name(), x, y, w, TEXT);
            y += 12;
            text(g, font, tr("uploader", e.uploader(), kind(e)), x, y, w, SUB);
            y += 11;
            text(g, font, e.isPrivate() ? tr("private.note", e.uploader()) : tr("filled", e.game(), e.character()), x, y, w, SUB);
            y += 11;
            text(g, font, tr("size", ModelUploadSession.formatBytes(e.size()),
                    new SimpleDateFormat("MM-dd HH:mm").format(new Date(e.submittedAt()))), x, y, w, SUB);
            y += 11;
            text(g, font, tr("id", e.modelId()), x, y, w, MUTED);
            if (!e.isPrivate()) {
                int fy = actionsTop() + STEP + 4;
                text(g, font, tr("category"), x, fy, 38, TEXT);
                fy += STEP;
                if (isOtherSelected()) {
                    text(g, font, tr("category.new"), x, fy, 38, TEXT);
                    fy += STEP;
                }
                text(g, font, tr("character"), x, fy, 38, TEXT);
            }
        } else if (info != null && !info.reviewer()) {
            text(g, font, tr("not_allowed"), dl + 8, top() + 24, frameRight() - dl - 20, ERROR);
        }

        String result = ModelReviewState.lastResult();
        if (!result.isEmpty()) {
            text(g, font, result, frameLeft() + 8, frameBottom() - 16, frameRight() - frameLeft() - 16, ModelReviewState.lastResultOk() ? OK : ERROR);
        }
        super.extractRenderState(g, mx, my, partial);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent e, boolean twice) {
        if (super.mouseClicked(e, twice)) {
            return true;
        }
        if (getFocused() instanceof EditBox) {
            setFocused(null);
        }
        int top = top() + 18;
        int rows = visibleRows();
        if (e.x() >= listLeft() && e.x() < listRight() && e.y() >= top && e.y() < top + rows * ROW_H) {
            int index = scroll + (int) ((e.y() - top) / ROW_H);
            if (index < entries.size()) {
                select(entries.get(index));
                init();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double h, double v) {
        if (x >= listLeft() && x < listRight()) {
            scroll = Math.max(0, scroll - (int) Math.signum(v));
            return true;
        }
        return false;
    }

    @Override
    public boolean keyPressed(KeyEvent e) {
        if (getFocused() instanceof EditBox box && box.isFocused() && e.isEscape()) {
            setFocused(null);
            return true;
        }
        return super.keyPressed(e);
    }

    @Override
    public void removed() {
        ModelReviewState.removeListener(listener);
    }

    @Override
    public void onClose() {
        McClient.setScreen(Minecraft.getInstance(), parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /** Opens the review screen and asks the server for fresh data. */
    public static void open(Screen parent) {
        ModelReviewState.clearLastResult();
        ModelReviewState.requestInfo();
        ModelReviewState.requestList();
        McClient.setScreen(Minecraft.getInstance(), new ModelReviewScreen(parent));
    }
}
