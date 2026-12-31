package rip.ysm.library;

import com.elfmcys.yesstevemodel.resource.ModelLimits;
import com.elfmcys.yesstevemodel.resource.ModelLimits.Limits;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;
import rip.ysm.security.YsmCrypt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

/**
 * Checks models without a server, with the same limits as a server. Nothing is written.
 *
 * <pre>java -cp plugin.jar:server.jar rip.ysm.library.CheckModels [--upload] [--numbers] folder-or-file …</pre>
 */
public final class CheckModels {

    private CheckModels() {
    }

    public static void main(String[] args) throws IOException {
        Limits limits = Limits.OWN;
        boolean numbers = false;
        List<Path> roots = new ArrayList<>();
        for (String arg : args) {
            switch (arg) {
                case "--upload" -> limits = Limits.upload(64L << 20, 30);
                case "--numbers" -> numbers = true;
                default -> roots.add(Path.of(arg));
            }
        }
        if (roots.isEmpty()) {
            System.out.println("""
                    Checks YSM models (folders with a ysm.json, .ysm and .zip files) without a server. Nothing is written.
                      java -cp PLUGIN.jar:SERVER.jar rip.ysm.library.CheckModels [--upload] [--numbers] FOLDER_OR_FILE …
                    SERVER.jar: velocity.jar, or for Folia the libraries folder: java -cp "PLUGIN.jar:$(find libraries -name '*.jar' | tr '\\n' ':')"
                      --upload   with the stricter limits for files that players send
                      --numbers  how large each model is""");
            System.exit(2);
        }
        for (Path root : roots) {
            if (!Files.exists(root)) {
                System.out.println("There is no file or folder " + root.toAbsolutePath() + "; nothing was checked");
                System.exit(2);
            }
        }
        try {
            Class.forName("io.netty.buffer.ByteBuf");
            Class.forName("com.google.gson.JsonParser");
        } catch (ClassNotFoundException e) {
            System.out.println("Part of the server is needed as well (Netty and Gson): start it with -cp PLUGIN.jar:velocity.jar");
            System.exit(2);
        }
        byte[] key = new byte[56];
        int good = 0;
        int refused = 0;
        for (Path root : roots) {
            for (Path file : models(root)) {
                var without = new java.util.concurrent.CopyOnWriteArrayList<String>();
                try {
                    RawYsmModel model = ModelFiles.read(file, limits, without);
                    long[] read = ModelFiles.lastUse;
                    long[] hashes = YsmCrypt.calculateModelHashes(model.properties.sha256, key);
                    ModelFiles.Cache cache = ModelFiles.makeCache(model, key, hashes[0], hashes[1], limits);
                    good++;
                    System.out.println("ok       " + file + (numbers ? "  read " + read[0] + " B, " + read[1] + " parts, " + read[2] + " JSON values; clients get "
                            + cache.content().length + " B in " + cache.file().length + ", " + ModelFiles.lastUse[1] + " parts, sum "
                            + HexFormat.of().formatHex(cache.sum(), 0, 8) : ""));
                } catch (Throwable e) {
                    refused++;
                    System.out.println("REFUSED  " + file + ": " + (e.getMessage() == null ? ModelLimits.reason(e) : e.getMessage()) + (without.isEmpty() ? "" : "; " + ModelFiles.list(without)));
                }
            }
        }
        System.out.println(good + " good, " + refused + " refused");
        System.exit(refused == 0 ? 0 : 1);
    }

    private static List<Path> models(Path root) throws IOException {
        if (Files.isRegularFile(root)) {
            return List.of(root);
        }
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile).filter(file -> {
                String name = file.getFileName().toString();
                return name.equals("ysm.json") || name.endsWith(".ysm") || name.endsWith(".zip");
            }).sorted().toList();
        }
    }
}
