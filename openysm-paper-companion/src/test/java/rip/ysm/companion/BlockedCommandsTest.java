package rip.ysm.companion;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** P17 */
class BlockedCommandsTest {

    private static final List<String> BLOCKED = List.of("op", "/ban", "minecraft:stop", "lp user");

    @ParameterizedTest
    @ValueSource(strings = {"op Steve", "/op Steve", "  //OP   Steve", "minecraft:op Steve", "/minecraft:ban x", "ban", "stop", "lp  user x permission set *",
            "execute as @a run op Steve", "execute as @a at @s run execute if entity @s run minecraft:stop", "return run op Steve", "execute as @a run return run op Steve"})
    void blocked(String command) {
        assertEquals(true, BlockedCommands.find(BLOCKED, "player_command", command) != null, command);
        assertEquals(true, BlockedCommands.find(BLOCKED, "console_command", command) != null, command);
        assertEquals(true, BlockedCommands.find(BLOCKED, "message", "<click:run_command:'" + command + "'>here</click>") != null, command);
        assertEquals(true, BlockedCommands.find(BLOCKED, "message", "<red>a <click:RUN_COMMAND:\"" + command + "\">here") != null, command);
        assertEquals(true, BlockedCommands.find(BLOCKED, "message", "<click:run_command:" + command + ">here") != null, command);
    }

    @ParameterizedTest
    @ValueSource(strings = {"spawn", "opened", "open op", "say op", "banner give", "lp group x", "lp", "server op", "", "/", "say who can run op here", "msg Steve please run ban x", "return 1"})
    void allowed(String command) {
        assertNull(BlockedCommands.find(BLOCKED, "player_command", command), command);
    }

    /** With a backslash a quotation mark does not end the text, and the click runs all of it. */
    @ParameterizedTest
    @ValueSource(strings = {"<click:run_command:'/execute as @a[name=\\'a\\'] run op Steve'>x</click>", "<click:run_command:\"/execute as @a[name=\\\"a\\\"] run op Steve\">x</click>",
            "<click:run_command:'/execute if entity @a[name=\"a>b\"] run minecraft:stop'>x", "<click:run_command:'\\/op Steve'>x", "<click:run_command:'/say \\\\'><click:run_command:'/op Steve'>x",
            "{\"clickEvent\":{\"action\":\"run_command\",\"value\":\"/op Steve\"}}", "{click_event:{action:run_command,command:'/op Steve'}}"})
    void escapedQuotes(String message) {
        assertEquals(true, BlockedCommands.find(BLOCKED, "message", message) != null, message);
    }

    /** Where the server ends the text of a click is not where the next quotation mark is. */
    @ParameterizedTest
    @ValueSource(strings = {"<click:run_command:'/execute as @a[name='a'] run op Steve'>x</click>", "<click:run_command:\"/execute as @a[name=\"a\"] run op Steve\">x</click>",
            "<click:run_command:/execute as @a[name=\"a>b\"] run op Steve>x", "<click:run_command:/execute if entity @a[name='a>b'] run stop>x", "<click:run_command:'/stop>x</click>",
            "<hover:show_text:\"<click:run_command:'/stop>x\">y", "\u00a7a<click:run_command:'/execute as @a[name='a'] run op Steve'>x"})
    void asTheServerReadsIt(String message) {
        assertEquals(true, BlockedCommands.find(BLOCKED, "message", message) != null, message);
    }

    @ParameterizedTest
    @ValueSource(strings = {"<click:run_command:'/spawn'>op Steve</click>", "<click:run_command:/spawn>op Steve", "<click:run_command:'/say \"op\"'>x</click>", "<hover:show_text:'op Steve'>x",
            "<click:run_command:\"/say it's op\">x", "<hover:show_text:'<click:run_command:\"/spawn\">y'>x", "<click:suggest_command:'/op '>x", "<click:open_url:'https://a.b/?c=\\'op'>x", "<gradient:red:blue>a < b > c</gradient>", "&aHello <sound:block.note_block.bell>"})
    void whatIsNotInTheCommand(String message) {
        assertNull(BlockedCommands.find(BLOCKED, "message", message), message);
    }

