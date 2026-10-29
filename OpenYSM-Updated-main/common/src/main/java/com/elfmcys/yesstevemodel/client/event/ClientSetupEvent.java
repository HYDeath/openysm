package com.elfmcys.yesstevemodel.client.event;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.animation.AnimationRegister;
import com.elfmcys.yesstevemodel.client.input.AnimationRouletteKey;
import com.elfmcys.yesstevemodel.client.input.DebugAnimationKey;
import com.elfmcys.yesstevemodel.client.input.ExtraAnimationKey;
import com.elfmcys.yesstevemodel.client.input.ExtraPlayerRenderKey;
import com.elfmcys.yesstevemodel.client.input.JoinPlayerAnimationKey;
import com.elfmcys.yesstevemodel.client.input.PlayerModelToggleKey;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.architectury.event.events.client.ClientLifecycleEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;

import rip.ysm.api.client.KeyMappingFactory;
import rip.ysm.api.PlatformAPI;
import net.minecraft.client.KeyMapping;

public final class ClientSetupEvent {

    private ClientSetupEvent() {
    }

    public static void register() {
        registerKeyMappings();
        if (YesSteveModel.isAvailable()) {
            AnimationRegister.registerAnimationState();
        }
        ClientLifecycleEvent.CLIENT_STARTED.register(client -> {
            rip.ysm.diag.UiTrace.startup();
            repairNegativeKeys();
            if (!YesSteveModel.isAvailable()) {
                return;
            }
            checkNativeInitialization();
        });
    }

    private static void registerKeyMappings() {
        KeyMappingFactory.register(PlayerModelToggleKey.KEY_MAPPING);
        KeyMappingFactory.register(JoinPlayerAnimationKey.KEY_MAPPING);
        YesSteveModel.LOGGER.info("Registered YSM join animation key mapping");
        if (!YesSteveModel.isAvailable()) {
            return;
        }
        KeyMappingFactory.register(AnimationRouletteKey.KEY_ROULETTE);
        KeyMappingFactory.register(AnimationRouletteKey.KEY_LOCK);
        KeyMappingFactory.register(DebugAnimationKey.KEY_MAPPING);
        KeyMappingFactory.register(ExtraPlayerRenderKey.KEY_MAPPING);
        for (KeyMapping mapping : ExtraAnimationKey.getKeyMappings()) {
            KeyMappingFactory.register(mapping);
        }
    }

    public static Object nativeClientInit() {
        try {
            if (!usesOpenGlBackend()) {
                var device = RenderSystem.tryGetDevice();
                if (device == null) {
                    return Component.literal("YSM: graphics device not available");
                }
                if (rip.ysm.compat.mc.McClient.maxTextureSize(device) <= 0) {
                    return Component.literal("YSM: graphics device reports no texture size");
                }
                return null;
            }
            int maxTexSize = GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE);
            if (maxTexSize <= 0) {
                return Component.literal("YSM: OpenGL context not available");
            }
            // 原始C++碼檢查了GL20（著色器）和 GL30（VAO）的可用性
            try {
                int testShader = GL20.glCreateShader(GL20.GL_VERTEX_SHADER);
                if (testShader != 0) {
                    GL20.glDeleteShader(testShader);
                }
            } catch (Exception e) {
                return Component.literal("YSM: GL20 (shaders) not available");
            }

            // 预載入default模型，延遲至第一次渲染tick
            // 不能在FMLClientSetupEvent中同步執行ModelAssembler，會導致StackOverflow
            //ClientModelManager.schedulePreloadDefaultModel();
            return null; // 成功
        } catch (Exception e) {
            return Component.literal("YSM Client Init Failed: " + e.getMessage());
        }
    }

    private static boolean usesOpenGlBackend() {
        return rip.ysm.compat.mc.McClient.isOpenGlBackend();
    }

    private static void repairNegativeKeys() {
        repair(PlayerModelToggleKey.KEY_MAPPING);
        repair(JoinPlayerAnimationKey.KEY_MAPPING);
        if (!YesSteveModel.isAvailable()) {
            return;
        }
        repair(AnimationRouletteKey.KEY_ROULETTE);
        repair(AnimationRouletteKey.KEY_LOCK);
        repair(DebugAnimationKey.KEY_MAPPING);
        repair(ExtraPlayerRenderKey.KEY_MAPPING);
        for (KeyMapping mapping : ExtraAnimationKey.getKeyMappings()) {
            repair(mapping);
        }
    }

    private static void repair(KeyMapping mapping) {
        String saved = mapping.saveString();
        if (saved != null && saved.contains(".-")) {
            mapping.setKey(InputConstants.UNKNOWN);
        }
    }

    private static void checkNativeInitialization() {
        Component component = (Component) nativeClientInit();
        if (component != null) {
            throw new RuntimeException("YSM Client Initialization Failed: " + component.getString(256));
        }
    }

    // 這裡本來有一個native方法，可能是運行時會初始化載入模型
}
