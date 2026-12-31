package com.elfmcys.yesstevemodel.resource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** C12: a model that is a folder reads its own files only. */
class FolderModelPathTest {

    @TempDir
    Path dir;

    private int bytesOf(String texture) throws Exception {
        Path model = Files.createDirectories(dir.resolve("custom/model"));
        Files.createDirectories(model.resolve("textures"));
        Files.write(dir.resolve("private.png"), Models.png(8, 8));
        Files.write(model.resolve("textures/own.png"), Models.png(8, 8));
        Files.writeString(model.resolve("ysm.json"), "{\"files\":{\"player\":{\"texture\":[\"" + texture + "\"]}}}");
        try (YSMFolderDeserializer reader = new YSMFolderDeserializer(model)) {
            var textures = reader.deserialize().mainEntity.textures.values();
            byte[] data = textures.isEmpty() ? null : textures.iterator().next().data;
            return data == null ? 0 : data.length;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    @Test
    void theOwnTextureIsRead() throws Exception {
        assertTrue(bytesOf("textures/own.png") > 0);
        assertTrue(bytesOf("textures/../textures/own.png") > 0);
    }

    @Test
    void filesOutsideAreNot() throws Exception {
        assertEquals(0, bytesOf("../../private.png"));
        assertEquals(0, bytesOf("textures/../../../private.png"));
        assertEquals(0, bytesOf("/" + dir.resolve("private.png")));
        Path model = Files.createDirectories(dir.resolve("custom/model/textures"));
        Files.write(dir.resolve("private.png"), Models.png(8, 8));
        Files.createSymbolicLink(model.resolve("link.png"), dir.resolve("private.png"));
        assertEquals(0, bytesOf("textures/link.png"));
    }
}
