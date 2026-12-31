package rip.ysm.compat.gun.tacz.fabric;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.animation.IAnimationPredicate;
import com.elfmcys.yesstevemodel.client.animation.molang.CtrlBinding;
import com.elfmcys.yesstevemodel.client.entity.LivingAnimatable;
import com.elfmcys.yesstevemodel.geckolib3.core.builder.Animation;
import com.elfmcys.yesstevemodel.geckolib3.core.builder.ILoopType;
import com.elfmcys.yesstevemodel.geckolib3.core.controller.PredicateBasedController;
import com.elfmcys.yesstevemodel.geckolib3.core.enums.AnimationState;
import com.elfmcys.yesstevemodel.geckolib3.core.enums.PlayState;
import com.elfmcys.yesstevemodel.geckolib3.core.event.predicate.AnimationEvent;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.util.StringPool;
import com.elfmcys.yesstevemodel.geckolib3.geo.animated.AnimatedGeoModel;
import com.mojang.blaze3d.vertex.PoseStack;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemStack;
import rip.ysm.compat.gun.tacz.ConditionTAC;
import rip.ysm.compat.gun.tacz.Lookups;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

public final class TacCompatImpl {
    private static final String MOD_ID = "tacz";
    // 诊断开关：JVM 参数 -Dysm.taczCompatDiag=true 优先；但部分启动器会把 -D 误当成程序参数忽略
    // （日志出现 "Completely ignored arguments: [-Dysm.taczCompatDiag=true]"），此时该 property 恒为空。
    // 因此增加两条不依赖 JVM 参数区的回退：环境变量 YSM_TACZ_COMPAT_DIAG=true，
    // 或游戏运行目录下存在标记文件 ysm_tacz_diag.flag。任一命中即开启。
    private static final boolean DIAGNOSTICS = resolveDiagnostics();

    private static boolean resolveDiagnostics() {
        if (Boolean.getBoolean("ysm.taczCompatDiag")) {
            return true;
        }
        String env = System.getenv("YSM_TACZ_COMPAT_DIAG");
        if (env != null && env.equalsIgnoreCase("true")) {
            return true;
        }
        try {
            return FabricLoader.getInstance().getGameDir().resolve("ysm_tacz_diag.flag").toFile().exists();
        } catch (Throwable ignored) {
            return false;
        }
    }
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();
    /**
     * Actions first seen more than one tick after their start begin at their elapsed playhead. Timeline actions
     * from the server are back-dated by the server-side elapsed time plus half the round trip, so this also
     * compensates network delay for observers.
     */
    private static final long LATE_START_THRESHOLD_MS = 50L;
    /** Last bridge sequence applied per YSM controller (body and first-person arms are separate controllers). */
    private static final Map<Object, Long> APPLIED_SEQUENCES = Collections.synchronizedMap(new WeakHashMap<>());
    /** Per-entity record of which bridge action the synchronized TACZ state was observed for. */
    private static final Map<UUID, SyncTrack> SYNC_TRACKS = new ConcurrentHashMap<>();
    private static volatile BridgeMethods bridgeMethodsCache;
    private static volatile boolean bridgeMethodsResolved;
    private static Boolean loadedCache;

    private TacCompatImpl() {
    }

    public static boolean isLoaded() {
        if (loadedCache == null) {
            loadedCache = FabricLoader.getInstance().isModLoaded(MOD_ID);
            diagnostic("startup", "modLoaded=" + loadedCache + " implementation=" + codeSource(TacCompatImpl.class));
        }
        return loadedCache;
    }

    public static boolean isLocalPlayerAiming() {
        LocalPlayer player = Minecraft.getInstance().player;
        return isLoaded() && player != null && Boolean.TRUE.equals(clientIsAim(player));
    }

