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
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import rip.ysm.compat.mc.McClient;
import rip.ysm.gui.ModernAnimationRouletteScreen;
import rip.ysm.gui.components.buttons.FooterButton;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.elfmcys.yesstevemodel.client.gui.NpcUiKit.*;

/**
 * Admin NPC editor (YSM side). Drafts stay isolated from the local player's model and are sent
 * only by Save. Native (FancyNpcs) settings live in {@link NpcNativeSettingsScreen} and apply at once.
 *
 * <p>The wire protocol is unchanged: EDIT carries {@code model, texture, idle, click} and the click
 * action keeps its {@code RIGHT|/LEFT|/ANY|} prefix.</p>
 */
public final class NpcEditorScreen extends Screen implements ShowsModels {
    @Nullable private static NpcEditorScreen openInstance;
    private static boolean permissionChecked, permissionGranted, pendingOpen;
    private static long openRequestedAt;

    private static final int ROW = 24, TAB_Y = 23, TAB_H = 18, PANEL_TOP = 45, SEARCH_H = 14, BTN_H = 18;
    private static final Set<String> AUTO_ANIMATIONS = Set.of(
            "idle", "walk", "run", "sneak", "sneaking", "jump", "swim", "swim_stand", "climb", "climbing",
            "ladder_up", "ladder_down", "ladder_stillness", "sleep", "death", "attacked", "riptide",
            "fly", "elytra_fly");

    private enum Tab {
        MODEL("模型与材质", "模型库"), IDLE("待机动作", "模型动作"), CLICK("点击动作", "模型动作"), GROUP("批量编辑", "所选 NPC 的待机动作");
        final String label, listTitle;
        Tab(String label, String listTitle) { this.label = label; this.listTitle = listTitle; }
    }

    private static final class Draft {
        final S2CNpcEditorPacket.Entry original;
        final String name;
        String model, texture, idle, click;
        boolean selected;
        Draft(S2CNpcEditorPacket.Entry e) { original = e; name = e.name(); undo(); }
        void undo() { model = original.modelId(); texture = original.textureId(); idle = original.actionName(); click = original.clickAction(); }
        boolean dirty() {
            return !model.equals(original.modelId()) || !texture.equals(original.textureId())
                    || !idle.equals(original.actionName()) || !click.equals(original.clickAction());
        }
        String type() { return original.nativeSettings().getOrDefault("type", "PLAYER"); }
        String display() {
            String d = plain(original.nativeSettings().getOrDefault("displayName", "")).trim();
            return d.isEmpty() || d.equals(name) ? name : d + " (" + name + ")";
        }
    }

    private record Layout(int left, int npcRight, int middle, int previewRight, int choices, int right, int top, int bottom) {
        int listTop() { return top + 18 + SEARCH_H + 4; }
        int rows() { return Math.max(0, (bottom - 2 - listTop()) / ROW); }
    }

    private final List<Draft> drafts = new ArrayList<>();
    private final List<Draft> visibleNpcs = new ArrayList<>();
    private final List<String> models = new ArrayList<>(), animations = new ArrayList<>(), visibleChoices = new ArrayList<>();
    /** Item-, mod- or state-specific animations (tac:…, use_mainhand:eat, …$mod:item): only listed while searching. */
    private final List<String> conditionalAnimations = new ArrayList<>();
    private final Map<FooterButton, Tab> contextButtons = new LinkedHashMap<>();
    private final PlayerPreviewEntity preview = new PlayerPreviewEntity();
    private int focus = -1, npcScroll, choiceScroll, trigger;
    /** Scroll the NPC list to the focused NPC on the next frame (after create / copy). */
    private boolean revealFocus;
    private final NpcPageLogic.Answers answers = new NpcPageLogic.Answers();
    /** The model library or the wheel is open: answers of the server do not reach this page until it is back. */
    private boolean elsewhere;
    private Tab tab = Tab.MODEL;
    private String previewToken = "", loadingModel = "", animationModel = "", status = "";
    private String npcQuery = "", choiceQuery = "";
    private boolean filterDirty = true, confirmClose;
    private int knownWords;
    private int statusColor = SUB;
    private EditBox npcSearch, choiceSearch;
    private FooterButton btnTrigger, btnApplyModel, btnUndoOne, btnUndoAll, btnSave, btnClose;

    private NpcEditorScreen(List<S2CNpcEditorPacket.Entry> entries) {
        super(Component.literal("NPC 编辑器"));
        accept(entries);
    }

    // ------------------------------------------------------------------ session & packets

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

    @Nullable
    private static NpcNativeSettingsScreen nativeScreen(Minecraft mc) {
        return McClient.screen(mc) instanceof NpcNativeSettingsScreen n ? n : null;
    }

