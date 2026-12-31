package rip.ysm.velocity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.stream.Stream;

/** What the Tab key offers behind {@code /ysmbridge}. */
final class CommandWords {

    private static final int MOST = 200;

    private CommandWords() {
    }

    /**
     * @param typed    the words so far, the last one unfinished
     * @param players  the names of all players
     * @param forced   the names of those who wear a forced model
     * @param models   the ids of all models
     * @param textures the textures of a model
     */
    static List<String> after(String[] typed, Collection<String> players, Collection<String> forced, Collection<String> models,
                              Function<String, List<String>> textures) {
        String last = typed.length == 0 ? "" : typed[typed.length - 1];
        if (typed.length <= 1) {
            return beginningWith(last, Stream.of("reload", "status", "cleancache", "force", "clear"));
        }
        String command = typed[0].toLowerCase(Locale.ROOT);
        if (typed.length == 2) {
            return switch (command) {
                case "reload", "重载" -> beginningWith(last, Stream.of("force"));
                case "force", "强制" -> beginningWith(last, players.stream());
                case "clear", "还原" -> beginningWith(last, forced.stream());
                default -> List.of();
            };
        }
        if (!command.equals("force") && !command.equals("强制")) {
            return List.of();
        }
        // A name may have blanks in it, and the client only replaces what stands behind the last one.
        String text = String.join(" ", List.of(typed).subList(2, typed.length));
        int done = text.length() - last.length();
        List<String> found = new ArrayList<>(beginningWith(text, models.stream()));
        for (String model : models) {
            if (text.startsWith(model + " ")) {
                beginningWith(text.substring(model.length() + 1), textures.apply(model).stream()).forEach(texture -> found.add(model + " " + texture));
            }
        }
        return found.stream().map(name -> name.substring(done)).distinct().limit(MOST).toList();
    }

    private static List<String> beginningWith(String typed, Stream<String> words) {
        return words.filter(word -> word.regionMatches(true, 0, typed, 0, typed.length())).sorted().limit(MOST).toList();
    }
}
