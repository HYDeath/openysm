package com.elfmcys.yesstevemodel.config;

import rip.ysm.config.YsmConfigSpec;

public class GeneralConfig {

    public static YsmConfigSpec.BooleanValue DISCLAIMER_SHOW;

    public static YsmConfigSpec.BooleanValue PRINT_ANIMATION_ROULETTE_MSG;

    /** Animation roulette lock (keeps the playing action while moving). Persisted so it survives world/server changes and restarts. */
    public static YsmConfigSpec.BooleanValue ROULETTE_LOCKED;

    public static YsmConfigSpec.BooleanValue DISABLE_SELF_MODEL;

    public static YsmConfigSpec.BooleanValue DISABLE_OTHER_MODEL;

    public static YsmConfigSpec.BooleanValue DISABLE_SELF_HANDS;

    public static YsmConfigSpec.BooleanValue DISABLE_PROJECTILE_MODEL;

    public static YsmConfigSpec.BooleanValue DISABLE_VEHICLE_MODEL;

    public static YsmConfigSpec.BooleanValue DISABLE_EXTERNAL_FP_ANIM;

    public static YsmConfigSpec.BooleanValue USE_COMPATIBILITY_RENDERER;

    public static YsmConfigSpec.DoubleValue SOUND_VOLUME;

    public static YsmConfigSpec.BooleanValue SHOW_MODEL_ID_FIRST;

    public static YsmConfigSpec.BooleanValue SOPHISTICATEDBACKPACK;

    public static YsmConfigSpec.BooleanValue PARCOOL;

    public static YsmConfigSpec.BooleanValue USE_GPU_RENDERER;

    /** -1 follows the JVM heap. Ceiling is 60. */
    public static YsmConfigSpec.IntValue STARTUP_WARMUP_MODELS;

    /** 0 follows the warmup budget. Visible players are never evicted. */
    public static YsmConfigSpec.IntValue MAX_RESIDENT_MODELS;

    /** Megabytes. Disk cache of the models downloaded from servers; the oldest files go first when it is over the limit. */
    public static YsmConfigSpec.IntValue CLIENT_CACHE_MAX_MB;

    /** When true, other players animate slower as they get farther away. */
    public static YsmConfigSpec.BooleanValue ANIMATION_DISTANCE_LOD;

    /** Blocks. 0 keeps YSM models at any distance. Beyond this, the vanilla player model is used. */
    public static YsmConfigSpec.IntValue MODEL_RENDER_DISTANCE;

    public static YsmConfigSpec.BooleanValue VANILLA_CAPE_FALLBACK;

    public static YsmConfigSpec.BooleanValue VANILLA_ELYTRA_FALLBACK;

    /** One [YSM] perf line per minute. Turn off after the frame-time split is known. */
    public static YsmConfigSpec.BooleanValue PERF_LOG;

    public static YsmConfigSpec.BooleanValue POSE_CACHE;

    /** Flat skinned mesh. A model that fails the first-draw check stays on the old path. */
    public static YsmConfigSpec.BooleanValue FAST_SKIN;

    /** Local player only: use this account's cape when the server skin has none. */
    public static YsmConfigSpec.BooleanValue LOCAL_ACCOUNT_CAPE_FALLBACK;

    public static YsmConfigSpec.EnumValue<RouletteSettingsMode> ROULETTE_SETTINGS_MODE;

    public static YsmConfigSpec.EnumValue<RouletteMode> ROULETTE_MODE;

    public static YsmConfigSpec.BooleanValue BLUR_GUI;

    public static YsmConfigSpec.EnumValue<TextureScreenMode> TEXTURE_SCREEN_MODE;

    public static YsmConfigSpec.EnumValue<ModelInfoScreenMode> MODEL_INFO_SCREEN_MODE;

    public enum RouletteSettingsMode {
        MODERN,
        CLASSIC
    }

    public enum RouletteMode {
        MODERN,
        CLASSIC
    }

    public enum TextureScreenMode {
        MODERN,
        CLASSIC
    }

    public enum ModelInfoScreenMode {
        MODERN,
        CLASSIC
    }

    public static boolean effectiveModernRoulette() {
        if (ROULETTE_MODE == null || ROULETTE_SETTINGS_MODE == null) return false;
        return ROULETTE_MODE.get() == RouletteMode.MODERN && ROULETTE_SETTINGS_MODE.get() == RouletteSettingsMode.MODERN;
    }

    public static YsmConfigSpec buildSpec() {
        YsmConfigSpec.Builder builder = new YsmConfigSpec.Builder();
        defineGeneral(builder);
        ExtraPlayerRenderConfig.define(builder);
        LoadingStateConfig.define(builder);
        return builder.build();
    }

