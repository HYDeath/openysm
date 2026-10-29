package com.elfmcys.yesstevemodel.client.renderer;

import com.elfmcys.yesstevemodel.client.gui.ExtraPlayerRenderScreen;
import com.elfmcys.yesstevemodel.config.ExtraPlayerRenderConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import rip.ysm.api.client.HudOverlay;

public class ExtraPlayerOverlay implements HudOverlay {
    @Override
    public void render(GuiGraphicsExtractor guiGraphics, Font font, float partialTick, int screenWidth, int screenHeight) {
        Minecraft minecraft;
        LocalPlayer localPlayer;
        if (ExtraPlayerRenderConfig.DISABLE_PLAYER_RENDER.get() || (localPlayer = (minecraft = Minecraft.getInstance()).player) == null || (rip.ysm.compat.mc.McClient.screen(minecraft) instanceof ExtraPlayerRenderScreen)) {
            return;
        }
        int savedWidth = ExtraPlayerRenderConfig.PLAYER_SCREEN_WIDTH.get();
        int savedHeight = ExtraPlayerRenderConfig.PLAYER_SCREEN_HEIGHT.get();
        float scale = ExtraPlayerRenderConfig.clampScale(ExtraPlayerRenderConfig.PLAYER_SCALE.get().floatValue(), screenWidth, screenHeight);
        int x = ExtraPlayerRenderConfig.adaptBoxPosX(ExtraPlayerRenderConfig.PLAYER_POS_X.get(), scale, savedWidth, screenWidth);
        int y = ExtraPlayerRenderConfig.adaptPosY(ExtraPlayerRenderConfig.PLAYER_POS_Y.get(), savedHeight, screenHeight);
        x = ExtraPlayerRenderConfig.clampPosX(x, scale, screenWidth);
        y = ExtraPlayerRenderConfig.clampPosY(y, scale, screenHeight);
        ModelPreviewRenderer.submitPlayerOverlay(guiGraphics, localPlayer, x, y, scale, ExtraPlayerRenderConfig.PLAYER_YAW_OFFSET.get().floatValue(), minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false));
    }
}