    public static void registerControllerFunctions(CtrlBinding binding) {
        if (!isLoaded()) {
            registerEmpty(binding);
            return;
        }
        try {
            binding.livingEntityVar("tac_hold_gun", ctx -> isTaczGun(rip.ysm.compat.gun.tacz.TacCompat.rebuildProxyItem(ctx.entity().getMainHandItem())));
            binding.livingEntityVar("tac_gun_type", ctx -> valueOrEmpty(getGunType(rip.ysm.compat.gun.tacz.TacCompat.rebuildProxyItem(ctx.entity().getMainHandItem()))));
            binding.livingEntityVar("tac_gun_id", ctx -> valueOrEmpty(getGunIdString(rip.ysm.compat.gun.tacz.TacCompat.rebuildProxyItem(ctx.entity().getMainHandItem()))));
            binding.livingEntityVar("tac_is_fire", ctx -> "fire".equals(bridgeAction(ctx.entity())) || getShootCooldown(ctx.entity()) > 0);
            binding.livingEntityVar("tac_is_aim", ctx -> isAiming(ctx.entity(), gunOperator(ctx.entity())));
            binding.livingEntityVar("tac_is_reload", ctx -> "reload".equals(bridgeAction(ctx.entity())) || hasPositiveCooldown(gunOperator(ctx.entity()), "getSynReloadState"));
            binding.livingEntityVar("tac_is_melee", ctx -> isBridgeMelee(ctx.entity()) || hasPositiveCooldown(gunOperator(ctx.entity()), "getSynMeleeCoolDown"));
            binding.livingEntityVar("tac_is_draw", ctx -> isDrawing(ctx.entity(), gunOperator(ctx.entity())));
            binding.livingEntityVar("tac_fire_mode", ctx -> valueOrEmpty(getFireMode(ctx.entity().getMainHandItem())));
            diagnostic("binding", "registered TACZ controller variables");
        } catch (Throwable error) {
            failure("binding", error);
            registerEmpty(binding);
        }
    }

    private static String valueOrEmpty(String value) {
        return value == null ? StringPool.EMPTY : value;
    }

    private static void registerEmpty(CtrlBinding binding) {
        binding.livingEntityVar("tac_hold_gun", ctx -> false);
        binding.livingEntityVar("tac_gun_type", ctx -> StringPool.EMPTY);
        binding.livingEntityVar("tac_gun_id", ctx -> StringPool.EMPTY);
        binding.livingEntityVar("tac_is_fire", ctx -> false);
        binding.livingEntityVar("tac_is_aim", ctx -> false);
        binding.livingEntityVar("tac_is_reload", ctx -> false);
        binding.livingEntityVar("tac_is_melee", ctx -> false);
        binding.livingEntityVar("tac_is_draw", ctx -> false);
        binding.livingEntityVar("tac_fire_mode", ctx -> StringPool.EMPTY);
    }

    public static boolean isGunItem(ItemStack stack) {
        return isLoaded() && isTaczGun(rip.ysm.compat.gun.tacz.TacCompat.rebuildProxyItem(stack));
    }

    public static void applyItemTransform(ItemStack stack, AnimatedGeoModel model, LivingEntity entity, PoseStack poseStack, int packedLightIn, float partialTicks) {
    }

    public static PlayState handleTaczAnimState(LivingEntity entity, AnimationEvent<? extends LivingAnimatable<?>> event, String animation, ILoopType loopType) {
        if (!isLoaded() || entity == null || !isTaczGun(rip.ysm.compat.gun.tacz.TacCompat.rebuildProxyItem(entity.getMainHandItem())) || animation == null) {
            return null;
        }
        String candidate = animation.startsWith("tac:") ? animation : "tac:" + animation;
        return playIfPresent(event, candidate, loopType);
    }

    public static PlayState handleGunHoldAnimState(ItemStack stack, AnimationEvent<? extends LivingAnimatable<?>> event) {
        stack = rip.ysm.compat.gun.tacz.TacCompat.rebuildProxyItem(stack);
        if (!isLoaded() || !isTaczGun(stack)) {
            return null;
        }
        LivingEntity entity = ((LivingAnimatable<?>) event.getAnimatable()).getEntity();
        if (entity == null) {
            return null;
        }
        Object operator = gunOperator(entity);
        String type = normalizeGunType(getGunType(stack));
        if (!entity.isSwimming() && entity.getPose() == Pose.SWIMMING) {
            return playGunAnimation(event, Math.abs(event.getLimbSwingAmount()) > 0.05f ? "tac:climb:" : "tac:climbing:", type, ILoopType.EDefaultLoopTypes.LOOP);
        }
        if (isAiming(entity, operator)) {
            return playGunAnimation(event, "tac:aim:", type, ILoopType.EDefaultLoopTypes.LOOP);
        }
        if (entity.onGround() && entity.isSprinting()) {
            return playGunAnimation(event, "tac:run:", type, ILoopType.EDefaultLoopTypes.LOOP);
        }
        return playGunAnimation(event, "tac:hold:", type, ILoopType.EDefaultLoopTypes.LOOP);
    }

