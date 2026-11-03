package com.elfmcys.yesstevemodel.command.subcommands.client;

import com.elfmcys.yesstevemodel.client.gui.NpcEditorScreen;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import rip.ysm.compat.mc.McClient;

/**
 * {@code /ysmclient npc} —— 打开管理员 NPC 编辑器。
 *
 * <p>这只是客户端的入口：真正的权限判定在代理（{@code openysm.npc.admin}）和后端的伴生插件上，
 * 没有权限的人即使打开了界面，列表也会被拒绝并显示原因。客户端不做权限判断，因为客户端侧的判断
 * 永远可以绕过。</p>
 */
public class NpcCommand {

    private static final String NAME = "npc";

    public static LiteralArgumentBuilder<CommandSourceStack> register() {
        return Commands.literal(NAME).executes(NpcCommand::openEditor);
    }

    private static int openEditor(com.mojang.brigadier.context.CommandContext<CommandSourceStack> context) {
        NpcEditorScreen.requestOpen();
        if (Minecraft.getInstance().player != null) {
            Minecraft.getInstance().player.sendSystemMessage(
                    Component.literal("正在验证 NPC 编辑权限…"));
        }
        return Command.SINGLE_SUCCESS;
    }
}
