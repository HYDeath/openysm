package com.elfmcys.yesstevemodel.command.subcommands.client;

import com.elfmcys.yesstevemodel.client.gui.NpcEditorScreen;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import dev.architectury.event.events.client.ClientCommandRegistrationEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import rip.ysm.compat.mc.McClient;

/** 客户端真正的 NPC 编辑器命令，注册到 ClientCommandRegistrationEvent。 */
public final class NpcClientCommand {

    private NpcClientCommand() {
    }

    public static LiteralArgumentBuilder<ClientCommandRegistrationEvent.ClientCommandSourceStack> register() {
        return LiteralArgumentBuilder
                .<ClientCommandRegistrationEvent.ClientCommandSourceStack>literal("npc")
                .requires(source -> NpcEditorScreen.hasNpcEditorPermission())
                .executes(NpcClientCommand::openEditor);
    }

    private static int openEditor(CommandContext<ClientCommandRegistrationEvent.ClientCommandSourceStack> context) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) {
            return 0;
        }
        NpcEditorScreen.requestOpen();
        minecraft.player.sendSystemMessage(
                Component.literal("正在验证 NPC 编辑权限…"));
        return Command.SINGLE_SUCCESS;
    }
}
