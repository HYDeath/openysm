package com.elfmcys.yesstevemodel.client.gui;

import com.elfmcys.yesstevemodel.client.ClientModelManager;
import com.elfmcys.yesstevemodel.client.entity.PlayerPreviewEntity;
import com.elfmcys.yesstevemodel.client.input.AnimationRouletteKey;
import com.elfmcys.yesstevemodel.client.input.PlayerModelToggleKey;
import com.elfmcys.yesstevemodel.client.model.ModelAssembly;
import com.elfmcys.yesstevemodel.client.renderer.ModelPreviewRenderer;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.network.message.C2SNpcEditorPacket;
import com.elfmcys.yesstevemodel.network.message.S2CNpcEditorPacket;
import com.elfmcys.yesstevemodel.util.InputUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import rip.ysm.compat.mc.McClient;
import rip.ysm.gui.ModernAnimationRouletteScreen;
import rip.ysm.gui.components.buttons.FooterButton;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** NPC drafts stay isolated from the local player's model and are applied only by Save. */
public final class NpcEditorScreen extends Screen {
    @Nullable private static NpcEditorScreen openInstance;
    private static boolean permissionChecked, permissionGranted, pendingOpen;
    private static long openRequestedAt;
    private static final int ROW = 30;

    private enum Tab {
        MODEL("模型"), IDLE("待机"), CLICK("交互动作"), GROUP("群舞");
        final String label;
        Tab(String label) { this.label = label; }
    }
    private static final class Draft {
        final S2CNpcEditorPacket.Entry original;
        final String name;
        String model, texture, idle, click;
        boolean selected;
        Draft(S2CNpcEditorPacket.Entry e) {
            original = e; name = e.name(); undo();
        }
        void undo() { model = original.modelId(); texture = original.textureId(); idle = original.actionName(); click = original.clickAction(); }
        boolean dirty() { return !model.equals(original.modelId()) || !texture.equals(original.textureId())
                || !idle.equals(original.actionName()) || !click.equals(original.clickAction()); }
    }
    private record Layout(int left, int npcRight, int middle, int previewRight, int choices,
                          int right, int top, int bottom) { }
    private final List<Draft> drafts = new ArrayList<>();
    private final List<String> models = new ArrayList<>(), animations = new ArrayList<>();
    private final PlayerPreviewEntity preview = new PlayerPreviewEntity();
    private int focus = -1, npcScroll, choiceScroll, trigger;
    private Tab tab = Tab.MODEL;
    private String previewToken = "", loadingModel = "", animationModel = "", status = "";
    private int statusColor = 0xFFB7C0CC;

