package com.elfmcys.yesstevemodel.client.event;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.entity.PlayerPreviewEntity;
import com.elfmcys.yesstevemodel.event.api.SpecialPlayerRenderEvent;
import dev.architectury.event.EventResult;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.entity.player.Player;
import rip.ysm.api.PlatformAPI;

public class PlayerSkinTextureManager {

    private static final Identifier STEVE_SKIN = Identifier.parse("textures/entity/player/wide/steve.png");

    private static final Identifier ALEX_SKIN = Identifier.parse("textures/entity/player/slim/alex.png");

    private static final String STEVE_TEXTURE_ID = "misc/2_steve";

    private static final String STEVE_TEXTURE_FILE = "textures/tartaric_acid.png";

    private static final String ALEX_TEXTURE_ID = "misc/1_alex";

    private PlayerSkinTextureManager() {
    }

    public static void register() {
        if (PlatformAPI.isServer()) {
            return;
        }
        SpecialPlayerRenderEvent.EVENT.register(PlayerSkinTextureManager::onRenderTexture);
    }

    private static EventResult onRenderTexture(SpecialPlayerRenderEvent event) {
        Identifier location;
        if (!YesSteveModel.isAvailable()) {
            return EventResult.pass();
        }
        Player player = event.getPlayer();
        if (isDefaultSkin(event.getModelId()) && player instanceof AbstractClientPlayer abstractClientPlayer) {
            location = getPlayerSkinTexture(event.getModelId(), abstractClientPlayer);
            event.setTextureLocation(location);
        }
        return EventResult.pass();
    }

    public static Identifier getPlayerSkinTexture(String modelId, AbstractClientPlayer player) {
        Minecraft minecraft = Minecraft.getInstance();
        AbstractClientPlayer skinPlayer = player;
        if (isPreviewDummy(player) && minecraft.player instanceof AbstractClientPlayer localPlayer) {
            skinPlayer = localPlayer;
        }

        PlayerInfo info = minecraft.getConnection() == null ? null : minecraft.getConnection().getPlayerInfo(skinPlayer.getUUID());
        Identifier serverSkin = skinLocation(info == null ? null : info.getSkin());
        if (serverSkin != null) {
            return serverSkin;
        }

        Identifier entitySkin = skinLocation(skinPlayer.getSkin());
        if (entitySkin != null) {
            return entitySkin;
        }
        return getSkinTexture(modelId);
    }

    private static Identifier skinLocation(PlayerSkin skin) {
        return skin != null && skin.body() != null ? skin.body().texturePath() : null;
    }

    private static boolean isPreviewDummy(AbstractClientPlayer player) {
        return PlayerPreviewEntity.isPreviewPlayer(player);
    }

    public static boolean isDefaultSkinModel(String str) {
        return isDefaultSkin(str);
    }

    private static boolean isDefaultSkin(String str) {
        return isSteveSkin(str) || isAlexSkin(str);
    }

    private static Identifier getSkinTexture(String str) {
        return isSteveSkin(str) ? STEVE_SKIN : ALEX_SKIN;
    }

    private static boolean isSteveSkin(String str) {
        String id = normalizeId(str);
        return id.equals(STEVE_TEXTURE_ID)
                || id.endsWith("/" + STEVE_TEXTURE_ID)
                || id.equals("steve")
                || id.endsWith("/steve")
                || id.equals(STEVE_TEXTURE_FILE)
                || id.endsWith("/" + STEVE_TEXTURE_FILE);
    }

    private static boolean isAlexSkin(String str) {
        String id = normalizeId(str);
        return id.equals(ALEX_TEXTURE_ID) || id.endsWith("/" + ALEX_TEXTURE_ID) || id.equals("alex") || id.endsWith("/alex");
    }

    private static String normalizeId(String str) {
        if (str == null) {
            return "";
        }
        String id = str.trim().replace('\\', '/').toLowerCase();
        if (id.endsWith("/ysm.json")) {
            id = id.substring(0, id.length() - "/ysm.json".length());
        }
        if (id.endsWith(".ysm")) {
            id = id.substring(0, id.length() - ".ysm".length());
        }
        if (id.startsWith("built/")) {
            id = id.substring("built/".length());
        } else if (id.startsWith("custom/")) {
            id = id.substring("custom/".length());
        }
        return id;
    }
}
