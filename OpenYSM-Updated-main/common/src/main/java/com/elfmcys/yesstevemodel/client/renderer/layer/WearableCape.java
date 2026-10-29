package com.elfmcys.yesstevemodel.client.renderer.layer;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.entity.CustomPlayerEntity;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;

/**
 * Cape texture the vanilla cape and the unskinned elytra both sample.
 * Server skins often arrive without a cape; the local player's own account cape fills that gap.
 */
public final class WearableCape {
    private static final long RETRY_MS = 120_000L;

    private static final String PENDING = "pending";

    private static volatile Identifier accountCape;
    private static volatile boolean accountSettled;
    private static volatile boolean inflight;
    private static volatile long nextTry;

    private static String capeReason = PENDING;
    private static String elytraReason = PENDING;
    private static String logged = "";

    private WearableCape() {
    }

    /** Molang {@code ysm.has_cape} for the local player when the server skin omitted the cape. */
    public static boolean modelHasCape(net.minecraft.client.player.AbstractClientPlayer player) {
        if (!(player instanceof LocalPlayer) || !accountFallback()) {
            return false;
        }
        requestAccountCape();
        return accountCape != null;
    }

    public static Identifier capeTexture(AvatarRenderState state, CustomPlayerEntity entity) {
        if (state != null && state.showCape && state.skin != null && state.skin.cape() != null) {
            return state.skin.cape().texturePath();
        }
        if (entity == null || !(entity.getEntity() instanceof AbstractClientPlayer player)) {
            return null;
        }
        if (!player.isModelPartShown(PlayerModelPart.CAPE)) {
            return null;
        }
        PlayerSkin skin = player.getSkin();
        if (skin != null && skin.cape() != null) {
            return skin.cape().texturePath();
        }
        if (player instanceof LocalPlayer && accountFallback()) {
            requestAccountCape();
            return accountCape;
        }
        return null;
    }

    /** Why {@link #capeTexture} just returned null. Meaningful on the render thread only. */
    public static String missReason(AvatarRenderState state, CustomPlayerEntity entity) {
        if (entity == null || !(entity.getEntity() instanceof AbstractClientPlayer player)) {
            return "not-player";
        }
        if (!player.isModelPartShown(PlayerModelPart.CAPE)) {
            return "cape-part-off";
        }
        if (player instanceof LocalPlayer && accountFallback() && !accountSettled) {
            return "account-pending";
        }
        return "no-cape-texture";
    }

    public static void cape(CustomPlayerEntity entity, String reason) {
        note(entity, reason, null);
    }

    public static void elytra(CustomPlayerEntity entity, String reason) {
        note(entity, null, reason);
    }

    private static void note(CustomPlayerEntity entity, String cape, String elytra) {
        if (entity == null || !(entity.getEntity() instanceof LocalPlayer)) {
            return;
        }
        if (cape != null) {
            capeReason = cape;
        }
        if (elytra != null) {
            elytraReason = elytra;
        }
        String line = capeReason + "|" + elytraReason;
        if (line.equals(logged)) {
            return;
        }
        logged = line;
        YesSteveModel.LOGGER.info("[YSM] wear cape={} elytra={}", capeReason, elytraReason);
    }

    private static boolean accountFallback() {
        if (GeneralConfig.LOCAL_ACCOUNT_CAPE_FALLBACK == null) {
            return true;
        }
        try {
            return Boolean.TRUE.equals(GeneralConfig.LOCAL_ACCOUNT_CAPE_FALLBACK.get());
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static void requestAccountCape() {
        long now = System.currentTimeMillis();
        if (inflight || now < nextTry) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getGameProfile() == null) {
            return;
        }
        inflight = true;
        nextTry = now + RETRY_MS;
        minecraft.getSkinManager().get(minecraft.getGameProfile()).whenComplete((optional, error) -> {
            inflight = false;
            accountSettled = true;
            if (error != null || optional == null || optional.isEmpty() || optional.get().cape() == null) {
                accountCape = null;
                return;
            }
            accountCape = optional.get().cape().texturePath();
        });
    }
}
