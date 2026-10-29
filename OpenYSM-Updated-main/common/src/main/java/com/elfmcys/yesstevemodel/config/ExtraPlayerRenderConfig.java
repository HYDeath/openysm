package com.elfmcys.yesstevemodel.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import rip.ysm.config.YsmConfigSpec;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Extra-player-render overlay config.
 *
 * Previously backed by ForgeConfigSpec (via forgeconfigapiport), which broke in
 * forgeconfigapiport 26.1.5 due to API changes (IntValue.set(Integer) removed,
 * Config-object-not-assigned NPE).  Replaced with a plain JSON file so this
 * screen works regardless of which ForgeConfigApiPort version is installed.
 *
 * Config file: .minecraft/config/yesstevemodel-extrarender.json
 */
public class ExtraPlayerRenderConfig {

    // ── Public config values (same names as before so callers need no changes) ──

    public static final BooleanValue DISABLE_PLAYER_RENDER = new BooleanValue("DisablePlayerRender", true);
    public static final IntValue     PLAYER_POS_X          = new IntValue("PlayerPosX",       10);
    public static final IntValue     PLAYER_POS_Y          = new IntValue("PlayerPosY",       10);
    public static final DoubleValue  PLAYER_SCALE          = new DoubleValue("PlayerScale",   40.0);
    public static final DoubleValue  PLAYER_YAW_OFFSET     = new DoubleValue("PlayerYawOffset", 5.0);
    public static final IntValue     PLAYER_SCREEN_WIDTH   = new IntValue("PlayerScreenWidth",  0);
    public static final IntValue     PLAYER_SCREEN_HEIGHT  = new IntValue("PlayerScreenHeight", 0);

    // ── Internal state ────────────────────────────────────────────────────────

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static volatile boolean loaded = false;

    /** One-shot marker. A file without this exact stamp is forced off once, then left alone. */
    private static final String FORCE_OFF_KEY = "ForceOffExtraRenderOnce";
    private static final String FORCE_OFF_VALUE = "2.6.6.0";

