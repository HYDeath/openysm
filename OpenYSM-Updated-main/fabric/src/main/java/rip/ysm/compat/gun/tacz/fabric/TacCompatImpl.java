package rip.ysm.compat.gun.tacz.fabric;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.animation.IAnimationPredicate;
import com.elfmcys.yesstevemodel.client.animation.molang.CtrlBinding;
import com.elfmcys.yesstevemodel.client.entity.LivingAnimatable;
import com.elfmcys.yesstevemodel.geckolib3.core.builder.ILoopType;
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

import java.util.Set;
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
            binding.livingEntityVar("tac_is_aim", ctx -> hasPositiveValue(gunOperator(ctx.entity()), "getSynAimingProgress"));
            binding.livingEntityVar("tac_is_reload", ctx -> "reload".equals(bridgeAction(ctx.entity())) || hasPositiveCooldown(gunOperator(ctx.entity()), "getSynReloadState"));
            binding.livingEntityVar("tac_is_melee", ctx -> isBridgeMelee(ctx.entity()) || hasPositiveCooldown(gunOperator(ctx.entity()), "getSynMeleeCoolDown"));
            binding.livingEntityVar("tac_is_draw", ctx -> hasPositiveCooldown(gunOperator(ctx.entity()), "getSynDrawCoolDown"));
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
        if (hasPositiveValue(operator, "getSynAimingProgress")) {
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
        String action = bridgeAction(entity);
        if ("reload".equals(action)) {
            return playGunAnimation(event, "tac:reload:", type, ILoopType.EDefaultLoopTypes.PLAY_ONCE);
        }
        if ("melee".equals(action) || "melee_left".equals(action)) {
            return playGunAnimation(event, "tac:melee:", type, ILoopType.EDefaultLoopTypes.PLAY_ONCE);
        }
        if ("melee_right".equals(action)) {
            PlayState heavy = playGunAnimation(event, "tac:melee:right:", type, ILoopType.EDefaultLoopTypes.PLAY_ONCE);
            return heavy != null ? heavy : playGunAnimation(event, "tac:melee:", type, ILoopType.EDefaultLoopTypes.PLAY_ONCE);
        }
        if ("fire".equals(action)) {
            boolean aiming = hasPositiveValue(operator, "getSynAimingProgress");
            return playGunAnimation(event, aiming ? "tac:aim:fire:" : "tac:hold:fire:", type, ILoopType.EDefaultLoopTypes.PLAY_ONCE);
        }
        if (hasPositiveCooldown(operator, "getSynReloadState")) {
            return playGunAnimation(event, "tac:reload:", type, ILoopType.EDefaultLoopTypes.PLAY_ONCE);
        }
        if (hasPositiveCooldown(operator, "getSynMeleeCoolDown")) {
            return playGunAnimation(event, "tac:melee:", type, ILoopType.EDefaultLoopTypes.PLAY_ONCE);
        }
        if (getShootCooldown(entity) > 0) {
            boolean climbing = !entity.isSwimming() && entity.getPose() == Pose.SWIMMING && Math.abs(event.getLimbSwingAmount()) <= 0.05f;
            String prefix = climbing ? "tac:climbing:fire:" : hasPositiveValue(operator, "getSynAimingProgress") ? "tac:aim:fire:" : "tac:hold:fire:";
            return playGunAnimation(event, prefix, type, ILoopType.EDefaultLoopTypes.PLAY_ONCE);
        }
        return null;
    }

    private static boolean isBridgeMelee(LivingEntity entity) {
        String action = bridgeAction(entity);
        return "melee".equals(action) || "melee_left".equals(action) || "melee_right".equals(action);
    }

    private static String bridgeAction(LivingEntity entity) {
        try {
            Class<?> bridge = Class.forName("cn.sh1rocu.tacz.compat.YsmActionBridge");
            Object value = bridge.getMethod("getAction", LivingEntity.class).invoke(null, entity);
            return value instanceof String action ? action : null;
        } catch (Throwable error) {
            return null;
        }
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
            Class<?> type = Class.forName("com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator");
            Object operator = type.getMethod("fromLocalPlayer", LocalPlayer.class).invoke(null, player);
            return positiveLong(operator, "getClientShootCoolDown");
        } catch (Throwable error) {
            failure("clientShootCooldown", error);
            return 0;
        }
    }

    private static PlayState playGunAnimation(AnimationEvent<? extends LivingAnimatable<?>> event, String prefix, String type, ILoopType loopType) {
        LivingAnimatable<?> animatable = (LivingAnimatable<?>) event.getAnimatable();
        ConditionTAC condition = animatable.getModelConfig().getTAC();
        if (condition != null) {
            String matched = condition.doTest(animatable.getEntity().getMainHandItem(), prefix);
            PlayState result = playIfPresent(event, matched, loopType);
            if (result != null) {
                return result;
            }
        }
        String requested = prefix + type;
        PlayState result = playIfPresent(event, requested, loopType);
        if (result != null || "rifle".equals(type)) {
            return result;
        }
        String fallback = prefix + "rifle";
        result = playIfPresent(event, fallback, loopType);
        if (result != null) {
            diagnosticOnce("animationFallback:" + requested + ':' + fallback, "animation",
                    "requested=" + requested + " fallback selected=" + fallback);
        }
        return result;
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
                || value.equals("rpg")) {
            return value;
        }
        if (value.contains("rpg") || value.contains("launcher")) return "rpg";
        if (value.contains("pistol") || value.contains("handgun")) return "pistol";
        return "rifle";
    }

    private static boolean hasPositiveValue(Object operator, String method) {
        return positiveLong(operator, method) > 0;
    }

    private static long positiveLong(Object operator, String method) {
        if (operator == null) return 0;
        try {
            Object value = operator.getClass().getMethod(method).invoke(operator);
            return value instanceof Number number ? Math.max(0L, number.longValue()) : 0L;
        } catch (Throwable error) {
            failure(method, error);
            return 0;
        }
    }

    private static boolean hasPositiveCooldown(Object operator, String method) {
        if (operator == null) return false;
        try {
            Object value = operator.getClass().getMethod(method).invoke(operator);
            if (value instanceof Number number) return number.doubleValue() > 0;
            if (value == null) return false;
            return ((Number) value.getClass().getMethod("getCountDown").invoke(value)).doubleValue() > 0;
        } catch (Throwable error) {
            failure(method, error);
            return false;
        }
    }

    private static Object gunOperator(LivingEntity entity) {
        if (entity == null) return null;
        try {
            Class<?> type = Class.forName("com.tacz.guns.api.entity.IGunOperator");
            return type.getMethod("fromLivingEntity", LivingEntity.class).invoke(null, entity);
        } catch (Throwable error) {
            failure("gunOperator", error);
            return null;
        }
    }

    private static boolean isTaczGun(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        try {
            Object item = stack.getItem();
            return Class.forName("com.tacz.guns.api.item.IGun").isInstance(item)
                    || Class.forName("com.tacz.guns.compat.lrtactical.MeleeCompatItem").isInstance(item);
        } catch (Throwable error) {
            failure("isTaczGun", error);
            return false;
        }
    }

    private static String getGunIdString(ItemStack stack) {
        try {
            Class<?> type = Class.forName("com.tacz.guns.api.item.IGun");
            Object item = stack.getItem();
            if (!type.isInstance(item)) return null;
            Object id = type.getMethod("getGunId", ItemStack.class).invoke(item, stack);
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
            Class<?> idType = Class.forName("net.minecraft.resources.Identifier");
            Object id = idType.getMethod("parse", String.class).invoke(null, gunId);
            Object optional = Class.forName("com.tacz.guns.api.TimelessAPI").getMethod("getCommonGunIndex", idType).invoke(null, id);
            if (!(boolean) optional.getClass().getMethod("isPresent").invoke(optional)) return "rifle";
            Object index = optional.getClass().getMethod("get").invoke(optional);
            Object result = index.getClass().getMethod("getType").invoke(index);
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
            Class<?> type = Class.forName("com.tacz.guns.api.item.IGun");
            Object item = stack.getItem();
            if (!type.isInstance(item)) return null;
            Object mode = type.getMethod("getFireMode", ItemStack.class).invoke(item, stack);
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
}
