package com.elfmcys.yesstevemodel.client.renderer;

import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;

import java.util.Locale;

/**
 * Decides whether a YSM model already draws its own cape or wings, so vanilla fallbacks stay off.
 */
public final class ModelWearables {
    private ModelWearables() {
    }

    public static boolean isBuiltinWingBone(String name) {
        if (name == null || name.isEmpty() || isElytraLocator(name)) {
            return false;
        }
        if (name.indexOf('翅') >= 0 || name.indexOf('翼') >= 0) {
            return true;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        int from = 0;
        while (from < lower.length()) {
            int at = lower.indexOf("wing", from);
            if (at < 0) {
                return false;
            }
            if (at == 0 || lower.charAt(at - 1) != 's') {
                return true;
            }
            from = at + 4;
        }
        return false;
    }

    public static boolean isElytraLocator(String name) {
        return "Elytra".equals(name) || (name != null && name.startsWith("Elytra"));
    }

    public static boolean isBuiltinCapeBone(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        if (name.indexOf('披') >= 0 || name.contains("斗篷")) {
            return true;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("cape") || lower.contains("cloak");
    }

    public static boolean molangUsesElytra(String text) {
        return text != null && (text.contains("has_elytra") || text.contains("elytra_rot"));
    }

    public static boolean molangUsesCape(String text) {
        return text != null && (text.contains("has_cape") || text.contains("cape_flap_amount"));
    }

    public static boolean rawUsesElytra(RawYsmModel raw) {
        return raw != null && scan(raw, true);
    }

    public static boolean rawUsesCape(RawYsmModel raw) {
        return raw != null && scan(raw, false);
    }

    private static boolean scan(RawYsmModel raw, boolean elytra) {
        if (raw.mainEntity == null) {
            return false;
        }
        if (raw.mainEntity.animationFiles != null) {
            for (RawYsmModel.RawAnimationFile file : raw.mainEntity.animationFiles.values()) {
                if (file == null) {
                    continue;
                }
                for (RawYsmModel.RawAnimation animation : file.animations.values()) {
                    if (animationMentions(animation, elytra)) {
                        return true;
                    }
                }
            }
        }
        if (raw.mainEntity.animationControllerFiles != null) {
            for (RawYsmModel.RawAnimationControllerFile file : raw.mainEntity.animationControllerFiles) {
                if (file == null || file.controllers == null) {
                    continue;
                }
                for (RawYsmModel.RawAnimationController controller : file.controllers.values()) {
                    if (controller == null) {
                        continue;
                    }
                    for (RawYsmModel.RawControllerState state : controller.states) {
                        if (stateMentions(state, elytra)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean animationMentions(RawYsmModel.RawAnimation animation, boolean elytra) {
        if (animation == null) {
            return false;
        }
        if (textMentions(animation.blendWeight, elytra)) {
            return true;
        }
        for (RawYsmModel.RawBoneAnimation bone : animation.boneAnimations) {
            if (keyframesMention(bone.rotation, elytra) || keyframesMention(bone.position, elytra) || keyframesMention(bone.scale, elytra)) {
                return true;
            }
        }
        for (RawYsmModel.RawTimelineEvent event : animation.timelineEvents) {
            for (String script : event.events) {
                if (textMentions(script, elytra)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean keyframesMention(java.util.List<RawYsmModel.RawKeyframe> frames, boolean elytra) {
        if (frames == null) {
            return false;
        }
        for (RawYsmModel.RawKeyframe frame : frames) {
            if (valuesMention(frame.preData, elytra) || valuesMention(frame.postData, elytra)) {
                return true;
            }
        }
        return false;
    }

    private static boolean valuesMention(Object[] values, boolean elytra) {
        if (values == null) {
            return false;
        }
        for (Object value : values) {
            if (textMentions(value, elytra)) {
                return true;
            }
        }
        return false;
    }

    private static boolean stateMentions(RawYsmModel.RawControllerState state, boolean elytra) {
        if (state == null) {
            return false;
        }
        for (String script : state.animations.values()) {
            if (textMentions(script, elytra)) {
                return true;
            }
        }
        for (String script : state.transitions.values()) {
            if (textMentions(script, elytra)) {
                return true;
            }
        }
        for (String script : state.onEntry) {
            if (textMentions(script, elytra)) {
                return true;
            }
        }
        for (String script : state.onExit) {
            if (textMentions(script, elytra)) {
                return true;
            }
        }
        return false;
    }

    private static boolean textMentions(Object value, boolean elytra) {
        if (!(value instanceof String text)) {
            return false;
        }
        return elytra ? molangUsesElytra(text) : molangUsesCape(text);
    }
}
