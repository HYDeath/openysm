package com.elfmcys.yesstevemodel.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import rip.ysm.compat.mc.McClient;
import rip.ysm.gui.components.buttons.FooterButton;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;

import static com.elfmcys.yesstevemodel.client.gui.NpcPageLogic.checkActionValue;
import static com.elfmcys.yesstevemodel.client.gui.NpcPageLogic.integer;
import static com.elfmcys.yesstevemodel.client.gui.NpcUiKit.*;

/**
 * Native FancyNpcs settings, sent through the same server-authorized CONFIGURE op as before.
 * Keys and values on the wire are unchanged; only the page layout and input handling are new:
 *
 * <ul>
 *   <li>the page stays open after a change and refreshes from the server's next list;</li>
 *   <li>switches toggle on click, short option lists cycle, long ones open a searchable picker;</li>
 *   <li>text values are edited in one bar with client-side checks before anything is sent;</li>
 *   <li>destructive actions use a second click to confirm instead of typing CONFIRM.</li>
 * </ul>
 */
public final class NpcNativeSettingsScreen extends Screen {
    static final int CATEGORY_BASIC = 0, CATEGORY_LOOK = 1, CATEGORY_BEHAVIOUR = 2, CATEGORY_EQUIPMENT = 3,
            CATEGORY_ATTRIBUTES = 4, CATEGORY_ACTIONS = 5, CATEGORY_MANAGE = 6;
    private static final String[] CATEGORIES = {"基本", "外观与皮肤", "行为与可见", "装备", "实体属性", "交互动作", "位置与管理"};
    private static final String[] SHORT_CATEGORIES = {"基本", "外观", "行为", "装备", "属性", "动作", "管理"};
    private static final String[] TRIGGERS = {"RIGHT_CLICK", "LEFT_CLICK", "ANY_CLICK", "CUSTOM"};
    private static final int ROW_H = 26, ROW_GAP = 2, BAR_H = 18, PICK_ROW = 14;
    private static final long CONFIRM_WINDOW_NANOS = 4_000_000_000L;

    private enum Kind { TEXT, BOOL, ENUM, ACTION, INFO, TRIGGERS, ACTION_ITEM }

    /**
     * @param button label of the row's main inline button (ACTION / ACTION_ITEM)
     * @param value  value sent for ACTION rows, action index for ACTION_ITEM rows
     */
    private record Row(Kind kind, String key, String label, String help, String button, String value,
                       boolean confirm, @Nullable Function<String, String> validator) {
        static Row text(String key, String label, String help) { return new Row(Kind.TEXT, key, label, help, "", "", false, null); }
        static Row text(String key, String label, String help, Function<String, String> v) { return new Row(Kind.TEXT, key, label, help, "", "", false, v); }
        static Row bool(String key, String label, String help) { return new Row(Kind.BOOL, key, label, help, "", "", false, null); }
        static Row choice(String key, String label, String help) { return new Row(Kind.ENUM, key, label, help, "", "", false, null); }
        static Row action(String key, String label, String help, String button, String value, boolean confirm) {
            return new Row(Kind.ACTION, key, label, help, button, value, confirm, null);
        }
        static Row info(String label, String help) { return new Row(Kind.INFO, "", label, help, "", "", false, null); }
        Row withValue(String v) { return new Row(kind, key, label, help, button, v, confirm, validator); }
    }

    private record Chip(int x, int y, int w, int h, Runnable action) { }

    private final NpcEditorScreen parent;
    private final String npc;
    private Map<String, String> settings;
    private final BiConsumer<String, String> submit;
    private final List<Row> rows = new ArrayList<>();
    private final List<Chip> chips = new ArrayList<>();
    private int category, scroll;
    private String trigger = "RIGHT_CLICK", actionType;
    /** The action that is being changed, as it was when 修改 was clicked; null for a new one. */
    @Nullable private NpcPageLogic.Action changing;
    private final NpcPageLogic.ActionNumbers numbers = new NpcPageLogic.ActionNumbers();
    @Nullable private Row editing, picking;
    @Nullable private String pendingKey, armedKey;
    private long armedAt;
    private String awaitingName = "";
    private String status = "点击一项即可修改；开关与选项立即生效，文本项在下方输入后应用";
    private int statusColor = SUB;

    private EditBox valueBox, pickerSearch;
    private FooterButton btnType, btnApply, btnCancel;
    private final List<String> pickerOptions = new ArrayList<>();
    private int pickerScroll;

    private int panelLeft, panelTop, panelRight, panelBottom, rowLeft, rowTop, rowRight, rowBottom, barY;
    private boolean verticalTabs;

    public NpcNativeSettingsScreen(NpcEditorScreen parent, String npc, Map<String, String> settings,
                                   int initialCategory, BiConsumer<String, String> submit) {
        super(Component.literal(npc.isBlank() ? "NPC 原生设置 · 新建" : "NPC 原生设置 · " + npc));
        this.parent = parent; this.npc = npc; this.settings = settings; this.submit = submit;
        this.category = npc.isBlank() ? CATEGORY_MANAGE : initialCategory;
        this.actionType = NpcPageLogic.typeOfNewAction(actionTypes());
    }

    NpcEditorScreen parent() { return parent; }
    String npcName() { return npc; }

    // ------------------------------------------------------------------ server feedback

    /** @param shown what the editor makes of this answer together with those before it */
    void onResult(boolean ok, NpcPageLogic.Answers.Shown shown) {
        pendingKey = null;
        numbers.answered(ok);
        if (!ok) awaitingName = "";
        setStatus(shown.text().isBlank() ? (shown.good() ? "已应用" : "操作失败") : shown.text(), shown.good() ? OK : ERROR);
    }

    /** Called with this NPC's refreshed settings, or null when it no longer exists. */
    void onList(@Nullable Map<String, String> fresh, Predicate<String> exists) {
        if (!awaitingName.isEmpty() && exists.test(awaitingName)) { McClient.setScreen(Minecraft.getInstance(), parent); return; }
        if (!npc.isBlank() && fresh == null) { McClient.setScreen(Minecraft.getInstance(), parent); return; }
        if (fresh != null) {
            settings = fresh;
            boolean waited = numbers.areOld(System.nanoTime());
            numbers.list();
            if (waited && !numbers.areOld(System.nanoTime())) armedKey = null; // "确认删除" was asked for the action that had this number before
        }
        buildRows();
    }

