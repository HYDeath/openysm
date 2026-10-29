package rip.ysm.compat.oculus.fabric;

import net.fabricmc.loader.api.FabricLoader;

import java.lang.reflect.Method;

public final class OculusCompatImpl {
    private static final boolean IRIS_LOADED = FabricLoader.getInstance().isModLoaded("iris");
    private static final Method SHADER_PACK_IN_USE = irisMethod("isShaderPackInUse");
    private static final Method SHADOW_PASS = irisMethod("isRenderingShadowPass");

    private OculusCompatImpl() {
    }

    public static boolean isLoaded() {
        return IRIS_LOADED;
    }

    public static boolean isPBRActive() {
        return IRIS_LOADED && shadowPass();
    }

    public static void updatePBRState() {
    }

    public static boolean isShaderPackInUse() {
        return IRIS_LOADED && invoke(SHADER_PACK_IN_USE);
    }

    public static boolean isRenderingShadowPass() {
        return IRIS_LOADED && shadowPass();
    }

    private static boolean shadowPass() {
        return invoke(SHADOW_PASS);
    }

    private static Method irisMethod(String name) {
        if (!IRIS_LOADED) {
            return null;
        }
        try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object instance = api.getMethod("getInstance").invoke(null);
            return instance.getClass().getMethod(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static volatile Object irisApi;

    private static boolean invoke(Method method) {
        if (method == null) {
            return false;
        }
        try {
            Object instance = irisApi;
            if (instance == null) {
                Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                instance = api.getMethod("getInstance").invoke(null);
                irisApi = instance;
            }
            return Boolean.TRUE.equals(method.invoke(instance));
        } catch (Throwable ignored) {
            return false;
        }
    }
}
