package rip.ysm.velocity;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Manual comparison tool: {@code gradle joinStorm -PoldJar=<previous bridge jar>} runs the same join scenario
 * against the previous bridge build (loaded child-first from the jar) and against the current classes.
 */
public final class JoinStormCompare {

    private JoinStormCompare() {
    }

    public static void main(String[] args) throws Exception {
        int players = args.length > 0 ? Integer.parseInt(args[0]) : 40;
        String oldJar = System.getProperty("oldJar");
        if (oldJar != null && !oldJar.isBlank()) {
            Path dir = Files.createTempDirectory("joinstorm-old");
            try {
                ClassLoader old = BridgeHarness.childFirstLoader(Path.of(oldJar));
                JoinStormScenario.Report report = JoinStormScenario.run(old, dir, players);
                System.out.println(report.line("OLD"));
            } catch (Throwable t) {
                System.out.println("OLD  could not be measured: " + t);
            }
        }
        Path dir = Files.createTempDirectory("joinstorm-new");
        JoinStormScenario.Report report = JoinStormScenario.run(BridgeHarness.class.getClassLoader(), dir, players);
        System.out.println(report.line("NEW"));
        System.exit(0);
    }
}
