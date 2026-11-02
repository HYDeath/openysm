package com.elfmcys.yesstevemodel.client.gui;

import com.elfmcys.yesstevemodel.client.ClientModelManager;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.network.message.C2SNpcEditorPacket;
import com.elfmcys.yesstevemodel.network.message.S2CNpcEditorPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import rip.ysm.compat.mc.McClient;
import rip.ysm.gui.components.buttons.FooterButton;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 管理员 NPC 编辑器。只在 YSM MOD 内可用，数据经代理转发给后端的伴生插件，由它写进 FancyNpcs。
 *
 * <p>三个页签：模型（把服务器模型库里的一条模型挂到 NPC 上）、动作（该 NPC 常驻播的动作）、
 * 群组（多选若干 NPC 一次性套用同一个模型/动作）。</p>
 *
 * <p>界面持有一份草稿：改动先落在本地，按「保存」才发出去，按「取消」直接丢弃。这样管理员在
 * 模型库里来回翻不会把每一个没选中的 NPC 都改一遍。</p>
 */
public class NpcEditorScreen extends Screen {

    /** 当前打开着的编辑器。服务器回来的列表/结果都直接交给它。 */
    @Nullable
    private static NpcEditorScreen openInstance;

    private static final int ROW_HEIGHT = 20;
    private static final int PANEL_MARGIN = 30;

    private enum Tab {
        MODEL("模型"), ACTION("动作"), GROUP("群组");

        private final String label;

        Tab(String label) {
            this.label = label;
        }
    }

    /** 一个 NPC 的编辑草稿。{@code original*} 用来判断是否真的改过。 */
    private static final class Draft {
        final String name;
        final String originalModelId;
        final String originalTextureId;
        final String originalAction;
        String modelId;
        String textureId;
        String action;
        boolean selected;

        Draft(S2CNpcEditorPacket.Entry entry) {
            this.name = entry.name();
            this.originalModelId = entry.modelId() == null ? "" : entry.modelId();
            this.originalTextureId = entry.textureId() == null ? "" : entry.textureId();
            this.originalAction = entry.actionName() == null ? "" : entry.actionName();
            this.modelId = this.originalModelId;
            this.textureId = this.originalTextureId;
            this.action = this.originalAction;
        }

        boolean isDirty() {
            return !equal(modelId, originalModelId) || !equal(textureId, originalTextureId)
                    || !equal(action, originalAction);
        }

        void revert() {
            this.modelId = originalModelId;
            this.textureId = originalTextureId;
            this.action = originalAction;
        }

        private static boolean equal(String a, String b) {
            return (a == null ? "" : a).equals(b == null ? "" : b);
        }
    }

    private final List<Draft> drafts = new ArrayList<>();
    /** 模型库快照，进界面时取一次；模型加载是异步的，翻页时不再反复重排。 */
    private final List<String> modelIds = new ArrayList<>();
    /**
     * 当前聚焦 NPC 所用模型自带动画名。切 NPC 或切模型时重算——动画名属于模型包，NPC 自己没有列表。
     */
    private final List<String> animationIds = new ArrayList<>();
    /** 上一次据此计算动画列表的模型 id，避免每帧重算。 */
    private String animationSourceModel = "\u0000";

    private Tab tab = Tab.MODEL;
    private int scroll;
    private int focusedIndex = -1;
    private String status = "";
    private int statusColor = 0xFFAAAAAA;
    private boolean awaitingList;

    public NpcEditorScreen() {
        super(Component.literal("NPC 编辑器"));
    }

    @Override
    protected void init() {
        openInstance = this;
        this.modelIds.clear();
        this.modelIds.addAll(sortedModelIds());
        this.awaitingList = true;
        requestList();
        rebuildFooter();
    }

    @Override
    public void removed() {
        if (openInstance == this) {
            openInstance = null;
        }
        super.removed();
    }

    private void requestList() {
        NetworkHandler.sendToServer(new C2SNpcEditorPacket(C2SNpcEditorPacket.NpcEditorOp.REQUEST_LIST,
                "", "", "", ""));
    }

