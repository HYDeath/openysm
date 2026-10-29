package com.elfmcys.yesstevemodel.client.event;

/**
 * Whether the local player's body, once a renderer is actually drawing it, should be the YSM model.
 *
 * <p>Vanilla first person never submits the local body: {@code LevelExtractor} skips the camera
 * entity unless the camera is detached or the player is sleeping. Hands and held items go through
 * {@code AvatarRenderer.renderHand}, not {@code submit}. So a {@code submit} that arrives while the
 * camera is still in the eyes is a mod asking for the third-person body (First-person Model adds the
 * player to {@code entityRenderStates} and then submits that state). A submit after the camera has
 * left the eyes is freecam, spectator, F5, or any other detached view.
 */
public final class LocalPlayerBodyPolicy {

    /** Farther than view bob, nearer than a camera that has actually left the head. */
    public static final double EYE_LOCK_RADIUS = 0.5D;

    public static final double EYE_LOCK_RADIUS_SQR = EYE_LOCK_RADIUS * EYE_LOCK_RADIUS;

    private static boolean hideHeadForEyeBody;

    private static boolean headWasHidden;

    private LocalPlayerBodyPolicy() {
    }

    public enum Body {
        /** Camera is in the eyes and nothing submitted a body. Do not draw one. */
        VANILLA_FIRST_PERSON,
        /** Draw the full YSM model, head included. */
        YSM,
        /** A first-person body mod is drawing the player from inside the eyes. Keep the head out of the camera. */
        YSM_HIDE_HEAD
    }

    public static boolean eyeLocked(boolean cameraTypeFirstPerson, boolean cameraEntityIsPlayer, boolean detached, boolean sleeping, double cameraToEyeDistanceSqr) {
        return cameraTypeFirstPerson
                && cameraEntityIsPlayer
                && !detached
                && !sleeping
                && cameraToEyeDistanceSqr <= EYE_LOCK_RADIUS_SQR;
    }

    /**
     * @param bodySubmitted true when {@code AvatarRenderer.submit} is drawing this player
     */
    public static Body choose(boolean localPlayer, boolean previewOrDoll, boolean eyeLocked, boolean bodySubmitted) {
        if (!localPlayer || previewOrDoll) {
            return Body.YSM;
        }
        if (!eyeLocked) {
            return Body.YSM;
        }
        if (bodySubmitted) {
            return Body.YSM_HIDE_HEAD;
        }
        return Body.VANILLA_FIRST_PERSON;
    }

    public static void beginEyeBody() {
        hideHeadForEyeBody = true;
    }

    public static void endEyeBody() {
        hideHeadForEyeBody = false;
    }

    public static boolean hideHeadForEyeBody() {
        return hideHeadForEyeBody;
    }

    public static void noteHeadHidden() {
        headWasHidden = true;
    }

    public static boolean consumeHeadHidden() {
        boolean hidden = headWasHidden;
        headWasHidden = false;
        return hidden;
    }
}
