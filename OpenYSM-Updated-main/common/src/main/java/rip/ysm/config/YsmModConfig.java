package rip.ysm.config;

/**
 * Stand-in for {@code net.neoforged.fml.config.ModConfig}. Kept in our package so a bundled
 * Forge Config API Port cannot shadow the type OpenYSM actually registers against.
 */
public final class YsmModConfig {

    private YsmModConfig() {
    }

    public enum Type {
        CLIENT,
        COMMON,
        SERVER
    }
}