    private static Path configPath() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return null;
        return mc.gameDirectory.toPath()
                .resolve("config")
                .resolve("yesstevemodel-extrarender.json");
    }

    static synchronized void ensureLoaded() {
        if (loaded) return;
        Path path = configPath();
        if (path == null) return;        // not yet safe to call Minecraft.getInstance()
        loaded = true;                   // mark loaded even on failure (use defaults)
        boolean needsForceOff = true;
        if (Files.exists(path)) {
            try {
                String json = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
                JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
                DISABLE_PLAYER_RENDER.value = getBool  (obj, DISABLE_PLAYER_RENDER.key, DISABLE_PLAYER_RENDER.value);
                PLAYER_POS_X.value          = getInt   (obj, PLAYER_POS_X.key,          PLAYER_POS_X.value);
                PLAYER_POS_Y.value          = getInt   (obj, PLAYER_POS_Y.key,          PLAYER_POS_Y.value);
                PLAYER_SCALE.value          = getDouble(obj, PLAYER_SCALE.key,          PLAYER_SCALE.value);
                PLAYER_YAW_OFFSET.value     = getDouble(obj, PLAYER_YAW_OFFSET.key,     PLAYER_YAW_OFFSET.value);
                PLAYER_SCREEN_WIDTH.value   = getInt   (obj, PLAYER_SCREEN_WIDTH.key,   PLAYER_SCREEN_WIDTH.value);
                PLAYER_SCREEN_HEIGHT.value  = getInt   (obj, PLAYER_SCREEN_HEIGHT.key,  PLAYER_SCREEN_HEIGHT.value);
                String marker = obj.has(FORCE_OFF_KEY) ? obj.get(FORCE_OFF_KEY).getAsString() : "";
                needsForceOff = !FORCE_OFF_VALUE.equals(marker);
            } catch (Exception ignored) {
                needsForceOff = true;
            }
        }
        if (needsForceOff) {
            DISABLE_PLAYER_RENDER.value = true;
            saveAll();
        }
    }

    static synchronized void saveAll() {
        Path path = configPath();
        if (path == null) return;
        try {
            Files.createDirectories(path.getParent());
            JsonObject obj = new JsonObject();
            obj.addProperty(DISABLE_PLAYER_RENDER.key, DISABLE_PLAYER_RENDER.value);
            obj.addProperty(PLAYER_POS_X.key,          PLAYER_POS_X.value);
            obj.addProperty(PLAYER_POS_Y.key,          PLAYER_POS_Y.value);
            obj.addProperty(PLAYER_SCALE.key,          PLAYER_SCALE.value);
            obj.addProperty(PLAYER_YAW_OFFSET.key,     PLAYER_YAW_OFFSET.value);
            obj.addProperty(PLAYER_SCREEN_WIDTH.key,   PLAYER_SCREEN_WIDTH.value);
            obj.addProperty(PLAYER_SCREEN_HEIGHT.key,  PLAYER_SCREEN_HEIGHT.value);
            obj.addProperty(FORCE_OFF_KEY, FORCE_OFF_VALUE);
            Files.write(path, GSON.toJson(obj).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
    }

    // ── JSON helpers ──────────────────────────────────────────────────────────

    private static boolean getBool  (JsonObject o, String k, boolean def) { return o.has(k) ? o.get(k).getAsBoolean() : def; }
    private static int     getInt   (JsonObject o, String k, int     def) { return o.has(k) ? o.get(k).getAsInt()     : def; }
    private static double  getDouble(JsonObject o, String k, double  def) { return o.has(k) ? o.get(k).getAsDouble()  : def; }

    // ── Kept for API compatibility with GeneralConfig.buildSpec() ─────────────

    /** No-op: config is now file-based; YsmConfigSpec entries removed. */
    public static void define(YsmConfigSpec.Builder builder) {}

    // ── Screen-layout utility helpers (unchanged from original) ──────────────

    public static int adaptBoxPosX(int x, float scale, int savedWidth, int currentWidth) {
        if (savedWidth <= 0 || currentWidth <= 0 || savedWidth == currentWidth) return x;
        float savedRange   = Math.max(1.0f, savedWidth   - scale);
        float currentRange = Math.max(1.0f, currentWidth - scale);
        return Math.round((x / savedRange) * currentRange);
    }

    public static int adaptPosY(int y, int savedHeight, int currentHeight) {
        if (savedHeight <= 0 || currentHeight <= 0 || savedHeight == currentHeight) return y;
        return Math.round((float) y * (float) currentHeight / (float) savedHeight);
    }

    public static float clampScale(float scale, int screenWidth, int screenHeight) {
        float maxScale = Math.min(360.0f,
                Math.min(Math.max(8.0f, screenWidth  - 20.0f),
                         Math.max(8.0f, (screenHeight - 20.0f) / 2.0f)));
        return Math.max(8.0f, Math.min(maxScale, scale));
    }

    public static int clampPosX(int x, float scale, int screenWidth) {
        int max = Math.max(0, screenWidth - (int) Math.ceil(scale));
        return Math.max(0, Math.min(max, x));
    }

    public static int clampPosY(int y, float scale, int screenHeight) {
        int max = Math.max(0, screenHeight - (int) Math.ceil(scale * 2.0f));
        return Math.max(0, Math.min(max, y));
    }

    // ── Value wrapper types ───────────────────────────────────────────────────

    public static final class IntValue {
        final String key;
        int value;
        IntValue(String key, int defaultValue) { this.key = key; this.value = defaultValue; }
        /** Returns the current value (loads from file on first call). */
        public Integer get()        { ensureLoaded(); return value; }
        public void    set(Integer v){ ensureLoaded(); value = v;   }
        /** Persists all ExtraPlayerRender settings to disk. */
        public void    save()        { saveAll();                   }
    }

    public static final class DoubleValue {
        final String key;
        double value;
        DoubleValue(String key, double defaultValue) { this.key = key; this.value = defaultValue; }
        public Double get()        { ensureLoaded(); return value; }
        public void   set(Double v){ ensureLoaded(); value = v;   }
        public void   save()       { saveAll();                   }
    }

    public static final class BooleanValue {
        final String key;
        boolean value;
        BooleanValue(String key, boolean defaultValue) { this.key = key; this.value = defaultValue; }
        public Boolean get()         { ensureLoaded(); return value; }
        public void    set(Boolean v){ ensureLoaded(); value = v != null && v; saveAll(); }
        public void    save()        { saveAll();                   }
    }
}
