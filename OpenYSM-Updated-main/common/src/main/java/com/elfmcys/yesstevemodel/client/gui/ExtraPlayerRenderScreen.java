package com.elfmcys.yesstevemodel.client.gui;

import com.elfmcys.yesstevemodel.client.renderer.ModelPreviewRenderer;
import rip.ysm.compat.mc.McClient;
import com.elfmcys.yesstevemodel.config.ExtraPlayerRenderConfig;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;


public class ExtraPlayerRenderScreen extends Screen {


    private int mouseStartX;

    private int mouseStartY;
    private float rotationX;
    private float rotationY;
    private boolean isDragging;
    private boolean isRightDragging;
    private int savedScreenWidth;
    private int savedScreenHeight;
    private boolean adaptedToScreen;
    private int offsetX;
    /** The mouse button that turns the figure; there is only one on Android. */
    private int turnButton;

    public ExtraPlayerRenderScreen() {
        super(Component.literal("YSM Extra Player Render Config GUI"));
        this.isDragging = false;
        this.isRightDragging = false;
        this.offsetX = 5;
        this.turnButton = InputConstants.MOUSE_BUTTON_RIGHT;
        this.mouseStartX = ExtraPlayerRenderConfig.PLAYER_POS_X.get().intValue();
        this.mouseStartY = ExtraPlayerRenderConfig.PLAYER_POS_Y.get().intValue();
        this.rotationX = ExtraPlayerRenderConfig.PLAYER_SCALE.get().floatValue();
        this.rotationY = ExtraPlayerRenderConfig.PLAYER_YAW_OFFSET.get().floatValue();
        this.savedScreenWidth = ExtraPlayerRenderConfig.PLAYER_SCREEN_WIDTH.get().intValue();
        this.savedScreenHeight = ExtraPlayerRenderConfig.PLAYER_SCREEN_HEIGHT.get().intValue();
        this.adaptedToScreen = false;
        if (PauseScreenButtonBuilder.isServerConnected()) {
            this.offsetX = 16;
            this.turnButton = InputConstants.MOUSE_BUTTON_LEFT;
        }
    }

    public void init() {
        clearWidgets();
        adaptTransformToScreenOnce();
        clampTransformToScreen();
        int i = -30;
        if (PauseScreenButtonBuilder.isServerConnected()) {
            addRenderableWidget(Button.builder(Component.translatable("controls.reset"), button -> {
                resetTransform();
            }).bounds((this.width / 2) - 50, this.height - 35, 100, 30).build());
            i = -60;
        }
        MutableComponent mutableComponentTranslatable = Component.translatable("gui.yes_steve_model.hide_or_show");
        int iWidth = this.font.width(mutableComponentTranslatable) + 24;
        addRenderableWidget(Checkbox.builder(mutableComponentTranslatable, this.font)
                .pos((this.width - iWidth) / 2, this.height + i)
                .selected(ExtraPlayerRenderConfig.DISABLE_PLAYER_RENDER.get().booleanValue())
                .onValueChange((cb, value) -> {
                    ExtraPlayerRenderConfig.DISABLE_PLAYER_RENDER.set(Boolean.valueOf(value));
                    ExtraPlayerRenderConfig.DISABLE_PLAYER_RENDER.save();
                })
                .build());
    }