    public static PlayState handleGunActionAnimState(ItemStack stack, AnimationEvent<? extends LivingAnimatable<?>> event) {
        stack = rip.ysm.compat.gun.tacz.TacCompat.rebuildProxyItem(stack);
        if (!isLoaded() || !isTaczGun(stack)) {
            return null;
        }
        LivingEntity entity = ((LivingAnimatable<?>) event.getAnimatable()).getEntity();
        if (entity == null) {
            return null;
        }
        Object operator = gunOperator(entity);
        String type = normalizeGunType(getGunType(stack));
        BridgeAction bridge = bridgeSnapshot(entity);
        boolean syncedReload = hasPositiveCooldown(operator, "getSynReloadState");
        boolean syncedMelee = hasPositiveCooldown(operator, "getSynMeleeCoolDown");
        SyncTrack track = SYNC_TRACKS.computeIfAbsent(entity.getUUID(), id -> new SyncTrack());
        track.observe(bridge, syncedReload, syncedMelee);
        reportEndedAction(entity, track, bridge);

        // Step C (docs/INVESTIGATION_YSM_TACZ.md): TACZ's synchronized state owns an action while it exists.
        // A bridge action only overrides it when it is newer input (fire/melee interrupting a reload).
        if (syncedReload && !(bridge != null && !"reload".equals(bridge.name()) && bridge.sequence() > track.reloadStartSequence)) {
            return playAction(event, "tac:reload:", type, operator, matching(bridge, "reload"), "synced");
        }
        if (syncedMelee && !(bridge != null && !isMelee(bridge.name()) && bridge.sequence() > track.meleeStartSequence)) {
            BridgeAction meleeBridge = bridge != null && isMelee(bridge.name()) ? bridge : null;
            return playMelee(event, type, operator, meleeBridge, meleeBridge == null ? "melee" : meleeBridge.name(), "synced");
        }
        if (bridge != null) {
            // The synchronized state was seen for this exact bridge action and has ended: the bridge expiry is
            // only an estimate, so it must not keep the body in the action.
            if ("reload".equals(bridge.name()) && track.reloadSyncedSequence == bridge.sequence()) {
                diagnosticOnce("syncedEnd:" + entity.getUUID() + ':' + bridge.sequence(), "timeline",
                        "entity=" + entity.getUUID() + " seq=" + bridge.sequence() + " action=reload endedBy=syncedState elapsedMs=" + bridge.elapsedMillis());
            } else if (isMelee(bridge.name()) && track.meleeSyncedSequence == bridge.sequence()) {
                diagnosticOnce("syncedEnd:" + entity.getUUID() + ':' + bridge.sequence(), "timeline",
                        "entity=" + entity.getUUID() + " seq=" + bridge.sequence() + " action=" + bridge.name() + " endedBy=syncedState elapsedMs=" + bridge.elapsedMillis());
            } else if ("reload".equals(bridge.name())) {
                return playAction(event, "tac:reload:", type, operator, bridge, "bridge");
            } else if (isMelee(bridge.name())) {
                return playMelee(event, type, operator, bridge, bridge.name(), "bridge");
            } else if ("fire".equals(bridge.name())) {
                boolean aiming = isAiming(entity, operator);
                return playAction(event, aiming ? "tac:aim:fire:" : "tac:hold:fire:", type, operator, bridge, "bridge");
            }
        }
        if (getShootCooldown(entity) > 0) {
            boolean climbing = !entity.isSwimming() && entity.getPose() == Pose.SWIMMING && Math.abs(event.getLimbSwingAmount()) <= 0.05f;
            String prefix = climbing ? "tac:climbing:fire:" : isAiming(entity, operator) ? "tac:aim:fire:" : "tac:hold:fire:";
            return playAction(event, prefix, type, operator, null, "shootCooldown");
        }
        return null;
    }

    private static PlayState playMelee(AnimationEvent<? extends LivingAnimatable<?>> event, String type, Object operator,
                                       BridgeAction bridge, String action, String source) {
        if ("melee_right".equals(action)) {
            PlayState heavy = playAction(event, "tac:melee:right:", type, operator, bridge, source);
            if (heavy != null) return heavy;
        }
        return playAction(event, "tac:melee:", type, operator, bridge, source);
    }

