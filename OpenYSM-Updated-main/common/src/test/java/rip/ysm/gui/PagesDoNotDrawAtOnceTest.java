package rip.ysm.gui;

import org.junit.jupiter.api.Test;
import rip.ysm.gpu.Pie;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** Row B11: the game collects a page and draws it later. What a page draws at once with GL is painted over; on OpenGL the wheel had no slices. */
class PagesDoNotDrawAtOnceTest {

    @Test
    void noPageCallsGlItself() throws Exception {
        Path classes = Path.of(Pie.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<String> found = new ArrayList<>();
        int looked = 0;
        for (String folder : new String[]{"rip/ysm/gui", "com/elfmcys/yesstevemodel/client/gui", "rip/ysm/gpu/Pie.class"}) {
            try (Stream<Path> files = Files.walk(classes.resolve(folder))) {
                for (Path file : files.filter(f -> f.toString().endsWith(".class")).toList()) {
                    looked++;
                    if (callsGl(file)) found.add(classes.relativize(file).toString());
                }
            }
        }
        assertTrue(looked > 50, "only " + looked + " classes were looked at");
        assertEquals(List.of(), found);
    }

    /** Row B7: the option "BlurGui" changed nothing on these pages, because the game had already blurred the world behind them. */
    @Test
    void whoeverAsksTheOptionLeavesTheBlurToIt() throws Exception {
        Path classes = Path.of(Pie.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<String> asks = new ArrayList<>(), blurredAnyway = new ArrayList<>();
        try (Stream<Path> files = Files.walk(classes.resolve("rip/ysm/gui"))) {
            for (Path file : files.filter(f -> f.toString().endsWith("Screen.class")).toList()) {
                String text = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
                if (!text.contains("BLUR_GUI")) continue;
                asks.add(file.getFileName().toString());
                if (!text.contains("extractBlurredBackground")) blurredAnyway.add(file.getFileName().toString());
            }
        }
        assertEquals(2, asks.size(), asks.toString());
        assertEquals(List.of(), blurredAnyway);
    }

    private static boolean callsGl(Path file) throws IOException {
        String text = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
        return text.contains("org/lwjgl/opengl/") || text.contains("GlStateManager");
    }
}