    public static void onPacket(S2CNpcEditorPacket packet) {
        Minecraft mc = Minecraft.getInstance();
        NpcNativeSettingsScreen nativeScreen = nativeScreen(mc);
        if (packet.isResult() && packet.getRequestId() == -1) {
            permissionChecked = true; permissionGranted = packet.isOk();
            if (!permissionGranted) {
                pendingOpen = false;
                if (openInstance != null || nativeScreen != null) { openInstance = null; McClient.setScreen(mc, null); }
            }
            return;
        }
        // The native settings page is a child of the editor; results and refreshed lists keep flowing to it.
        NpcEditorScreen editor = openInstance != null ? openInstance : nativeScreen != null ? nativeScreen.parent() : null;
        if (editor == null && pendingOpen) {
            pendingOpen = false;
            if (!packet.isResult()) McClient.setScreen(mc, new NpcEditorScreen(packet.getEntries()));
            else if (mc.player != null) mc.player.sendSystemMessage(Component.literal(packet.getMessage()));
            return;
        }
        if (editor == null) return;
        if (packet.isResult()) {
            NpcPageLogic.Answers.Shown shown = editor.answers.answer(packet.isOk(), packet.getMessage());
            editor.setStatus(shown.text(), shown.good() ? OK : ERROR);
            if (nativeScreen != null) nativeScreen.onResult(packet.isOk(), shown);
            if (packet.isOk()) requestList();
        } else {
            editor.accept(packet.getEntries());
            if (nativeScreen != null) nativeScreen.onList(editor.settingsOf(nativeScreen.npcName()), editor::has);
        }
    }

    private void accept(List<S2CNpcEditorPacket.Entry> entries) {
        boolean first = drafts.isEmpty() && status.isEmpty();
        String old = focused() == null ? "" : focused().name;
        List<Draft> previous = new ArrayList<>(drafts);
        drafts.clear();
        for (S2CNpcEditorPacket.Entry entry : entries) {
            entry.nativeSettings().forEach((k, v) -> { if (SHARED_KEYS.contains(k)) sharedSettings.put(k, v); });
        }
        for (S2CNpcEditorPacket.Entry entry : entries) {
            Draft updated = new Draft(entry);
            for (Draft existing : previous) if (existing.name.equals(entry.name())) {
                updated.selected = existing.selected;
                // A type change on the server wipes the YSM model, so an old draft would be stale.
                if (existing.dirty() && existing.type().equals(updated.type())) {
                    updated.model = existing.model; updated.texture = existing.texture;
                    updated.idle = existing.idle; updated.click = existing.click;
                }
                break;
            }
            drafts.add(updated);
        }
        String created = answers.arrived(this::has), want = created.isEmpty() ? old : created;
        if (!created.isEmpty()) {
            // A just created / copied NPC must be visible in the list it is focused in.
            npcQuery = ""; npcScroll = 0; revealFocus = true;
            if (npcSearch != null) npcSearch.setValue("");
            // The server only answers "已保存"; say what happened and which NPC is now selected.
            setStatus(answers.note() + want, OK);
        }
        focus = -1;
        for (int i = 0; i < drafts.size(); i++) if (drafts.get(i).name.equals(want)) focus = i;
        if (focus < 0 && !drafts.isEmpty()) focus = 0;
        syncTrigger();
        previewToken = ""; animationModel = ""; filterDirty = true;
        if (first) setStatus(drafts.isEmpty() ? "还没有 NPC，点击「新建 NPC」创建第一个" : "已载入 " + drafts.size() + " 个 NPC", SUB);
    }

    boolean has(String name) {
        for (Draft d : drafts) if (d.name.equals(name)) return true;
        return false;
    }

    @Nullable
    private Map<String, String> settingsOf(String name) {
        for (Draft d : drafts) if (d.name.equals(name)) return withShared(d.original.nativeSettings());
        return null;
    }

    /**
     * Option lists that are the same for every NPC. A server with many NPCs sends them only once (in the first entry) to keep
     * the list under the 1 MiB plugin-message limit; every NPC's settings page still needs them.
     */
    private static final java.util.Set<String> SHARED_KEYS = java.util.Set.of(
            "typeOptions", "glowingColorOptions", "visibilityOptions", "actionTypes", "actionTriggers", "capabilities");
    private final Map<String, String> sharedSettings = new java.util.HashMap<>();

    private Map<String, String> withShared(Map<String, String> own) {
        if (sharedSettings.isEmpty() || own.keySet().containsAll(sharedSettings.keySet())) return own;
        Map<String, String> merged = new java.util.LinkedHashMap<>(sharedSettings);
        merged.putAll(own);
        return merged;
    }

    private void setStatus(String text, int color) { status = text == null ? "" : text; statusColor = color; }

    // ------------------------------------------------------------------ widgets

    private Layout layout() {
        int left = 6, right = width - 6, gap = 4, available = right - left - 2 * gap;
        int npcW = Math.max(90, Math.min(170, available * 24 / 100));
        int choiceW = Math.max(100, Math.min(220, available * 30 / 100));
        int npcRight = left + npcW, middle = npcRight + gap;
        int choices = right - choiceW, previewRight = choices - gap;
        return new Layout(left, npcRight, middle, previewRight, choices, right, PANEL_TOP, height - 44);
    }

