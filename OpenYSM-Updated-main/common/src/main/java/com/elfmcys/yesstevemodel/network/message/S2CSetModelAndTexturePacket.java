package com.elfmcys.yesstevemodel.network.message;

import com.elfmcys.yesstevemodel.capability.PlayerCapability;
import com.elfmcys.yesstevemodel.client.ClientModelManager;
import com.elfmcys.yesstevemodel.client.UnconfirmedModels;
import com.elfmcys.yesstevemodel.event.EntityJoinCallbackEvent;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import rip.ysm.api.network.PacketContext;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

public class S2CSetModelAndTexturePacket {

    private static final ConcurrentMap<UUID, S2CSetModelAndTexturePacket> CLIENT_MODEL_STATE_CACHE = new ConcurrentHashMap<>();

    /** Those in it that come from the server before. */
    private static final UnconfirmedModels UNCONFIRMED = new UnconfirmedModels();

    private final int entityId;

    private final String modelId;

    private final String textureId;

    private final boolean disabled;

    private final S2CSyncPlayerStatePacket entityModelSync;

    public S2CSetModelAndTexturePacket(int entityId, String modelId, String textureId, boolean disabled, S2CSyncPlayerStatePacket playerState) {
        this.entityId = entityId;
        this.modelId = modelId;
        this.textureId = textureId;
        this.entityModelSync = playerState;
        this.disabled = disabled;
    }

    public static void encode(S2CSetModelAndTexturePacket other, FriendlyByteBuf friendlyByteBuf) {
        friendlyByteBuf.writeVarInt(other.entityId);
        friendlyByteBuf.writeUtf(other.modelId);
        friendlyByteBuf.writeUtf(other.textureId);
        friendlyByteBuf.writeBoolean(other.disabled);
        S2CSyncPlayerStatePacket.encode(other.entityModelSync, friendlyByteBuf);
    }

    public static S2CSetModelAndTexturePacket decode(FriendlyByteBuf friendlyByteBuf) {
        return new S2CSetModelAndTexturePacket(friendlyByteBuf.readVarInt(), friendlyByteBuf.readUtf(), friendlyByteBuf.readUtf(), friendlyByteBuf.readBoolean(), S2CSyncPlayerStatePacket.decode(friendlyByteBuf));
    }

    public static void handle(S2CSetModelAndTexturePacket other, PacketContext ctx) {
        if (ctx.isClientSide()) {
            EntityJoinCallbackEvent.addCallback(other.entityId, entity -> applyOnClient(entity, other));
        }
    }

    @Environment(EnvType.CLIENT)
    public static void applyOnClient(Entity entity, S2CSetModelAndTexturePacket other) {
        if (!(entity instanceof Player)) {
            return;
        }

        Optional<PlayerCapability> capability = PlayerCapability.get(entity);
        CLIENT_MODEL_STATE_CACHE.put(entity.getUUID(), other);
        UNCONFIRMED.confirmed(entity.getUUID());
        // 诊断：FancyNpcs 的 NPC 是包级假 ServerPlayer，能走到这里就说明整条玩家渲染链路对它成立。
        // 没有这行日志就意味着模型包根本没到，或实体还没进客户端世界。
        if (Boolean.getBoolean("ysm.debug.npc")) {
            com.elfmcys.yesstevemodel.YesSteveModel.LOGGER.info(
                    "[YSM][npc] model packet applied: entity={} uuid={} model={} texture={} capability={}",
                    entity.getId(), entity.getUUID(), other.modelId, other.textureId, capability.isPresent());
        }
        capability.ifPresent(cap -> applyToCapability(entity, cap, other, false));
    }

    /**
     * Replays the last model packet for this player onto a freshly created capability (the entity
     * object was replaced: respawn, dimension change). Only the appearance (model, texture, molang
     * variables) is restored. The cached packet's action field says what the player was doing when
     * that packet was sent, not now, so replaying it would stop whatever action is playing.
     */
    @Environment(EnvType.CLIENT)
    public static void applyCachedState(Entity entity, PlayerCapability capability) {
        if (!(entity instanceof Player)) {
            return;
        }
        S2CSetModelAndTexturePacket cached = CLIENT_MODEL_STATE_CACHE.get(entity.getUUID());
        if (cached != null) {
            applyToCapability(entity, capability, cached, true);
        }
    }

    public static void clearClientCache() {
        CLIENT_MODEL_STATE_CACHE.clear();
        UNCONFIRMED.serverChanged(Set.of());
    }

    /** What is known stays, so that nobody is seen in the plain skin until the next server tells who wears what. */
    public static void serverChanged() {
        UNCONFIRMED.serverChanged(CLIENT_MODEL_STATE_CACHE.keySet());
    }

    /**
     * Every second, once the server has sent its list of models: a player of whom it says nothing for a while wears no model here, whatever
     * the server before said. The own player is left alone, the client itself names that model to the server.
     */
    @Environment(EnvType.CLIENT)
    public static void dropUnconfirmed(Collection<? extends Player> players) {
        if (UNCONFIRMED.isEmpty()) {
            return;
        }
        Map<UUID, Player> others = new HashMap<>();
        for (Player player : players) {
            if (!player.isLocalPlayer()) {
                others.put(player.getUUID(), player);
            }
        }
        for (UUID uuid : UNCONFIRMED.overdue(others.keySet(), System.nanoTime())) {
            S2CSetModelAndTexturePacket old = CLIENT_MODEL_STATE_CACHE.remove(uuid);
            com.elfmcys.yesstevemodel.YesSteveModel.LOGGER.info("[YSM] This server says nothing about the model of player {}; it was {} on the server before", uuid, old == null ? null : old.modelId);
            PlayerCapability.get(others.get(uuid)).filter(cap -> old != null && old.modelId.equals(cap.getModelId())).ifPresent(PlayerCapability::resetModel);
        }
    }

    @Environment(EnvType.CLIENT)
    private static void applyToCapability(Entity entity, PlayerCapability capability, S2CSetModelAndTexturePacket state, boolean replay) {
        capability.initModelWithTexture(state.modelId, state.textureId);
        capability.setForceDisabled(state.disabled);
        S2CSyncPlayerStatePacket.handleCapability(entity, state.entityModelSync, !replay);
        ClientModelManager.loadCachedModelOnDemand(state.modelId, () -> {
            if (CLIENT_MODEL_STATE_CACHE.get(entity.getUUID()) != state) {
                return;
            }
            // The action may have arrived while the model was still loading (an NPC's standing animation is sent right
            // after its model). Re-initialising resets it, so a viewer entering range got the plain idle; keep it.
            String action = capability.currentOrPendingAction();
            capability.initModelWithTexture(state.modelId, state.textureId);
            capability.setForceDisabled(state.disabled);
            S2CSyncPlayerStatePacket.handleCapability(entity, state.entityModelSync, !replay);
            String after = capability.currentOrPendingAction();
            if (action != null && !action.isEmpty() && !"idle".equals(action) && (after == null || after.isEmpty() || "idle".equals(after))) {
                capability.requestModelSwitch(action);
            }
            if (Boolean.getBoolean("ysm.debug.npc")) {
                com.elfmcys.yesstevemodel.YesSteveModel.LOGGER.info("[YSM][npc] model loaded later: entity={} kept '{}' -> now '{}'",
                        entity.getId(), action, capability.currentOrPendingAction());
            }
        });
    }
}
