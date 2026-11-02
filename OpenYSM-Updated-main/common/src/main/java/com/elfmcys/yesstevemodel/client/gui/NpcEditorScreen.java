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
            case ACTION -> renderNpcList(g, left, listTop, right, visibleRows, mouseX, mouseY, false);
            case GROUP -> renderNpcList(g, left, listTop, right, visibleRows, mouseX, mouseY, false);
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
        return tab == Tab.MODEL ? Math.max(drafts.size(), modelIds.size()) : drafts.size();
    }

    /**
     * 模型页签左列是 NPC、右列是模型库。用一列混合绘制比再开一个面板区域简单，也让滚动只有一个偏移量。
     */
    private void renderNpcList(GuiGraphicsExtractor g, int left, int listTop, int right,
                               int visibleRows, int mouseX, int mouseY, boolean withModels) {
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
            if (withModels) {
                int modelIndex = scroll + row;
                if (modelIndex < modelIds.size()) {
                    boolean hovered = mouseY >= y && mouseY < y + ROW_HEIGHT && mouseX >= split;
                    int bg = hovered ? 0xFF333333 : 0x00000000;
                    if (bg != 0) {
                        g.fill(split, y, right, y + ROW_HEIGHT, bg);
                    }
                    String id = modelIds.get(modelIndex);
                    Draft focused = focused();
                    boolean inUse = focused != null && id.equals(focused.modelId);
                    g.text(this.font, Component.literal(id), split + 8, y + 6,
                            inUse ? 0xFF88CC88 : 0xFFCCCCCC, false);
                }
            }
        }
        g.fill(split, listTop, split + 1, listTop + visibleRows * ROW_HEIGHT, 0xFF555555);
    }

    @Nullable
    private Draft focused() {
        return focusedIndex >= 0 && focusedIndex < drafts.size() ? drafts.get(focusedIndex) : null;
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
        if (tab == Tab.MODEL && index < modelIds.size()) {
            Draft target = focused();
            if (target == null) {
                status = "先在左侧选中一个 NPC";
                statusColor = 0xFFDD8888;
                return true;
            }
            target.modelId = modelIds.get(index);
            status = "已选择 " + target.modelId + "（按保存生效）";
            statusColor = 0xFFEEEE88;
            return true;
        }
        return false;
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

    /** 动作页签里，键盘上/下切换 NPC，回车把当前模型的第一个动作套上去。 */
    @Override
    public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
        if (event.key() == 257 || event.key() == 335) { // Enter / numpad enter
            Draft target = focused();
            if (target != null && tab == Tab.ACTION) {
                status = "动作名请通过 /ysm npc action 设定（模型自带动作列表随时间变化）";
                statusColor = 0xFFAAAAAA;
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
