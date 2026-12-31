package com.elfmcys.yesstevemodel.client;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.capability.StarModelsCapability;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The favourites, kept in a file of the game folder, one model id in a line. The list of the player itself is gone with
 * each respawn, change of server and join, and only a server with the mod sends it again; one with the plugin does not keep it.
 */
public final class FavouriteModels {

    private FavouriteModels() {
    }

    /** For a player object that the game has just made. A server that keeps the list sends its own afterwards, which then counts. */
    public static void giveTo(LocalPlayer player) {
        Set<String> kept = read(file());
        if (!kept.isEmpty()) {
            StarModelsCapability.get(player).ifPresent(cap -> kept.forEach(cap::addModel));
        }
    }

    public static void keep(String modelId, boolean favourite) {
        keep(file(), modelId, favourite);
    }

    /** Reads the file anew each time: a second game may use the same folder. */
    static void keep(Path file, String modelId, boolean favourite) {
        if (modelId == null || modelId.isEmpty() || modelId.indexOf('\n') >= 0 || modelId.indexOf('\r') >= 0) {
            return;
        }
        Set<String> kept = read(file);
        if (!(favourite ? kept.add(modelId) : kept.remove(modelId))) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            Path next = file.resolveSibling(file.getFileName() + ".new");
            Files.write(next, kept);
            Files.move(next, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException failure) {
            YesSteveModel.LOGGER.warn("[YSM] the favourites could not be written to {}", file, failure);
        }
    }

    static Set<String> read(Path file) {
        Set<String> kept = new LinkedHashSet<>();
        if (Files.isRegularFile(file)) {
            try {
                kept.addAll(Files.readAllLines(file));
                kept.remove("");
            } catch (IOException failure) {
                YesSteveModel.LOGGER.warn("[YSM] the favourites could not be read from {}", file, failure);
            }
        }
        return kept;
    }

    private static Path file() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve(YesSteveModel.MOD_ID).resolve("favourites.txt");
    }
}
