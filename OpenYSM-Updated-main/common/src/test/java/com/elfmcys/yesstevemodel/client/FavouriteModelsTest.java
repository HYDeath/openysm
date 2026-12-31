package com.elfmcys.yesstevemodel.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Row C14: a favourite was gone after each respawn, change of server and join. */
class FavouriteModelsTest {

    @TempDir
    Path folder;

    @Test
    void whatWasChosenIsThereTheNextTime() {
        Path file = folder.resolve("config/yes_steve_model/favourites.txt");
        assertTrue(FavouriteModels.read(file).isEmpty());
        FavouriteModels.keep(file, "wine_fox/01_taisho_maid", true);
        FavouriteModels.keep(file, "\u72d0\u72f8/ \u540d\u5b57 with blanks", true);
        FavouriteModels.keep(file, "wine_fox/01_taisho_maid", true);
        assertEquals(List.of("wine_fox/01_taisho_maid", "\u72d0\u72f8/ \u540d\u5b57 with blanks"), List.copyOf(FavouriteModels.read(file)));
        FavouriteModels.keep(file, "wine_fox/01_taisho_maid", false);
        assertEquals(List.of("\u72d0\u72f8/ \u540d\u5b57 with blanks"), List.copyOf(FavouriteModels.read(file)));
    }

    @Test
    void aNameThatWouldBreakTheFileIsLeftOut() {
        Path file = folder.resolve("favourites.txt");
        for (String bad : new String[]{null, "", "a\nb", "a\rb"}) FavouriteModels.keep(file, bad, true);
        assertFalse(Files.exists(file));
    }

    @Test
    void aDamagedOrBlockedFileStopsNothing() throws Exception {
        Path file = folder.resolve("favourites.txt");
        Files.write(file, new byte[]{(byte) 0xff, (byte) 0xfe, 0, 1});
        assertTrue(FavouriteModels.read(file).isEmpty());
        FavouriteModels.keep(file, "a", true);
        assertEquals(List.of("a"), List.copyOf(FavouriteModels.read(file)));
        Path blocked = Files.writeString(folder.resolve("plain"), "").resolve("favourites.txt");
        assertDoesNotThrow(() -> FavouriteModels.keep(blocked, "a", true));
    }
}