    @Override protected void init() {
        openInstance = this;
        if (elsewhere) {
            elsewhere = false;
            if (answers.returned()) {
                if (statusColor == INFO) setStatus("已重新读取列表；带 ● 的 NPC 还没有保存", SUB); // it still said "正在保存…"
                requestList();
            }
        }
        models.clear(); models.addAll(ClientModelManager.getKnownModelIds()); models.sort(String.CASE_INSENSITIVE_ORDER); models.addFirst("");
        filterDirty = true;
        clearWidgets(); contextButtons.clear();
        Layout l = layout();

        npcSearch = searchBox(l.left + 3, l.top + 18, l.npcRight - l.left - 6, "搜索 NPC", npcQuery, v -> { npcQuery = v; npcScroll = 0; filterDirty = true; });
        choiceSearch = searchBox(l.choices + 3, l.top + 18, l.right - l.choices - 6, "搜索", choiceQuery, v -> { choiceQuery = v; choiceScroll = 0; filterDirty = true; });

        int bx = l.middle + 4, bw = l.previewRight - l.middle - 8, half = (bw - 4) / 2;
        int rowA = l.bottom - 2 * BTN_H - 6, rowB = l.bottom - BTN_H - 3;
        String modelKey = keyName(PlayerModelToggleKey.KEY_MAPPING), wheelKey = keyName(AnimationRouletteKey.KEY_ROULETTE);
        context(Tab.MODEL, new FooterButton(bx, rowA, bw, BTN_H, Component.literal("打开模型库" + modelKey), this::openModelPicker));
        context(Tab.MODEL, new FooterButton(bx, rowB, 18, BTN_H, Component.literal("◀"), () -> cycleTexture(-1)));
        context(Tab.MODEL, new FooterButton(bx + bw - 18, rowB, 18, BTN_H, Component.literal("▶"), () -> cycleTexture(1)));
        context(Tab.IDLE, new FooterButton(bx, rowA, bw, BTN_H, Component.literal("动作轮盘" + wheelKey), this::openWheel));
        context(Tab.IDLE, new FooterButton(bx, rowB, bw, BTN_H, Component.literal("清除待机动作"), () -> chooseAnimation("")));
        btnTrigger = context(Tab.CLICK, new FooterButton(bx, rowA, bw, BTN_H, Component.literal(""), this::cycleTrigger));
        context(Tab.CLICK, new FooterButton(bx, rowB, half, BTN_H, Component.literal("动作轮盘" + wheelKey), this::openWheel));
        context(Tab.CLICK, new FooterButton(bx + bw - half, rowB, half, BTN_H, Component.literal("清除点击动作"), () -> chooseAnimation("")));
        context(Tab.GROUP, new FooterButton(bx, rowA, half, BTN_H, Component.literal("全选"), () -> selectAll(true)));
        context(Tab.GROUP, new FooterButton(bx + bw - half, rowA, half, BTN_H, Component.literal("全不选"), () -> selectAll(false)));
        btnApplyModel = context(Tab.GROUP, new FooterButton(bx, rowB, bw, BTN_H, Component.literal(""), this::applyModelToSelected));

        int y = height - 24, gap = 4, w = Math.max(44, Math.min(78, (width - 12 - 5 * gap - 8) / 6));
        addRenderableWidget(new FooterButton(6, y, w, BTN_H + 1, Component.literal("原生设置"), () -> openNative(NpcNativeSettingsScreen.CATEGORY_BASIC)));
        addRenderableWidget(new FooterButton(6 + w + gap, y, w, BTN_H + 1, Component.literal("新建 NPC"), () -> openNative(NpcNativeSettingsScreen.CATEGORY_MANAGE, true)));
        int x = width - 6 - 4 * w - 3 * gap;
        btnUndoOne = addRenderableWidget(new FooterButton(x, y, w, BTN_H + 1, Component.literal("撤销此 NPC"), this::undoFocused));
        btnUndoAll = addRenderableWidget(new FooterButton(x + (w + gap), y, w, BTN_H + 1, Component.literal("全部撤销"), this::undoAll));
        btnSave = addRenderableWidget(new FooterButton(x + 2 * (w + gap), y, w, BTN_H + 1, Component.literal("保存"), this::save));
        btnClose = addRenderableWidget(new FooterButton(x + 3 * (w + gap), y, w, BTN_H + 1, Component.literal("关闭"), this::onClose));
        syncWidgets();
    }

    private EditBox searchBox(int x, int y, int w, String hint, String value, java.util.function.Consumer<String> responder) {
        EditBox box = new EditBox(font, x, y, Math.max(20, w), SEARCH_H, Component.literal(hint));
        box.setHint(Component.literal(hint));
        box.setMaxLength(64);
        box.setValue(value);
        box.setResponder(responder);
        return addRenderableWidget(box);
    }

    private FooterButton context(Tab owner, FooterButton button) {
        contextButtons.put(button, owner);
        return addRenderableWidget(button);
    }