    public void extractRenderState(GuiGraphicsExtractor guiGraphics, int mouseX, int mouseY, float partialTick) {
        adaptTransformToScreenSizeChange();
        clampTransformToScreen();
        int boxLeft = this.mouseStartX;
        int boxTop = this.mouseStartY;
        int boxRight = (int) (boxLeft + (this.rotationX));
        int boxBottom = (int) (boxTop + (this.rotationX * 2.0f));
        guiGraphics.verticalLine((this.width / 2) - 1, -2, this.height + 2, -1610612737);
        guiGraphics.horizontalLine(-2, this.width + 2, (this.height / 2) - 1, -1610612737);
        guiGraphics.verticalLine(10, -2, this.height + 2, -1610612737);
        guiGraphics.verticalLine(this.width - 10, -2, this.height + 2, -1610612737);
        guiGraphics.horizontalLine(-2, this.width + 2, 10, -1610612737);
        guiGraphics.horizontalLine(-2, this.width + 2, this.height - 10, -1610612737);
        guiGraphics.verticalLine(boxLeft, boxTop, boxBottom, -65536);
        guiGraphics.verticalLine(boxRight, boxTop, boxBottom, -65536);
        guiGraphics.horizontalLine(boxLeft, boxRight, boxTop, -65536);
        guiGraphics.horizontalLine(boxLeft, boxRight, boxBottom, -65536);
        guiGraphics.fillGradient(boxLeft, boxTop, boxRight, boxBottom, 1342177279, 1342177279);
        guiGraphics.fillGradient(boxLeft - this.offsetX, boxTop - this.offsetX, boxLeft + this.offsetX, boxTop + this.offsetX, -16711777, -16711777);
        guiGraphics.fillGradient(boxRight - this.offsetX, boxBottom - this.offsetX, boxRight + this.offsetX, boxBottom + this.offsetX, -16777057, -16777057);
        int tipY = 15;
        for (FormattedCharSequence formattedCharSequence : this.font.split(Component.translatable("gui.yes_steve_model.extra_player_render.tips"), 500)) {
            guiGraphics.text(this.font, formattedCharSequence, (this.width - 15) - this.font.width(formattedCharSequence), tipY, -1);
            tipY += 10;
        }
        if (Minecraft.getInstance().player != null && !ExtraPlayerRenderConfig.DISABLE_PLAYER_RENDER.get().booleanValue()) {
            ModelPreviewRenderer.submitPlayerOverlay(guiGraphics, Minecraft.getInstance().player, this.mouseStartX, this.mouseStartY, this.rotationX, this.rotationY, this.minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false));
        }
        super.extractRenderState(guiGraphics, mouseX, mouseY, partialTick);
    }

    @Override
    protected void extractBlurredBackground(net.minecraft.client.gui.GuiGraphicsExtractor guiGraphics) {

    }

    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mouseX = event.x();
        double mouseY = event.y();
        int button = event.button();
        boolean inLeftHandleX = ((double) (this.mouseStartX - this.offsetX)) < mouseX && mouseX < ((double) (this.mouseStartX + this.offsetX));
        boolean inLeftHandleY = ((double) (this.mouseStartY - this.offsetX)) < mouseY && mouseY < ((double) (this.mouseStartY + this.offsetX));
        if (McClient.isPrimaryButton(button) && inLeftHandleX && inLeftHandleY) {
            this.isDragging = true;
        }
        int rightHandleX = (int) (this.mouseStartX + (this.rotationX));
        int rightHandleY = (int) (this.mouseStartY + (this.rotationX * 2.0f));
        boolean inRightHandleX = ((double) (rightHandleX - this.offsetX)) < mouseX && mouseX < ((double) (rightHandleX + this.offsetX));
        boolean inRightHandleY = ((double) (rightHandleY - this.offsetX)) < mouseY && mouseY < ((double) (rightHandleY + this.offsetX));
        if (McClient.isPrimaryButton(button) && inRightHandleX && inRightHandleY) {
            this.isRightDragging = true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    public boolean mouseReleased(MouseButtonEvent event) {
        this.isDragging = false;
        this.isRightDragging = false;
        return super.mouseReleased(event);
    }

    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        double mouseX = event.x();
        double mouseY = event.y();
        if (this.isRightDragging) {
            this.rotationX = (float) Math.min(mouseX - this.mouseStartX, (mouseY - this.mouseStartY) / 2.0d);
            clampTransformToScreen();
            return true;
        }
        if (this.isDragging) {
            this.mouseStartX = (int) mouseX;
            this.mouseStartY = (int) mouseY;
            clampTransformToScreen();
            return true;
        }
        if (event.button() == this.turnButton) {
            this.rotationY += (float) (dragX * 2.0d);
            return true;
        }
        return false;
    }

    /** Alt+R. With Alt held no "r" is ever typed (nothing on Windows, another sign on a Mac), so it has to be the key itself. */
    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == InputConstants.KEY_R && event.hasAltDown()) {
            resetTransform();
            return true;
        }
        return super.keyPressed(event);
    }

    private void resetTransform() {
        this.mouseStartX = 10;
        this.mouseStartY = 10;
        this.rotationX = 40.0f;
        this.rotationY = 5.0f;
        this.savedScreenWidth = this.width;
        this.savedScreenHeight = this.height;
        this.adaptedToScreen = true;
        clampTransformToScreen();
    }

    private void adaptTransformToScreenOnce() {
        if (this.adaptedToScreen || this.width <= 0 || this.height <= 0) {
            return;
        }
        this.mouseStartX = ExtraPlayerRenderConfig.adaptBoxPosX(this.mouseStartX, this.rotationX, this.savedScreenWidth, this.width);
        this.mouseStartY = ExtraPlayerRenderConfig.adaptPosY(this.mouseStartY, this.savedScreenHeight, this.height);
        this.savedScreenWidth = this.width;
        this.savedScreenHeight = this.height;
        this.adaptedToScreen = true;
    }

    private void adaptTransformToScreenSizeChange() {
        if (this.width <= 0 || this.height <= 0 || this.savedScreenWidth == this.width && this.savedScreenHeight == this.height) {
            return;
        }
        this.mouseStartX = ExtraPlayerRenderConfig.adaptBoxPosX(this.mouseStartX, this.rotationX, this.savedScreenWidth, this.width);
        this.mouseStartY = ExtraPlayerRenderConfig.adaptPosY(this.mouseStartY, this.savedScreenHeight, this.height);
        this.savedScreenWidth = this.width;
        this.savedScreenHeight = this.height;
    }

    @Override
    public void resize(int width, int height) {
        super.resize(width, height);
        adaptTransformToScreenSizeChange();
        clampTransformToScreen();
    }

    private void clampTransformToScreen() {
        if (this.width <= 0 || this.height <= 0) {
            return;
        }
        this.rotationX = ExtraPlayerRenderConfig.clampScale(this.rotationX, this.width, this.height);
        this.mouseStartX = ExtraPlayerRenderConfig.clampPosX(this.mouseStartX, this.rotationX, this.width);
        this.mouseStartY = ExtraPlayerRenderConfig.clampPosY(this.mouseStartY, this.rotationX, this.height);
    }

    public void onClose() {
        clampTransformToScreen();
        ExtraPlayerRenderConfig.PLAYER_POS_X.set(Integer.valueOf(this.mouseStartX));
        ExtraPlayerRenderConfig.PLAYER_POS_Y.set(Integer.valueOf(this.mouseStartY));
        ExtraPlayerRenderConfig.PLAYER_SCALE.set(Double.valueOf(this.rotationX));
        ExtraPlayerRenderConfig.PLAYER_YAW_OFFSET.set(Double.valueOf(this.rotationY));
        ExtraPlayerRenderConfig.PLAYER_SCREEN_WIDTH.set(Integer.valueOf(this.width));
        ExtraPlayerRenderConfig.PLAYER_SCREEN_HEIGHT.set(Integer.valueOf(this.height));
        ExtraPlayerRenderConfig.PLAYER_POS_X.save();
        super.onClose();
    }
}
