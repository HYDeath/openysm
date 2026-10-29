package com.elfmcys.yesstevemodel.client.input;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.capability.PlayerCapability;
import com.elfmcys.yesstevemodel.client.model.ModelAssembly;
import com.elfmcys.yesstevemodel.geckolib3.core.controller.IAnimationController;
import com.elfmcys.yesstevemodel.geckolib3.core.controller.PredicateBasedController;
import com.elfmcys.yesstevemodel.geckolib3.core.controller.controllers.PlayerAnimationController;
import com.elfmcys.yesstevemodel.geckolib3.core.enums.AnimationState;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.util.StringPool;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.network.message.C2SJoinAnimationFollowPacket;
import com.elfmcys.yesstevemodel.network.message.C2SPlayAnimationByNamePacket;
import com.elfmcys.yesstevemodel.network.message.C2SPlayAnimationPacket;
import com.elfmcys.yesstevemodel.resource.models.ModelProperties;
import com.elfmcys.yesstevemodel.util.data.OrderedStringMap;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.apache.commons.lang3.StringUtils;
import rip.ysm.api.PlatformAPI;
import rip.ysm.api.client.KeyMappingFactory;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class JoinPlayerAnimationKey {
    private static final int KEY_EQUAL = 46;
    private static final int KEY_KP_EQUAL = 103;
    public static final KeyMapping KEY_MAPPING = KeyMappingFactory.createInGameNone("key.yes_steve_model.join_animation.desc", rip.ysm.compat.mc.McClient.keyboard(), KEY_EQUAL, KeyMappingFactory.YSM_CATEGORY);
    private static UUID followingPlayer;
    private static String lastFollowedAnimation = StringPool.EMPTY;
    private static long lastJoinSendTick = -1L;
    private static boolean lastEqualKeyDown;
    private static boolean lastMappedKeyDown;
    private static boolean announcedFollowing;
    private static float lastTargetAnimationTick = -1.0f;
    private static final Set<Integer> remoteMutedFollowers = ConcurrentHashMap.newKeySet();

    private JoinPlayerAnimationKey() {
    }

    public static void register() {
    }

    public static void tick(Minecraft minecraft) {
        if (PlatformAPI.isServer()) {
            return;
        }
        LocalPlayer localPlayer = minecraft.player;
        if (localPlayer == null) {
            return;
        }
        suppressMutedFollowerSounds(minecraft, localPlayer);
        boolean handledClick = false;
        while (KEY_MAPPING.consumeClick()) {
            onKeyInput(minecraft, localPlayer);
            handledClick = true;
        }
        boolean mappedKeyDown = KEY_MAPPING.isDown();
        boolean equalKeyDown = rip.ysm.compat.mc.McClient.isKeyDown(KEY_EQUAL)
                || rip.ysm.compat.mc.McClient.isKeyDown(KEY_KP_EQUAL);
        if (((mappedKeyDown && !lastMappedKeyDown) || (equalKeyDown && !lastEqualKeyDown)) && !handledClick) {
            onKeyInput(minecraft, localPlayer);
        }
        lastMappedKeyDown = mappedKeyDown;
        lastEqualKeyDown = equalKeyDown;
        if (followingPlayer == null || minecraft.level == null) {
            return;
        }
        if (localPlayer.isShiftKeyDown()) {
            clearFollow(localPlayer, true);
            return;
        }
        Player target = minecraft.level.players().stream()
                .filter(player -> followingPlayer.equals(player.getUUID()))
                .findFirst()
                .orElse(null);
        if (target == null || !target.isAlive()) {
            clearFollow(localPlayer, false);
            return;
        }
        PlayerCapability.get(target).ifPresent(targetCap -> {
            String animationKey = targetCap.getSelectedModelId();
            if (StringUtils.isBlank(animationKey)) {
                animationKey = StringPool.EMPTY;
            }
            boolean targetPlaying = targetCap.getAnimationState(PlayerAnimationController.CAP_CONTROLLER_KEY) != AnimationState.IDLE;
            float targetAnimationTick = getAnimationTick(targetCap);
            boolean restarted = targetPlaying && targetAnimationTick >= 0.0f && lastTargetAnimationTick > targetAnimationTick + 2.0f;
            if (!targetPlaying || "idle".equals(animationKey)) {
                if (!StringUtils.isBlank(lastFollowedAnimation)) {
                    followAnimation(localPlayer, targetCap, StringPool.EMPTY);
                }
                lastTargetAnimationTick = targetAnimationTick;
                return;
            }
            if (restarted || !animationKey.equals(lastFollowedAnimation)) {
                followAnimation(localPlayer, targetCap, animationKey);
            }
            lastTargetAnimationTick = targetAnimationTick;
        });
        if (localPlayer.tickCount % 80 == 0) {
            announceFollowing(true);
            showOverlay(Component.literal("YSM: 正在跟随表情动作，按蹲下取消。"));
        }
    }

    public static boolean isSuppressingLocalSounds(Entity entity) {
        Minecraft minecraft = Minecraft.getInstance();
        return entity != null && ((followingPlayer != null && minecraft.player != null && entity == minecraft.player) || remoteMutedFollowers.contains(entity.getId()));
    }

    public static void setRemoteFollowerMuted(int entityId, boolean muted) {
        if (muted) {
            remoteMutedFollowers.add(entityId);
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null && minecraft.level.getEntity(entityId) instanceof Player player) {
                PlayerCapability.get(player).ifPresent(PlayerCapability::stopAllSounds);
            }
        } else {
            remoteMutedFollowers.remove(entityId);
        }
    }

    private static void suppressMutedFollowerSounds(Minecraft minecraft, LocalPlayer localPlayer) {
        if (localPlayer.tickCount % 10 != 0) {
            return;
        }
        if (followingPlayer != null) {
            PlayerCapability.get(localPlayer).ifPresent(PlayerCapability::stopAllSounds);
        }
        if (minecraft.level == null || remoteMutedFollowers.isEmpty()) {
            return;
        }
        for (Integer entityId : remoteMutedFollowers) {
            if (minecraft.level.getEntity(entityId) instanceof Player player) {
                PlayerCapability.get(player).ifPresent(PlayerCapability::stopAllSounds);
            }
        }
    }

    private static void onKeyInput(Minecraft minecraft, LocalPlayer localPlayer) {
        if (rip.ysm.compat.mc.McClient.overlay(minecraft) != null || rip.ysm.compat.mc.McClient.screen(minecraft) != null) {
            return;
        }
        Player targetPlayer = getLookedAtPlayer(minecraft, localPlayer);
        if (localPlayer == null || targetPlayer == null) {
            showOverlay(Component.literal("YSM: 请看向要加入表情的玩家。"));
            return;
        }
        if (targetPlayer == localPlayer) {
            showOverlay(Component.literal("YSM: 请看向要加入表情的玩家。"));
            return;
        }
        followingPlayer = targetPlayer.getUUID();
        lastFollowedAnimation = StringPool.EMPTY;
        lastTargetAnimationTick = -1.0f;
        announceFollowing(true);
        showOverlay(Component.literal("YSM: 已加入 " + targetPlayer.getName().getString() + " 的表情动作，按蹲下取消。"));
        PlayerCapability.get(targetPlayer).ifPresent(targetCap -> {
            String animationKey = targetCap.getSelectedModelId();
            if (StringUtils.isBlank(animationKey) || "idle".equals(animationKey)) {
                return;
            }
            followAnimation(localPlayer, targetCap, animationKey);
        });
    }

    private static void clearFollow(LocalPlayer localPlayer, boolean notify) {
        followingPlayer = null;
        lastFollowedAnimation = StringPool.EMPTY;
        lastJoinSendTick = -1L;
        lastTargetAnimationTick = -1.0f;
        announceFollowing(false);
        if (notify) {
            showOverlay(Component.literal("YSM: 已取消表情动作跟随。"));
        }
    }

    private static void announceFollowing(boolean following) {
        if (announcedFollowing == following) {
            return;
        }
        announcedFollowing = following;
        if (following && Minecraft.getInstance().player != null) {
            PlayerCapability.get(Minecraft.getInstance().player).ifPresent(PlayerCapability::stopAllSounds);
        }
        NetworkHandler.sendToServer(new C2SJoinAnimationFollowPacket(following));
    }

    private static void followAnimation(LocalPlayer localPlayer, PlayerCapability targetCap, String animationKey) {
        if (lastJoinSendTick == localPlayer.tickCount) {
            return;
        }
        lastJoinSendTick = localPlayer.tickCount;
        if (StringUtils.isBlank(animationKey) || "idle".equals(animationKey)) {
            lastFollowedAnimation = StringPool.EMPTY;
            NetworkHandler.sendToServer(C2SPlayAnimationPacket.createDefault());
            return;
        }
        PlayerCapability.get(localPlayer).ifPresent(localCap -> {
            copyAnimationProgress(targetCap, localCap);
            if (joinAnimation(localPlayer, localCap, animationKey)) {
                lastFollowedAnimation = animationKey;
            }
        });
    }

    private static void copyAnimationProgress(PlayerCapability targetCap, PlayerCapability localCap) {
        IAnimationController<?> target = targetCap.getAnimationData().getAnimationControllerByName(PlayerAnimationController.CAP_CONTROLLER_KEY);
        IAnimationController<?> local = localCap.getAnimationData().getAnimationControllerByName(PlayerAnimationController.CAP_CONTROLLER_KEY);
        if (target instanceof PredicateBasedController<?> targetController && local instanceof PredicateBasedController<?> localController) {
            localController.setNextAnimationStartTick(targetController.getAnimationTick(targetCap.getSeekTime()));
        }
    }

    private static boolean joinAnimation(LocalPlayer localPlayer, PlayerCapability localCap, String animationKey) {
        ModelAssembly modelAssembly = localCap.getModelAssembly();
        if (modelAssembly == null) {
            return false;
        }
        ModelProperties properties = modelAssembly.getModelData().getModelProperties();
        if (localCap.getAnimation(animationKey) != null) {
            localCap.requestModelSwitch(animationKey);
            NetworkHandler.sendToServer(C2SPlayAnimationPacket.createDefault());
            NetworkHandler.sendToServer(new C2SPlayAnimationByNamePacket(animationKey));
            return true;
        }
        OrderedStringMap<String, String> defaultAnimations = properties.getExtraAnimation();
        int index = indexOf(defaultAnimations, animationKey);
        if (index >= 0) {
            play(index, StringPool.EMPTY);
            return true;
        }
        for (Map.Entry<String, OrderedStringMap<String, String>> entry : properties.getExtraAnimationClassify().entrySet()) {
            index = indexOf(entry.getValue(), animationKey);
            if (index >= 0) {
                play(index, entry.getKey());
                return true;
            }
        }
        showOverlay(Component.literal("YSM: 当前模型没有同名表情动作 " + animationKey));
        return false;
    }

    private static Player getLookedAtPlayer(Minecraft minecraft, LocalPlayer localPlayer) {
        if (minecraft.hitResult instanceof EntityHitResult entityHit && entityHit.getType() == HitResult.Type.ENTITY && entityHit.getEntity() instanceof Player player) {
            return player;
        }
        if (minecraft.level == null || localPlayer == null) {
            return null;
        }
        Vec3 eye = localPlayer.getEyePosition();
        Vec3 look = localPlayer.getViewVector(1.0f).normalize();
        Player best = null;
        double bestDistance = 6.0D;
        for (Player player : minecraft.level.players()) {
            if (player == localPlayer || !player.isAlive()) {
                continue;
            }
            Vec3 target = player.getBoundingBox().getCenter().subtract(eye);
            double distance = target.length();
            if (distance > bestDistance || distance <= 0.001D) {
                continue;
            }
            double angle = look.dot(target.normalize());
            if (angle > 0.985D) {
                best = player;
                bestDistance = distance;
            }
        }
        return best;
    }

    private static float getAnimationTick(PlayerCapability cap) {
        IAnimationController<?> controller = cap.getAnimationData().getAnimationControllerByName(PlayerAnimationController.CAP_CONTROLLER_KEY);
        if (controller instanceof PredicateBasedController<?> predicateController) {
            return predicateController.getAnimationTick(cap.getSeekTime());
        }
        return -1.0f;
    }

    private static void showOverlay(Component component) {
        if (Minecraft.getInstance().player != null) {
            Minecraft.getInstance().player.sendOverlayMessage(component);
        }
    }

    private static int indexOf(OrderedStringMap<String, String> animations, String animationKey) {
        for (int i = 0; i < animations.size(); i++) {
            if (animationKey.equals(animations.getKeyAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private static void play(int index, String category) {
        NetworkHandler.sendToServer(C2SPlayAnimationPacket.createDefault());
        NetworkHandler.sendToServer(new C2SPlayAnimationPacket(index, category));
    }
}