    private NpcEditorScreen(List<S2CNpcEditorPacket.Entry> entries) {
        super(Component.literal("FancyNpcs / YSM NPC 编辑器"));
        accept(entries);
    }
    public static void resetSession() {
        permissionChecked = false; permissionGranted = false; pendingOpen = false; openInstance = null;
    }
    public static boolean hasNpcEditorPermission() { return permissionChecked && permissionGranted; }
    public static void requestOpen() {
        Minecraft mc = Minecraft.getInstance();
        if (!hasNpcEditorPermission()) {
            if (mc.player != null) mc.player.sendSystemMessage(Component.literal("需要 openysm.npc.admin 权限"));
            return;
        }
        if (openInstance != null || (pendingOpen && System.nanoTime() - openRequestedAt < 10_000_000_000L)) return;
        pendingOpen = true; openRequestedAt = System.nanoTime(); requestList();
    }
    private static void requestList() {
        NetworkHandler.sendToServer(new C2SNpcEditorPacket(C2SNpcEditorPacket.NpcEditorOp.REQUEST_LIST, "", "", "", "", ""));
    }
    public static void onPacket(S2CNpcEditorPacket packet) {
        Minecraft mc = Minecraft.getInstance();
        if (packet.isResult() && packet.getRequestId() == -1) {
            permissionChecked = true; permissionGranted = packet.isOk();
            if (!permissionGranted) {
                pendingOpen = false;
                if (openInstance != null) { openInstance = null; McClient.setScreen(mc, null); }
            }
            return;
        }
        if (openInstance == null && pendingOpen) {
            pendingOpen = false;
            if (!packet.isResult()) McClient.setScreen(mc, new NpcEditorScreen(packet.getEntries()));
            else if (mc.player != null) mc.player.sendSystemMessage(Component.literal(packet.getMessage()));
            return;
        }
        if (openInstance == null) return;
        if (packet.isResult()) {
            openInstance.status = packet.getMessage();
            openInstance.statusColor = packet.isOk() ? 0xFF8BE39B : 0xFFFF8888;
            if (packet.isOk()) requestList();
        } else openInstance.accept(packet.getEntries());
    }
    private void accept(List<S2CNpcEditorPacket.Entry> entries) {
        String old = focused() == null ? "" : focused().name;
        List<Draft> previous = new ArrayList<>(drafts);
        drafts.clear();
        for (S2CNpcEditorPacket.Entry entry : entries) {
            Draft updated = new Draft(entry);
            for (Draft existing : previous) if (existing.name.equals(entry.name())) {
                updated.selected = existing.selected;
                if (existing.dirty() && existing.original.nativeSettings().getOrDefault("type", "PLAYER")
                        .equals(entry.nativeSettings().getOrDefault("type", "PLAYER"))) {
                    updated.model = existing.model; updated.texture = existing.texture;
                    updated.idle = existing.idle; updated.click = existing.click;
                }
                break;
            }
            drafts.add(updated);
        }
        focus = -1;
        for (int i = 0; i < drafts.size(); i++) if (drafts.get(i).name.equals(old)) focus = i;
        if (focus < 0 && !drafts.isEmpty()) focus = 0;
        previewToken = ""; animationModel = ""; status = "已载入 " + drafts.size() + " 个 NPC";
    }
    @Override protected void init() {
        openInstance = this;
        models.clear(); models.addAll(ClientModelManager.getKnownModelIds()); models.sort(String.CASE_INSENSITIVE_ORDER); models.addFirst("");
        clearWidgets();
        int w = Math.max(45, Math.min(76, (width - 24) / 4)), y = height - 25;
        addRenderableWidget(new FooterButton(6, y, w, 19, Component.literal("原生设置"), this::openNative));
        addRenderableWidget(new FooterButton(width - 3 * (w + 4), y, w, 19, Component.literal("保存"), this::save));
        addRenderableWidget(new FooterButton(width - 2 * (w + 4), y, w, 19, Component.literal("撤销"), () -> {
            drafts.forEach(Draft::undo); previewToken = ""; animationModel = ""; status = "已撤销未保存修改";
        }));
        addRenderableWidget(new FooterButton(width - w - 4, y, w, 19, Component.literal("关闭"), this::onClose));
    }
    @Override public void removed() { if (openInstance == this) openInstance = null; super.removed(); }
    private void save() {
        int n = 0;
        for (Draft d : drafts) if (d.dirty()) {
            NetworkHandler.sendToServer(new C2SNpcEditorPacket(C2SNpcEditorPacket.NpcEditorOp.EDIT, d.name, d.model, d.texture, d.idle, d.click)); n++;
        }
        status = n == 0 ? "没有未保存的修改" : "正在保存 " + n + " 个 NPC…";
    }
    private void openNative() {
        Draft d = focused();
        McClient.setScreen(Minecraft.getInstance(), new NpcNativeSettingsScreen(this,
                d == null ? "" : d.name, d == null ? Map.of() : d.original.nativeSettings(), (key, value) -> {
            McClient.setScreen(Minecraft.getInstance(), this);
            NetworkHandler.sendToServer(C2SNpcEditorPacket.configure(key.equals("create") || d == null ? value : d.name, key, value));
            status = "正在应用原生设置…";
        }));
    }
    private Layout layout() {
        int left = 6, right = width - 6, available = right - left - 8;
        int npcRight = left + Math.max(46, available * 22 / 100), middle = npcRight + 4;
        int previewRight = middle + available * 36 / 100;
        return new Layout(left, npcRight, middle, previewRight, previewRight + 4, right, 62, height - 43);
    }
    private void text(GuiGraphicsExtractor g, String value, int x, int y, int maxWidth, int color) {
        if (maxWidth <= 0) return;
        String v = font.plainSubstrByWidth(value, Math.max(0, maxWidth));
        if (!v.equals(value) && maxWidth > font.width("…")) v = font.plainSubstrByWidth(value, maxWidth - font.width("…")) + "…";
        g.text(font, Component.literal(v), x, y, color, false);
    }
    @Override public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float partial) {
        Layout l = layout();
        g.fill(0, 0, width, height, 0xED151A22);
        text(g, title.getString(), 7, 7, width - 14, 0xFFFFFFFF);
        text(g, "Y 选择模型 · Z 选择动作 · 原生设置编辑名称、皮肤和指令", 7, 20, width - 14, 0xFFB3C7D8);
        int x = 6;
        for (Tab t : Tab.values()) {
            int w = (width - 24) / 4;
            g.fill(x, 34, x + w, 54, tab == t ? 0xFF315F84 : 0xFF28323E);
            text(g, t.label, x + 6, 40, w - 12, 0xFFFFFFFF); x += w + 4;
        }
        panel(g, l.left, l.top, l.npcRight, l.bottom, "NPC");
        panel(g, l.middle, l.top, l.previewRight, l.bottom, "模型预览");
        panel(g, l.choices, l.top, l.right, l.bottom, tab == Tab.MODEL ? "模型 / Y 选择" : "动作 / Z 选择");
        int start = l.top + 20, visible = Math.max(0, (l.bottom - start) / ROW);
        npcScroll = Math.max(0, Math.min(npcScroll, Math.max(0, drafts.size() - visible)));
        int count = tab == Tab.MODEL ? models.size() : animations.size() + 1;
        choiceScroll = Math.max(0, Math.min(choiceScroll, Math.max(0, count - visible)));
        for (int row = 0; row < visible; row++) {
            int i = npcScroll + row, y = start + row * ROW;
            if (i >= drafts.size()) break;
            Draft d = drafts.get(i);
            if (i == focus) g.fill(l.left + 1, y, l.npcRight - 1, y + ROW - 1, 0xFF315F84);
            String display = d.original.nativeSettings().getOrDefault("displayName", "");
            String visibleName = display.isBlank() ? d.name : display + " (" + d.name + ")";
            text(g, (tab == Tab.GROUP ? (d.selected ? "[✓] " : "[ ] ") : "") + visibleName,
                    l.left + 4, y + 3, l.npcRight - l.left - 8, d.dirty() ? 0xFFFFD878 : 0xFFFFFFFF);
            text(g, label(d.model), l.left + 4, y + 16, l.npcRight - l.left - 8, 0xFFB6C9DB);
        }
        Draft d = focused();
        if (d != null) renderPreview(g, l, d, partial);
        ensureAnimations();
        for (int row = 0; row < visible; row++) {
            int i = choiceScroll + row, y = start + row * ROW;
            String id = tab == Tab.MODEL ? (i < models.size() ? models.get(i) : null)
                    : i == 0 ? "" : i - 1 < animations.size() ? animations.get(i - 1) : null;
            if (id == null) break;
            if (mx >= l.choices && mx < l.right && my >= y && my < y + ROW)
                g.fill(l.choices + 1, y, l.right - 1, y + ROW - 1, 0xFF354351);
            text(g, tab == Tab.MODEL ? label(id) : id.isEmpty() ? "清除动作" : animationLabel(id), l.choices + 5, y + 3, l.right - l.choices - 10, 0xFFFFFFFF);
            text(g, id, l.choices + 5, y + 16, l.right - l.choices - 10, 0xFF9AAFC2);
        }
        text(g, status, 6, height - 38, width - 12, statusColor);
        super.extractRenderState(g, mx, my, partial);
    }
    private void panel(GuiGraphicsExtractor g, int x, int y, int right, int bottom, String heading) {
        g.fill(x, y, right, bottom, 0xB91D2733); g.fill(x, y, right, y + 17, 0xFF2D3C4D);
        text(g, heading, x + 4, y + 4, right - x - 8, 0xFFACD9F9);
    }
    private void renderPreview(GuiGraphicsExtractor g, Layout l, Draft d, float partial) {
        int x = l.middle + 4, w = l.previewRight - x - 4, y = l.top + 20;
        text(g, d.name, x, y, w, 0xFFFFFFFF);
        text(g, label(d.model), x, y + 13, w, 0xFF8BE39B);
        ModelAssembly a = preparePreview(d);
        int bottom = l.bottom - 37, top = y + 28;
        if (a != null && bottom - top > 12) {
            int scale = Math.max(4, Math.min((bottom - top) * 45 / 100, w * 45 / 100));
            ModelPreviewRenderer.submitLivingEntityPreview(g, x, top, l.previewRight - 3, bottom, scale, partial, preview, true, true);
        }
        String first = tab == Tab.MODEL ? "Y / 点击：选择模型" : tab == Tab.CLICK ? "触发：" + triggerLabel() + "（点击）" : "Z / 点击：选择动作";
        text(g, first, x, l.bottom - 32, w, 0xFFFFD878);
        text(g, tab == Tab.MODEL ? "材质：" + (d.texture.isBlank() ? "默认" : d.texture)
                : "动作：" + animationLabel(tab == Tab.CLICK ? clickAnimation(d.click) : d.idle), x, l.bottom - 20, w, 0xFFCAD7E1);
        text(g, tab == Tab.MODEL ? "点击材质切换" : "Z 打开模型自带动作轮盘", x, l.bottom - 9, w, 0xFF98BEDC);
    }
    private ModelAssembly preparePreview(Draft d) {
        if (d.model.isBlank()) return null;
        ModelAssembly a = ClientModelManager.getModelContext(d.model).orElse(null);
        if (a == null) {
            if (!loadingModel.equals(d.model)) { loadingModel = d.model; ClientModelManager.loadCachedModelForPreview(d.model); }
            return null;
        }
        String texture = d.texture.isBlank() ? a.getAnimationBundle().getDefaultTextureName() : d.texture;
        String token = d.model + "|" + texture;
        if (!token.equals(previewToken)) {
            preview.resetModel(); preview.initModelWithTexture(d.model, texture); previewToken = token;
            preview.getAnimationStateMachine().setCurrentAnimation("idle");
        }
        return a;
    }
    private String label(String id) {
        if (id.isBlank()) return "未设置 YSM 模型";
        return ClientModelManager.getModelContext(id).map(a -> a.getDisplayName(id)).orElse(id.substring(id.lastIndexOf('/') + 1));
    }
    private String animationLabel(String id) {
        if (id.isBlank()) return "无";
        Draft d = focused();
        ModelAssembly a = d == null ? null : ClientModelManager.getModelContext(d.model).orElse(null);
        if (a != null && a.getModelData().getModelProperties() != null) {
            var properties = a.getModelData().getModelProperties();
            String display = properties.getExtraAnimation().get(id);
            if (display == null) for (var group : properties.getExtraAnimationClassify().values()) {
                if (group.containsKey(id)) { display = group.get(id); break; }
            }
            if (display != null && !display.isBlank() && !display.startsWith("#"))
                return ModelMetadataPresenter.getLocalizedModelString(a, "properties.extra_animation." + id, display);
        }
        String key = "gui.yes_steve_model.texture.button." + id.replace(':', '.');
        return rip.ysm.compat.mc.LegacyFormat.hasTranslation(key) ? Component.translatable(key).getString() : id;
    }
    private void ensureAnimations() {
        Draft d = focused(); if (d == null) return;
        if (animationModel.equals(d.model)) return;
        ModelAssembly a = ClientModelManager.getModelContext(d.model).orElse(null); if (a == null) return;
        java.util.LinkedHashSet<String> choices = new java.util.LinkedHashSet<>();
        var properties = a.getModelData().getModelProperties();
        if (properties != null) {
            choices.addAll(properties.getExtraAnimation().keySet());
            properties.getExtraAnimationClassify().values().forEach(group -> choices.addAll(group.keySet()));
        }
        choices.addAll(a.getAnimationBundle().getMainAnimations().keySet());
        choices.removeIf(v -> v.startsWith("——") || v.startsWith("#"));
        animations.clear(); animations.addAll(choices); animationModel = d.model;
    }
    private void openModelPicker() {
        Draft d = focused(); if (d == null) { status = "先选择 NPC；也可在原生设置中新建"; return; }
        McClient.setScreen(Minecraft.getInstance(), new PlayerModelScreen(value -> {
            int split = value.indexOf('|'); d.model = split < 0 ? value : value.substring(0, split);
            d.texture = split < 0 ? "" : value.substring(split + 1); d.idle = ""; d.click = "";
            previewToken = ""; animationModel = ""; animations.clear(); choiceScroll = 0;
            McClient.setScreen(Minecraft.getInstance(), this); status = "模型已选，保存后生效";
        }, this));
    }
    private void openWheel() {
        Draft d = focused(); if (d == null) return;
        ModelAssembly a = preparePreview(d);
        if (a == null) { status = "先选择并加载模型"; return; }
        McClient.setScreen(Minecraft.getInstance(), new ModernAnimationRouletteScreen(d.model, a, preview, this, this::chooseAnimation));
    }
    private String triggerLabel() { return trigger == 1 ? "左键" : trigger == 2 ? "任意点击" : "右键"; }
    private String clickAnimation(String encoded) { int p = encoded.indexOf('|'); return p < 0 ? encoded : encoded.substring(p + 1); }
    private void chooseAnimation(String id) {
        if (id.equalsIgnoreCase("stop")) id = "";
        Draft d = focused(); if (d == null) return;
        if (tab == Tab.CLICK) d.click = id.isBlank() ? "" : (trigger == 1 ? "LEFT|" : trigger == 2 ? "ANY|" : "RIGHT|") + id;
        else if (tab == Tab.GROUP) { for (Draft item : drafts) if (item.selected) item.idle = id; }
        else d.idle = id;
        status = "动作：" + animationLabel(id) + "，保存后生效";
    }
    @Override public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent e, boolean twice) {
        if (super.mouseClicked(e, twice)) return true;
        int x = 6;
        for (Tab t : Tab.values()) {
            int w = (width - 24) / 4;
            if (e.y() >= 34 && e.y() < 54 && e.x() >= x && e.x() < x + w) { tab = t; choiceScroll = 0; return true; }
            x += w + 4;
        }
        Layout l = layout(); int start = l.top + 20;
        if (e.y() < start || e.y() >= l.bottom) return false;
        int row = (int) ((e.y() - start) / ROW);
        if (e.x() >= l.left && e.x() < l.npcRight) {
            int index = npcScroll + row; if (index >= drafts.size()) return false;
            focus = index; if (tab == Tab.GROUP) drafts.get(index).selected = !drafts.get(index).selected;
            String click = focused().click; trigger = click.startsWith("LEFT|") ? 1 : click.startsWith("ANY|") ? 2 : 0;
            animationModel = ""; animations.clear(); choiceScroll = 0; return true;
        }
        if (e.x() >= l.middle && e.x() < l.previewRight) {
            if (e.y() >= l.bottom - 35) {
                if (tab == Tab.MODEL) {
                    if (e.y() < l.bottom - 23) openModelPicker();
                    else {
                        Draft d = focused(); ModelAssembly a = d == null ? null : preparePreview(d);
                        if (a != null) { List<String> keys = a.getAnimationBundle().getTextures().getKeys();
                            if (!keys.isEmpty()) d.texture = keys.get(Math.floorMod(keys.indexOf(d.texture) + 1, keys.size())); }
                    }
                } else if (tab == Tab.CLICK && e.y() < l.bottom - 23) {
                    trigger = (trigger + 1) % 3;
                    Draft d = focused();
                    if (d != null && !d.click.isBlank()) chooseAnimation(clickAnimation(d.click));
                }
                else openWheel();
                return true;
            }
        }
        if (e.x() >= l.choices && e.x() < l.right) {
            Draft d = focused(); if (d == null) return false;
            int index = choiceScroll + row;
            if (tab == Tab.MODEL && index < models.size()) { d.model = models.get(index); d.texture = ""; d.idle = ""; d.click = ""; animationModel = ""; animations.clear(); }
            else if (tab != Tab.MODEL && index <= animations.size()) chooseAnimation(index == 0 ? "" : animations.get(index - 1));
            return true;
        }
        return false;
    }
    @Override public boolean mouseScrolled(double x, double y, double h, double v) {
        Layout l = layout(); if (y < l.top + 20 || y >= l.bottom) return false;
        int step = (int) Math.signum(v);
        if (x < l.npcRight) npcScroll = Math.max(0, npcScroll - step);
        else if (x >= l.choices) choiceScroll = Math.max(0, choiceScroll - step);
        return true;
    }
    @Override public boolean keyPressed(net.minecraft.client.input.KeyEvent e) {
        if (InputUtil.isKeyPressed(e, AnimationRouletteKey.KEY_ROULETTE)) { openWheel(); return true; }
        if (PlayerModelToggleKey.KEY_MAPPING.matches(e)) { openModelPicker(); return true; }
        return super.keyPressed(e);
    }
    @Nullable private Draft focused() { return focus >= 0 && focus < drafts.size() ? drafts.get(focus) : null; }
    @Override public boolean isPauseScreen() { return false; }
}