    private void setStatus(String text, int color) { status = text; statusColor = color; }

    // ------------------------------------------------------------------ rows

    private void buildRows() {
        rows.clear();
        switch (category) {
            case CATEGORY_BASIC -> {
                rows.add(Row.text("displayName", "显示名称", "头顶名称，支持 <red>…</red> 标签或 &c 颜色代码；@none 隐藏名称"));
                rows.add(Row.choice("type", "实体类型", "修改会清除 YSM 模型与装备；只有 PLAYER 显示 YSM 模型"));
                rows.add(Row.text("scale", "缩放", "0.0625 ~ 16，默认 1", v -> number(v, 0.0625, 16)));
                rows.add(Row.text("interactionCooldown", "交互冷却", "秒，0 = 无冷却", v -> number(v, 0, 86400)));
                rows.add(Row.bool("showInTab", "在 Tab 列表显示", "玩家列表中是否出现此 NPC"));
                rows.add(Row.bool("collidable", "碰撞", "玩家能否推挤 / 被阻挡"));
            }
            case CATEGORY_LOOK -> {
                rows.add(Row.text("skin", "原生皮肤", "玩家名 / UUID / @none；无 MOD 客户端看到此皮肤"));
                if (supports("skinSlim")) rows.add(Row.bool("skinSlim", "纤细手臂（Alex）", "皮肤使用 slim 模型"));
                rows.add(Row.bool("mirrorSkin", "镜像观看者皮肤", "开启后每个玩家看到的是自己的皮肤"));
                rows.add(Row.bool("glowing", "发光", "描边高亮"));
                rows.add(Row.choice("glowingColor", "发光颜色", "发光描边的颜色"));
            }
            case CATEGORY_BEHAVIOUR -> {
                rows.add(Row.bool("turnToPlayer", "看向玩家", "附近有玩家时转头看向他"));
                rows.add(Row.text("turnToPlayerDistance", "看向距离", "-1 = 默认，0 = 禁用，> 0 = 格数", v -> integer(v, -1, 512)));
                rows.add(Row.choice("visibility", "可见规则", "所有人 / 需要权限 / 手动指定"));
                rows.add(Row.text("visibilityDistance", "可视距离", "-1 = 使用服务端默认，单位：格", v -> integer(v, -1, 4096)));
            }
            case CATEGORY_EQUIPMENT -> {
                String[][] slots = {{"MAINHAND", "主手"}, {"OFFHAND", "副手"}, {"HEAD", "头盔"}, {"CHEST", "胸甲"}, {"LEGS", "护腿"}, {"FEET", "靴子"}};
                for (String[] s : slots) rows.add(Row.text("equipment." + s[0], s[1], "「手持」复制你主手的物品；或输入物品 ID"));
                if (supports("equipment.clearAll"))
                    rows.add(Row.action("equipment.clearAll", "清空全部装备", "移除 6 个槽位的物品", "清空", "CONFIRM", true));
            }
            case CATEGORY_ATTRIBUTES -> {
                settings.keySet().stream().filter(k -> k.startsWith("attributeOptions.")).sorted()
                        .forEach(k -> rows.add(Row.choice("attribute." + k.substring(17), attributeLabel(k.substring(17)),
                                "可选：" + optionList("attribute." + k.substring(17), settings.get(k)))));
                if (rows.isEmpty()) rows.add(Row.info("没有可调整的属性", "当前实体类型（" + settings.getOrDefault("type", "PLAYER") + "）不提供额外属性"));
            }
            case CATEGORY_ACTIONS -> {
                rows.add(new Row(Kind.TRIGGERS, "", "触发方式", "", "", "", false, null));
                String prefix = "action." + trigger + ".";
                settings.keySet().stream().filter(k -> k.startsWith(prefix))
                        .sorted(Comparator.comparingInt(NpcNativeSettingsScreen::actionIndex))
                        .forEach(k -> {
                            String index = k.substring(k.lastIndexOf('.') + 1);
                            rows.add(new Row(Kind.ACTION_ITEM, "action.remove." + trigger, "#" + index, actionSummary(settings.get(k)), "删除", index, true, null));
                        });
                if (rows.size() == 1) rows.add(Row.info("还没有动作", triggerLabel(trigger) + " 时不会执行任何动作"));
                rows.add(Row.text("action.add." + trigger, "添加动作", "选择类型并填写参数，追加到末尾"));
                rows.add(Row.action("action.clear." + trigger, "清空此触发方式", "删除全部动作，同时移除 YSM 点击动作", "清空", "CONFIRM", true));
            }
            default -> {
                if (!npc.isBlank()) {
                    rows.add(Row.info("当前位置", location()));
                    rows.add(Row.action("moveHere", "移到我的位置", "把 NPC 移到你现在站的位置和朝向", "移动", settings.getOrDefault("moveHere", ""), true));
                    rows.add(Row.action("teleport", "传送到 NPC", "把你传送到 NPC 身边", "传送", settings.getOrDefault("teleport", ""), false));
                    rows.add(Row.text("moveTo", "精确坐标", "格式：世界 | x | y | z | 朝向 | 俯仰（编辑时已填好当前位置）", NpcNativeSettingsScreen::checkLocation));
                    if (supports("rotate")) rows.add(Row.text("rotate", "只改朝向", "yaw|pitch，位置不变", NpcNativeSettingsScreen::checkRotation));
                    if (supports("center")) rows.add(Row.action("center", "对齐方块中心", "把 x / z 移到所在方块正中", "对齐", "", false));
                    if (supports("fix")) rows.add(Row.action("fix", "修复 NPC", "重新生成 NPC，解决显示异常", "修复", "", false));
                }
                rows.add(Row.text("create", "新建 NPC", "输入内部名：字母、数字、_ 或 -", NpcNativeSettingsScreen::checkName));
                if (!npc.isBlank()) {
                    rows.add(Row.text("copy", "复制当前 NPC", "输入新内部名，复制全部配置", NpcNativeSettingsScreen::checkName));
                    rows.add(Row.action("delete", "删除 NPC", "永久删除「" + npc + "」，不可撤销", "删除", "CONFIRM", true));
                } else {
                    rows.add(Row.info("提示", "在编辑器中选中一个 NPC 后，其它分类才会可用"));
                }
            }
        }
        clampScroll();
    }