    /**
     * Selects and plays one action animation. When the action comes from a new bridge sequence the controller is
     * restarted once (YSM ignores a repeated request for the same animation name, so back-to-back reloads or a
     * second shot after the first animation finished would otherwise be skipped), and an action first seen late
     * (entity was off-screen, packet handled before the model rendered) starts at its elapsed playhead.
     */
    private static PlayState playAction(AnimationEvent<? extends LivingAnimatable<?>> event, String prefix, String type,
                                        Object operator, BridgeAction bridge, String source) {
        LivingAnimatable<?> animatable = (LivingAnimatable<?>) event.getAnimatable();
        Resolved resolved = resolveGunAnimation(event, prefix, type);
        if (resolved == null) {
            return null;
        }
        PredicateBasedController<?> controller = event.getController();
        boolean restarted = false;
        float startTicks = 0f;
        // Sequence 0 means a legacy TACZ bridge without timeline data: keep the old request-only behaviour.
        if (bridge != null && bridge.sequence() != 0L && controller != null) {
            Long applied = APPLIED_SEQUENCES.get(controller);
            if (applied == null || applied != bridge.sequence()) {
                APPLIED_SEQUENCES.put(controller, bridge.sequence());
                AnimationState state = animatable.getAnimationState(controller.getName());
                boolean running = state == AnimationState.RUNNING || state == AnimationState.BEGINNING_TRANSITION;
                // A fire action that is still playing is not restarted: automatic fire keeps a stable cadence
                // instead of a restart storm. Every other new action restarts exactly once.
                if (!("fire".equals(bridge.name()) && running)) {
                    controller.stopTransition();
                    restarted = true;
                    if (!"fire".equals(bridge.name()) && bridge.elapsedMillis() > LATE_START_THRESHOLD_MS) {
                        startTicks = Math.min(bridge.elapsedMillis() / 50f, Math.max(0f, resolved.animation().animationLength - 1f));
                        controller.setNextAnimationStartTick(startTicks);
                    }
                }
                if (DIAGNOSTICS) {
                    LivingEntity entity = animatable.getEntity();
                    diagnostic("timeline", "event=select entity=" + (entity == null ? "?" : entity.getUUID())
                            + " local=" + isLocalPlayer(entity)
                            + " seq=" + bridge.sequence() + " action=" + bridge.name() + " bridgeSource=" + bridge.source()
                            + " stateSource=" + source + " controller=" + controller.getName()
                            + " animation=" + resolved.name() + " resolvedFrom=" + resolved.origin()
                            + " animLengthMs=" + Math.round(resolved.animation().animationLength * 50f)
                            + " bridgeDurationMs=" + bridge.durationMillis() + " elapsedMs=" + bridge.elapsedMillis()
                            + " startOffsetTicks=" + startTicks + " restarted=" + restarted + " previousState=" + state
                            + " syncedReload=" + describeReloadState(operator)
                            + " syncedMeleeCd=" + positiveLong(operator, "getSynMeleeCoolDown")
                            + " shootCd=" + (entity == null ? 0 : getShootCooldown(entity)));
                }
            }
        }
        return IAnimationPredicate.playAnimationWithLoop(event, resolved.name(), ILoopType.EDefaultLoopTypes.PLAY_ONCE);
    }

    private static boolean isMelee(String action) {
        return "melee".equals(action) || "melee_left".equals(action) || "melee_right".equals(action);
    }

    private static BridgeAction matching(BridgeAction bridge, String name) {
        return bridge != null && name.equals(bridge.name()) ? bridge : null;
    }

    private static boolean isBridgeMelee(LivingEntity entity) {
        return isMelee(bridgeAction(entity));
    }

    private static String bridgeAction(LivingEntity entity) {
        BridgeAction action = bridgeSnapshot(entity);
        return action == null ? null : action.name();
    }

    private static void reportEndedAction(LivingEntity entity, SyncTrack track, BridgeAction bridge) {
        long current = bridge == null ? 0L : bridge.sequence();
        if (track.lastSeenSequence != 0L && track.lastSeenSequence != current && DIAGNOSTICS) {
            diagnostic("timeline", "event=end entity=" + entity.getUUID() + " seq=" + track.lastSeenSequence
                    + " action=" + track.lastSeenAction + " lastElapsedMs=" + track.lastSeenElapsed
                    + " replacedBy=" + (bridge == null ? "none" : bridge.name() + "#" + bridge.sequence()));
        }
        track.lastSeenSequence = current;
        track.lastSeenAction = bridge == null ? null : bridge.name();
        track.lastSeenElapsed = bridge == null ? -1L : bridge.elapsedMillis();
    }

    /**
     * Reads the TACZ action bridge. Newer TACZ builds expose a sequence/start/duration; older ones only expose
     * {@code getAction}, in which case the sequence stays 0 and no restart/offset logic is applied.
     */
    private static BridgeAction bridgeSnapshot(LivingEntity entity) {
        if (entity == null) return null;
        BridgeMethods methods = bridgeMethods();
        if (methods == null) return null;
        try {
            Object value = methods.getAction.invoke(null, entity);
            if (!(value instanceof String name)) return null;
            if (methods.getSequence == null) {
                return new BridgeAction(name, 0L, -1L, -1L, false, "legacy");
            }
            long sequence = (long) methods.getSequence.invoke(null, entity);
            long elapsed = (long) methods.getElapsed.invoke(null, entity);
            long duration = (long) methods.getDuration.invoke(null, entity);
            boolean remote = (boolean) methods.isRemote.invoke(null, entity);
            Object source = methods.getSource == null ? null : methods.getSource.invoke(null, entity);
            return new BridgeAction(name, sequence, elapsed, duration, remote,
                    source instanceof String text ? text : remote ? "remote" : "local");
        } catch (Throwable error) {
            failure("bridgeSnapshot", error);
            return null;
        }
    }

