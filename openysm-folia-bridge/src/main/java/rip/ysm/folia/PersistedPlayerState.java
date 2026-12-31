package rip.ysm.folia;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What is kept of a player between visits. On Folia it is used by the threads of several regions and by the writer. */
final class PersistedPlayerState {

    private static final int MAX_EXPRESSIONS = 128;
    private static final int MAX_MOLANG_VARS = 256;

    volatile String modelId;
    volatile String textureId;
    volatile int modelHashId;
    /**
     * The player picked a model that the server did not have, one of their own computer (permission {@code openysm.localmodel}).
     * Without this mark, a stored model that the server does not have is one that was deleted.
     */
    volatile boolean clientLocal;
    private final Map<String, Float> molangVars = new TreeMap<>();
    private final List<String> expressions = new ArrayList<>();

    /** {@code v.name=number}, which is what a slider sends for every step while it is dragged. */
    private static final Pattern NUMBER_SETTING = Pattern.compile("\\s*+([a-zA-Z_][\\w.]*+)\\s*+=\\s*+-?[\\d.]++\\s*+;?+\\s*+");

    /**
     * A number for the same variable as just before takes the place of that one, so dragging a slider does not push out every other
     * setting. False when the script is not kept because it is empty or too long.
     */
    synchronized boolean addExpression(String expression) {
        if (!ClientPackets.isUsableExpression(expression)) {
            return false;
        }
        Matcher setting = NUMBER_SETTING.matcher(expression);
        if (!expressions.isEmpty() && setting.matches()) {
            Matcher previous = NUMBER_SETTING.matcher(expressions.get(expressions.size() - 1));
            if (previous.matches() && previous.group(1).equals(setting.group(1))) {
                expressions.set(expressions.size() - 1, expression);
                return true;
            }
        }
        expressions.add(expression);
        while (expressions.size() > MAX_EXPRESSIONS) {
            expressions.remove(0);
        }
        return true;
    }

    synchronized List<String> expressions() {
        return new ArrayList<>(expressions);
    }

    synchronized void putMolangVar(String key, float value) {
        if (ClientPackets.isUsableVariable(key, value) && (molangVars.containsKey(key) || molangVars.size() < MAX_MOLANG_VARS)) {
            molangVars.put(key, value);
        }
    }

    synchronized Map<String, Float> molangVars() {
        return new TreeMap<>(molangVars);
    }
}