    private List<String> sortedModelIds() {
        List<String> ids = new ArrayList<>(ClientModelManager.getKnownModelIds());
        ids.sort(String.CASE_INSENSITIVE_ORDER);
        return ids;
    }

    private void rebuildFooter() {
        clearWidgets();
        int y = this.height - 32;
        addRenderableWidget(new FooterButton(this.width / 2 - 110, y, 70, 20,
                Component.literal("保存"), this::save));
        addRenderableWidget(new FooterButton(this.width / 2 - 35, y, 70, 20,
                Component.literal("撤销"), this::undo));
        addRenderableWidget(new FooterButton(this.width / 2 + 40, y, 70, 20,
                Component.literal("关闭"), this::close));
    }

    private void close() {
        McClient.setScreen(Minecraft.getInstance(), null);
    }

    private void undo() {
        for (Draft draft : drafts) {
            draft.revert();
        }
        status = "已撤销全部未保存改动";
        statusColor = 0xFFAAAAAA;
    }

    private void save() {
        int sent = 0;
        for (Draft draft : drafts) {
            if (!draft.isDirty()) {
                continue;
            }
            NetworkHandler.sendToServer(new C2SNpcEditorPacket(C2SNpcEditorPacket.NpcEditorOp.EDIT,
                    draft.name, draft.modelId, draft.textureId, draft.action));
            sent++;
        }
        if (sent == 0) {
            status = "没有需要保存的改动";
            statusColor = 0xFFAAAAAA;
            return;
        }
        status = "已提交 " + sent + " 项改动，等待服务端确认…";
        statusColor = 0xFFEEEE88;
    }

    /** 服务器回来的列表或结果。由 {@code S2CNpcEditorPacket} 在客户端线程调用。 */
    public static void onPacket(S2CNpcEditorPacket packet) {
        NpcEditorScreen screen = openInstance;
        if (screen == null) {
            return;
        }
        if (packet.isResult()) {
            screen.status = packet.isOk() ? ("已保存: " + packet.getMessage())
                    : ("失败: " + packet.getMessage());
            screen.statusColor = packet.isOk() ? 0xFF88DD88 : 0xFFDD8888;
            // 保存成功后重新拉一次，让草稿和真实状态对齐。
            if (packet.isOk()) {
                screen.requestList();
            }
            return;
        }
        screen.awaitingList = false;
        String keepName = screen.focusedIndex >= 0 && screen.focusedIndex < screen.drafts.size()
                ? screen.drafts.get(screen.focusedIndex).name : null;
        screen.drafts.clear();
        for (S2CNpcEditorPacket.Entry entry : packet.getEntries()) {
            screen.drafts.add(new Draft(entry));
        }
        screen.focusedIndex = -1;
        if (keepName != null) {
            for (int i = 0; i < screen.drafts.size(); i++) {
                if (keepName.equals(screen.drafts.get(i).name)) {
                    screen.focusedIndex = i;
                    break;
                }
            }
        }
        screen.status = "已载入 " + screen.drafts.size() + " 个 NPC";
        screen.statusColor = 0xFFAAAAAA;
    }