    private static BridgeMethods bridgeMethods() {
        if (bridgeMethodsResolved) return bridgeMethodsCache;
        BridgeMethods methods = null;
        try {
            Class<?> bridge = Class.forName("cn.sh1rocu.tacz.compat.YsmActionBridge");
            Method getAction = bridge.getMethod("getAction", LivingEntity.class);
            Method getSequence = null, getElapsed = null, getDuration = null, isRemote = null;
            try {
                getSequence = bridge.getMethod("getActionSequence", LivingEntity.class);
                getElapsed = bridge.getMethod("getActionElapsedMillis", LivingEntity.class);
                getDuration = bridge.getMethod("getActionDurationMillis", LivingEntity.class);
                isRemote = bridge.getMethod("isActionRemote", LivingEntity.class);
            } catch (NoSuchMethodException legacy) {
                getSequence = null;
                diagnostic("bridge", "legacy YsmActionBridge without timeline methods; restart/offset logic disabled");
            }
            Method getSource = null;
            try {
                getSource = bridge.getMethod("getActionSource", LivingEntity.class);
            } catch (NoSuchMethodException beforeTimelineProtocol) {
                // TACZ builds before the s2c_action_timeline protocol only report local/remote.
            }
            methods = new BridgeMethods(getAction, getSequence, getElapsed, getDuration, isRemote, getSource);
            diagnostic("bridge", "resolved YsmActionBridge timeline=" + (getSequence != null));
        } catch (Throwable error) {
            failure("bridgeMethods", error);
        }
        bridgeMethodsCache = methods;
        bridgeMethodsResolved = true;
        return methods;
    }

    private static String describeReloadState(Object operator) {
        if (operator == null) return "none";
        try {
            Object state = Lookups.method(operator.getClass(), "getSynReloadState").invoke(operator);
            if (state == null) return "null";
            Object type = Lookups.method(state.getClass(), "getStateType").invoke(state);
            Object countDown = Lookups.method(state.getClass(), "getCountDown").invoke(state);
            return type + "/" + countDown + "ms";
        } catch (Throwable error) {
            return "error";
        }
    }

    private static boolean isLocalPlayer(LivingEntity entity) {
        return entity instanceof LocalPlayer localPlayer && Minecraft.getInstance().player == localPlayer;
    }

    private static long getShootCooldown(LivingEntity entity) {
        long cooldown = positiveLong(gunOperator(entity), "getSynShootCoolDown");
        if (entity instanceof LocalPlayer localPlayer && Minecraft.getInstance().player == localPlayer) {
            cooldown = Math.max(cooldown, clientShootCooldown(localPlayer));
        }
        return cooldown;
    }

    private static long clientShootCooldown(LocalPlayer player) {
        try {
            Class<?> type = Lookups.type("com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator");
            Object operator = Lookups.method(type, "fromLocalPlayer", LocalPlayer.class).invoke(null, player);
            return positiveLong(operator, "getClientShootCoolDown");
        } catch (Throwable error) {
            failure("clientShootCooldown", error);
            return 0;
        }
    }

    private static PlayState playGunAnimation(AnimationEvent<? extends LivingAnimatable<?>> event, String prefix, String type, ILoopType loopType) {
        Resolved resolved = resolveGunAnimation(event, prefix, type);
        return resolved == null ? null : IAnimationPredicate.playAnimationWithLoop(event, resolved.name(), loopType);
    }

