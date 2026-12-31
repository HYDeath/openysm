package rip.ysm.library;

import java.util.function.Consumer;

/** One number of a settings file. A wrong one costs only itself, and the log says which one it is and what is used instead. */
public final class NumberSetting {

    private NumberSetting() {
    }

    /**
     * @param text   as it stands in the file; null: the setting is not there
     * @param normal is used for what is no number and for what is below zero; what is too small or too large counts as the nearest that is allowed
     */
    public static double read(String key, String text, double normal, double min, double max, Consumer<String> warning) {
        if (text == null) {
            return normal;
        }
        double value = Double.NaN;
        try {
            value = Double.parseDouble(text.strip());
        } catch (NumberFormatException e) {
            // it stays "not a number"
        }
        double used = value >= 0 ? Math.max(min, Math.min(max, value)) : normal;
        if (used != value) {
            warning.accept("The setting " + key + " is \"" + text + "\", which is " + (value >= 0
                    ? "not between " + plain(min) + " and " + plain(max) : "not a number that can be used") + "; " + plain(used) + " is used");
        }
        return used;
    }

    private static String plain(double number) {
        return number == Math.rint(number) ? String.valueOf((long) number) : String.valueOf(number);
    }
}