    private static int actionIndex(String key) {
        try { return Integer.parseInt(key.substring(key.lastIndexOf('.') + 1)); } catch (NumberFormatException e) { return Integer.MAX_VALUE; }
    }

    private String location() {
        String world = settings.getOrDefault("location.world", "");
        if (world.isEmpty()) return "未知";
        return world + "  " + coord("location.x") + ", " + coord("location.y") + ", " + coord("location.z");
    }

    private String coord(String key) {
        String raw = settings.getOrDefault(key, "?");
        try { return String.format(Locale.ROOT, "%.2f", Double.parseDouble(raw)); } catch (NumberFormatException e) { return raw; }
    }

    /** "type|value" as sent by the server, shown as "<type label>：<value>". */
    private static String actionSummary(String raw) {
        if (raw == null) return "";
        NpcPageLogic.Action a = NpcPageLogic.Action.parse(raw);
        return a.value().isBlank() ? actionTypeLabel(a.type()) : actionTypeLabel(a.type()) + "：" + a.value();
    }

    /**
     * Keys beyond the original set appear only when the bridge plugin lists them in the
     * {@code capabilities} setting (pipe-separated), so an older bridge never sees unknown keys.
     */
    private boolean supports(String key) {
        for (String k : settings.getOrDefault("capabilities", "").split("\\|")) if (k.equals(key)) return true;
        return false;
    }

    private List<String> actionTypes() {
        List<String> out = new ArrayList<>();
        for (String t : settings.getOrDefault("actionTypes", "message").split("\\|")) if (!t.isBlank()) out.add(t);
        return out;
    }

    private List<String> options(Row row) {
        String raw = switch (row.key) {
            case "type" -> settings.getOrDefault("typeOptions", "PLAYER");
            case "visibility" -> "ALL|PERMISSION_REQUIRED|MANUAL";
            case "glowingColor" -> settings.getOrDefault("glowingColorOptions", "WHITE");
            default -> row.key.startsWith("attribute.") ? settings.getOrDefault("attributeOptions." + row.key.substring(10), "") : "";
        };
        List<String> out = new ArrayList<>();
        for (String o : raw.split("\\|")) if (!o.isBlank()) out.add(o);
        // The server sends colours in hash order; show them in the usual Minecraft order instead.
        if (row.key.equals("glowingColor")) out.sort(Comparator.comparingInt(o -> {
            int i = COLOR_ORDER.indexOf(o.toLowerCase(Locale.ROOT));
            return i < 0 ? Integer.MAX_VALUE : i;
        }));
        return out;
    }

    private static final List<String> COLOR_ORDER = List.of("black", "dark_blue", "dark_green", "dark_aqua", "dark_red",
            "dark_purple", "gold", "gray", "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow", "white");

    private static String optionList(String key, String raw) {
        List<String> out = new ArrayList<>();
        for (String o : raw.split("\\|")) if (!o.isBlank()) out.add(optionLabel(key, o));
        return String.join(" / ", out);
    }

    /** FancyNpcs attribute names for PLAYER and common mobs; unknown ones stay as sent. */
    private static String attributeLabel(String name) {
        String zh = switch (name) {
            case "invisible" -> "隐身"; case "on_fire" -> "着火"; case "on_ground" -> "站在地面";
            case "pose" -> "姿势"; case "shaking" -> "颤抖"; case "silent" -> "静音"; case "use_item" -> "使用物品";
            case "baby" -> "幼年"; case "variant" -> "变种"; case "color" -> "颜色"; case "sitting" -> "坐下";
            case "angry" -> "愤怒"; case "saddled" -> "鞍"; case "sheared" -> "已剪毛"; case "collar_color" -> "项圈颜色";
            default -> null;
        };
        return zh == null ? name : zh + " · " + name;
    }

    // ------------------------------------------------------------------ validation & labels

    @Nullable
    private static String number(String v, double min, double max) {
        try {
            double d = Double.parseDouble(v.trim());
            return d >= min && d <= max ? null : "取值范围 " + trim(min) + " ~ " + trim(max);
        } catch (NumberFormatException e) {
            return "请输入数字";
        }
    }

