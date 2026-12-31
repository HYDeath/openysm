package com.elfmcys.yesstevemodel.capability.fabric.client;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.capability.PlayerCapability;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import com.elfmcys.yesstevemodel.network.message.S2CSetModelAndTexturePacket;
import com.elfmcys.yesstevemodel.util.GoneEntries;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

public final class PlayerCapabilityClientStore {

    private static final ConcurrentMap<UUID, PlayerCapability> STORE = new ConcurrentHashMap<>();
    private static final Set<String> DUPLICATE_UUID_WARNINGS = ConcurrentHashMap.newKeySet();
    private static final Set<String> REPLACEMENT_WARNINGS = ConcurrentHashMap.newKeySet();

    private static final GoneEntries<PlayerCapability> GONE = new GoneEntries<>(20 * 60);

    private PlayerCapabilityClientStore() {
    }

    public static Optional<PlayerCapability> get(Player player) {
        if (!(player instanceof AbstractClientPlayer)) {
            return Optional.empty();
        }
        UUID uuid = player.getUUID();
        PlayerCapability existing = STORE.get(uuid);
        if (existing != null && existing.entity == player) {
            return Optional.of(existing);
        }

        LocalPlayer localPlayer = Minecraft.getInstance().player;
        if (localPlayer != null && player != localPlayer && uuid.equals(localPlayer.getUUID())) {
            warnDuplicateUuid(player, localPlayer);
            return Optional.empty();
        }

        if (existing != null && existing.entity != player) {
            warnCapabilityReplacement(player, existing);
        }

        PlayerCapability fresh = new PlayerCapability(player);
        STORE.put(uuid, fresh);
        S2CSetModelAndTexturePacket.applyCachedState(player, fresh);
        return Optional.of(fresh);
    }

    /** Players who are gone: whoever comes back is a new object, and gets the model from the last packet about them. */
    public static void sweep(long tick) {
        GONE.sweep(STORE, cap -> !cap.isLocalPlayer && cap.entity != Minecraft.getInstance().player && EntityStore.isGone(cap), tick);
    }

    public static void clear() {
        STORE.clear();
        S2CSetModelAndTexturePacket.clearClientCache();
    }

    public static void collectActiveModelIds(Set<String> out) {
        Player self = Minecraft.getInstance().player;
        double pinDistanceSqr = pinDistanceSqr();
        for (PlayerCapability cap : STORE.values()) {
            if (cap == null || cap.entity == null) {
                continue;
            }
            if (cap.entity.isRemoved() && !cap.isLocalPlayer) {
                continue;
            }
            if (pinDistanceSqr > 0.0d && self != null && cap.entity != self) {
                if (cap.entity.level() != self.level() || cap.entity.distanceToSqr(self) > pinDistanceSqr) {
                    continue;
                }
            }
            if (cap.isModelActive()) {
                addModelId(out, cap.getModelId());
            }
            if (cap.isLocalPlayer) {
                addModelId(out, cap.getModelId());
                addModelId(out, cap.selectedModelId);
            }
        }
    }

    /** 0 pins every player. Otherwise the render cutoff plus a margin, so a model is not evicted while still drawn. */
    private static double pinDistanceSqr() {
        int blocks = 160;
        if (GeneralConfig.MODEL_RENDER_DISTANCE != null) {
            try {
                int configured = GeneralConfig.MODEL_RENDER_DISTANCE.get();
                blocks = configured <= 0 ? 0 : configured + 32;
            } catch (Throwable ignored) {
                blocks = 160;
            }
        }
        return blocks <= 0 ? 0.0d : (double) blocks * (double) blocks;
    }

    private static void addModelId(Set<String> out, String id) {
        if (id != null && !id.isBlank()) {
            out.add(id);
        }
    }

    private static void warnDuplicateUuid(Player player, LocalPlayer localPlayer) {
        String playerClass = player.getClass().getName();
        if (DUPLICATE_UUID_WARNINGS.add(playerClass)) {
            YesSteveModel.LOGGER.warn(
                    "[YSM] Ignoring capability lookup for same-UUID non-local player object: class={} id={} spectator={} localClass={}",
                    playerClass,
                    player.getId(),
                    player.isSpectator(),
                    localPlayer.getClass().getName(),
                    new Throwable("Same UUID as the current client player")
            );
        }
    }

    private static void warnCapabilityReplacement(Player player, PlayerCapability existing) {
        String playerClass = player.getClass().getName();
        if (REPLACEMENT_WARNINGS.add(playerClass)) {
            Player oldEntity = existing.entity;
            YesSteveModel.LOGGER.warn(
                    "[YSM] Replacing cached player capability: newClass={} newId={} newSpectator={} oldClass={} oldId={}",
                    playerClass,
                    player.getId(),
                    player.isSpectator(),
                    oldEntity == null ? "<null>" : oldEntity.getClass().getName(),
                    oldEntity == null ? -1 : oldEntity.getId(),
                    new Throwable("Player capability entity instance changed")
            );
        }
    }
}
