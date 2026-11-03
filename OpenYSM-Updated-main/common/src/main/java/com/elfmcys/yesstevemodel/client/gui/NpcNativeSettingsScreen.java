package com.elfmcys.yesstevemodel.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import rip.ysm.compat.mc.McClient;
import rip.ysm.gui.components.buttons.FooterButton;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/** Native FancyNpcs settings use the same server-authorized edit session as the YSM page. */
public final class NpcNativeSettingsScreen extends Screen {
    private record Setting(String key, String label, String help) { }
    private static final List<Setting> BASIC = List.of(
            new Setting("displayName", "显示名称", "支持 FancyNpcs 原生文本格式"),
            new Setting("skin", "降级皮肤", "玩家名称、UUID 或 @none；无 YSM 的玩家显示此皮肤"),
            new Setting("mirrorSkin", "镜像玩家皮肤", "true / false"),
            new Setting("showInTab", "显示在 Tab 列表", "true / false"),
            new Setting("type", "实体类型", "修改类型会清除模型属性；原生 YSM 模型只用于玩家 NPC"),
            new Setting("scale", "NPC 大小", "0.0625 至 16"),
            new Setting("turnToPlayer", "看向玩家", "true / false"),
            new Setting("turnToPlayerDistance", "看向玩家距离", "-1 使用服务端默认"),
            new Setting("visibilityDistance", "可视距离", "-1 使用服务端默认"),
            new Setting("visibility", "可见范围规则", "ALL / PERMISSION_REQUIRED / MANUAL"),
            new Setting("collidable", "碰撞", "true / false"),
            new Setting("glowing", "发光", "true / false"),
            new Setting("glowingColor", "发光颜色", "原版颜色，例如 WHITE / RED / AQUA"),
            new Setting("interactionCooldown", "交互冷却", "使用 FancyNpcs 原生时间单位"));
    private final NpcEditorScreen parent;
    private final String npc;
    private final Map<String, String> settings;
    private final BiConsumer<String, String> submit;
    private final List<Setting> rows = new ArrayList<>();
    private int category, page;
    private EditBox valueBox;
    private Setting editing;
    private String trigger = "RIGHT_CLICK", actionType = "message";
    private String help = "选择设置后输入内容并应用；YSM 模型与原生皮肤独立保存";
    private int left, right, top, bottom, rowTop, visible;

