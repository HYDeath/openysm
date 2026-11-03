package com.elfmcys.yesstevemodel.network.message;

import net.minecraft.network.FriendlyByteBuf;
import rip.ysm.api.network.PacketContext;

/**
 * 管理员 NPC 编辑器的上行请求。服务端（以及代理）只按权限转发，真正落库在 backend 的伴生插件里。
 */
public class C2SNpcEditorPacket {

    /** 请求种类。用序数编码，新增时只能往后追加，不能插队。 */
    public enum NpcEditorOp {
        /** 索取 NPC 列表，其余字段留空。 */
        REQUEST_LIST,
        /** 修改一个 NPC：缺少哪一项就保持原值，空串表示清除该项。 */
        EDIT,
        /** Native setting: modelId carries settingKey, textureId carries settingValue. */
        CONFIGURE
    }

    private final NpcEditorOp op;
    private final String npcName;
    private final String modelId;
    private final String textureId;
    private final String actionName;
    private final String clickAction;

    public C2SNpcEditorPacket(NpcEditorOp op, String npcName, String modelId, String textureId, String actionName) {
        this(op, npcName, modelId, textureId, actionName, "");
    }

    public C2SNpcEditorPacket(NpcEditorOp op, String npcName, String modelId, String textureId,
                              String actionName, String clickAction) {
        this.op = op;
        this.npcName = npcName == null ? "" : npcName;
        this.modelId = modelId == null ? "" : modelId;
        this.textureId = textureId == null ? "" : textureId;
        this.actionName = actionName == null ? "" : actionName;
        this.clickAction = clickAction == null ? "" : clickAction;
    }

    public static C2SNpcEditorPacket configure(String npcName, String settingKey, String settingValue) {
        return new C2SNpcEditorPacket(NpcEditorOp.CONFIGURE, npcName, settingKey, settingValue, "", "");
    }

    public String settingKey() { return modelId; }
    public String settingValue() { return textureId; }

    public NpcEditorOp op() {
        return op;
    }

    public String npcName() {
        return npcName;
    }

    public String modelId() {
        return modelId;
    }

    public String textureId() {
        return textureId;
    }

    public String actionName() {
        return actionName;
    }

    public String clickAction() {
        return clickAction;
    }

    public static void encode(C2SNpcEditorPacket message, FriendlyByteBuf buf) {
        buf.writeVarInt(message.op.ordinal());
        buf.writeUtf(message.npcName, 128);
        buf.writeUtf(message.modelId, 256);
        buf.writeUtf(message.textureId, message.op == NpcEditorOp.CONFIGURE ? 4096 : 256);
        buf.writeUtf(message.actionName, 128);
        buf.writeUtf(message.clickAction, 128);
    }

    public static C2SNpcEditorPacket decode(FriendlyByteBuf buf) {
        int ordinal = buf.readVarInt();
        NpcEditorOp[] values = NpcEditorOp.values();
        NpcEditorOp op = ordinal >= 0 && ordinal < values.length ? values[ordinal] : NpcEditorOp.REQUEST_LIST;
        return new C2SNpcEditorPacket(op, buf.readUtf(128), buf.readUtf(256),
                buf.readUtf(op == NpcEditorOp.CONFIGURE ? 4096 : 256), buf.readUtf(128), buf.readUtf(128));
    }

    public static void handle(C2SNpcEditorPacket message, PacketContext ctx) {
        // 服务端的权威处理在代理与伴生插件；客户端自己发出去就没有别的事要做。
    }
}
