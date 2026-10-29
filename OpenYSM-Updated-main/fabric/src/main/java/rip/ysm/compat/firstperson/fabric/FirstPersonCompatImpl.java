package rip.ysm.compat.firstperson.fabric;

import com.elfmcys.yesstevemodel.YesSteveModel;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * First-person Model (CurseForge, tr7zw, mod ids {@code firstperson} and {@code firstpersonmod}).
 * 2.7.3 on 26.3 still exposes {@code dev.tr7zw.firstperson.api.FirstPersonAPI#isRenderingPlayer()},
 * which is true only while that mod submits the third-person body. The offset handler is the same
 * contract official YSM used: keep the mod's horizontal body offset and place the eyes on the model.
 */
public final class FirstPersonCompatImpl {

    private static final String[] MOD_IDS = {"firstperson", "firstpersonmod"};

    private static volatile boolean absent;
    private static volatile boolean bound;
    private static volatile boolean warned;
    private static volatile Method isRenderingPlayer;
    private static volatile float cameraDistance = 24.0f / 16.0f;

    private FirstPersonCompatImpl() {
    }

    public static boolean isLoaded() {
        ensureBound();
        return bound;
    }

    public static boolean isFirstPersonActive() {
        if (!isLoaded() || isRenderingPlayer == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(isRenderingPlayer.invoke(null));
        } catch (Throwable failure) {
            return false;
        }
    }

    public static boolean shouldHideHead() {
        return isFirstPersonActive();
    }

    public static void setCameraDistance(float distance) {
        cameraDistance = distance / 16.0f;
    }

    private static void ensureBound() {
        if (absent || bound) {
            return;
        }
        synchronized (FirstPersonCompatImpl.class) {
            if (absent || bound) {
                return;
            }
            if (!modPresent()) {
                absent = true;
                return;
            }
            try {
                Class<?> api = Class.forName("dev.tr7zw.firstperson.api.FirstPersonAPI");
                Method rendering = api.getMethod("isRenderingPlayer");
                Class<?> handler = Class.forName("dev.tr7zw.firstperson.api.PlayerOffsetHandler");
                Object proxy = Proxy.newProxyInstance(handler.getClassLoader(), new Class<?>[]{handler}, (unused, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return objectMethod(unused, method.getName(), args);
                    }
                    if ("applyOffset".equals(method.getName()) && args != null && args.length >= 4 && args[3] instanceof Vec3 current) {
                        return new Vec3(current.x, 1.5D - cameraDistance, current.z);
                    }
                    return null;
                });
                api.getMethod("registerPlayerHandler", Object.class).invoke(null, proxy);
                isRenderingPlayer = rendering;
                bound = true;
            } catch (Throwable failure) {
                if (!warned) {
                    warned = true;
                    YesSteveModel.LOGGER.warn("[YSM] First-person Model is installed but its API could not be bound", failure);
                }
            }
        }
    }

    private static boolean modPresent() {
        for (String modId : MOD_IDS) {
            if (FabricLoader.getInstance().isModLoaded(modId)) {
                return true;
            }
        }
        return false;
    }

    private static Object objectMethod(Object proxy, String name, Object[] args) {
        return switch (name) {
            case "toString" -> "YsmPlayerOffsetHandler";
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == (args == null || args.length == 0 ? null : args[0]);
            default -> null;
        };
    }
}