    /** ConditionTAC (model-specific) first, then the exact gun type, then (knives) pistol, then the rifle fallback. */
    private static Resolved resolveGunAnimation(AnimationEvent<? extends LivingAnimatable<?>> event, String prefix, String type) {
        LivingAnimatable<?> animatable = (LivingAnimatable<?>) event.getAnimatable();
        ConditionTAC condition = animatable.getModelConfig().getTAC();
        if (condition != null) {
            String matched = condition.doTest(animatable.getEntity().getMainHandItem(), prefix);
            Resolved result = resolveIfPresent(event, matched, "conditionTAC");
            if (result != null) {
                return result;
            }
        }
        String requested = prefix + type;
        Resolved result = resolveIfPresent(event, requested, "exactType");
        if (result != null || "rifle".equals(type)) {
            return result;
        }
        if ("knife".equals(type)) {
            // Gun-pack knives: a one-handed pistol pose is closer than a rifle when the model has no knife set.
            String pistol = prefix + "pistol";
            result = resolveIfPresent(event, pistol, "pistolFallback");
            if (result != null) {
                diagnosticOnce("animationFallback:" + requested + ':' + pistol, "animation",
                        "requested=" + requested + " fallback selected=" + pistol);
                return result;
            }
        }
        String fallback = prefix + "rifle";
        result = resolveIfPresent(event, fallback, "rifleFallback");
        if (result != null) {
            diagnosticOnce("animationFallback:" + requested + ':' + fallback, "animation",
                    "requested=" + requested + " fallback selected=" + fallback);
        }
        return result;
    }

    private static Resolved resolveIfPresent(AnimationEvent<? extends LivingAnimatable<?>> event, String animation, String origin) {
        if (animation == null || animation.isBlank()) {
            return null;
        }
        Animation resolved = event.getAnimatable().getAnimation(animation);
        if (resolved == null) {
            diagnosticOnce("missingAnimation:" + animation, "animation", "missing=" + animation);
            return null;
        }
        diagnosticOnce("animation:" + animation, "animation", "selected=" + animation + " origin=" + origin
                + " lengthMs=" + Math.round(resolved.animationLength * 50f) + " loop=" + resolved.loop);
        return new Resolved(animation, resolved, origin);
    }

    private static PlayState playIfPresent(AnimationEvent<? extends LivingAnimatable<?>> event, String animation, ILoopType loopType) {
        if (animation == null || animation.isBlank() || event.getAnimatable().getAnimation(animation) == null) {
            diagnosticOnce("missingAnimation:" + animation, "animation", "missing=" + animation);
            return null;
        }
        diagnosticOnce("animation:" + animation, "animation", "selected=" + animation);
        return IAnimationPredicate.playAnimationWithLoop(event, animation, loopType);
    }

    public static void handleGunSound(LivingEntity entity, ItemStack stack) {
    }

    public static void handleItemSound(ItemStack stack) {
    }

    public static Identifier getGunTexture(ItemStack stack) {
        stack = rip.ysm.compat.gun.tacz.TacCompat.rebuildProxyItem(stack);
        String id = getGunIdString(stack);
        return id == null ? null : Identifier.tryParse(id);
    }

    private static String normalizeGunType(String type) {
        if (type == null || type.isBlank()) return "rifle";
        String value = type.strip().toLowerCase(java.util.Locale.ROOT).replace('-', '_').replace(' ', '_');
        if (value.equals("mg")) return "machine_gun";
        if (value.equals("rifle") || value.equals("pistol") || value.equals("sniper")
                || value.equals("shotgun") || value.equals("smg") || value.equals("machine_gun")
                || value.equals("rpg") || value.equals("knife")) {
            return value;
        }
        if (value.contains("rpg") || value.contains("launcher")) return "rpg";
        if (value.contains("pistol") || value.contains("handgun")) return "pistol";
        return "rifle";
    }

    /** Any positive number; reads floats such as the 0..1 aiming progress without truncating them to 0. */
    private static boolean hasPositiveValue(Object operator, String method) {
        if (operator == null) return false;
        try {
            Object value = Lookups.method(operator.getClass(), method).invoke(operator);
            return value instanceof Number number && number.doubleValue() > 0;
        } catch (Throwable error) {
            failure(method, error);
            return false;
        }
    }

    /**
     * Aim: this client's own input for the local player; for other players the server timeline (Bridge servers
     * never send TACZ's synced entity data) or, on servers that do, TACZ's synced aiming progress.
     */
    private static boolean isAiming(LivingEntity entity, Object operator) {
        if (entity == null) return false;
        if (isLocalPlayer(entity)) {
            Boolean local = clientIsAim((LocalPlayer) entity);
            if (local != null) return local;
        }
        return bridgeState(entity, true) || hasPositiveValue(operator, "getSynAimingProgress");
    }

    /** Draw: the TACZ bridge draw state (server timeline or local input), or TACZ's synced draw cooldown. */
    private static boolean isDrawing(LivingEntity entity, Object operator) {
        if (entity == null) return false;
        return bridgeState(entity, false) || hasPositiveCooldown(operator, "getSynDrawCoolDown");
    }

    private static Boolean clientIsAim(LocalPlayer player) {
        try {
            Class<?> type = Lookups.type("com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator");
            Object operator = Lookups.method(type, "fromLocalPlayer", LocalPlayer.class).invoke(null, player);
            return operator == null ? null : (Boolean) Lookups.method(type, "isAim").invoke(operator);
        } catch (Throwable error) {
            failure("clientIsAim", error);
            return null;
        }
    }

