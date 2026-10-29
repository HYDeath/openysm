package rip.ysm.api.config;

import dev.architectury.injectables.annotations.ExpectPlatform;
import rip.ysm.config.YsmConfigSpec;
import rip.ysm.config.YsmModConfig;

public final class ConfigRegistration {

    private ConfigRegistration() {
    }

    @ExpectPlatform
    public static void register(String modId, YsmModConfig.Type type, YsmConfigSpec spec) {
        throw new AssertionError();
    }
}
