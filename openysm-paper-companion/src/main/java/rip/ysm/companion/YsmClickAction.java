package rip.ysm.companion;

import de.oliver.fancynpcs.api.Npc;
import de.oliver.fancynpcs.api.actions.NpcAction;
import de.oliver.fancynpcs.api.actions.executor.ActionExecutionContext;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * FancyNpcs 的原生动作 {@code ysm_action_once}：玩家点击 NPC 时，让这个 NPC 播一次指定动作。
 *
 * <p>之所以做成 FancyNpcs 的 {@code NpcAction} 而不是自己监听交互事件：触发时机（左键/右键/
 * ANY_CLICK 的先后）、交互冷却、以及「动作序列里排第几」这些都由 FancyNpcs 已经实现好了，
 * 管理员也能直接用现成的 {@code /npc action} 命令绑定。</p>
 *
 * <p>编译期直接依赖 {@code fn-v2-api}：这个类要继承 {@code NpcAction}，反射造不出来。
 * jar 里不带 FancyNpcs 的类，服务端没装时本类根本不会被加载——{@link NpcBridge} 只有在确认
 * FancyNpcs 存在后才会实例化它。</p>
 */
final class YsmClickAction extends NpcAction {

    /** 动作名，对应 {@code /npc action <npc> add <trigger> ysm_action_once <value>}。 */
    static final String ACTION_NAME = "ysm_action_once";

    private final NpcBridge bridge;

    YsmClickAction(NpcBridge bridge) {
        // requiresValue = true：动作名由管理员在绑定动作时给出
        super(ACTION_NAME, true);
        this.bridge = bridge;
    }

    @Override
    public void execute(@NotNull ActionExecutionContext context, @Nullable String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        Player player = context.getPlayer();
        if (player == null) {
            return;
        }
        Npc npc = context.getNpc();
        if (npc == null) {
            return;
        }
        bridge.playActionOnce(npc, player, value.trim());
    }
}