    private static boolean bridgeState(LivingEntity entity, boolean aim) {
        StateMethods methods = stateMethods();
        if (methods == null) return false;
        try {
            Method method = aim ? methods.isAiming() : methods.isDrawing();
            return method != null && (boolean) method.invoke(null, entity);
        } catch (Throwable error) {
            failure(aim ? "bridgeAim" : "bridgeDraw", error);
            return false;
        }
    }

    private static volatile StateMethods stateMethodsCache;
    private static volatile boolean stateMethodsResolved;

    /** TACZ builds before the aim/draw timeline have neither method; then only TACZ's synced data is used. */
    private static StateMethods stateMethods() {
        if (stateMethodsResolved) return stateMethodsCache;
        StateMethods methods = null;
        try {
            Class<?> bridge = Class.forName("cn.sh1rocu.tacz.compat.YsmActionBridge");
            Method isAiming = null, isDrawing = null;
            try {
                isAiming = bridge.getMethod("isAiming", LivingEntity.class);
                isDrawing = bridge.getMethod("isDrawing", LivingEntity.class);
            } catch (NoSuchMethodException older) {
                diagnostic("bridge", "YsmActionBridge without aim/draw state; using TACZ synced data only");
            }
            methods = new StateMethods(isAiming, isDrawing);
        } catch (Throwable error) {
            failure("stateMethods", error);
        }
        stateMethodsCache = methods;
        stateMethodsResolved = true;
        return methods;
    }

    private record StateMethods(Method isAiming, Method isDrawing) {
    }

    private static volatile Method meleeGunMethod;
    private static volatile boolean meleeGunResolved;

    /**
     * Gun-pack knives (cs2knife, mcs2 knives) declare {@code "type": "rpg"} in their index. TACZ's own test is
     * {@code GunDurability.isMeleeGun}; builds without it fall back to the same id heuristic.
     */
    private static boolean isMeleeGun(ItemStack stack, String gunId) {
        if (!meleeGunResolved) {
            try {
                meleeGunMethod = Class.forName("com.tacz.guns.api.item.builder.GunDurability")
                        .getMethod("isMeleeGun", ItemStack.class);
            } catch (Throwable missing) {
                meleeGunMethod = null;
            }
            meleeGunResolved = true;
        }
        if (meleeGunMethod != null) {
            try {
                return (boolean) meleeGunMethod.invoke(null, stack);
            } catch (Throwable error) {
                failure("isMeleeGun", error);
            }
        }
        if (gunId == null) return false;
        String id = gunId.toLowerCase(java.util.Locale.ROOT);
        int colon = id.indexOf(':');
        String namespace = colon < 0 ? "" : id.substring(0, colon);
        String path = id.substring(colon + 1);
        return namespace.contains("knife") || path.contains("knife") || path.contains("karambit")
                || path.contains("bayonet") || path.contains("dagger") || path.contains("melee");
    }

    private static long positiveLong(Object operator, String method) {
        if (operator == null) return 0;
        try {
            Object value = Lookups.method(operator.getClass(), method).invoke(operator);
            return value instanceof Number number ? Math.max(0L, number.longValue()) : 0L;
        } catch (Throwable error) {
            failure(method, error);
            return 0;
        }
    }

    private static boolean hasPositiveCooldown(Object operator, String method) {
        if (operator == null) return false;
        try {
            Object value = Lookups.method(operator.getClass(), method).invoke(operator);
            if (value instanceof Number number) return number.doubleValue() > 0;
            if (value == null) return false;
            return ((Number) Lookups.method(value.getClass(), "getCountDown").invoke(value)).doubleValue() > 0;
        } catch (Throwable error) {
            failure(method, error);
            return false;
        }
    }

    private static Object gunOperator(LivingEntity entity) {
        if (entity == null) return null;
        try {
            Class<?> type = Lookups.type("com.tacz.guns.api.entity.IGunOperator");
            return Lookups.method(type, "fromLivingEntity", LivingEntity.class).invoke(null, entity);
        } catch (Throwable error) {
            failure("gunOperator", error);
            return null;
        }
    }

    private static boolean isTaczGun(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        try {
            Object item = stack.getItem();
            return Lookups.type("com.tacz.guns.api.item.IGun").isInstance(item)
                    || Lookups.type("com.tacz.guns.compat.lrtactical.MeleeCompatItem").isInstance(item);
        } catch (Throwable error) {
            failure("isTaczGun", error);
            return false;
        }
    }