    // =====================================================================================
    // 绘制
    // =====================================================================================

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, this.width, this.height, 0xC0000000);

        int left = PANEL_MARGIN;
        int right = this.width - PANEL_MARGIN;
        int top = PANEL_MARGIN;

        g.text(this.font, this.title, left, top, 0xFFFFFFFF, false);

        // 页签
        int tabX = left;
        for (Tab candidate : Tab.values()) {
            boolean active = candidate == tab;
            int w = this.font.width(candidate.label) + 16;
            g.fill(tabX, top + 14, tabX + w, top + 34, active ? 0xFF2A5A8A : 0xFF1A1A1A);
            g.text(this.font, Component.literal(candidate.label), tabX + 8, top + 20,
                    active ? 0xFFFFFFFF : 0xFFAAAAAA, false);
            tabX += w + 4;
        }

        int listTop = top + 40;
        int listBottom = this.height - 46;
        g.fill(left, listTop, right, listBottom, 0x80000000);

        int visibleRows = Math.max(1, (listBottom - listTop) / ROW_HEIGHT);
        int maxScroll = Math.max(0, rowCount() - visibleRows);
        if (scroll > maxScroll) {
            scroll = maxScroll;
        }

        if (awaitingList && drafts.isEmpty()) {
            g.text(this.font, Component.literal("正在向服务端索取 NPC 列表…"), left + 8, listTop + 8,
                    0xFFAAAAAA, false);
        }

        switch (tab) {
            case MODEL -> renderNpcList(g, left, listTop, right, visibleRows, mouseX, mouseY, true);
            case ACTION -> {
                ensureAnimationList();
                renderNpcList(g, left, listTop, right, visibleRows, mouseX, mouseY, false);
            }
            case GROUP -> {
                ensureAnimationList();
                renderNpcList(g, left, listTop, right, visibleRows, mouseX, mouseY, false);
            }
        }

        // 动作页签的右侧栏放的是动画名，提示放在列表下方，避免和 NPC 行抢位。
        if (tab == Tab.ACTION) {
            String hint;
            if (focused() == null) {
                hint = "左侧选中一个 NPC，右侧会列出它所用模型自带的动画";
            } else if (focused().modelId.isBlank()) {
                hint = "该 NPC 还没有 YSM 模型；先到「模型」页签选一个";
            } else if (focusedModelPending()) {
                hint = "模型 " + focused().modelId + " 仍在加载，动画列表稍后出现";
            } else if (animationIds.isEmpty()) {
                hint = "模型 " + focused().modelId + " 没有可用的动画";
            } else {
                hint = "右侧 " + animationIds.size() + " 个动画，点击即设为该 NPC 的常驻动作";
            }
            g.text(this.font, Component.literal(hint), left + 8, listBottom - 12, 0xFFAAAAAA, false);
        }

        // 底部当前选中项的详情
        int dy = listBottom + 2;
        Draft focused = focused();
        if (focused != null) {
            String line = "选中: " + focused.name
                    + "  模型 " + (focused.modelId.isBlank() ? "(无)" : focused.modelId)
                    + "  材质 " + (focused.textureId.isBlank() ? "(默认)" : focused.textureId)
                    + "  动作 " + (focused.action.isBlank() ? "(无)" : focused.action);
            g.text(this.font, Component.literal(line), left, dy, 0xFFDDDDDD, false);
        }
        if (!status.isEmpty()) {
            g.text(this.font, Component.literal(status), left, dy + 11, statusColor, false);
        }

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    private int rowCount() {
        return Math.max(drafts.size(), rightColumnSize());
    }

    /** 右侧栏条目数。模型页签是模型库，动作与群组页签是动画名（另加一行「清除动作」）。 */
    private int rightColumnSize() {
        return switch (tab) {
            case MODEL -> modelIds.size();
            case ACTION, GROUP -> animationIds.size() + (animationIds.isEmpty() ? 0 : 1);
        };
    }

    /** 右侧栏第 {@code index} 行的文字；越界返回 null。 */
    @Nullable
    private String rightColumnLabel(int index) {
        if (tab == Tab.MODEL) {
            return index < modelIds.size() ? modelIds.get(index) : null;
        }
        if (animationIds.isEmpty() || index >= animationIds.size() + 1) {
            return null;
        }
        // 第 0 行固定是「清除」，这样管理员永远有办法把动作去掉，而不是只能换成别的。
        return index == 0 ? "（清除动作）" : animationIds.get(index - 1);
    }

    /**
     * 左右两栏共用一个滚动偏移。用一列混合绘制比再开一个面板区域简单，也让滚动只有一个状态。
     */
    private void renderNpcList(GuiGraphicsExtractor g, int left, int listTop, int right,
                               int visibleRows, int mouseX, int mouseY, boolean unusedLegacyFlag) {
        int split = left + (right - left) * 55 / 100;
        for (int row = 0; row < visibleRows; row++) {
            int index = scroll + row;
            int y = listTop + row * ROW_HEIGHT;
            if (index < drafts.size()) {
                Draft draft = drafts.get(index);
                boolean hovered = mouseY >= y && mouseY < y + ROW_HEIGHT && mouseX < split;
                int bg = index == focusedIndex ? 0xFF2A5A8A : (hovered ? 0xFF333333 : 0x00000000);
                if (bg != 0) {
                    g.fill(left, y, split, y + ROW_HEIGHT, bg);
                }
                if (tab == Tab.GROUP && draft.selected) {
                    g.fill(left, y, left + 3, y + ROW_HEIGHT, 0xFF88CC88);
                }
                int color = draft.isDirty() ? 0xFFEEEE88 : 0xFFDDDDDD;
                g.text(this.font, Component.literal(draft.name), left + 8, y + 6, color, false);
            }
            String label = rightColumnLabel(index);
            if (label != null) {
                boolean hovered = mouseY >= y && mouseY < y + ROW_HEIGHT && mouseX >= split;
                int bg = hovered ? 0xFF333333 : 0x00000000;
                if (bg != 0) {
                    g.fill(split, y, right, y + ROW_HEIGHT, bg);
                }
                Draft focused = focused();
                boolean inUse;
                if (tab == Tab.MODEL) {
                    inUse = focused != null && label.equals(focused.modelId);
                } else if (index == 0) {
                    inUse = focused != null && focused.action.isBlank();
                } else {
                    inUse = focused != null && label.equals(focused.action);
                }
                g.text(this.font, Component.literal(label), split + 8, y + 6,
                        inUse ? 0xFF88CC88 : 0xFFCCCCCC, false);
            }
        }
        g.fill(split, listTop, split + 1, listTop + visibleRows * ROW_HEIGHT, 0xFF555555);
    }

    @Nullable
    private Draft focused() {
        return focusedIndex >= 0 && focusedIndex < drafts.size() ? drafts.get(focusedIndex) : null;
    }

    /**
     * 右侧栏在「动作」页签下显示的是该 NPC 所挂模型自带的动画名。动画列表来自模型包
     * （{@code PlayerModelBundle.getMainAnimations()}），所以必须先有模型才能列。
     *
     * <p>模型可能是异步加载的：{@code getModelContext} 在没有装配时返回空。这种情况下返回空列表，
     * 由 {@link #ensureAnimationList()} 在后续帧重试，而不是把「模型没加载」误报成「这个模型没有动画」。</p>
     */
    private void ensureAnimationList() {
        Draft target = focused();
        String source = target == null ? "" : target.modelId;
        if (source.equals(this.animationSourceModel)) {
            return;
        }
        this.animationSourceModel = source;
        this.animationIds.clear();
        if (source.isBlank()) {
            return;
        }
        ClientModelManager.getModelContext(source).ifPresent(assembly -> {
            var animations = assembly.getAnimationBundle().getMainAnimations();
            if (animations == null) {
                return;
            }
            for (String name : animations.keySet()) {
                if (name != null && !name.isBlank()) {
                    animationIds.add(name);
                }
            }
            animationIds.sort(String.CASE_INSENSITIVE_ORDER);
        });
    }

    /** 该模型是否还等着加载；用于给管理员一条「正在加载」而不是「没有动画」的提示。 */
    private boolean focusedModelPending() {
        Draft target = focused();
        return target != null && !target.modelId.isBlank()
                && ClientModelManager.getModelContext(target.modelId).isEmpty();
    }

    // =====================================================================================
    // 输入
    // =====================================================================================

    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) {
            return true;
        }
        int left = PANEL_MARGIN;
        int right = this.width - PANEL_MARGIN;
        int top = PANEL_MARGIN;
        int listTop = top + 40;
        int listBottom = this.height - 46;

        // 页签
        int tabX = left;
        for (Tab candidate : Tab.values()) {
            int w = this.font.width(candidate.label) + 16;
            if (event.y() >= top + 14 && event.y() < top + 34 && event.x() >= tabX && event.x() < tabX + w) {
                tab = candidate;
                scroll = 0;
                return true;
            }
            tabX += w + 4;
        }

        if (event.y() < listTop || event.y() >= listBottom) {
            return false;
        }
        int row = (int) ((event.y() - listTop) / ROW_HEIGHT);
        int index = scroll + row;
        int split = left + (right - left) * 55 / 100;

        if (event.x() < split) {
            if (index >= drafts.size()) {
                return false;
            }
            if (tab == Tab.GROUP) {
                // 群组页签里点 NPC 是勾选，不是聚焦：多选后一次性套用。
                Draft draft = drafts.get(index);
                draft.selected = !draft.selected;
                focusedIndex = index;
            } else {
                focusedIndex = index;
            }
            return true;
        }

        // 右侧栏：模型页签是模型库，动作/群组页签是动画名（第 0 行是「清除动作」）。
        Draft target = focused();
        if (target == null) {
            status = "先在左侧选中一个 NPC";
            statusColor = 0xFFDD8888;
            return true;
        }
        if (tab == Tab.MODEL) {
            if (index >= modelIds.size()) {
                return false;
            }
            target.modelId = modelIds.get(index);
            // 换了模型，之前的动作名多半已经不存在；清掉，避免保存一个模型里没有的动画。
            target.action = "";
            animationSourceModel = "\u0000";
            status = "已选择 " + target.modelId + "（按保存生效）";
            statusColor = 0xFFEEEE88;
            return true;
        }
        String label = rightColumnLabel(index);
        if (label == null) {
            return false;
        }
        String newAction = index == 0 ? "" : label;
        if (tab == Tab.GROUP) {
            // 群组：套用到所有勾选的 NPC，一次点完整个舞蹈队。
            int applied = 0;
            for (Draft draft : drafts) {
                if (!draft.selected) {
                    continue;
                }
                draft.action = newAction;
                draft.modelId = target.modelId;
                draft.textureId = target.textureId;
                applied++;
            }
            if (applied == 0) {
                status = "先在左侧勾选要一起动作的 NPC（可多选）";
                statusColor = 0xFFDD8888;
            } else {
                status = "已对 " + applied + " 个 NPC 套用"
                        + (newAction.isEmpty() ? "「清除动作」" : "动作 " + newAction) + "（按保存生效）";
                statusColor = 0xFFEEEE88;
            }
            return true;
        }
        target.action = newAction;
        status = newAction.isEmpty()
                ? "已清除该 NPC 的动作（按保存生效）"
                : "已选择动作 " + newAction + "（按保存生效）";
        statusColor = 0xFFEEEE88;
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        int listTop = PANEL_MARGIN + 40;
        int listBottom = this.height - 46;
        int visibleRows = Math.max(1, (listBottom - listTop) / ROW_HEIGHT);
        int maxScroll = Math.max(0, rowCount() - visibleRows);
        scroll = Math.max(0, Math.min(maxScroll, scroll - (int) Math.signum(vertical)));
        return true;
    }

    /**
     * Enter / 小键盘 Enter：在动作与群组页签里，把右侧当前高亮之外最常用的操作交给键盘——
     * 对已勾选的 NPC 应用「清除动作」。鼠标仍是主要入口，这里只是给批量操作留一个快捷键。
     */
    @Override
    public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
        if (event.key() == 257 || event.key() == 335) { // Enter / numpad enter
            if (tab == Tab.ACTION || tab == Tab.GROUP) {
                Draft target = focused();
                if (target == null) {
                    status = "先在左侧选中一个 NPC";
                    statusColor = 0xFFDD8888;
                    return true;
                }
                target.action = "";
                status = "已清除该 NPC 的动作（按保存生效）";
                statusColor = 0xFFEEEE88;
            }
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /** 供命令层判断用：编辑器只在装有 YSM 的客户端才有意义。 */
    public static String describe() {
        return String.format(Locale.ROOT, "NpcEditorScreen(open=%s)", openInstance != null);
    }
}
