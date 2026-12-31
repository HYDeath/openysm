package com.elfmcys.yesstevemodel.client.event;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.capability.PlayerCapability;
import com.elfmcys.yesstevemodel.client.gui.AnimationRouletteScreen;
import com.elfmcys.yesstevemodel.client.input.AltKey;
import com.elfmcys.yesstevemodel.client.input.AnimationRouletteKey;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.network.message.C2SPlayAnimationPacket;
import dev.architectury.event.EventResult;
import dev.architectury.event.events.client.ClientRawInputEvent;
import dev.architectury.event.events.client.ClientTickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.LocalPlayer;
import rip.ysm.gui.ModernAnimationRouletteScreen;

/**
 * Animation roulette "lock": while locked, the action the player is playing is kept when they move;
 * while unlocked, moving cancels it.
 *
 * <p>The flag is purely client side and never touched by the server or by world / server changes.
 * It is persisted in the client config so it also survives a client restart, and every change is
 * logged (with a stack trace when started with {@code -Dysm.debug.lock=1}) so an unexpected flip can
 * be traced to its cause.</p>
 */
public class AnimationLockEvent {

    private static final boolean DEBUG = Boolean.getBoolean("ysm.debug.lock");

    private static boolean animationLocked = false;

    private AnimationLockEvent() {
    }

    public static void register() {
        animationLocked = readPersisted();
        if (animationLocked) {
            YesSteveModel.LOGGER.info("[YSM] Roulette lock restored from config: on");
        }
        ClientRawInputEvent.KEY_PRESSED.register((client, action, event) -> {
            if (YesSteveModel.isAvailable() && AltKey.isAsked(action, event, AnimationRouletteKey.KEY_LOCK)) {
                if (canToggleWithKey()) {
                    setLocked(!animationLocked, "key");
                    AltKey.keepFromOthers(event, AnimationRouletteKey.KEY_LOCK, client.options.keyMappings);
                } else if (DEBUG) {
                    YesSteveModel.LOGGER.info("[YSM] Roulette lock key ignored: not in game or another screen is open");
                }
            }
            return EventResult.pass();
        });
        ClientTickEvent.CLIENT_POST.register(AnimationLockEvent::onClientTick);
    }

    /**
     * The raw key event fires for every screen, including chat. Typing a command that happens to
     * contain the bound character (for example while teleporting or switching server) must not flip
     * the lock, so only react in the world or on the roulette screens themselves.
     */
    private static boolean canToggleWithKey() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null) {
            return false;
        }
        Screen screen = rip.ysm.compat.mc.McClient.screen(minecraft);
        return screen == null
                || screen instanceof AnimationRouletteScreen
                || screen instanceof ModernAnimationRouletteScreen;
    }

    private static void onClientTick(Minecraft client) {
        LocalPlayer localPlayer;
        if (YesSteveModel.isAvailable() && !animationLocked && (localPlayer = client.player) != null && isPlayerMoving(localPlayer)) {
            PlayerCapability.get(localPlayer).ifPresent(cap -> {
                if (cap.isModelSwitching()) {
                    cap.clearModelSwitch();
                    if (NetworkHandler.isClientConnected()) {
                        NetworkHandler.sendToServer(C2SPlayAnimationPacket.createDefault());
                    }
                }
            });
        }
    }

    public static boolean isPlayerMoving(LocalPlayer localPlayer) {
        ClientInput input = localPlayer.input;
        if (input == null) {
            return false;
        }
        net.minecraft.world.phys.Vec2 move = input.getMoveVector();
        return isSignificantImpulse(move.x) || isSignificantImpulse(move.y) || input.keyPresses.jump() || input.keyPresses.shift();
    }

    private static boolean isSignificantImpulse(float impulse) {
        return Math.abs(impulse) > 1.0E-5f;
    }

    public static void toggleLock() {
        setLocked(!animationLocked, "button");
    }

    public static boolean isLocked() {
        return animationLocked;
    }

    /** Single place that changes the flag: persists it and leaves an audit trail. */
    public static void setLocked(boolean locked, String reason) {
        if (animationLocked == locked) {
            return;
        }
        animationLocked = locked;
        persist(locked);
        YesSteveModel.LOGGER.info("[YSM] Roulette lock -> {} ({})", locked ? "on" : "off", reason);
        if (DEBUG) {
            YesSteveModel.LOGGER.info("[YSM] Roulette lock change trace", new Throwable("roulette lock change"));
        }
    }

    private static boolean readPersisted() {
        try {
            return GeneralConfig.ROULETTE_LOCKED != null && Boolean.TRUE.equals(GeneralConfig.ROULETTE_LOCKED.get());
        } catch (Throwable t) {
            return false;
        }
    }

    private static void persist(boolean locked) {
        try {
            if (GeneralConfig.ROULETTE_LOCKED != null) {
                // set() persists immediately (see YsmConfigSpec.ConfigValue.set)
                GeneralConfig.ROULETTE_LOCKED.set(locked);
            }
        } catch (Throwable t) {
            YesSteveModel.LOGGER.warn("[YSM] Could not persist roulette lock state: {}", t.toString());
        }
    }
}
