package com.elfmcys.yesstevemodel.client.gui;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Predicate;

/** What the two NPC pages decide without drawing anything, kept apart from them so that it can be tested. */
final class NpcPageLogic {

    private NpcPageLogic() {
    }

    // ------------------------------------------------------------------ actions of an NPC

    /** An action as the server sends it: {@code type|value}. */
    record Action(String type, String value) {
        static Action parse(String raw) {
            int p = raw.indexOf('|');
            return p < 0 ? new Action(raw, "") : new Action(raw.substring(0, p), raw.substring(p + 1));
        }
    }

    /** The server sends its list by the alphabet, which begins with "block_until_done"; that one says nothing and drops what was typed. */
    static String typeOfNewAction(List<String> offered) {
        return offered.isEmpty() || offered.contains("message") ? "message" : offered.getFirst();
    }

    /** @param stored the type of the action that is being changed: it stays in the round even when the server does not offer it */
    static String nextType(List<String> offered, String current, String stored) {
        List<String> round = new ArrayList<>(offered);
        if (!stored.isBlank() && !round.contains(stored)) round.add(stored);
        return round.isEmpty() ? current : round.get(Math.floorMod(round.indexOf(current) + 1, round.size()));
    }

    /** Mirrors what each FancyNpcs action does with its value (fn-v2-api actions/types) and the limits of the bridge plugin. */
    @Nullable
    static String checkActionValue(String type, String v) {
        return switch (type) {
            case "block_until_done", "execute_random_action" -> null;
            case "wait" -> integer(v, 0, 3600);
            case "need_item" -> v.trim().matches("[A-Za-z0-9_:.-]+( \\d+)?") ? null : "格式：物品ID [数量]，如 diamond 3";
            default -> v.isBlank() ? "请输入参数" : null;
        };
    }

    @Nullable
    static String integer(String v, long min, long max) {
        try {
            long n = Long.parseLong(v.trim());
            return n >= min && n <= max ? null : "取值范围 " + min + " ~ " + max;
        } catch (NumberFormatException e) {
            return "请输入整数";
        }
    }

    /**
     * Only the number of an action is sent, and a move or a removal changes the numbers. Until the new list is here the page still
     * shows the old ones: whatever carries a number would hit another action.
     */
    static final class ActionNumbers {
        static final long PATIENCE_NANOS = 3_000_000_000L;
        private boolean old;
        private long since;
        /** Changes without an answer; and how many answers are to come up to that of the last change of the numbers. */
        private int open, untilMine;

        /** False when this may not be sent now. */
        boolean mayBeSent(String key, long now) {
            boolean carriesNumber = key.startsWith("action.set.") || key.startsWith("action.moveUp.")
                    || key.startsWith("action.moveDown.") || key.startsWith("action.remove.");
            return !carriesNumber || !areOld(now);
        }

        void sent(String key, long now) {
            open++;
            if (key.startsWith("action.moveUp.") || key.startsWith("action.moveDown.")
                    || key.startsWith("action.remove.") || key.startsWith("action.clear.")) {
                old = true;
                since = now;
                untilMine = open;
            }
        }

        /** The server answers in the order in which it was asked. A refused move has moved nothing. */
        void answered(boolean ok) {
            if (open > 0) open--;
            if (untilMine > 0 && --untilMine == 0 && !ok) old = false;
        }

        /** A list that comes before the answer was asked for before the move and still has the old numbers. */
        void list() {
            if (untilMine == 0) old = false;
        }

        boolean areOld(long now) {
            if (old && now - since >= PATIENCE_NANOS) { // an answer got lost; the page must not stay locked
                old = false;
                open = untilMine = 0;
            }
            return old;
        }
    }

    // ------------------------------------------------------------------ rows

    /** The height that whole rows take of {@code available}: a row that is cut off could be read but not clicked. */
    static int wholeRows(int available, int row, int gap) {
        return Math.max(1, (available + gap) / (row + gap)) * (row + gap) - gap;
    }

    /** Whether this row is the one in the edit bar. An action of the list is changed under another key than its own. */
    static boolean isEdited(String rowKey, String rowValue, String editKey, String editValue) {
        if (rowKey.isEmpty()) return false;
        if (editKey.startsWith("action.set.")) return rowKey.equals("action.remove." + editKey.substring(11)) && rowValue.equals(editValue);
        return rowKey.equals(editKey);
    }

    // ------------------------------------------------------------------ text

    /**
     * {@code value} in at most {@code maxLines} lines; only what does not fit then ends with an ellipsis.
     *
     * @param cut the beginning of a text that is not wider than a number of pixels
     */
    static List<String> lines(String value, int maxLines, int maxWidth, int ellipsis, BiFunction<String, Integer, String> cut) {
        List<String> out = new ArrayList<>();
        String rest = value;
        while (!rest.isEmpty()) {
            int fits = cut.apply(rest, maxWidth).length();
            if (fits == rest.length()) {
                out.add(rest);
                break;
            }
            if (fits == 0 || out.size() == maxLines - 1) {
                out.add(cut.apply(rest, Math.max(0, maxWidth - ellipsis)) + "…");
                break;
            }
            int end = breakAt(rest, fits);
            out.add(rest.substring(0, end).stripTrailing());
            rest = rest.substring(end).stripLeading();
        }
        return out;
    }

    /** Chinese can be broken anywhere, a word or a command not, unless it fills the line alone. */
    private static int breakAt(String s, int end) {
        int i = end;
        while (i > 0 && inWord(s.charAt(i - 1)) && inWord(s.charAt(end))) i--;
        return i == 0 ? end : i;
    }

    private static boolean inWord(char c) { return c > ' ' && c < 127; }

    // ------------------------------------------------------------------ answers of the server

    /** What the editor remembers between a change that was sent and the answers to it. */
    static final class Answers {
        private int open, batch, refused;
        private String refusal = "", awaited = "", note = "";
        private boolean missed;

        record Shown(boolean good, String text) { }

        /** Something new is on its way; what was refused before does not matter any more. */
        void sent(int count) {
            open += count;
            batch = count;
            refused = 0;
            refusal = "";
        }

        /**
         * An NPC with this name is to be selected as soon as it is in the list. One that exists already will be refused:
         * waiting for that name would select the other NPC and the next change would go to it.
         */
        void await(String name, String note, boolean exists) {
            this.awaited = exists ? "" : name;
            this.note = note;
        }

        /** One answer. Good news does not cover up that something else of the same save was refused. */
        Shown answer(boolean ok, @Nullable String said) {
            String message = said == null ? "" : said;
            open = Math.max(0, open - 1);
            if (!ok) {
                awaited = "";
                refused++;
                refusal = message;
            }
            if (refused == 0) return new Shown(true, message);
            return new Shown(false, batch > 1 ? "有 " + refused + " 个没有保存：" + refusal : refusal);
        }

        /** The editor is shown again after a page during which answers do not reach it. True when one may have gone by. */
        boolean returned() {
            if (open == 0) return false;
            open = 0;
            missed = true;
            return true;
        }

        /** A new list: the name that was waited for and is there now, or "". */
        String arrived(Predicate<String> exists) {
            String name = !awaited.isEmpty() && exists.test(awaited) ? awaited : "";
            if (!name.isEmpty() || missed) awaited = ""; // the list was asked for after the change: not in it means refused
            missed = false;
            return name;
        }

        String note() { return note; }
    }
}
