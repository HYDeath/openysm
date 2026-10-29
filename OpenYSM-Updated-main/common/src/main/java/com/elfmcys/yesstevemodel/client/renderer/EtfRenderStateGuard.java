package com.elfmcys.yesstevemodel.client.renderer;

import com.elfmcys.yesstevemodel.YesSteveModel;
import net.minecraft.client.renderer.entity.state.EntityRenderState;

import java.lang.reflect.Field;

/**
 * ETF 7.x stores its render state on {@code EntityRenderState.etf$state} and mounts that object
 * for the whole {@code EntityRenderDispatcher.submit}. Re-running {@code extractRenderState} on
 * the same state replaces the field, so ETF later verifies an object that was never mounted and
 * logs "ETFState stack has popped early" once per feature layer.
 */
public final class EtfRenderStateGuard {
    private static final Field ETF_STATE = findEtfState();
    private static volatile boolean loggedRestore;

    private EtfRenderStateGuard() {
    }

    public static Object capture(EntityRenderState state) {
        if (ETF_STATE == null || state == null) {
            return null;
        }
        try {
            return ETF_STATE.get(state);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void restore(EntityRenderState state, Object saved) {
        if (ETF_STATE == null || state == null) {
            return;
        }
        try {
            Object current = ETF_STATE.get(state);
            if (current == saved) {
                return;
            }
            ETF_STATE.set(state, saved);
            if (!loggedRestore) {
                loggedRestore = true;
                YesSteveModel.LOGGER.info("[YSM] Restored ETF render state after an in-submit extract (this log is once per session)");
            }
        } catch (Throwable ignored) {
        }
    }

    private static Field findEtfState() {
        try {
            Field field = EntityRenderState.class.getDeclaredField("etf$state");
            field.setAccessible(true);
            return field;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
