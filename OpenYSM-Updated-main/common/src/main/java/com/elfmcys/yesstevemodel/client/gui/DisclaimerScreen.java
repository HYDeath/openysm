package com.elfmcys.yesstevemodel.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

public class DisclaimerScreen extends Screen {

    private Checkbox checkbox;

    private int textY;

    private int textHeight;

    public DisclaimerScreen() {
        super(Component.literal("Disclaimer GUI"));
    }

    public void init() {
        clearWidgets();
        int size = this.font.split(Component.translatable("gui.yes_steve_model.disclaimer.text"), 400).size();
        Objects.requireNonNull(this.font);
        int i = (size * 9) + 20 + 20 + 10 + 20;
        this.textY = (this.width - 400) / 2;
        this.textHeight = (this.height - i) / 2;
        MutableComponent mutableComponentTranslatable = Component.translatable("gui.yes_steve_model.disclaimer.read");
        int iWidth = this.font.width(mutableComponentTranslatable);
        this.checkbox = Checkbox.builder(mutableComponentTranslatable, this.font)
                .pos((this.width - iWidth) / 2, (this.textHeight + i) - 50)
                .selected(hasAccepted())
                .onValueChange((cb, selected) -> {
                    // Persist acceptance the moment the box is ticked (file-based, no ForgeConfig needed).
                    if (selected) {
                        saveAccepted();
                    }
                })
                .build();
        addRenderableWidget(this.checkbox);
        addRenderableWidget(new Button.Builder(Component.translatable("gui.yes_steve_model.disclaimer.close"), button -> {
            if (this.checkbox.selected()) {
                saveAccepted();
                rip.ysm.compat.mc.McClient.setScreen(Minecraft.getInstance(), new PlayerModelScreen());
            } else {
                rip.ysm.compat.mc.McClient.setScreen(Minecraft.getInstance(), null);
            }
        }).size(300, 20).pos((this.width - 300) / 2, (this.textHeight + i) - 20).build());
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE) {
            onClose();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return true;
    }

    @Override
    public void onClose() {
        if ((this.checkbox != null && this.checkbox.selected()) || hasAccepted()) {
            saveAccepted();
        }
        rip.ysm.compat.mc.McClient.setScreen(Minecraft.getInstance(), null);
    }

    public void extractRenderState(GuiGraphicsExtractor guiGraphics, int mouseX, int mouseY, float partialTick) {
        extractBackground(guiGraphics, mouseX, mouseY, partialTick);
        super.extractRenderState(guiGraphics, mouseX, mouseY, partialTick);
        guiGraphics.textWithWordWrap(this.font, Component.translatable("gui.yes_steve_model.disclaimer.text"), this.textY, this.textHeight, 400, -1);
    }

    @Override
    protected void extractBlurredBackground(net.minecraft.client.gui.GuiGraphicsExtractor guiGraphics) {

    }

    public static boolean shouldShowDisclaimer() {
        return !hasAccepted();
    }

    private static boolean hasAccepted() {
        return Files.isRegularFile(statePath());
    }

    private static void saveAccepted() {
        try {
            Path path = statePath();
            Files.createDirectories(path.getParent());
            Files.writeString(path, "accepted=true\n");
        } catch (IOException ignored) {
        }
    }

    private static Path statePath() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("yes_steve_model").resolve("disclaimer.accepted");
    }

}
