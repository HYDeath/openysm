package rip.ysm.velocity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Per-player YSM state that survives a proxy restart: the selected model/texture plus the model
 * settings (molang feedback variables and the last few expressions).
 *
 * <p>This object is touched from several threads at once (Velocity event executors, scheduler
 * tasks, the model-sync pool and the state writer), so every mutable member is either volatile,
 * concurrent or guarded by {@code this}. The expression list in particular used to be a plain
 * {@link ArrayList} that got corrupted by concurrent add/remove and then threw a
 * NullPointerException while the state was being replayed.</p>
 */
final class PersistedState {

    static final int MAX_EXPRESSIONS = 16;
    static final int MAX_EXPRESSION_LENGTH = 512;
    static final int MAX_MOLANG_VARS = 256;
    static final int MAX_VAR_NAME_LENGTH = 64;

    volatile String modelId;
    volatile String textureId;
    volatile int modelHashId;
    /**
     * The player picked a model that the server did not have, one of their own computer (permission {@code openysm.localmodel}).
     * Without this mark, a stored model that the server does not have is one that was deleted.
     */
    volatile boolean clientLocal;
    final Map<String, Float> molangVars = new ConcurrentHashMap<>();
    private final ArrayList<String> expressions = new ArrayList<>();

    /** {@code v.name=number}, which is what a slider sends for every step while it is dragged. */
    private static final Pattern NUMBER_SETTING = Pattern.compile("\\s*+([a-zA-Z_][\\w.]*+)\\s*+=\\s*+-?[\\d.]++\\s*+;?+\\s*+");

    /**
     * Appends an expression, keeping only the newest {@link #MAX_EXPRESSIONS}. A number for the same variable as just before takes the
     * place of that one, so dragging a slider does not push out every other setting. Returns false if it was rejected.
     */
    synchronized boolean addExpression(String expression) {
        if (!isUsableExpression(expression)) {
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

    /** A copy that is safe to iterate while other threads keep adding expressions. */
    synchronized List<String> expressionsSnapshot() {
        return new ArrayList<>(expressions);
    }

    synchronized void replaceExpressions(Collection<String> values) {
        expressions.clear();
        for (String value : values) {
            if (isUsableExpression(value)) {
                expressions.add(value);
            }
        }
        while (expressions.size() > MAX_EXPRESSIONS) {
            expressions.remove(0);
        }
    }

    /** Returns false when the variable was rejected by the size limits or has a non-finite value. */
    boolean putMolangVar(String key, float value) {
        if (key == null || key.isEmpty() || key.length() > MAX_VAR_NAME_LENGTH || !Float.isFinite(value)) {
            return false;
        }
        if (!molangVars.containsKey(key) && molangVars.size() >= MAX_MOLANG_VARS) {
            return false;
        }
        molangVars.put(key, value);
        return true;
    }

    private static boolean isUsableExpression(String expression) {
        // the literal "null" is what a corrupted list used to be persisted as
        return expression != null && !expression.isBlank() && expression.length() <= MAX_EXPRESSION_LENGTH
                && !"null".equals(expression);
    }
}
