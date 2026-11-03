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
    /**
     * Admin NPC editor request. One id carries both operations; the payload's first varint is the op:
     * 0 = request the NPC list (no other fields), 1 = edit one NPC (then utf npcName, modelId,
     * textureId, actionName). An empty modelId clears the YSM model, an empty actionName clears the
     * action. The proxy forwards it to the backend companion, which is the only side that reaches
     * FancyNpcs.
     *
     * <p>One id, not two: the client binds a discriminator per packet class, so two ids for the same
     * class would collapse into the last one registered and the list request would go out as an edit.
     * Must stay in step with {@code NetworkHandler.register(29, C2SNpcEditorPacket...)}.</p>
     */
    static final int C2S_NPC_EDITOR = 29;
    /** Admin NPC editor: the NPC list. payload: varint count, then per NPC: utf name utf modelId utf textureId utf actionName varint entityId. */
    static final int S2C_NPC_LIST = 30;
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
    /**
     * A FancyNpcs NPC now carries a YSM model. The proxy remembers the mapping so it can push the model
     * to every viewer that later sees the NPC. payload: entityId(varint) utf npcName utf modelId utf textureId.
     * An empty modelId clears the mapping (same meaning as {@link #M2P_NPC_CLEAR}).
     */
    static final int M2P_NPC_STATE = 9;
    /** An NPC no longer uses a YSM model. payload: entityId(varint). */
    static final int M2P_NPC_CLEAR = 10;
    /**
     * One viewer is about to receive this NPC. FancyNpcs spawns NPCs per viewer but the NPC never enters
     * the world, so this replaces the player-to-player tracking event for NPCs.
     * payload: viewerUuid(16B) entityId(varint) utf modelId utf textureId.
     */
    static final int M2P_NPC_VIEW = 11;
    /**
     * One NPC click action, played once for the player who clicked it. Not stored: it must not become
     * the NPC's standing action, and other viewers must not see it.
     * payload: viewerUuid(16B) entityId(varint) utf actionName.
     */
    static final int M2P_NPC_ACTION_ONCE = 14;

    // Proxy -> Backend
    /** Ask the companion to (re)report entity ids for all online players. payload: none. */
    static final int P2M_REQUEST_ENTITY_IDS = 1;
    /** Ask the companion to perform a real server-side arm swing for a player. payload: uuid(16B) hand(varint). */
    static final int P2M_DO_SWING = 2;
    /** Ask the companion to (re)report every NPC that currently uses a YSM model. payload: none. */
    static final int P2M_REQUEST_NPCS = 3;
    /** Ask the companion to send the full NPC list for the editor. payload: uuid(16B) requestId(varint). */
    static final int P2M_NPC_LIST_REQUEST = 4;
    /**
     * Apply an editor change to one NPC. payload: uuid(16B) requestId(varint) utf npcName utf modelId
     * utf textureId utf actionName.
     */
    static final int P2M_NPC_EDIT = 5;
    /** Companion answer to {@link #P2M_NPC_LIST_REQUEST}. payload: requestId(varint) varint count, then per NPC: utf name utf modelId utf textureId utf actionName varint entityId. */
    static final int M2P_NPC_LIST = 12;
    /** Companion answer to {@link #P2M_NPC_EDIT}. payload: requestId(varint) boolean ok utf message. */
    static final int M2P_NPC_EDIT_RESULT = 13;

    /**
     * Version 3 includes native NPC settings in editor lists. Older peers must not send their
     * shorter list entries to the current editor.
     */
    static final int COMPANION_PROTO_VERSION = 3;
    /** The oldest companion protocol this proxy can work with at all. */
    static final int COMPANION_MIN_PROTO_VERSION = 1;
}
