package com.elfmcys.yesstevemodel.client.input;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.util.InputUtil;
import dev.architectury.event.EventResult;
import dev.architectury.event.events.client.ClientRawInputEvent;
import rip.ysm.api.PlatformAPI;

import java.util.Arrays;

public class InputStateKey {

    public static volatile boolean[] keyStates = new boolean[349];

    public static volatile boolean[] mouseStates = new boolean[8];

    /** Something was pressed since all of them were let go. */
    private static boolean anyDown;

    private static final int[] SCANCODE_TO_GLFW = new int[512];

    static {
        Arrays.fill(SCANCODE_TO_GLFW, -1);
        for (int i = 0; i < 26; i++) {
            SCANCODE_TO_GLFW[4 + i] = 65 + i;
        }
        for (int i = 1; i <= 9; i++) {
            SCANCODE_TO_GLFW[29 + i] = 48 + i;
        }
        SCANCODE_TO_GLFW[39] = 48;
        SCANCODE_TO_GLFW[40] = 257;
        SCANCODE_TO_GLFW[41] = 256;
        SCANCODE_TO_GLFW[42] = 259;
        SCANCODE_TO_GLFW[43] = 258;
        SCANCODE_TO_GLFW[44] = 32;
        SCANCODE_TO_GLFW[45] = 45;
        SCANCODE_TO_GLFW[46] = 61;
        SCANCODE_TO_GLFW[47] = 91;
        SCANCODE_TO_GLFW[48] = 93;
        SCANCODE_TO_GLFW[49] = 92;
        SCANCODE_TO_GLFW[51] = 59;
        SCANCODE_TO_GLFW[52] = 39;
        SCANCODE_TO_GLFW[53] = 96;
        SCANCODE_TO_GLFW[54] = 44;
        SCANCODE_TO_GLFW[55] = 46;
        SCANCODE_TO_GLFW[56] = 47;
        SCANCODE_TO_GLFW[57] = 280;
        for (int i = 0; i < 12; i++) {
            SCANCODE_TO_GLFW[58 + i] = 290 + i;
        }
        SCANCODE_TO_GLFW[70] = 283;
        SCANCODE_TO_GLFW[71] = 281;
        SCANCODE_TO_GLFW[72] = 284;
        SCANCODE_TO_GLFW[73] = 260;
        SCANCODE_TO_GLFW[74] = 268;
        SCANCODE_TO_GLFW[75] = 266;
        SCANCODE_TO_GLFW[76] = 261;
        SCANCODE_TO_GLFW[77] = 269;
        SCANCODE_TO_GLFW[78] = 267;
        SCANCODE_TO_GLFW[79] = 262;
        SCANCODE_TO_GLFW[80] = 263;
        SCANCODE_TO_GLFW[81] = 264;
        SCANCODE_TO_GLFW[82] = 265;
        SCANCODE_TO_GLFW[83] = 282;
        SCANCODE_TO_GLFW[84] = 331;
        SCANCODE_TO_GLFW[85] = 332;
        SCANCODE_TO_GLFW[86] = 333;
        SCANCODE_TO_GLFW[87] = 334;
        SCANCODE_TO_GLFW[88] = 335;
        SCANCODE_TO_GLFW[89] = 321;
        SCANCODE_TO_GLFW[90] = 322;
        SCANCODE_TO_GLFW[91] = 323;
        SCANCODE_TO_GLFW[92] = 324;
        SCANCODE_TO_GLFW[93] = 325;
        SCANCODE_TO_GLFW[94] = 326;
        SCANCODE_TO_GLFW[95] = 327;
        SCANCODE_TO_GLFW[96] = 328;
        SCANCODE_TO_GLFW[97] = 329;
        SCANCODE_TO_GLFW[98] = 320;
        SCANCODE_TO_GLFW[99] = 330;
        SCANCODE_TO_GLFW[101] = 348;
        SCANCODE_TO_GLFW[103] = 336;
        for (int i = 0; i < 12; i++) {
            SCANCODE_TO_GLFW[104 + i] = 302 + i;
        }
        SCANCODE_TO_GLFW[224] = 341;
        SCANCODE_TO_GLFW[225] = 340;
        SCANCODE_TO_GLFW[226] = 342;
        SCANCODE_TO_GLFW[227] = 343;
        SCANCODE_TO_GLFW[228] = 345;
        SCANCODE_TO_GLFW[229] = 344;
        SCANCODE_TO_GLFW[230] = 346;
        SCANCODE_TO_GLFW[231] = 347;
    }

    private InputStateKey() {
    }

    public static void register() {
        if (PlatformAPI.isServer()) {
            return;
        }
        ClientRawInputEvent.KEY_PRESSED.register((client, action, event) -> {
            onKeyInput(event.key(), action);
            return EventResult.pass();
        });
        ClientRawInputEvent.MOUSE_CLICKED_PRE.register((client, buttonInfo, action) -> {
            onMouseInput(buttonInfo.button(), action);
            return EventResult.pass();
        });
    }

    /**
     * Every tick. While a screen is open, or the window is in the background, the game does not say that a key was let go: all of them
     * count as up then, and one that is still held counts again when it is pressed again.
     */
    public static void tick() {
        if (anyDown && !InputUtil.isPlayerReady()) {
            letGo();
        }
    }

    private static void letGo() {
        anyDown = false;
        Arrays.fill(keyStates, false);
        Arrays.fill(mouseStates, false);
    }

    private static void onKeyInput(int scancode, int action) {
        if (!YesSteveModel.isAvailable()) {
            return;
        }
        if (!InputUtil.isPlayerReady()) {
            letGo(); // the screen may be closed again before the next tick
            return;
        }
        if (scancode < 0 || scancode >= SCANCODE_TO_GLFW.length) {
            return;
        }
        int keyCode = com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE == 256 ? scancode : SCANCODE_TO_GLFW[scancode]; // 26.1.2 already gives the numbers of GLFW
        if (keyCode < 32 || keyCode > 348) {
            return;
        }
        if (action == 1) {
            keyStates[keyCode] = true;
            anyDown = true;
        } else if (action == 0) {
            keyStates[keyCode] = false;
        }
    }

    private static void onMouseInput(int button, int action) {
        if (!YesSteveModel.isAvailable()) {
            return;
        }
        if (!InputUtil.isPlayerReady()) {
            letGo();
            return;
        }
        int glfwButton = com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE == 256 ? button : switch (button) { // the same for the buttons
            case 1 -> 0;
            case 3 -> 1;
            case 2 -> 2;
            case 4 -> 3;
            case 5 -> 4;
            case 6 -> 5;
            case 7 -> 6;
            case 8 -> 7;
            default -> button;
        };
        if (glfwButton < 0 || glfwButton > 7) {
            return;
        }
        if (action == 1) {
            mouseStates[glfwButton] = true;
            anyDown = true;
        } else if (action == 0) {
            mouseStates[glfwButton] = false;
        }
    }
}