    public static void defineGeneral(YsmConfigSpec.Builder builder) {
        builder.push("general");
        builder.comment("Whether to display disclaimer GUI");
        DISCLAIMER_SHOW = builder.define("DisclaimerShow", true);
        builder.comment("Whether to print animation roulette play message");
        PRINT_ANIMATION_ROULETTE_MSG = builder.define("PrintAnimationRouletteMsg", false);
        builder.comment("Whether the animation roulette lock is on (the playing action is kept while moving)");
        ROULETTE_LOCKED = builder.define("RouletteLocked", false);
        builder.comment("Prevents rendering of self player's model");
        DISABLE_SELF_MODEL = builder.define("DisableSelfModel", false);
        builder.comment("Prevents rendering of other player's model");
        DISABLE_OTHER_MODEL = builder.define("DisableOtherModel", false);
        builder.comment("Prevents rendering of self player's hand");
        DISABLE_SELF_HANDS = builder.define("DisableSelfHands", false);
        builder.comment("Prevents rendering of projectile model");
        DISABLE_PROJECTILE_MODEL = builder.define("DisableProjectileModel", false);
        builder.comment("Prevents rendering of vehicle model");
        DISABLE_VEHICLE_MODEL = builder.define("DisableVehicleModel", false);
        builder.comment("Disable first person animation from other mods.");
        DISABLE_EXTERNAL_FP_ANIM = builder.define("DisableExternalFirstPersonAnim", false);
        builder.comment("If rendering errors occur, try turning on this.");
        USE_COMPATIBILITY_RENDERER = builder.define("UseCompatibilityRenderer", false);
        builder.comment("Test renderer.");
        USE_GPU_RENDERER = builder.define("UseGpuRenderer", true);
        builder.comment("How many cached models to parse into memory after joining. -1 follows the JVM heap (ceiling 60).");
        STARTUP_WARMUP_MODELS = builder.defineInRange("StartupWarmupModels", -1, -1, 60);
        builder.comment("Soft cap on models kept parsed in memory. 0 follows the warmup budget. Models in use are never evicted.");
        MAX_RESIDENT_MODELS = builder.defineInRange("MaxResidentModels", 0, 0, 512);
        builder.comment("Disk cache for models downloaded from servers, in MB. When it is over the limit, the oldest cached files are deleted as you leave a server and have to be downloaded again.");
        CLIENT_CACHE_MAX_MB = builder.defineInRange("ClientCacheMaxMB", 1024, 128, 16384);
        builder.comment("Slow down other players' YSM animations by distance.");
        ANIMATION_DISTANCE_LOD = builder.define("AnimationDistanceLod", true);
        builder.comment("Switch other players back to the vanilla model past this distance, in blocks. 0 disables the cutoff.");
        MODEL_RENDER_DISTANCE = builder.defineInRange("ModelRenderDistance", 128, 0, 512);
        builder.comment("Draw the player's vanilla cape when the YSM model does not include one.");
        VANILLA_CAPE_FALLBACK = builder.define("VanillaCapeFallback", true);
        builder.comment("Draw the worn elytra, including custom elytra skins, when the YSM model does not include wings.");
        VANILLA_ELYTRA_FALLBACK = builder.define("VanillaElytraFallback", true);
        builder.comment("Log one [YSM] perf line per minute with per-frame time split.");
        PERF_LOG = builder.define("PerfLog", true);
        builder.comment("Skin meshes through a flat cache. A model that fails the first-draw position check stays on the old path.");
        FAST_SKIN = builder.define("FastSkin", true);
        builder.comment("Keep a model's bone matrices while its pose does not change instead of rebuilding them every frame, and send them to the graphics card in one copy. Turn off if parts of a model look wrong.");
        POSE_CACHE = builder.define("PoseCache", true);
        builder.comment("When the server skin has no cape, draw this account's own cape on the local player.");
        LOCAL_ACCOUNT_CAPE_FALLBACK = builder.define("LocalAccountCapeFallback", true);
        ROULETTE_SETTINGS_MODE = builder.defineEnum("RouletteSettingsMode", RouletteSettingsMode.MODERN);
        ROULETTE_MODE = builder.defineEnum("RouletteMode", RouletteMode.CLASSIC);
        BLUR_GUI = builder.define("BlurGui", true);
        TEXTURE_SCREEN_MODE = builder.defineEnum("TextureScreenMode", TextureScreenMode.MODERN);
        MODEL_INFO_SCREEN_MODE = builder.defineEnum("ModelInfoScreenMode", ModelInfoScreenMode.MODERN);
        builder.comment("The amount of volume when the animation is played.");
        SOUND_VOLUME = builder.defineInRange("SoundVolume", 100.0d, 0.0d, 100.0d);
        builder.comment("Whether to display model ID first in the model selection screen, instead of the model name filled in by the model author.");
        SHOW_MODEL_ID_FIRST = builder.define("ShowModelIdFirst", false);
        builder.pop();
        builder.push("Integration");
        SOPHISTICATEDBACKPACK = builder.define("SophisticatedBackpack", true);
        PARCOOL = builder.define("Parcool", true);
        builder.pop();
    }
}