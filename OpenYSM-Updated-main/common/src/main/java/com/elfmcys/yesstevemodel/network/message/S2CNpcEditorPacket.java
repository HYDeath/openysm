package com.elfmcys.yesstevemodel.network.message;

import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.network.FriendlyByteBuf;
import rip.ysm.api.network.PacketContext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

/**
 * 管理员 NPC 编辑器的数据包，双向复用：
 *
 * <ul>
 *   <li>count == -1：一条编辑结果。字段为 {@code requestId, ok, message}。</li>
 *   <li>count >= 0：NPC 列表。每项为 {@code name, modelId, textureId, actionName, clickAction,
 *       entityId, nativeSettings}；设置表按 VarInt 数量、UTF key/value 编码。</li>
 * </ul>
 *
 * <p>两类内容共用一个包 id，是为了不额外占用协议里稀缺的 discriminator。客户端靠负的 count 分辨。</p>
 */
public class S2CNpcEditorPacket {

    /** 编辑结果：-1 是列表永远不会产生的 count，作为判别标记。 */
    public static final int KIND_RESULT = -1;

    private final int kind;
    private final List<Entry> entries;
    private final int requestId;
    private final boolean ok;
    private final String message;

    private S2CNpcEditorPacket(int kind, List<Entry> entries, int requestId, boolean ok, String message) {
        this.kind = kind;
        this.entries = entries;
        this.requestId = requestId;
        this.ok = ok;
        this.message = message;
    }

    public static S2CNpcEditorPacket result(int requestId, boolean ok, String message) {
        return new S2CNpcEditorPacket(KIND_RESULT, Collections.emptyList(), requestId, ok, message);
    }

    public static S2CNpcEditorPacket list(List<Entry> entries) {
        return new S2CNpcEditorPacket(entries.size(), entries, 0, true, "");
    }

    public boolean isResult() {
        return this.kind == KIND_RESULT;
    }

    public List<Entry> getEntries() {
        return this.entries;
    }

    public int getRequestId() {
        return this.requestId;
    }

    public boolean isOk() {
        return this.ok;
    }

    public String getMessage() {
        return this.message;
    }

    public static void encode(S2CNpcEditorPacket message, FriendlyByteBuf buf) {
        buf.writeVarInt(message.kind);
        if (message.kind == KIND_RESULT) {
            buf.writeVarInt(message.requestId);
            buf.writeBoolean(message.ok);
            buf.writeUtf(message.message == null ? "" : message.message, 512);
            return;
        }
        for (Entry entry : message.entries) {
            buf.writeUtf(entry.name(), 128);
            buf.writeUtf(entry.modelId(), 256);
            buf.writeUtf(entry.textureId(), 256);
            buf.writeUtf(entry.actionName(), 128);
            buf.writeUtf(entry.clickAction(), 128);
            buf.writeVarInt(entry.entityId());
            if (entry.nativeSettings().size() > 512) throw new IllegalArgumentException("Too many NPC settings");
            buf.writeVarInt(entry.nativeSettings().size());
            entry.nativeSettings().forEach((key, value) -> {
                buf.writeUtf(key, 128);
                buf.writeUtf(value, 4096);
            });
        }
    }

    public static S2CNpcEditorPacket decode(FriendlyByteBuf buf) {
        int kind = buf.readVarInt();
        if (kind == KIND_RESULT) {
            return result(buf.readVarInt(), buf.readBoolean(), buf.readUtf(512));
        }
        // A corrupt or hostile frame must not allocate an unbounded list.
        if (kind < 0 || kind > 4096) {
            return list(Collections.emptyList());
        }
        List<Entry> entries = new ArrayList<>(Math.min(kind, 256));
        for (int i = 0; i < kind; i++) {
            String name = buf.readUtf(128), model = buf.readUtf(256), texture = buf.readUtf(256);
            String action = buf.readUtf(128), click = buf.readUtf(128);
            int entity = buf.readVarInt();
            int count = buf.readVarInt();
            if (count < 0 || count > 512) throw new IllegalArgumentException("Invalid NPC settings count");
            Map<String, String> settings = new LinkedHashMap<>();
            for (int j = 0; j < count; j++) settings.put(buf.readUtf(128), buf.readUtf(4096));
            entries.add(new Entry(name, model, texture, action, click, entity, settings));
        }
        return list(entries);
    }

    public static void handle(S2CNpcEditorPacket message, PacketContext ctx) {
        if (ctx.isClientSide()) {
            ctx.enqueueWork(() -> NpcEditorClient.accept(message));
        }
    }

    /** 一个 NPC 在编辑器里的条目。{@code entityId} 仅用于调试显示。 */
    public record Entry(String name, String modelId, String textureId, String actionName,
                        String clickAction, int entityId, Map<String, String> nativeSettings) {
        public Entry {
            nativeSettings = nativeSettings == null ? Map.of() : Map.copyOf(nativeSettings);
        }
        public Entry(String name, String modelId, String textureId, String actionName,
                     String clickAction, int entityId) {
            this(name, modelId, textureId, actionName, clickAction, entityId, Map.of());
        }
    }

    /**
     * 客户端侧的接收端。刻意放在独立类里并延迟加载：服务器端不需要这些 GUI 类型，统一放在这里可以
     * 让 {@code handle()} 在服务端被安全忽略。
     */
    @Environment(EnvType.CLIENT)
    private static final class NpcEditorClient {
        static void accept(S2CNpcEditorPacket message) {
            com.elfmcys.yesstevemodel.client.gui.NpcEditorScreen.onPacket(message);
        }
    }
}