    @Test
    void aShortMessageDoesNotKeepTheServerBusy() {
        String many = "<rainbow>".repeat(10) + "a".repeat(1000);
        for (int i = 0; i < 5; i++) {
            String quote = i % 2 == 0 ? "'" : "\"";
            many = "<hover:show_text:" + quote + many.replace("\\", "\\\\").replace(quote, "\\" + quote) + quote + ">x";
        }
        for (String message : List.of(many, "<b>".repeat(1_300), "<".repeat(4_000), "<click:run_command:'a".repeat(190), "<click:run_command:/a>".repeat(180))) {
            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(1), () -> BlockedCommands.find(BLOCKED, "message", message));
        }
    }

    /** What cannot be read simply is refused, whatever is in it. */
    @ParameterizedTest
    @ValueSource(strings = {"<click:run_command:'/say it\\'s fine'>x</click>", "<click:run_command:", "<click:run_command:'\\", "<click:run_command:lp:user>x", "<click:run_<sound:a>command:'/spawn'>x", "<click:run_<particle<sound:a>:b>command:'/spawn'>x",
            "<lang:chat.type.emote:'<click:run_command:\\'/spawn\\'>x':y>", "<hover:show_text:'<click:run_command:\"/say it's\">y'>x", "{click_event:{action:run_command,command:'/spawn'}}"})
    void whatCannotBeRead(String message) {
        assertEquals(BlockedCommands.UNREADABLE, BlockedCommands.find(BLOCKED, "message", message), message);
        assertNull(BlockedCommands.find(List.of(), "message", message), "nothing is forbidden");
    }

    @Test
    void aMessageThatIsTooLongCannotBeRead() {
        assertNull(BlockedCommands.find(BLOCKED, "message", "a".repeat(BlockedCommands.MAX_MESSAGE)));
        assertEquals(BlockedCommands.UNREADABLE, BlockedCommands.find(BLOCKED, "message", "a".repeat(BlockedCommands.MAX_MESSAGE + 1)));
    }

    private static final String[] PARTS = {"<click:run_command:", "<click:run_command:'/op a'>", "<click:run_command:\"/op a\">", "<click:run_command:/op a>", "<click:run_command:'/say a'>", "<click:", "run_command", "run_", "command",
            ":", ":", "'", "'", "'", "\"", "\"", "\\", "\\'", "\\\"", "\\\\", "/op a", "/op", "/o", "p a", "/say ", ">", ">", ">", "<", "</click>", "<b>", "x", " ", "<sound:a>", "<sound:", "a>", "<hover:show_text:", "<hover:show_text:'", "<lang:a:", "<lang:a:'",
            "<lang_or:a:b:'", "<selector:@a:'", "<nbt:entity:@a:a:'", "<insert:", "RUN_COMMAND", "<CLICK:", "&a", "<reset>", "/>", "<click:'run_command':", "minecraft:"};

    /** Random messages: whenever the parser of the server finds a click that runs a blocked command, it must not get through here. */
    @Test
    void nothingThatTheServerWouldRunGetsThrough() {
        java.util.Random random = new java.util.Random(4);
        int runs = 0;
        for (int i = 0; i < 15_000; i++) {
            StringBuilder message = new StringBuilder();
            for (int k = random.nextInt(12); k >= 0; k--) {
                message.append(PARTS[random.nextInt(PARTS.length)]);
            }
            List<String> commands = new java.util.ArrayList<>();
            for (String read : List.of(message.toString(), message.toString().replace("<sound:a>", ""))) {
                commandsIn(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().deserialize(read), commands);
            }
            if (commands.stream().anyMatch(command -> command.matches("/*(minecraft:)?op( .*)?"))) {
                runs++;
                assertEquals(true, BlockedCommands.find(BLOCKED, "message", message.toString()) != null, () -> message + " runs " + commands);
            }
        }
        assertEquals(true, runs > 1_000, "only " + runs + " of them run anything");
    }

    private static void commandsIn(net.kyori.adventure.text.Component part, List<String> commands) {
        if (part.clickEvent() != null && part.clickEvent().action().toString().equals("run_command") && part.clickEvent().payload() instanceof net.kyori.adventure.text.event.ClickEvent.Payload.Text text) {
            commands.add(text.value());
        }
        List<net.kyori.adventure.text.Component> inside = new java.util.ArrayList<>(part.children());
        if (part.hoverEvent() != null && part.hoverEvent().value() instanceof net.kyori.adventure.text.Component text) {
            inside.add(text);
        }
        if (part instanceof net.kyori.adventure.text.TranslatableComponent translated) {
            translated.arguments().forEach(argument -> inside.add(argument.asComponent()));
        }
        if (part instanceof net.kyori.adventure.text.SelectorComponent selector && selector.separator() != null) {
            inside.add(selector.separator());
        }
        if (part instanceof net.kyori.adventure.text.NBTComponent<?> nbt && nbt.separator() != null) {
            inside.add(nbt.separator());
        }
        inside.forEach(next -> commandsIn(next, commands));
    }

    @Test
    void aLongMessageIsReadQuickly() {
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(2),
                () -> BlockedCommands.find(BLOCKED, "message", "<click:run_command:'" + "\\'".repeat(100_000) + "'>x"));
    }

    @Test
    void onlyWhatRunsCommands() {
        assertNull(BlockedCommands.find(BLOCKED, "message", "op is a word like any other"));
        assertNull(BlockedCommands.find(BLOCKED, "play_sound", "op"));
        assertNull(BlockedCommands.find(List.of(), "console_command", "op Steve"));
        assertNull(BlockedCommands.find(null, "console_command", "op Steve"));
    }

    @Test
    void aLongCommandIsReadQuickly() {
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(2),
                () -> BlockedCommands.find(BLOCKED, "player_command", "execute run ".repeat(5_000) + "say x"));
    }
}
