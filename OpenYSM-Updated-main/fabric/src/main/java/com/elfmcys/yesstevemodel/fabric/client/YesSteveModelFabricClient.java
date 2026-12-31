package com.elfmcys.yesstevemodel.fabric.client;

import com.elfmcys.yesstevemodel.capability.fabric.client.PlayerCapabilityClientStore;
import com.elfmcys.yesstevemodel.capability.fabric.client.ProjectileCapabilityClientStore;
import com.elfmcys.yesstevemodel.capability.fabric.client.VehicleCapabilityClientStore;
import com.elfmcys.yesstevemodel.client.ClientModelManager;
import com.elfmcys.yesstevemodel.client.renderer.AnimationDebugOverlay;
import com.elfmcys.yesstevemodel.client.renderer.ExtraPlayerOverlay;
import com.elfmcys.yesstevemodel.client.renderer.ModelSyncStateOverlay;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import rip.ysm.api.client.HudOverlay;
import rip.ysm.compat.firstperson.FirstPersonCompat;

public final class YesSteveModelFabricClient implements ClientModInitializer {
    private static final int SWEEP_TICKS = 200;

    private static long ticks;

    @Override
    public void onInitializeClient() {
        EtfStackLogFilter.install();
        HudOverlay debugOverlay = AnimationDebugOverlay.createOverlay();
        HudOverlay loadingOverlay = new ExtraPlayerOverlay();
        HudOverlay syncOverlay = new ModelSyncStateOverlay();
        HudElementRegistry.attachElementAfter(VanillaHudElements.CHAT, Identifier.fromNamespaceAndPath("yes_steve_model", "overlays"), (guiGraphics, tickDelta) -> {
            Minecraft mc = Minecraft.getInstance();
            int w = mc.getWindow().getGuiScaledWidth();
            int h = mc.getWindow().getGuiScaledHeight();
            float partial = tickDelta.getGameTimeDeltaPartialTick(false);
            debugOverlay.render(guiGraphics, mc.font, partial, w, h);
            loadingOverlay.render(guiGraphics, mc.font, partial, w, h);
            syncOverlay.render(guiGraphics, mc.font, partial, w, h);
        });

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (++ticks % 20 == 0) {
                ClientModelManager.everySecond();
            }
            if (ticks % SWEEP_TICKS == 0) {
                PlayerCapabilityClientStore.sweep(ticks);
                VehicleCapabilityClientStore.sweep(ticks);
                ProjectileCapabilityClientStore.sweep(ticks);
            }
        });

        ClientModelManager.loadDefaultModel();
        FirstPersonCompat.isLoaded();
    }
}
