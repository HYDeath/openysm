package rip.ysm.compat.mc;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.toasts.ToastManager;
import net.minecraft.client.gui.screens.Overlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.util.Util;
import org.joml.Matrix4f;

import java.net.URI;
import java.nio.file.Path;
import java.util.Locale;

public final class McClient {
    private static volatile Boolean openGlBackend;

    private McClient() {
    }

    public static InputConstants.Type keyboard() {
        return InputConstants.Type.KEYSYM;
    }

    public static boolean isKeyDown(int key) {
        return InputConstants.isKeyDown(Minecraft.getInstance().getWindow(), key);
    }

    /** 26.1.2 still uses GLFW buttons: left is 0, right is 1. */
    public static boolean isBackClick(int button) {
        return button == 1;
    }

    /** Matches AbstractWidget.isValidClickButton on 26.1.2 (button == 0). */
    public static boolean isPrimaryButton(int button) {
        return button == 0;
    }

    public static boolean isSecondaryButton(int button) {
        return isBackClick(button);
    }

    /**
     * 页面背后的"毛玻璃"：两种渲染后端都用原版的整屏背景模糊（页面是先收集、后绘制的，这时直接用 GL 画会被盖掉）。
     * 原版一帧只允许模糊一次（第二次会抛 IllegalStateException），而 {@code Screen.extractBackground}
     * 本身就可能已经糊过了，所以抛了就当"已经模糊"。玩家把原版"菜单背景模糊"调成 0 时不糊。
     */
    public static void blurBackdrop(GuiGraphicsExtractor graphics) {
        if (Minecraft.getInstance().options.getMenuBackgroundBlurriness() < 1) {
            return;
        }
        try {
            graphics.blurBeforeThisStratum();
        } catch (IllegalStateException alreadyBlurred) {
            // 这一帧原版已经模糊过
        }
    }

    public static boolean isOpenGlBackend() {
        Boolean cached = openGlBackend;
        if (cached != null) {
            return cached;
        }
        Object device = RenderSystem.tryGetDevice();
        if (device == null) {
            return true;
        }
        String backend = backendName(device);
        boolean openGl = backend == null || backend.toLowerCase(Locale.ROOT).contains("opengl");
        openGlBackend = openGl;
        return openGl;
    }

    public static Screen screen(Minecraft minecraft) {
        return minecraft.screen;
    }

    public static Overlay overlay(Minecraft minecraft) {
        return minecraft.getOverlay();
    }

    public static ToastManager toasts(Minecraft minecraft) {
        return minecraft.getToastManager();
    }

    public static void setScreen(Minecraft minecraft, Screen screen) {
        minecraft.setScreen(screen);
    }

    public static Camera mainCamera(GameRenderer gameRenderer) {
        return gameRenderer.getMainCamera();
    }

    public static Matrix4f modelViewMatrix() {
        return RenderSystem.getModelViewMatrix();
    }

    public static void openUri(URI uri) {
        Util.getPlatform().openUri(uri);
    }

    public static void openPath(Path path) {
        Util.getPlatform().openPath(path);
    }

    public static int maxTextureSize(Object device) {
        return ((com.mojang.blaze3d.systems.GpuDevice) device).getMaxTextureSize();
    }

    public static String backendName(Object device) {
        return ((com.mojang.blaze3d.systems.GpuDevice) device).getBackendName();
    }
}
