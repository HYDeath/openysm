package rip.ysm.compat.xaero;

/**
 * Xaero builds a radar icon by submitting the live entity renderer into a small
 * immediate buffer. A full YSM mesh overflows that buffer and kills the process.
 * The icon falls back to the vanilla player model; the world and the model GUI do not.
 */
public final class RadarIconGuard {
    private static final StackWalker WALKER = StackWalker.getInstance();

    private RadarIconGuard() {
    }

    public static boolean isActive() {
        return WALKER.walk(stream -> stream.limit(64).anyMatch(frame -> {
            String name = frame.getClassName();
            return name.startsWith("xaero.hud.minimap.radar.icon")
                    || name.startsWith("xaero.lib.client.graphics.DynamicImmediate");
        }));
    }
}