    private static String getGunIdString(ItemStack stack) {
        try {
            Class<?> type = Lookups.type("com.tacz.guns.api.item.IGun");
            Object item = stack.getItem();
            if (!type.isInstance(item)) return null;
            Object id = Lookups.method(type, "getGunId", ItemStack.class).invoke(item, stack);
            return id == null ? null : id.toString();
        } catch (Throwable error) {
            failure("getGunId", error);
            return null;
        }
    }

    private static String getGunType(ItemStack stack) {
        try {
            String gunId = getGunIdString(stack);
            if (gunId == null) return null;
            if (isMeleeGun(stack, gunId)) {
                diagnosticOnce("gun:" + gunId, "gun", "id=" + gunId + " type=knife (melee gun)");
                return "knife";
            }
            Class<?> idType = Lookups.type("net.minecraft.resources.Identifier");
            Object id = Lookups.method(idType, "parse", String.class).invoke(null, gunId);
            Object optional = Lookups.method(Lookups.type("com.tacz.guns.api.TimelessAPI"), "getCommonGunIndex", idType).invoke(null, id);
            if (!(boolean) Lookups.method(optional.getClass(), "isPresent").invoke(optional)) return "rifle";
            Object index = Lookups.method(optional.getClass(), "get").invoke(optional);
            Object result = Lookups.method(index.getClass(), "getType").invoke(index);
            String type = result == null ? "rifle" : result.toString();
            diagnosticOnce("gun:" + gunId, "gun", "id=" + gunId + " type=" + type);
            return type;
        } catch (Throwable error) {
            failure("getGunType", error);
            return isTaczGun(stack) ? "rifle" : null;
        }
    }

    private static String getFireMode(ItemStack stack) {
        try {
            Class<?> type = Lookups.type("com.tacz.guns.api.item.IGun");
            Object item = stack.getItem();
            if (!type.isInstance(item)) return null;
            Object mode = Lookups.method(type, "getFireMode", ItemStack.class).invoke(item, stack);
            return mode == null ? null : mode.toString();
        } catch (Throwable error) {
            failure("getFireMode", error);
            return null;
        }
    }

    private static void diagnostic(String phase, String message) {
        if (DIAGNOSTICS) {
            YesSteveModel.LOGGER.info("[YsmTaczDiag] phase={} {}", phase, message);
        }
    }

    private static void diagnosticOnce(String key, String phase, String message) {
        if (DIAGNOSTICS && REPORTED.add(key)) {
            diagnostic(phase, message);
        }
    }

    private static void failure(String phase, Throwable error) {
        if (!DIAGNOSTICS) return;
        String key = "failure:" + phase + ':' + error.getClass().getName() + ':' + error.getMessage();
        if (REPORTED.add(key)) {
            YesSteveModel.LOGGER.warn("[YsmTaczDiag] phase={} error={} message={}", phase, error.getClass().getSimpleName(), error.getMessage(), error);
        }
    }

    private static String codeSource(Class<?> type) {
        try {
            return String.valueOf(type.getProtectionDomain().getCodeSource().getLocation());
        } catch (Throwable error) {
            return "unknown";
        }
    }

    private record BridgeAction(String name, long sequence, long elapsedMillis, long durationMillis, boolean remote,
                                String source) {
    }

    private record BridgeMethods(Method getAction, Method getSequence, Method getElapsed, Method getDuration, Method isRemote,
                                 Method getSource) {
    }

    private record Resolved(String name, Animation animation, String origin) {
    }

    private static final class SyncTrack {
        private boolean reloadActive;
        private boolean meleeActive;
        /** Bridge sequence current when the synchronized reload/melee state became active. */
        private long reloadStartSequence;
        private long meleeStartSequence;
        /** Bridge reload/melee sequence for which the synchronized state was observed active. */
        private long reloadSyncedSequence = -1L;
        private long meleeSyncedSequence = -1L;
        private long lastSeenSequence;
        private String lastSeenAction;
        private long lastSeenElapsed = -1L;

        private void observe(BridgeAction bridge, boolean syncedReload, boolean syncedMelee) {
            long sequence = bridge == null ? 0L : bridge.sequence();
            if (syncedReload && !reloadActive) reloadStartSequence = sequence;
            if (syncedMelee && !meleeActive) meleeStartSequence = sequence;
            reloadActive = syncedReload;
            meleeActive = syncedMelee;
            if (bridge != null && sequence != 0L) {
                if (syncedReload && "reload".equals(bridge.name())) reloadSyncedSequence = sequence;
                if (syncedMelee && isMelee(bridge.name())) meleeSyncedSequence = sequence;
            }
        }
    }
}
