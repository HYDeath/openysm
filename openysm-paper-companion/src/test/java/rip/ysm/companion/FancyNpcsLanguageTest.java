package rip.ysm.companion;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FancyNpcsLanguageTest {

    @TempDir
    private Path dir;

    private Path file() {
        return dir.resolve("FancyNpcs/languages/zh_cn.yml");
    }

    private static byte[] ours() throws Exception {
        try (var in = FancyNpcsLanguage.class.getResourceAsStream("/languages/zh_cn.yml")) {
            return in.readAllBytes();
        }
    }

    private void start() {
        assertTrue(FancyNpcsLanguage.deploy(dir.resolve("FancyNpcs").toFile(), new File(dir.toFile(), "Companion/zh_cn.yml.sha256"), true, Logger.getAnonymousLogger()));
    }

    @Test
    void itComesWhenItIsMissing() throws Exception {
        start();
        assertArrayEquals(ours(), Files.readAllBytes(file()));
        start();
        assertArrayEquals(ours(), Files.readAllBytes(file()));
    }

    @Test
    void whatTheOwnerChangedStays() throws Exception {
        start();
        Files.writeString(file(), Files.readString(file()) + "# mine\n");
        byte[] changed = Files.readAllBytes(file());
        start();
        start();
        assertArrayEquals(changed, Files.readAllBytes(file()));
    }

    /** Somebody who had a version of this plugin that did not write down what it brought. */
    @Test
    void anUnknownFileFromBeforeIsTheOwners() throws Exception {
        Files.createDirectories(file().getParent());
        Files.writeString(file(), "mine: true\n");
        start();
        assertEquals("mine: true\n", Files.readString(file()));
    }

    /** The next version of this plugin finds what this one brought. */
    @Test
    void anOlderOneOfOursIsReplaced() throws Exception {
        Files.createDirectories(file().getParent());
        Files.writeString(file(), "old: true\n");
        Files.createDirectories(dir.resolve("Companion"));
        Files.writeString(dir.resolve("Companion/zh_cn.yml.sha256"), java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest("old: true\n".getBytes())));
        start();
        assertArrayEquals(ours(), Files.readAllBytes(file()));
    }
}
