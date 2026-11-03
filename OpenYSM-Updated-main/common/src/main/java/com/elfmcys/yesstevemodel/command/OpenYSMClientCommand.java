package com.elfmcys.yesstevemodel.command;

import com.elfmcys.yesstevemodel.client.gui.NpcEditorScreen;
import com.elfmcys.yesstevemodel.command.subcommands.client.CacheCommand;
import com.elfmcys.yesstevemodel.command.subcommands.client.NpcClientCommand;
import com.elfmcys.yesstevemodel.util.YSMMessageFormatter;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.architectury.event.events.client.ClientCommandRegistrationEvent;


public class OpenYSMClientCommand {

    public static void registerClientCommands(CommandDispatcher<ClientCommandRegistrationEvent.ClientCommandSourceStack> commandDispatcher) {
        LiteralArgumentBuilder<ClientCommandRegistrationEvent.ClientCommandSourceStack> root = LiteralArgumentBuilder.<ClientCommandRegistrationEvent.ClientCommandSourceStack>literal("openysm")
                .requires(source -> true);

        root.then(CacheCommand.register());

        // Client-local command; its requirement reads the proxy's permission snapshot dynamically.
        root.then(NpcClientCommand.register());
        commandDispatcher.register(root);

        // User-facing alias: /ysmclient npc. Brigadier hides it until the proxy grants permission.
        LiteralArgumentBuilder<ClientCommandRegistrationEvent.ClientCommandSourceStack> alias = LiteralArgumentBuilder
                .<ClientCommandRegistrationEvent.ClientCommandSourceStack>literal("ysmclient")
                .requires(source -> NpcEditorScreen.hasNpcEditorPermission())
                .then(NpcClientCommand.register());
        commandDispatcher.register(alias);
    }
}