    private static String trim(double d) { return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d); }

    @Nullable
    private static String checkName(String v) {
        if (v.length() > 64) return "内部名最长 64 个字符";
        return v.matches("[A-Za-z0-9_-]{1,64}") ? null : "内部名只能包含字母、数字、_ 和 -";
    }

    @Nullable
    private static String checkRotation(String v) {
        String[] parts = v.split("\\|", -1);
        if (parts.length != 2) return "格式：yaw|pitch";
        return number(parts[0], -360, 360) == null && number(parts[1], -90, 90) == null ? null : "yaw -360~360，pitch -90~90";
    }

    @Nullable
    private static String checkLocation(String v) {
        String[] parts = v.split("\\|", -1);
        if (parts.length != 6 || parts[0].isBlank()) return "格式：世界|x|y|z|yaw|pitch";
        for (int i = 1; i < 6; i++) if (number(parts[i], -3.0E7, 3.0E7) != null) return "坐标与角度必须是数字";
        return null;
    }

    private static String triggerLabel(String t) {
        return switch (t) { case "LEFT_CLICK" -> "左键"; case "ANY_CLICK" -> "任意点击"; case "CUSTOM" -> "自定义"; default -> "右键"; };
    }

    private static String actionTypeLabel(String t) {
        return switch (t) {
            case "message" -> "发送消息"; case "player_command" -> "玩家指令"; case "player_command_as_op" -> "OP 指令";
            case "console_command" -> "控制台指令"; case "send_to_server" -> "跨服传送"; case "wait" -> "等待";
            case "need_permission" -> "权限检查"; case "play_sound" -> "播放声音"; case "block_until_done" -> "等待完成";
            case "execute_random_action" -> "随机动作"; case "need_item" -> "需要物品";
            case "ysm_action_once" -> "YSM 单次动作"; default -> t;
        };
    }

    private static String actionTypeHint(String t) {
        return switch (t) {
            case "message" -> "消息文本，支持 MiniMessage / 颜色代码 / PAPI 占位符";
            case "player_command", "player_command_as_op" -> "指令（不带 /），{player} 为玩家名";
            case "console_command" -> "控制台指令，{player} 为玩家名";
            case "send_to_server" -> "目标子服名称";
            case "wait" -> "等待的秒数（整数）";
            case "need_item" -> "物品ID [数量]；玩家没有时停止后续动作";
            case "need_permission" -> "权限节点；没有权限时停止后续动作";
            case "play_sound" -> "声音 ID，如 minecraft:entity.villager.yes";
            case "block_until_done", "execute_random_action" -> "无需参数，直接应用";
            case "ysm_action_once" -> "模型动作名，如 extra1；点击时播放一次（仅 PLAYER）";
            default -> "动作参数";
        };
    }

    private static String optionLabel(String key, String option) {
        String zh = switch (key) {
            case "visibility" -> switch (option) { case "ALL" -> "所有人"; case "PERMISSION_REQUIRED" -> "需要权限"; case "MANUAL" -> "手动指定"; default -> null; };
            case "glowingColor" -> switch (option.toUpperCase(Locale.ROOT)) {
                case "WHITE" -> "白"; case "BLACK" -> "黑"; case "RED" -> "红"; case "DARK_RED" -> "深红"; case "GOLD" -> "金";
                case "YELLOW" -> "黄"; case "GREEN" -> "绿"; case "DARK_GREEN" -> "深绿"; case "AQUA" -> "青"; case "DARK_AQUA" -> "深青";
                case "BLUE" -> "蓝"; case "DARK_BLUE" -> "深蓝"; case "LIGHT_PURPLE" -> "粉紫"; case "DARK_PURPLE" -> "紫";
                case "GRAY" -> "灰"; case "DARK_GRAY" -> "深灰"; default -> null; };
            case "type" -> option.equals("PLAYER") ? "玩家（YSM）" : null;
            default -> key.startsWith("attribute.") ? switch (option) {
                case "true" -> "是"; case "false" -> "否"; case "standing" -> "站立"; case "crouching" -> "潜行";
                case "sleeping" -> "睡觉"; case "swimming" -> "游泳"; case "sitting" -> "坐下";
                case "main_hand" -> "主手"; case "off_hand" -> "副手"; case "none" -> "无"; default -> null;
            } : null;
        };
        return zh == null ? option : zh + " · " + option;
    }

    // ------------------------------------------------------------------ layout & widgets

    @Override protected void init() {
        String typed = valueBox != null && editing != null ? valueBox.getValue() : null;
        clearWidgets();
        int pw = Math.min(width - 16, 600), ph = Math.min(height - 16, 360);
        panelLeft = (width - pw) / 2; panelTop = (height - ph) / 2; panelRight = panelLeft + pw; panelBottom = panelTop + ph;
        verticalTabs = pw >= 420;
        rowLeft = verticalTabs ? panelLeft + 92 : panelLeft;
        rowTop = verticalTabs ? panelTop + 22 : panelTop + 42;
        rowRight = panelRight;
        barY = panelBottom - 60;
        rowBottom = rowTop + NpcPageLogic.wholeRows(barY - 12 - rowTop, ROW_H, ROW_GAP); // the line above the bar needs 11

        int bw = 48;
        int typeW = editing != null && isActionEdit(editing) ? Math.min(96, (rowRight - rowLeft) / 4) : 0;
        int boxX = rowLeft + (typeW > 0 ? typeW + 4 : 0);
        btnType = addRenderableWidget(new FooterButton(rowLeft, barY, Math.max(1, typeW), BAR_H, Component.literal(actionTypeLabel(actionType)), this::cycleActionType));
        valueBox = new EditBox(font, boxX, barY, Math.max(30, rowRight - boxX - 2 * (bw + 4)), BAR_H, Component.literal("设置值"));
        valueBox.setMaxLength(4096);
        addRenderableWidget(valueBox);
        btnApply = addRenderableWidget(new FooterButton(rowRight - 2 * bw - 4, barY, bw, BAR_H, Component.literal("应用"), this::applyEdit));
        btnCancel = addRenderableWidget(new FooterButton(rowRight - bw, barY, bw, BAR_H, Component.literal("取消"), this::cancelEdit));
        addRenderableWidget(new FooterButton(panelRight - 96, panelBottom - 20, 96, BAR_H + 1, Component.literal("返回 NPC 编辑器"), this::onClose));

        pickerSearch = new EditBox(font, 0, 0, 100, 14, Component.literal("搜索"));
        pickerSearch.setHint(Component.literal("搜索选项"));
        pickerSearch.setMaxLength(64);
        pickerSearch.setResponder(v -> { pickerScroll = 0; refilterPicker(); });

        buildRows();
        if (editing != null) {
            valueBox.setValue(typed != null ? typed : defaultValue(editing));
            setFocused(valueBox);
        }
        syncEditBar();
        if (autoCreate) {
            autoCreate = false;
            for (Row row : rows) if (row.key.equals("create")) { startEdit(row); break; }
        }
    }

    private boolean autoCreate;

    /** Opened from the editor's 新建 NPC: go straight to typing the new NPC's name (Enter creates it). */
    NpcNativeSettingsScreen startCreating() {
        autoCreate = true;
        return this;
    }

    private void syncEditBar() {
        boolean on = editing != null;
        boolean addAction = on && isActionEdit(editing);
        valueBox.visible = on; btnApply.visible = on; btnCancel.visible = on;
        btnType.visible = addAction;
        btnType.setMessage(Component.literal("类型：" + actionTypeLabel(actionType)));
        if (addAction) valueBox.setHint(Component.literal(actionTypeHint(actionType)));
        else if (on) valueBox.setHint(Component.literal(editing.help));
    }

    private String defaultValue(Row row) {
        if (row.key.equals("rotate")) {
            return settings.getOrDefault("location.yaw", "0") + "|" + settings.getOrDefault("location.pitch", "0");
        }
        if (row.key.equals("moveTo")) {
            String world = settings.getOrDefault("location.world", "");
            if (world.isEmpty()) return "";
            return world + "|" + settings.getOrDefault("location.x", "0") + "|" + settings.getOrDefault("location.y", "0") + "|"
                    + settings.getOrDefault("location.z", "0") + "|" + settings.getOrDefault("location.yaw", "0") + "|"
                    + settings.getOrDefault("location.pitch", "0");
        }
        if (isActionEdit(row)) {
            NpcPageLogic.Action stored = storedAction(row);
            return stored == null ? "" : stored.value();
        }
        if (row.key.equals("create") || row.key.equals("copy")) return "";
        return settings.getOrDefault(row.key, "");
    }

    // ------------------------------------------------------------------ actions

    private void send(Row row, String value) {
        if (npc.isBlank() && !row.key.equals("create")) { setStatus("先在编辑器中选择一个 NPC", ERROR); return; }
        if (numbersAreOld(row)) return;
        numbers.sent(row.key, System.nanoTime());
        if (row.key.equals("create") || row.key.equals("copy")) awaitingName = parent.has(value) ? "" : value; // a name that is taken will be refused
        pendingKey = row.key; armedKey = null;
        submit.accept(row.key, value);
        setStatus("正在应用「" + row.label + "」…", INFO);
    }

    private boolean numbersAreOld(Row row) {
        if (numbers.mayBeSent(row.key, System.nanoTime())) return false;
        setStatus("正在等服务器的新顺序，请再点一次", DIRTY);
        return true;
    }

    private void startEdit(Row row) {
        closePicker();
        if (isActionEdit(row)) {
            NpcPageLogic.Action stored = storedAction(row);
            if (stored == null && row.key.startsWith("action.set.")) { setStatus("这个动作已经不在了", ERROR); return; }
            changing = stored;
            actionType = stored == null ? NpcPageLogic.typeOfNewAction(actionTypes()) : stored.type();
        }
        editing = row; armedKey = null;
        init();
        valueBox.setValue(defaultValue(row));
        setFocused(valueBox);
        setStatus(row.label + "：" + row.help, SUB);
    }

    /** The action that this row changes, as it is now; null when the row adds one. */
    @Nullable
    private NpcPageLogic.Action storedAction(Row row) {
        String raw = row.key.startsWith("action.set.") ? settings.get("action." + row.key.substring(11) + "." + row.value) : null;
        return raw == null ? null : NpcPageLogic.Action.parse(raw);
    }

    private void applyEdit() {
        if (editing == null) return;
        Row row = editing;
        if (numbersAreOld(row)) return; // what was typed stays
        if (row.key.startsWith("action.set.") && !java.util.Objects.equals(changing, storedAction(row))) {
            // Only its number is sent: after a move or a removal that is another action.
            editing = null; init();
            setStatus("动作的顺序或内容刚刚变了，没有修改；请重新点那一行的「修改」", ERROR);
            return;
        }
        String value = valueBox.getValue();
        if (!isActionEdit(row) && value.isBlank() && !row.key.startsWith("equipment.") && !row.key.equals("displayName") && !row.key.equals("skin")) {
            setStatus("请输入内容", ERROR); return;
        }
        String error = isActionEdit(row) ? checkActionValue(actionType, value) : row.validator == null ? null : row.validator.apply(value.trim());
        if (error != null) { setStatus(row.label + "：" + error, ERROR); return; }
        if (row.key.startsWith("action.add.")) value = actionType + "|" + value;
        else if (row.key.startsWith("action.set.")) value = row.value + "|" + actionType + "|" + value;
        else if (row.validator != null) value = value.trim();
        editing = null;
        init();
        send(row, value);
    }

    private static boolean isActionEdit(Row row) {
        return row.key.startsWith("action.add.") || row.key.startsWith("action.set.");
    }

    private void cancelEdit() {
        editing = null; init();
        setStatus("已取消编辑", SUB);
    }

    private void cycleActionType() {
        actionType = NpcPageLogic.nextType(actionTypes(), actionType, changing == null ? "" : changing.type());
        syncEditBar();
    }

    private void activate(Row row, boolean backwards) {
        switch (row.kind) {
            case TEXT -> startEdit(row);
            case BOOL -> send(row, String.valueOf(!Boolean.parseBoolean(settings.getOrDefault(row.key, "false"))));
            case ENUM -> {
                List<String> opts = options(row);
                if (opts.size() < 2) { setStatus("服务器没有提供「" + row.label + "」的可选值", ERROR); return; }
                if (opts.size() <= 4) {
                    int i = opts.indexOf(settings.getOrDefault(row.key, opts.getFirst()));
                    send(row, opts.get(Math.floorMod(i + (backwards ? -1 : 1), opts.size())));
                } else openPicker(row);
            }
            case ACTION -> confirmOrRun(row, () -> send(row, row.value));
            default -> { }
        }
    }

    private void confirmOrRun(Row row, Runnable run) {
        String token = row.key + "#" + row.value;
        if (row.confirm && !(token.equals(armedKey) && System.nanoTime() - armedAt < CONFIRM_WINDOW_NANOS)) {
            armedKey = token; armedAt = System.nanoTime();
            setStatus("再次点击「确认」以" + row.button + "（" + row.help + "）", DIRTY);
            return;
        }
        armedKey = null;
        run.run();
    }

    private boolean armed(Row row) {
        return (row.key + "#" + row.value).equals(armedKey) && System.nanoTime() - armedAt < CONFIRM_WINDOW_NANOS;
    }

    private void openPicker(Row row) {
        if (editing != null) { editing = null; init(); }
        picking = row; pickerScroll = 0;
        pickerSearch.setValue("");
        addWidget(pickerSearch);
        setFocused(pickerSearch);
        refilterPicker();
        int current = pickerOptions.indexOf(settings.getOrDefault(row.key, ""));
        if (current > 5) pickerScroll = current - 2;
    }

    private void closePicker() {
        if (picking == null) return;
        picking = null;
        removeWidget(pickerSearch);
        setFocused(null);
    }

    /** Enter takes the option whose id or label equals the search text, else the first match. */
    private String bestPickerOption() {
        String q = pickerSearch.getValue().trim();
        for (String o : pickerOptions) {
            if (o.equalsIgnoreCase(q) || picking != null && optionLabel(picking.key, o).equalsIgnoreCase(q)) return o;
            if (picking != null) {
                String label = optionLabel(picking.key, o);
                int dot = label.indexOf(" · ");
                if (dot > 0 && label.substring(0, dot).equals(q)) return o;
            }
        }
        return pickerOptions.getFirst();
    }

    private void refilterPicker() {
        pickerOptions.clear();
        if (picking == null) return;
        String q = pickerSearch.getValue().trim().toLowerCase(Locale.ROOT);
        for (String o : options(picking)) {
            if (q.isEmpty() || o.toLowerCase(Locale.ROOT).contains(q) || optionLabel(picking.key, o).toLowerCase(Locale.ROOT).contains(q)) pickerOptions.add(o);
        }
    }

    private void pick(String option) {
        Row row = picking;
        closePicker();
        if (row != null) send(row, option);
    }

    private void selectCategory(int c) {
        if (npc.isBlank() && c != CATEGORY_MANAGE) { setStatus("先在编辑器中选择一个 NPC", ERROR); return; }
        closePicker();
        category = c; scroll = 0; editing = null; armedKey = null;
        init();
    }

    private int contentHeight() { return Math.max(0, rows.size() * (ROW_H + ROW_GAP) - ROW_GAP); }
    private void clampScroll() { scroll = Math.max(0, Math.min(scroll, Math.max(0, contentHeight() - (rowBottom - rowTop)))); }

    // ------------------------------------------------------------------ rendering

    @Override public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float partial) {
        chips.clear();
        boolean blocked = picking != null;
        int hx = blocked ? Integer.MIN_VALUE : mx, hy = blocked ? Integer.MIN_VALUE : my;
        g.fill(0, 0, width, height, BACKDROP);
        g.fill(panelLeft, panelTop, panelRight, panelTop + 18, HEADER);
        g.fill(panelLeft, panelTop, panelLeft + 2, panelTop + 18, ACCENT);
        text(g, font, title.getString(), panelLeft + 7, panelTop + 5, (panelRight - panelLeft) * 2 / 3, TEXT);
        String display = plain(settings.getOrDefault("displayName", ""));
        if (!display.isBlank()) textRight(g, font, display, panelRight - 6, panelTop + 5, (panelRight - panelLeft) / 3 - 10, SUB);

        renderTabs(g, hx, hy);
        Row hovered = renderRows(g, hx, hy);

        if (editing == null) {
            String hint = hovered == null ? "" : hovered.label + "：" + hovered.help;
            text(g, font, hint, rowLeft + 2, barY + 5, rowRight - rowLeft - 4, MUTED);
        } else {
            text(g, font, "编辑「" + editing.label + "」", rowLeft + 2, barY - 11, rowRight - rowLeft - 4, INFO);
        }
        super.extractRenderState(g, hx, hy, partial);
        // Same left edge as the rows, the hint and the edit bar (with vertical tabs the panel edge is further left).
        status(g, font, status, rowLeft + 2, panelBottom - 34, rowRight - rowLeft - 4, statusColor, hx, hy);
        if (picking != null) renderPicker(g, mx, my, partial);
    }

    private void renderTabs(GuiGraphicsExtractor g, int mx, int my) {
        if (verticalTabs) {
            int y = panelTop + 22;
            for (int i = 0; i < CATEGORIES.length; i++, y += 20) tab(g, i, panelLeft, y, 88, 19, mx, my);
        } else {
            int x = panelLeft;
            for (int i = 0; i < CATEGORIES.length; i++) {
                int w = font.width(SHORT_CATEGORIES[i]) + 10;
                if (x + w > panelRight) break;
                tab(g, i, x, panelTop + 22, w, 16, mx, my);
                x += w + 2;
            }
        }
    }

    private void tab(GuiGraphicsExtractor g, int index, int x, int y, int w, int h, int mx, int my) {
        boolean selected = category == index, disabled = npc.isBlank() && index != CATEGORY_MANAGE;
        boolean hover = inside(mx, my, x, y, w, h);
        g.fill(x, y, x + w, y + h, selected ? 0xC0202020 : hover && !disabled ? 0x900B0B0B : PANEL);
        if (selected) {
            if (verticalTabs) g.fill(x, y, x + 2, y + h, ACCENT);
            else g.fill(x, y + h - 1, x + w, y + h, ACCENT);
        }
        text(g, font, (verticalTabs ? CATEGORIES : SHORT_CATEGORIES)[index], x + (verticalTabs ? 8 : 5), y + (h - 8) / 2, w - 10, disabled ? MUTED : selected ? TEXT : SUB);
        if (!disabled) chips.add(new Chip(x, y, w, h, () -> selectCategory(index)));
    }

    @Nullable
    private Row renderRows(GuiGraphicsExtractor g, int mx, int my) {
        clampScroll();
        Row hovered = null;
        g.enableScissor(rowLeft, rowTop, rowRight, rowBottom);
        int right = rowRight - 5;
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            int y = rowTop + i * (ROW_H + ROW_GAP) - scroll;
            if (y + ROW_H <= rowTop || y >= rowBottom) continue;
            boolean visible = y >= rowTop && y + ROW_H <= rowBottom;
            boolean hover = visible && inside(mx, my, rowLeft, y, right - rowLeft, ROW_H);
            if (hover) hovered = row;
            boolean clickable = row.kind == Kind.TEXT || row.kind == Kind.BOOL || row.kind == Kind.ENUM || row.kind == Kind.ACTION;
            boolean edited = editing != null && NpcPageLogic.isEdited(row.key, row.value, editing.key, editing.value); // init() makes new rows
            g.fill(rowLeft, y, right, y + ROW_H, edited ? ROW_SELECTED : hover && clickable ? ROW_HOVER : ROW);
            if (edited) g.fill(rowLeft, y, rowLeft + 2, y + ROW_H, ACCENT);
            if (clickable && visible) {
                final Row target = row;
                chips.add(new Chip(rowLeft, y, right - rowLeft, ROW_H, () -> activate(target, false)));
            }
            if (row.kind == Kind.TRIGGERS) { renderTriggers(g, row, y, right, mx, my, visible); continue; }

            int labelW = (right - rowLeft) * 45 / 100;
            text(g, font, row.label, rowLeft + 7, y + 4, labelW - 10, row.kind == Kind.INFO ? SUB : TEXT);
            int chipRight = right - 4, cy = y + 4, ch = 12;
            if (row.kind != Kind.ACTION_ITEM) text(g, font, row.help, rowLeft + 7, y + 15, right - rowLeft - 14, MUTED);
            chipRight = renderControls(g, row, chipRight, cy, ch, mx, my, visible);
            // An action has up to four buttons beside its text, not above it.
            if (row.kind == Kind.ACTION_ITEM) text(g, font, row.help, rowLeft + 7, y + 15, chipRight - rowLeft - 10, SUB);
            if (row.kind != Kind.ACTION_ITEM) {
                String value = currentValue(row);
                int maxW = chipRight - (rowLeft + labelW) - 6;
                boolean pending = row.key.equals(pendingKey) && !row.key.isEmpty();
                textRight(g, font, pending ? "保存中…" : value, chipRight - 6, y + 4, maxW,
                        pending ? INFO : value.equals("未设置") ? MUTED : INFO);
            }
        }
        g.disableScissor();
        scrollbar(g, rowRight - 3, rowTop, rowBottom, contentHeight(), rowBottom - rowTop, scroll);
        return hovered;
    }

    /** Draws the row's inline buttons from the right edge leftwards; returns the left edge used. */
    private int renderControls(GuiGraphicsExtractor g, Row row, int right, int y, int h, int mx, int my, boolean visible) {
        switch (row.kind) {
            case TEXT -> {
                right = control(g, "编辑", right, y, h, mx, my, visible, CHIP, () -> startEdit(row));
                if (row.key.startsWith("equipment.")) {
                    right = control(g, "清空", right, y, h, mx, my, visible, CHIP, () -> send(row, "CLEAR"));
                    right = control(g, "手持", right, y, h, mx, my, visible, CHIP, () -> send(row, "HAND"));
                }
            }
            case BOOL -> {
                boolean on = Boolean.parseBoolean(settings.getOrDefault(row.key, "false"));
                right = control(g, on ? "开" : "关", right, y, h, mx, my, visible, on ? 0xC02E7D46 : CHIP, () -> activate(row, false));
            }
            case ENUM -> right = control(g, options(row).size() > 4 ? "选择…" : "切换", right, y, h, mx, my, visible, CHIP, () -> activate(row, false));
            case ACTION -> right = control(g, armed(row) ? "确认" + row.button : row.button, right, y, h, mx, my, visible,
                    row.confirm ? (armed(row) ? 0xE0B02828 : DANGER) : CHIP, () -> activate(row, false));
            case ACTION_ITEM -> {
                right = control(g, armed(row) ? "确认删除" : row.button, right, y + 3, h + 2, mx, my, visible,
                        armed(row) ? 0xE0B02828 : DANGER, () -> confirmOrRun(row, () -> send(row, row.value)));
                if (supports("action.set")) right = control(g, "修改", right, y + 3, h + 2, mx, my, visible, CHIP,
                        () -> startEdit(Row.text("action.set." + trigger, "修改动作 " + row.label, "改类型或参数，回车应用")
                                .withValue(row.value)));
                if (supports("action.moveDown")) right = control(g, "↓", right, y + 3, h + 2, mx, my, visible, CHIP,
                        () -> send(Row.action("action.moveDown." + trigger, "下移 " + row.label, "", "", row.value, false), row.value));
                if (supports("action.moveUp")) right = control(g, "↑", right, y + 3, h + 2, mx, my, visible, CHIP,
                        () -> send(Row.action("action.moveUp." + trigger, "上移 " + row.label, "", "", row.value, false), row.value));
            }
            default -> { }
        }
        return right;
    }

    private int control(GuiGraphicsExtractor g, String label, int right, int y, int h, int mx, int my, boolean visible, int base, Runnable action) {
        int w = Math.max(28, font.width(label) + 10), x = right - w;
        boolean hover = inside(mx, my, x, y, w, h);
        chip(g, font, x, y, w, h, label, hover, base);
        if (visible) chips.add(new Chip(x, y, w, h, action));
        return x - 3;
    }

    private void renderTriggers(GuiGraphicsExtractor g, Row row, int y, int right, int mx, int my, boolean visible) {
        text(g, font, row.label, rowLeft + 7, y + 9, 60, TEXT);
        int x = rowLeft + 70, w = Math.max(36, (right - x - 4 - 3 * 3) / 4);
        for (String t : TRIGGERS) {
            boolean selected = t.equals(trigger), hover = inside(mx, my, x, y + 5, w, 16);
            chip(g, font, x, y + 5, w, 16, triggerLabel(t), hover, selected ? 0xE0505050 : CHIP);
            if (selected) g.fill(x, y + 20, x + w, y + 21, ACCENT);
            if (visible) chips.add(new Chip(x, y + 5, w, 16, () -> { trigger = t; editing = null; armedKey = null; init(); }));
            x += w + 3;
        }
    }

    private String currentValue(Row row) {
        return switch (row.kind) {
            case BOOL -> "";
            case INFO -> "";
            case ENUM -> {
                String v = settings.getOrDefault(row.key, "");
                yield v.isBlank() ? "未设置" : optionLabel(row.key, v);
            }
            case ACTION -> "";
            default -> {
                String v = settings.getOrDefault(row.key, "");
                yield v.isBlank() ? (row.key.equals("create") || row.key.equals("copy") || row.key.equals("moveTo") || row.key.startsWith("action.add.") ? "" : "未设置") : plain(v);
            }
        };
    }

    private void renderPicker(GuiGraphicsExtractor g, int mx, int my, float partial) {
        Row row = picking; if (row == null) return;
        int w = Math.min(240, panelRight - panelLeft - 40), h = Math.min(260, panelBottom - panelTop - 30);
        int x = (width - w) / 2, y = (height - h) / 2;
        g.nextStratum();
        g.fill(0, 0, width, height, 0x80000000);
        g.fill(x, y, x + w, y + h, 0xF0141414);
        g.outline(x, y, w, h, 0x60FFFFFF);
        g.fill(x, y, x + 2, y + 16, ACCENT);
        text(g, font, "选择「" + row.label + "」", x + 7, y + 4, w - 14, TEXT);
        int top = y + 20;
        if (row.key.equals("type")) {
            text(g, font, "注意：修改类型会清除 YSM 模型与装备", x + 6, top, w - 12, DIRTY);
            top += 12;
        }
        pickerSearch.setX(x + 4); pickerSearch.setY(top); pickerSearch.setWidth(w - 8);
        pickerSearch.extractRenderState(g, mx, my, partial);
        int listTop = top + 18, listBottom = y + h - 4, visible = Math.max(1, (listBottom - listTop) / PICK_ROW);
        pickerScroll = Math.max(0, Math.min(pickerScroll, Math.max(0, pickerOptions.size() - visible)));
        String current = settings.getOrDefault(row.key, "");
        if (pickerOptions.isEmpty()) text(g, font, "没有匹配的选项", x + 8, listTop + 3, w - 16, MUTED);
        for (int i = 0; i < visible && pickerScroll + i < pickerOptions.size(); i++) {
            String option = pickerOptions.get(pickerScroll + i);
            int ry = listTop + i * PICK_ROW;
            boolean hover = inside(mx, my, x + 2, ry, w - 8, PICK_ROW), selected = option.equals(current);
            if (selected || hover) g.fill(x + 2, ry, x + w - 6, ry + PICK_ROW, selected ? ROW_SELECTED : ROW_HOVER);
            text(g, font, optionLabel(row.key, option), x + 8, ry + 3, w - 30, TEXT);
            if (selected) g.text(font, "✓", x + w - 16, ry + 3, OK, false);
        }
        scrollbar(g, x + w - 4, listTop, listTop + visible * PICK_ROW, pickerOptions.size(), visible, pickerScroll);
    }

    // ------------------------------------------------------------------ input

    @Override public boolean mouseClicked(MouseButtonEvent e, boolean twice) {
        if (picking != null) return pickerClick(e, twice);
        if (super.mouseClicked(e, twice)) {
            // A clicked button takes the focus; whoever is typing goes on typing after 类型 or a refused 应用.
            if (editing != null) setFocused(valueBox);
            return true;
        }
        // Right click on a short option row cycles backwards.
        // Button numbers differ between client lines (26.3: left = 1, right = 3); McClient knows which is which.
        if (McClient.isSecondaryButton(e.button())) {
            Row row = rowAt(e.x(), e.y());
            if (row != null && row.kind == Kind.ENUM && options(row).size() <= 4) { activate(row, true); return true; }
        }
        if (!McClient.isPrimaryButton(e.button())) return false;
        for (int i = chips.size() - 1; i >= 0; i--) {
            Chip c = chips.get(i);
            if (inside(e.x(), e.y(), c.x, c.y, c.w, c.h)) { c.action.run(); return true; }
        }
        if (getFocused() == valueBox && editing == null) setFocused(null);
        return false;
    }

    @Nullable
    private Row rowAt(double mx, double my) {
        if (mx < rowLeft || mx >= rowRight || my < rowTop || my >= rowBottom) return null;
        int index = (int) ((my - rowTop + scroll) / (ROW_H + ROW_GAP));
        return index >= 0 && index < rows.size() ? rows.get(index) : null;
    }

    private boolean pickerClick(MouseButtonEvent e, boolean twice) {
        Row row = picking; if (row == null) return false;
        int w = Math.min(240, panelRight - panelLeft - 40), h = Math.min(260, panelBottom - panelTop - 30);
        int x = (width - w) / 2, y = (height - h) / 2;
        if (!inside(e.x(), e.y(), x, y, w, h)) { closePicker(); return true; }
        if (pickerSearch.mouseClicked(e, twice)) { setFocused(pickerSearch); return true; }
        int listTop = pickerSearch.getY() + 18;
        if (e.y() >= listTop) {
            int index = pickerScroll + (int) ((e.y() - listTop) / PICK_ROW);
            if (index >= 0 && index < pickerOptions.size() && e.y() < y + h - 4) pick(pickerOptions.get(index));
        }
        return true;
    }

    @Override public boolean mouseScrolled(double x, double y, double h, double v) {
        int step = (int) Math.signum(v);
        if (picking != null) { pickerScroll = Math.max(0, pickerScroll - step); return true; }
        if (x >= rowLeft && x < rowRight && y >= rowTop && y < rowBottom) {
            scroll -= step * (ROW_H + ROW_GAP); clampScroll(); return true;
        }
        return super.mouseScrolled(x, y, h, v);
    }

    @Override public boolean keyPressed(KeyEvent e) {
        if (picking != null) {
            if (e.isEscape()) { closePicker(); return true; }
            if (e.isConfirmation() && !pickerOptions.isEmpty()) { pick(bestPickerOption()); return true; }
            return pickerSearch.keyPressed(e) || true;
        }
        if (editing != null) {
            if (e.isEscape()) { cancelEdit(); return true; }
            if (e.isConfirmation()) { applyEdit(); return true; }
        }
        return super.keyPressed(e);
    }

    @Override public boolean charTyped(net.minecraft.client.input.CharacterEvent e) {
        if (picking != null) return pickerSearch.charTyped(e);
        return super.charTyped(e);
    }

    @Override public void onClose() {
        closePicker();
        McClient.setScreen(Minecraft.getInstance(), parent);
    }

    @Override public boolean isPauseScreen() { return false; }
}
