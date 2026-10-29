package rip.ysm.velocity;

/**
 * Constants shared between the Velocity proxy and the backend companion plugin.
 *
 * <p>Two separate channels are involved:
 * <ul>
 *   <li>{@link #YSM_CHANNEL} — the real YSM client protocol, spoken between the Minecraft client
 *       and the Velocity proxy. The proxy performs the encrypted handshake / model sync and relays
 *       gameplay packets here, exactly like the Folia bridge did.</li>
 *   <li>{@link #COMPANION_CHANNEL} — an internal proxy&lt;-&gt;backend channel. The companion plugin
 *       reports each player's per-server entity id and forwards projectile / vehicle events, because
 *       the proxy cannot know the numeric entity id a backend server assigned to a player.</li>
 * </ul>
 */
final class BridgeProtocol {

    private BridgeProtocol() {
    }

    /** Default YSM client channel; overridable in proxy config. */
    static final String YSM_CHANNEL = "yes_steve_model:2_6_0";

    /** Internal proxy &lt;-&gt; companion channel. */
    static final String COMPANION_CHANNEL = "openysm:bridge";

    static final String YSM_VERSION = "2.6.0";
    static final String YSM_BRAND = "open_ysm:v1";

    // ---- YSM client protocol packet IDs (must match the Fabric client + Folia bridge) ----
    static final int S2C_MODEL_SYNC = 1;
    static final int C2S_MODEL_SYNC = 2;
    static final int S2C_EXECUTE_MOLANG = 3;
    static final int S2C_SET_MODEL = 4;
    static final int C2S_SWITCH_MODEL = 5;
    static final int C2S_PLAY_ANIMATION = 7;
    static final int C2S_COMPLETE_FEEDBACK = 15;
    static final int S2C_SYNC_PROJECTILE_MODEL = 16;
    static final int C2S_EXECUTE_MOLANG = 17;
    static final int C2S_ANIMATION_EXPRESSION = 18;
    static final int S2C_ANIMATION_EXPRESSION = 19;
    static final int S2C_PLAYER_STATE = 21;
    static final int S2C_SYNC_VEHICLE_MODEL = 22;
    static final int C2S_SWING_ARM = 23;
    static final int C2S_JOIN_ANIMATION_FOLLOW = 24;
    static final int S2C_JOIN_ANIMATION_FOLLOW = 25;
    static final int C2S_PLAY_ANIMATION_BY_NAME = 26;
    static final int C2S_REQUEST_MODEL_RESYNC = 27;
    static final int S2C_VERSION_CHECK = 51;
    static final int C2S_VERSION_CHECK = 52;

    // ---- Internal companion protocol (COMPANION_CHANNEL) packet IDs ----
    // Backend -> Proxy
    /** Companion hello + protocol version. payload: varint protoVersion, utf serverName. */
    static final int M2P_HELLO = 1;
    /** Report a player's entity id on this backend. payload: uuid(16B) entityId(varint). */
    static final int M2P_ENTITY_ID = 2;
    /** Projectile launched by a player. payload: uuid(16B) projectileEntityId(varint). */
    static final int M2P_PROJECTILE = 3;
    /** Player entered a vehicle. payload: uuid(16B) vehicleEntityId(varint). */
    static final int M2P_VEHICLE = 4;
    /** Player swung an arm (used to drive remote swing animations). payload: uuid(16B) hand(varint). */
    static final int M2P_SWING = 5;
    /**
     * A viewer started tracking (sees) another player. Lets the proxy push the tracked player's model
     * to that one viewer the instant they enter view, so there's no "vanilla skin then YSM" flicker.
     * payload: viewerUuid(16B) trackedUuid(16B).
     */
    static final int M2P_TRACK = 6;
    /**
     * Backend (Arena) asks the proxy to force a player's live YSM model without writing persistence.
     * payload: uuid(16B) utf modelId utf textureId.
     */
    static final int M2P_FORCE_MODEL = 7;
    /**
     * Backend asks the proxy to drop a forced overlay and restore the pre-force snapshot.
     * payload: uuid(16B).
     */
    static final int M2P_CLEAR_FORCE = 8;

    // Proxy -> Backend
    /** Ask the companion to (re)report entity ids for all online players. payload: none. */
    static final int P2M_REQUEST_ENTITY_IDS = 1;
    /** Ask the companion to perform a real server-side arm swing for a player. payload: uuid(16B) hand(varint). */
    static final int P2M_DO_SWING = 2;

    static final int COMPANION_PROTO_VERSION = 1;
}
