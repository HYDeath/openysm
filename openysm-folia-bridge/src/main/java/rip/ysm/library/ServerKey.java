package rip.ysm.library;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.logging.Logger;

/** The key of {@code cache/server_index}. The names of all files that clients keep come from it: with another one everybody loads all models again. */
public final class ServerKey {

    private static final int LENGTH = 56;

    private ServerKey() {
    }

    /**
     * @param inUse the key since the last time, null at the start. It stays, whatever happened to the file.
     * @return always a key, also when the file can be neither read nor written
     */
    public static byte[] load(Path file, byte[] inUse, Logger logger) {
        String why;
        boolean mayWrite = true;
        try {
            byte[] content = Files.readAllBytes(file);
            try {
                byte[] key = Base64.getDecoder().decode(JsonParser.parseString(new String(content, StandardCharsets.UTF_8))
                        .getAsJsonObject().get("server_key").getAsString());
                if (key.length == LENGTH) {
                    return key;
                }
                why = "is damaged (the key has " + key.length + " bytes)";
            } catch (RuntimeException e) {
                why = "is damaged";
            }
            try {
                why += " and is kept as " + DamagedFile.keep(file).getFileName();
            } catch (IOException e) {
                why += " and could not be copied (" + e + ")";
                mayWrite = false;
            }
        } catch (NoSuchFileException e) {
            why = "is not there";
        } catch (IOException e) {
            why = "could not be read (" + e + ")"; // it may be in order
            mayWrite = false;
        }
        byte[] key = inUse;
        if (key == null) {
            key = new byte[LENGTH];
            new SecureRandom().nextBytes(key);
        }
        String text = "[OpenYSM] The key file " + file.getFileName() + " " + why + "; " + (inUse == null ? "a new key is used" : "the key in use stays");
        if (mayWrite) {
            JsonObject json = new JsonObject();
            json.addProperty("server_key", Base64.getEncoder().encodeToString(key));
            try {
                CacheFolder.write(file, new GsonBuilder().setPrettyPrinting().create().toJson(json).getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                mayWrite = false;
                text += ", and could not be saved (" + e + ")";
            }
        }
        if (why.equals("is not there") && mayWrite) {
            logger.info(text);
        } else {
            logger.warning(text + (inUse == null ? ". All clients load all models once more" : "") + (mayWrite ? "." : ", and again after the next start of the server."));
        }
        return key;
    }
}