    private static String keyName(net.minecraft.client.KeyMapping mapping) {
        try {
            String key = mapping.getTranslatedKeyMessage().getString();
            return key.isBlank() ? "" : " [" + key + "]";
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** Visibility, labels and enabled state follow the model; cheap enough to do every frame. */
    private void syncWidgets() {
        Draft d = focused();
        int dirty = dirtyCount(), selected = selectedCount();
        contextButtons.forEach((button, owner) -> { button.visible = owner == tab; button.active = d != null; });
        if (btnTrigger != null) btnTrigger.setMessage(Component.literal("触发方式：" + triggerLabel() + "（点击切换）"));
        if (btnApplyModel != null) {
            btnApplyModel.setMessage(Component.literal("把当前模型应用到所选 (" + selected + ")"));
            btnApplyModel.active = d != null && selected > 0;
        }
        if (btnUndoOne != null) btnUndoOne.active = d != null && d.dirty();
        if (btnUndoAll != null) btnUndoAll.active = dirty > 0;
        if (btnSave != null) { btnSave.active = dirty > 0; btnSave.setMessage(Component.literal(dirty > 0 ? "保存 (" + dirty + ")" : "保存")); }
        if (btnClose != null) btnClose.setMessage(Component.literal(confirmClose ? "放弃并关闭" : "关闭"));
    }

    @Override public void removed() {
        // While the native settings page is open, onPacket reaches this editor through that page's parent().
        if (openInstance == this) openInstance = null;
        super.removed();
    }

    // ------------------------------------------------------------------ actions

    private void save() {
        int n = 0;
        for (Draft d : drafts) if (d.dirty()) {
            NetworkHandler.sendToServer(new C2SNpcEditorPacket(C2SNpcEditorPacket.NpcEditorOp.EDIT, d.name, d.model, d.texture, d.idle, d.click)); n++;
        }
        confirmClose = false;
        if (n > 0) answers.sent(n);
        setStatus(n == 0 ? "没有未保存的修改" : "正在保存 " + n + " 个 NPC…", n == 0 ? SUB : INFO);
    }

    private void undoFocused() {
        Draft d = focused(); if (d == null) return;
        d.undo(); syncTrigger(); resetPreview(); setStatus("已撤销「" + d.name + "」的未保存修改", SUB);
    }

    private void undoAll() {
        drafts.forEach(Draft::undo); syncTrigger(); resetPreview(); confirmClose = false;
        setStatus("已撤销全部未保存修改", SUB);
    }

    private void openNative(int category) {
        openNative(category, false);
    }

    private void openNative(int category, boolean create) {
        Draft d = focused();
        String npc = d == null ? "" : d.name;
        NpcNativeSettingsScreen screen = new NpcNativeSettingsScreen(this, npc,
                d == null ? withShared(Map.of()) : withShared(d.original.nativeSettings()), category,
                (key, value) -> submitNative(npc, key, value));
        McClient.setScreen(Minecraft.getInstance(), create ? screen.startCreating() : screen);
    }

    private void submitNative(String npc, String key, String value) {
        boolean creates = key.equals("create") || key.equals("copy");
        answers.sent(1);
        if (creates) answers.await(value, key.equals("copy") ? "已复制为 " : "已新建 NPC：", has(value));
        // "create" names the new NPC; every other key targets the NPC the page was opened for.
        String target = key.equals("create") || npc.isBlank() ? value : npc;
        NetworkHandler.sendToServer(C2SNpcEditorPacket.configure(target, key, value));
        setStatus("正在应用原生设置…", INFO);
    }

    private void openModelPicker() {
        Draft d = focused(); if (d == null) { setStatus("先在左侧选择一个 NPC，或点击「新建 NPC」", DIRTY); return; }
        elsewhere = true;
        McClient.setScreen(Minecraft.getInstance(), new PlayerModelScreen(value -> {
            int split = value.indexOf('|');
            setModel(d, split < 0 ? value : value.substring(0, split), split < 0 ? "" : value.substring(split + 1));
            McClient.setScreen(Minecraft.getInstance(), this);
        }, this));
    }

    private void setModel(Draft d, String model, String texture) {
        boolean hadActions = !d.idle.isBlank() || !d.click.isBlank();
        d.model = model; d.texture = texture; d.idle = ""; d.click = "";
        resetPreview(); choiceScroll = 0;
        setStatus(model.isBlank() ? "已移除 YSM 模型，保存后生效"
                : "已选择「" + label(model) + "」" + (hadActions ? "，原有动作已清除" : "") + "，保存后生效", DIRTY);
    }

    private void cycleTexture(int direction) {
        Draft d = focused(); ModelAssembly a = d == null ? null : preparePreview(d);
        if (a == null) { setStatus("先选择并加载模型", DIRTY); return; }
        List<String> keys = a.getAnimationBundle().getTextures().getKeys();
        if (keys.isEmpty()) return;
        String current = d.texture.isBlank() ? a.getAnimationBundle().getDefaultTextureName() : d.texture;
        d.texture = keys.get(Math.floorMod(keys.indexOf(current) + direction, keys.size()));
        setStatus("材质：" + d.texture + "，保存后生效", DIRTY);
    }

    private void openWheel() {
        Draft d = focused(); if (d == null) return;
        ModelAssembly a = preparePreview(d);
        if (a == null) { setStatus(d.model.isBlank() ? "先为这个 NPC 选择 YSM 模型" : "模型加载中，请稍候", DIRTY); return; }
        elsewhere = true;
        McClient.setScreen(Minecraft.getInstance(), new ModernAnimationRouletteScreen(d.model, a, preview, this, this::chooseAnimation));
    }

    private void cycleTrigger() {
        trigger = (trigger + 1) % 3;
        Draft d = focused();
        if (d != null && !d.click.isBlank()) chooseAnimation(clickAnimation(d.click));
        else setStatus("触发方式：" + triggerLabel() + "；选择动作后生效", SUB);
    }

    private void chooseAnimation(String id) {
        if (id.equalsIgnoreCase("stop")) id = "";
        Draft d = focused(); if (d == null) return;
        if (tab == Tab.CLICK) d.click = id.isBlank() ? "" : (trigger == 1 ? "LEFT|" : trigger == 2 ? "ANY|" : "RIGHT|") + id;
        else if (tab == Tab.GROUP) {
            int n = 0;
            for (Draft item : drafts) if (item.selected) { item.idle = id; n++; }
            if (n == 0) { setStatus("先在左侧勾选要批量修改的 NPC", DIRTY); return; }
            int missing = selectedMissing(id);
            setStatus("已把 " + n + " 个 NPC 的待机动作设为「" + animationLabel(id) + "」，保存后生效"
                    + (missing > 0 ? "；其中 " + missing + " 个的模型没有这个动作，会保持原地站立" : ""), missing > 0 ? ERROR : DIRTY);
            return;
        } else d.idle = id;
        setStatus((tab == Tab.CLICK ? "点击动作：" : "待机动作：") + animationLabel(id) + "，保存后生效", DIRTY);
    }

    private void selectAll(boolean value) {
        for (Draft d : visibleNpcs()) d.selected = value;
        setStatus(value ? "已选择 " + selectedCount() + " 个 NPC" : "已取消全部选择", SUB);
    }

    private void applyModelToSelected() {
        Draft source = focused(); if (source == null) return;
        int n = 0;
        for (Draft d : drafts) if (d.selected && d != source) {
            d.model = source.model; d.texture = source.texture; d.idle = ""; d.click = ""; n++;
        }
        resetPreview();
        setStatus(n == 0 ? "没有其他已选的 NPC" : "已把「" + label(source.model) + "」应用到 " + n + " 个 NPC（动作已清除），保存后生效", n == 0 ? SUB : DIRTY);
    }

    private void resetPreview() { previewToken = ""; animationModel = ""; animations.clear(); filterDirty = true; }

    private void syncTrigger() {
        Draft d = focused(); String click = d == null ? "" : d.click;
        trigger = click.startsWith("LEFT|") ? 1 : click.startsWith("ANY|") ? 2 : 0;
    }

    @Override public void onClose() {
        int dirty = dirtyCount();
        if (dirty > 0 && !confirmClose) {
            confirmClose = true;
            setStatus("还有 " + dirty + " 个 NPC 未保存。再按一次「放弃并关闭」或 Esc 将丢弃这些修改", DIRTY);
            return;
        }
        McClient.setScreen(Minecraft.getInstance(), null);
    }

    // ------------------------------------------------------------------ data helpers

    private int dirtyCount() { int n = 0; for (Draft d : drafts) if (d.dirty()) n++; return n; }
    private int selectedCount() { int n = 0; for (Draft d : drafts) if (d.selected) n++; return n; }
    @Nullable private Draft focused() { return focus >= 0 && focus < drafts.size() ? drafts.get(focus) : null; }

    private List<Draft> visibleNpcs() { refilter(); return visibleNpcs; }

    private void refilter() {
        ensureAnimations();
        if (!filterDirty && knownWords == ClientModelManager.knownWords()) return;
        filterDirty = false;
        knownWords = ClientModelManager.knownWords();
        if (!npcQuery.isBlank() || tab == Tab.MODEL && !choiceQuery.isBlank()) ClientModelManager.readMissingWords();
        String nq = npcQuery.trim().toLowerCase(Locale.ROOT), cq = choiceQuery.trim().toLowerCase(Locale.ROOT);
        visibleNpcs.clear();
        for (Draft d : drafts) {
            if (nq.isEmpty() || d.display().toLowerCase(Locale.ROOT).contains(nq) || d.model.toLowerCase(Locale.ROOT).contains(nq)
                    || label(d.model).toLowerCase(Locale.ROOT).contains(nq)) visibleNpcs.add(d);
        }
        visibleChoices.clear();
        List<String> source = tab == Tab.MODEL ? models : animations;
        if (tab != Tab.MODEL) visibleChoices.add("");
        if (tab != Tab.MODEL && !cq.isEmpty()) { source = new ArrayList<>(animations); source.addAll(conditionalAnimations); }
        for (String id : source) {
            if (tab != Tab.MODEL && id.isEmpty()) continue;
            String shown = tab == Tab.MODEL ? label(id) : animationLabel(id);
            if (cq.isEmpty() || id.toLowerCase(Locale.ROOT).contains(cq) || shown.toLowerCase(Locale.ROOT).contains(cq)) visibleChoices.add(id);
        }
    }

    @Override public List<String> shownModels() {
        Draft d = focused();
        return d == null ? List.of() : ShowsModels.of(d.model);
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
        if (id.isBlank()) return "不使用 YSM 模型";
        return ClientModelManager.getModelContext(id).map(a -> a.getDisplayName(id)).orElseGet(() -> {
            var words = ClientModelManager.wordsOf(id); // not loaded, but its name was read before
            String name = words == null ? "" : words.name(Minecraft.getInstance().getLanguageManager().getSelected());
            return name.isBlank() ? id.substring(id.lastIndexOf('/') + 1) : name;
        });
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
        Draft d = focused(); if (d == null || animationModel.equals(d.model)) return;
        ModelAssembly a = ClientModelManager.getModelContext(d.model).orElse(null);
        if (a == null) {
            if (!animations.isEmpty() || !conditionalAnimations.isEmpty()) { animations.clear(); conditionalAnimations.clear(); filterDirty = true; }
            return;
        }
        animations.clear(); conditionalAnimations.clear();
        animations.addAll(orderedAnimations(a, conditionalAnimations));
        animationModel = d.model; filterDirty = true;
    }

    /**
     * The model's wheel animations first (its extra_animation entries, then extraN), then its other plain
     * animations. State-driven ones (idle, walk, …) are dropped; item/mod/state variants go to {@code conditional}.
     */
    private static List<String> orderedAnimations(ModelAssembly a, List<String> conditional) {
        LinkedHashSet<String> wheel = new LinkedHashSet<>();
        var properties = a.getModelData().getModelProperties();
        if (properties != null) wheel.addAll(properties.getExtraAnimation().keySet());
        LinkedHashSet<String> all = new LinkedHashSet<>(wheel);
        if (properties != null) properties.getExtraAnimationClassify().values().forEach(group -> all.addAll(group.keySet()));
        all.addAll(a.getAnimationBundle().getMainAnimations().keySet());
        List<String> extras = new ArrayList<>(), plain = new ArrayList<>();
        for (String name : all) {
            if (name.isBlank() || name.startsWith("——") || name.startsWith("#") || AUTO_ANIMATIONS.contains(name) || wheel.contains(name)) continue;
            if (name.matches("extra\\d+")) extras.add(name);
            else if (name.indexOf(':') >= 0 || name.indexOf('$') >= 0) conditional.add(name);
            else plain.add(name);
        }
        extras.sort(Comparator.comparingInt(n -> Integer.parseInt(n.substring(5))));
        List<String> out = new ArrayList<>();
        for (String name : wheel) if (!name.startsWith("——") && !name.startsWith("#") && !AUTO_ANIMATIONS.contains(name)) out.add(name);
        out.addAll(extras); out.addAll(plain);
        return out;
    }

    /** How many of the selected NPCs wear a loaded model that has no animation called {@code id}. */
    private int selectedMissing(String id) {
        int missing = 0;
        for (Draft item : drafts) {
            if (!item.selected || id.isBlank() || item.model.isBlank()) continue;
            ModelAssembly a = ClientModelManager.getModelContext(item.model).orElse(null);
            if (a == null) continue;
            List<String> conditional = new ArrayList<>();
            List<String> names = orderedAnimations(a, conditional);
            if (!names.contains(id) && !conditional.contains(id) && !a.getAnimationBundle().getMainAnimations().containsKey(id)) missing++;
        }
        return missing;
    }

    private String triggerLabel() { return trigger == 1 ? "左键" : trigger == 2 ? "任意点击" : "右键"; }
    private static String clickAnimation(String encoded) { int p = encoded.indexOf('|'); return p < 0 ? encoded : encoded.substring(p + 1); }
    private static String clickTrigger(String encoded) {
        return encoded.startsWith("LEFT|") ? "左键" : encoded.startsWith("ANY|") ? "任意点击" : "右键";
    }

    // ------------------------------------------------------------------ rendering

    @Override public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float partial) {
        refilter();
        syncWidgets();
        Layout l = layout();
        g.fill(0, 0, width, height, BACKDROP);
        renderHeader(g, mx, my);
        renderNpcList(g, l, mx, my);
        renderPreview(g, l, partial);
        renderChoices(g, l, mx, my);
        super.extractRenderState(g, mx, my, partial);
        status(g, font, status, 8, height - 38, width - 16, statusColor, mx, my);
    }

    private void renderHeader(GuiGraphicsExtractor g, int mx, int my) {
        g.fill(0, 0, width, 19, HEADER);
        g.fill(0, 19, width, 20, 0x30FFFFFF);
        text(g, font, title.getString(), 8, 6, 120, TEXT);
        int dirty = dirtyCount();
        String summary = drafts.size() + " 个 NPC" + (dirty > 0 ? " · " + dirty + " 项未保存" : "");
        textRight(g, font, summary, width - 8, 6, width / 2, dirty > 0 ? DIRTY : SUB);
        int x = 6;
        for (Tab t : Tab.values()) {
            int w = font.width(t.label) + 20;
            boolean hover = inside(mx, my, x, TAB_Y, w, TAB_H);
            g.fill(x, TAB_Y, x + w, TAB_Y + TAB_H, tab == t ? 0xC0202020 : hover ? 0x900B0B0B : PANEL);
            if (tab == t) g.fill(x, TAB_Y + TAB_H - 1, x + w, TAB_Y + TAB_H, ACCENT);
            g.text(font, t.label, x + 10, TAB_Y + 5, tab == t ? TEXT : SUB, false);
            x += w + 2;
        }
    }

    private void renderNpcList(GuiGraphicsExtractor g, Layout l, int mx, int my) {
        List<Draft> list = visibleNpcs();
        String note = tab == Tab.GROUP ? "已选 " + selectedCount() : list.size() == drafts.size() ? String.valueOf(drafts.size()) : list.size() + "/" + drafts.size();
        panel(g, font, l.left, l.top, l.npcRight, l.bottom, "NPC", note);
        int top = l.listTop(), rows = l.rows();
        if (revealFocus) {
            revealFocus = false;
            int at = list.indexOf(focused());
            if (at >= 0 && (at < npcScroll || at >= npcScroll + rows)) npcScroll = at - rows / 2;
        }
        npcScroll = Math.max(0, Math.min(npcScroll, Math.max(0, list.size() - rows)));
        if (list.isEmpty()) {
            text(g, font, drafts.isEmpty() ? "暂无 NPC" : "没有匹配的 NPC", l.left + 6, top + 4, l.npcRight - l.left - 12, MUTED);
        }
        Draft focused = focused();
        for (int row = 0; row < rows && npcScroll + row < list.size(); row++) {
            Draft d = list.get(npcScroll + row);
            int y = top + row * ROW, x = l.left + 2, right = l.npcRight - 4;
            boolean hover = inside(mx, my, x, y, right - x, ROW - 1);
            if (d == focused) { g.fill(x, y, right, y + ROW - 1, ROW_SELECTED); g.fill(x, y, x + 2, y + ROW - 1, ACCENT); }
            else if (hover) g.fill(x, y, right, y + ROW - 1, ROW_HOVER);
            int tx = x + 5;
            if (tab == Tab.GROUP) {
                g.outline(tx, y + 7, 9, 9, d.selected ? ACCENT : SUB);
                if (d.selected) g.fill(tx + 2, y + 9, tx + 7, y + 14, ACCENT);
                tx += 13;
            }
            int dotW = d.dirty() ? 8 : 0;
            text(g, font, d.display(), tx, y + 3, right - tx - 3 - dotW, d.dirty() ? DIRTY : TEXT);
            if (dotW > 0) g.text(font, "●", right - 8, y + 3, DIRTY, false);
            String sub = d.type().equals("PLAYER") ? label(d.model) : d.type();
            text(g, font, sub, tx, y + 13, right - tx - 3, d.model.isBlank() ? MUTED : SUB);
        }
        scrollbar(g, l.npcRight - 3, top, top + rows * ROW, list.size(), rows, npcScroll);
    }

    private void renderPreview(GuiGraphicsExtractor g, Layout l, float partial) {
        Draft d = focused();
        panel(g, font, l.middle, l.top, l.previewRight, l.bottom, "预览", d != null && d.dirty() ? "未保存" : "");
        int x = l.middle + 6, w = l.previewRight - x - 6, y = l.top + 21;
        if (d == null) {
            text(g, font, "左侧选择一个 NPC", x, y, w, SUB);
            text(g, font, "或点击下方「新建 NPC」", x, y + 12, w, MUTED);
            return;
        }
        text(g, font, d.display(), x, y, w, TEXT);
        String detail = switch (tab) {
            case MODEL -> label(d.model);
            case IDLE -> "待机动作：" + animationLabel(d.idle);
            case CLICK -> d.click.isBlank() ? "点击动作：无" : clickTrigger(d.click) + " → " + animationLabel(clickAnimation(d.click));
            case GROUP -> "已选 " + selectedCount() + " 个 · 右侧选待机动作";
        };
        text(g, font, detail, x, y + 11, w, d.model.isBlank() && tab == Tab.MODEL ? MUTED : OK);

        int top = y + 25, bottom = l.bottom - 2 * BTN_H - (tab == Tab.MODEL ? 12 : 10);
        ModelAssembly a = preparePreview(d);
        if (!d.type().equals("PLAYER")) {
            centered(g, "实体类型为 " + d.type(), (top + bottom) / 2 - 10, l, SUB);
            centered(g, "YSM 模型只对 PLAYER 类型生效", (top + bottom) / 2 + 2, l, MUTED);
        } else if (a != null && bottom - top > 12) {
            int scale = Math.max(4, Math.min((bottom - top) * 45 / 100, w * 45 / 100));
            ModelPreviewRenderer.submitLivingEntityPreview(g, x - 2, top, l.previewRight - 3, bottom, scale, partial, preview, true, true);
        } else if (d.model.isBlank()) {
            centered(g, "还没有设置 YSM 模型", (top + bottom) / 2 - 10, l, SUB);
            centered(g, "打开模型库，或在右侧列表中选择", (top + bottom) / 2 + 2, l, MUTED);
        } else {
            centered(g, "模型加载中…", (top + bottom) / 2 - 4, l, SUB);
        }
        if (tab == Tab.MODEL) {
            String texture = d.texture.isBlank() ? "默认材质" : d.texture;
            int ty = l.bottom - BTN_H - 3 + 5;
            String fitted = fit(font, texture, w - 48);
            g.text(font, fitted, l.middle + (l.previewRight - l.middle - font.width(fitted)) / 2, ty, d.model.isBlank() ? MUTED : TEXT, false);
        }
    }

    private void centered(GuiGraphicsExtractor g, String value, int y, Layout l, int color) {
        String v = fit(font, value, l.previewRight - l.middle - 12);
        g.text(font, v, l.middle + (l.previewRight - l.middle - font.width(v)) / 2, y, color, false);
    }

    private void renderChoices(GuiGraphicsExtractor g, Layout l, int mx, int my) {
        Draft d = focused();
        panel(g, font, l.choices, l.top, l.right, l.bottom, tab.listTitle, String.valueOf(Math.max(0, visibleChoices.size() - (tab == Tab.MODEL ? 0 : 1))));
        int top = l.listTop(), rows = l.rows();
        choiceScroll = Math.max(0, Math.min(choiceScroll, Math.max(0, visibleChoices.size() - rows)));
        if (tab != Tab.MODEL && (d == null || d.model.isBlank())) {
            text(g, font, "先为 NPC 选择 YSM 模型", l.choices + 6, top + 4, l.right - l.choices - 12, MUTED);
            return;
        }
        String current = d == null ? null : switch (tab) {
            case MODEL -> d.model;
            case IDLE, GROUP -> d.idle;
            case CLICK -> clickAnimation(d.click);
        };
        for (int row = 0; row < rows && choiceScroll + row < visibleChoices.size(); row++) {
            String id = visibleChoices.get(choiceScroll + row);
            int y = top + row * ROW, x = l.choices + 2, right = l.right - 4;
            boolean selected = id.equals(current), hover = inside(mx, my, x, y, right - x, ROW - 1);
            if (selected) { g.fill(x, y, right, y + ROW - 1, ROW_SELECTED); g.fill(x, y, x + 2, y + ROW - 1, ACCENT); }
            else if (hover) g.fill(x, y, right, y + ROW - 1, ROW_HOVER);
            String title = tab == Tab.MODEL ? label(id) : id.isEmpty() ? "无动作" : animationLabel(id);
            int markW = selected ? 10 : 0;
            text(g, font, title, x + 5, y + 3, right - x - 8 - markW, id.isEmpty() ? SUB : TEXT);
            if (selected) g.text(font, "✓", right - 9, y + 3, OK, false);
            text(g, font, id.isEmpty() ? (tab == Tab.MODEL ? "使用原生皮肤" : "清除") : id, x + 5, y + 13, right - x - 8, MUTED);
        }
        scrollbar(g, l.right - 3, top, top + rows * ROW, visibleChoices.size(), rows, choiceScroll);
    }

    // ------------------------------------------------------------------ input

    @Override public boolean mouseClicked(MouseButtonEvent e, boolean twice) {
        if (btnClose == null || !btnClose.isMouseOver(e.x(), e.y())) confirmClose = false;
        if (super.mouseClicked(e, twice)) return true;
        if (getFocused() instanceof EditBox) setFocused(null);
        int x = 6;
        for (Tab t : Tab.values()) {
            int w = font.width(t.label) + 20;
            if (inside(e.x(), e.y(), x, TAB_Y, w, TAB_H)) { selectTab(t); return true; }
            x += w + 2;
        }
        Layout l = layout();
        int top = l.listTop();
        if (e.y() < top || e.y() >= top + l.rows() * ROW) return false;
        int row = (int) ((e.y() - top) / ROW);
        if (e.x() >= l.left && e.x() < l.npcRight) {
            List<Draft> list = visibleNpcs();
            int index = npcScroll + row; if (index >= list.size()) return false;
            Draft d = list.get(index);
            focus = drafts.indexOf(d);
            if (tab == Tab.GROUP) d.selected = !d.selected;
            syncTrigger(); animationModel = ""; animations.clear(); choiceScroll = 0; filterDirty = true;
            return true;
        }
        if (e.x() >= l.choices && e.x() < l.right) {
            Draft d = focused(); if (d == null) return false;
            int index = choiceScroll + row; if (index >= visibleChoices.size()) return false;
            String id = visibleChoices.get(index);
            if (tab == Tab.MODEL) setModel(d, id, "");
            else if (!d.model.isBlank()) chooseAnimation(id);
            return true;
        }
        return false;
    }

    private void selectTab(Tab t) {
        if (tab == t) return;
        tab = t; choiceScroll = 0; choiceQuery = ""; filterDirty = true;
        if (choiceSearch != null) choiceSearch.setValue("");
    }

    @Override public boolean mouseScrolled(double x, double y, double h, double v) {
        Layout l = layout(); if (y < l.listTop() || y >= l.bottom) return false;
        int step = (int) Math.signum(v);
        if (x < l.npcRight) npcScroll = Math.max(0, npcScroll - step);
        else if (x >= l.choices) choiceScroll = Math.max(0, choiceScroll - step);
        return true;
    }

    @Override public boolean keyPressed(KeyEvent e) {
        boolean typing = getFocused() instanceof EditBox box && box.isFocused();
        if (typing) {
            if (e.isEscape()) { setFocused(null); return true; }
            return super.keyPressed(e);
        }
        if (InputUtil.isKeyPressed(e, AnimationRouletteKey.KEY_ROULETTE)) { openWheel(); return true; }
        if (PlayerModelToggleKey.KEY_MAPPING.matches(e)) { openModelPicker(); return true; }
        if (!e.isEscape()) confirmClose = false;
        return super.keyPressed(e);
    }

    @Override public boolean isPauseScreen() { return false; }
}
