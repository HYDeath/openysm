package rip.ysm.companion;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * FancyNpcs has a list of commands that no NPC may run ({@code blocked_commands}). Its own check is not in its API, so this one
 * is stricter where it is not known how FancyNpcs compares: with or without a slash and a namespace, in any case, also behind
 * {@code execute … run} and {@code return run}, and in the click events of a message.
 */
final class BlockedCommands {

    /** Instead of an entry of the list: there is a command in the message, but it is not written in the plain way. */
    static final String UNREADABLE = new String("?");
    /** Characters. The editor takes no more either. */
    static final int MAX_MESSAGE = 4096;

    private static final String RUN = "run_command";
    /** The plain way. An unquoted command with a colon would end there. */
    private static final Pattern CLICK = Pattern.compile("<click:" + RUN + ":(?:\"([^\"\\\\<>]*)\"|'([^'\\\\<>]*)'|([^\"'\\\\<>:]*))>", Pattern.CASE_INSENSITIVE);

    private BlockedCommands() {
    }

    /** The entry of the list that forbids this action of an NPC, {@link #UNREADABLE}, or null. */
    static String find(List<String> blocked, String actionType, String argument) {
        if (blocked == null || blocked.isEmpty()) {
            return null;
        }
        return switch (actionType) {
            case "player_command", "console_command" -> find(blocked, argument);
            case "message" -> findInClicks(blocked, argument);
            default -> null;
        };
    }

    /**
     * Not with the parser of the server: a short message can keep that busy for minutes. This goes through the message once, reads the
     * commands that are written in the plain way, and gives up when there is another one anywhere: in a tag inside the texts of other tags,
     * with a backslash, or cut in two by a tag that FancyNpcs takes out of the message first (sound, particle).
     */
    private static String findInClicks(List<String> blocked, String message) {
        if (message.length() > MAX_MESSAGE) {
            return UNREADABLE;
        }
        Matcher click = CLICK.matcher(message);
        ArrayDeque<StringBuilder> around = new ArrayDeque<>(); // the tags that are open here, each without the tags in it
        StringBuilder text = new StringBuilder();
        boolean unreadable = false;
        for (int i = 0; i < message.length(); i++) {
            char next = message.charAt(i);
            if (next == '<' && click.region(i, message.length()).lookingAt()) {
                String command = click.group(1) != null ? click.group(1) : click.group(2) != null ? click.group(2) : click.group(3);
                String entry = find(blocked, command);
                if (entry != null) {
                    return entry;
                }
                // in the text of another tag one of the quotation marks may end that text
                unreadable |= !around.isEmpty() && (command.indexOf('"') >= 0 || command.indexOf('\'') >= 0);
                i = click.end() - 1;
            } else if (next == '<') {
                around.push(text);
                text = new StringBuilder();
            } else if (next == '>' && !around.isEmpty()) {
                unreadable |= runsSomething(text);
                text = around.pop();
            } else {
                text.append(next);
            }
        }
        unreadable |= runsSomething(text);
        for (StringBuilder open : around) {
            unreadable |= runsSomething(open);
        }
        return unreadable ? UNREADABLE : null;
    }

    private static boolean runsSomething(CharSequence text) {
        StringBuilder letters = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char next = Character.toLowerCase(text.charAt(i));
            if (next >= 'a' && next <= 'z' || next == '_') {
                letters.append(next);
            }
        }
        return letters.indexOf(RUN) >= 0;
    }

    private static String find(List<String> blocked, String command) {
        String words = words(command);
        for (String entry : blocked) {
            String wanted = words(entry);
            if (wanted.isEmpty()) {
                continue;
            }
            boolean mayRunMore = false;
            for (int start = 0; start >= 0; ) {
                String here = name(words.substring(start));
                if (startsWith(here, name(wanted))) {
                    return entry;
                }
                // only these two run another command; for others " run " is a word like any other
                mayRunMore |= startsWith(here, "execute");
                int next = mayRunMore || startsWith(here, "return run") ? words.indexOf(" run ", start) : -1;
                start = next < 0 ? -1 : next + 5;
            }
        }
        return null;
    }

    private static boolean startsWith(String command, String entry) {
        return command.equals(entry) || command.startsWith(entry + " ");
    }

    private static String words(String text) {
        return text == null ? "" : text.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    /** Without slashes and the namespace of the command. */
    private static String name(String command) {
        int start = 0;
        while (start < command.length() && (command.charAt(start) == '/' || command.charAt(start) == ' ')) {
            start++;
        }
        String plain = command.substring(start);
        int end = plain.indexOf(' ') < 0 ? plain.length() : plain.indexOf(' ');
        return plain.substring(plain.lastIndexOf(':', end - 1) + 1);
    }
}
