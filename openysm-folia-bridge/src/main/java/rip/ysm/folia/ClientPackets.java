package rip.ysm.folia;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reads the client packets that are passed on to the other players and decides what may pass. A packet that is refused is neither sent to
 * anybody nor stored. The numbers are those of the Velocity bridge.
 *
 * <p>A client names an entity in some of them. It is only ever its own player: the one other use in the mod, for the maids of Touhou Little
 * Maid, does not exist on a Bukkit server. So another id is refused, and what is sent on always carries the id of the sender.</p>
 */
final class ClientPackets {

    static final int MAX_EXPRESSION_LENGTH = 512;
    static final int MAX_ANIMATION_NAME_LENGTH = 128;
    static final int MAX_FEEDBACK_VARIABLES = 64;
    static final int MAX_VAR_NAME_LENGTH = 64;
    /** {@code ysm.sync} takes at most this many numbers. */
    static final int MAX_SYNC_ARGUMENTS = 16;

    record Feedback(int modelHashId, Map<String, Float> values) {
    }

    private ClientPackets() {
    }

    /** The molang script to run on the sender's model, or null. */
    static String executeMolang(byte[] inner, int senderEntityId) {
        int[] offset = {1};
        String expression = OpenYSMFoliaBridgePlugin.readUtf(inner, offset);
        int entityId = OpenYSMFoliaBridgePlugin.readVarInt(inner, offset);
        return entityId == senderEntityId && isUsableExpression(expression) ? expression : null;
    }

    static boolean isUsableExpression(String expression) {
        return expression != null && !expression.isBlank() && expression.length() <= MAX_EXPRESSION_LENGTH;
    }

    /** The changed settings of the sender's model, or null. */
    static Feedback completeFeedback(byte[] inner, int senderEntityId) {
        int[] offset = {1};
        int modelHashId = OpenYSMFoliaBridgePlugin.readInt(inner, offset);
        int entityId = OpenYSMFoliaBridgePlugin.readVarInt(inner, offset);
        int count = OpenYSMFoliaBridgePlugin.readUnsignedByte(inner, offset);
        if (entityId != senderEntityId || count <= 0 || count > MAX_FEEDBACK_VARIABLES) {
            return null;
        }
        Map<String, Float> values = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            String key = OpenYSMFoliaBridgePlugin.readUtf(inner, offset);
            if (key == null || inner.length - offset[0] < 4) {
                break;
            }
            float value = OpenYSMFoliaBridgePlugin.readFloat(inner, offset);
            if (isUsableVariable(key, value)) {
                values.put(key, value);
            }
        }
        return values.isEmpty() ? null : new Feedback(modelHashId, values);
    }

    static boolean isUsableVariable(String key, float value) {
        return !key.isEmpty() && key.length() <= MAX_VAR_NAME_LENGTH && Float.isFinite(value);
    }

    /**
     * The numbers of {@code ysm.sync}, one count byte and the floats, or null. The receiving clients make room for as many numbers as the
     * count says, so a wrong count must not reach them.
     */
    static byte[] animationExpression(byte[] inner) {
        if (inner.length < 2 || inner[1] < 0 || inner[1] > MAX_SYNC_ARGUMENTS || inner.length != 2 + inner[1] * 4) {
            return null;
        }
        return Arrays.copyOfRange(inner, 1, inner.length);
    }

    /** The name of the animation to play, or null. */
    static String animationName(byte[] inner) {
        String name = OpenYSMFoliaBridgePlugin.readUtf(inner, new int[]{1});
        return name != null && name.length() <= MAX_ANIMATION_NAME_LENGTH ? name : null;
    }
}