    public NpcNativeSettingsScreen(NpcEditorScreen parent, String npc, Map<String, String> settings,
                                   BiConsumer<String, String> submit) {
        super(Component.literal("FancyNpcs 原生设置 / " + (npc.isBlank() ? "新建 NPC" : npc)));
        this.parent = parent; this.npc = npc; this.settings = settings; this.submit = submit;
    }
    private void buildRows() {
        rows.clear();
        if (category == 0) rows.addAll(BASIC);
        if (category == 1) {
            for (String slot : List.of("MAINHAND", "OFFHAND", "HEAD", "CHEST", "LEGS", "FEET"))
                rows.add(new Setting("equipment." + slot, switch (slot) {
                    case "MAINHAND" -> "主手装备"; case "OFFHAND" -> "副手装备"; case "HEAD" -> "头盔";
                    case "CHEST" -> "胸甲"; case "LEGS" -> "护腿"; default -> "靴子";
                }, "HAND 复制管理员主手（含物品数据）；CLEAR 清空；也可填原版物品名"));
            settings.keySet().stream().filter(k -> k.startsWith("attributeOptions."))
                    .sorted().forEach(k -> rows.add(new Setting("attribute." + k.substring(17),
                            "属性：" + k.substring(17), "可选值：" + settings.get(k))));
        }
        if (category == 2) {
            rows.add(new Setting("action.add." + trigger, "添加交互动作", "动作类型由上方切换；内容只填写参数"));
            settings.keySet().stream().filter(k -> k.startsWith("action." + trigger + "."))
                    .sorted(Comparator.comparingInt(k -> Integer.parseInt(k.substring(k.lastIndexOf('.') + 1))))
                    .forEach(k -> rows.add(new Setting("action.remove." + trigger, "删除动作 " + k.substring(k.lastIndexOf('.') + 1), settings.get(k))));
            rows.add(new Setting("action.clear." + trigger, "清空此触发器动作", "输入 CONFIRM 确认；YSM 点击动作绑定也会清除"));
        }
        if (category == 3) {
            rows.add(new Setting("moveHere", "将 NPC 移到我这里", "点击应用后移动到管理员当前位置"));
            rows.add(new Setting("moveTo", "设置精确位置", "格式：世界|x|y|z|yaw|pitch"));
            rows.add(new Setting("teleport", "传送到 NPC", "点击应用后传送管理员，不移动 NPC"));
            rows.add(new Setting("create", "新建 NPC", "输入新的内部名称（使用 FancyNpcs 允许的字符）"));
            rows.add(new Setting("copy", "复制当前 NPC", "输入新名称；复制模型、皮肤和原生配置"));
            rows.add(new Setting("delete", "删除当前 NPC", "输入 CONFIRM 确认删除，不能撤销"));
        }
    }
    @Override protected void init() {
        String preservedInput = valueBox != null && editing != null ? valueBox.getValue() : null;
        clearWidgets(); left = 7; right = width - 7; top = 8; bottom = height - 8;
        rowTop = 76; visible = Math.max(1, (height - 151) / 26);
        buildRows(); page = Math.max(0, Math.min(page, Math.max(0, (rows.size() - 1) / visible)));
        String[] tabs = {"基本与皮肤", "装备与属性", "交互与指令", "位置与管理"};
        int w = (right - left - 12) / 4;
        for (int i = 0; i < tabs.length; i++) {
            final int target = i;
            addRenderableWidget(new FooterButton(left + i * (w + 4), 26, w, 19, Component.literal(tabs[i]), () -> {
                category = target; page = 0; editing = null; init();
            }));
        }
        if (category == 2) {
            addRenderableWidget(new FooterButton(left, 49, (right - left) / 2 - 2, 18,
                    Component.literal("触发：" + trigger), () -> {
                trigger = switch (trigger) { case "RIGHT_CLICK" -> "LEFT_CLICK"; case "LEFT_CLICK" -> "ANY_CLICK"; case "ANY_CLICK" -> "CUSTOM"; default -> "RIGHT_CLICK"; };
                editing = null; page = 0; init();
            }));
            addRenderableWidget(new FooterButton(width / 2 + 2, 49, (right - left) / 2 - 2, 18,
                    Component.literal("动作：" + actionType), () -> {
                String[] types = settings.getOrDefault("actionTypes", "message").split("\\|");
                int index = List.of(types).indexOf(actionType); actionType = types[Math.floorMod(index + 1, types.length)]; init();
            }));
        }
        int y = height - 66;
        valueBox = new EditBox(font, left, y, Math.max(30, right - left - 64), 18, Component.literal("设置值"));
        valueBox.setMaxLength(4096);
        if (editing != null) valueBox.setValue(preservedInput == null ? defaultValue(editing) : preservedInput);
        addRenderableWidget(valueBox);
        addRenderableWidget(new FooterButton(right - 59, y, 59, 18, Component.literal("应用设置"), this::apply));
        addRenderableWidget(new FooterButton(left, height - 27, 56, 19, Component.literal("上一页"), () -> { page = Math.max(0, page - 1); init(); }));
        addRenderableWidget(new FooterButton(left + 60, height - 27, 56, 19, Component.literal("下一页"), () -> { if ((page + 1) * visible < rows.size()) page++; init(); }));
        addRenderableWidget(new FooterButton(right - 70, height - 27, 70, 19, Component.literal("返回模型页"), this::onClose));
    }
    private String defaultValue(Setting s) {
        if (s.key.startsWith("action.remove.")) return s.label.substring(s.label.lastIndexOf(' ') + 1);
        if (s.key.startsWith("action.add.")) return "";
        return settings.getOrDefault(s.key, "");
    }
    private void apply() {
        if (editing == null) { help = "先选择一项设置"; return; }
        String value = valueBox.getValue();
        if ((editing.key.equals("delete") || editing.key.startsWith("action.clear.")) && !value.equals("CONFIRM")) {
            help = "请输入 CONFIRM 确认此操作"; return;
        }
        if (editing.key.startsWith("action.add.")) value = actionType + "|" + value;
        submit.accept(editing.key, value);
    }
    private void text(GuiGraphicsExtractor g, String s, int x, int y, int w, int color) {
        g.text(font, Component.literal(font.plainSubstrByWidth(s, Math.max(0, w))), x, y, color, false);
    }
    @Override public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float partial) {
        g.fill(0, 0, width, height, 0xF0151A22);
        text(g, title.getString(), left, top, right - left, 0xFFFFFFFF);
        if (category != 2) text(g, category == 3 ? "当前位置：" + settings.getOrDefault("location.world", "") + " "
                + settings.getOrDefault("location.x", "") + ", " + settings.getOrDefault("location.y", "") + ", " + settings.getOrDefault("location.z", "")
                : "原生皮肤为无 YSM 玩家保留；各项由服务端权限复验", left, 55, right - left, 0xFFB3C7D8);
        for (int i = 0; i < visible; i++) {
            int index = page * visible + i; if (index >= rows.size()) break;
            Setting s = rows.get(index); int y = rowTop + i * 26;
            g.fill(left, y, right, y + 24, s == editing ? 0xFF315F84 : 0xFF253240);
            text(g, s.label, left + 5, y + 3, (right - left) / 2, 0xFFFFFFFF);
            text(g, s.key.startsWith("action.remove.") ? s.help : settings.getOrDefault(s.key, "点击编辑"),
                    width / 2, y + 3, right - width / 2 - 5, 0xFFACD9F9);
            text(g, s.help, left + 5, y + 14, right - left - 10, 0xFF94A9BB);
        }
        text(g, help, left, height - 82, right - left, 0xFFFFD878);
        text(g, (page + 1) + " / " + Math.max(1, (rows.size() + visible - 1) / visible), left + 122, height - 20, 60, 0xFFB3C7D8);
        super.extractRenderState(g, mx, my, partial);
    }
    @Override public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent e, boolean twice) {
        if (super.mouseClicked(e, twice)) return true;
        if (e.x() < left || e.x() >= right || e.y() < rowTop || e.y() >= rowTop + visible * 26) return false;
        int index = page * visible + (int) ((e.y() - rowTop) / 26);
        if (index >= rows.size()) return false;
        editing = rows.get(index); help = editing.label + "：" + editing.help;
        valueBox.setValue(defaultValue(editing)); valueBox.setFocused(true); setFocused(valueBox); return true;
    }
    @Override public void onClose() { McClient.setScreen(Minecraft.getInstance(), parent); }
    @Override public boolean isPauseScreen() { return false; }
}
