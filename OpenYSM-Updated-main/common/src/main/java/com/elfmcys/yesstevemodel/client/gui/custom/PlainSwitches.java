package com.elfmcys.yesstevemodel.client.gui.custom;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.gui.custom.configs.RadioConfig;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.util.StringPool;
import com.elfmcys.yesstevemodel.molang.lexer.MolangLexer;
import com.elfmcys.yesstevemodel.molang.lexer.Token;
import com.elfmcys.yesstevemodel.molang.lexer.TokenKind;
import it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.Collection;
import java.util.List;

/**
 * The variables that the settings page of a model reads and sets and that belong to one figure only, such as {@code v.hat}. Those in
 * {@code v.roaming} are kept elsewhere and travel by themselves.
 */
public final class PlainSwitches {

    private PlainSwitches() {
    }

    /** Their names as numbers of {@link StringPool}. Never fails: what is missing or cannot be read in a model of a player has no switches. */
    public static int[] of(@Nullable Collection<ExtraAnimationButtons> groups) {
        IntLinkedOpenHashSet names = new IntLinkedOpenHashSet();
        if (groups == null) {
            return names.toIntArray();
        }
        for (ExtraAnimationButtons group : groups) {
            if (group == null || group.getConfigForms() == null) {
                continue;
            }
            for (AbstractConfig form : group.getConfigForms()) {
                if (form == null) {
                    continue;
                }
                try {
                    read(form, names);
                } catch (IOException | RuntimeException e) {
                    YesSteveModel.LOGGER.debug("Cannot read the setting {} of a model", form.getTitle(), e);
                }
            }
        }
        names.remove(StringPool.getName("roaming"));
        return names.toIntArray();
    }

    private static void read(AbstractConfig form, IntSet names) throws IOException {
        List<Token> read = words(form.getValue());
        if (isVariable(read, 0) && (read.size() == 3 || read.size() == 4 && read.get(3).kind() == TokenKind.SEMICOLON)) {
            names.add(StringPool.computeIfAbsent(read.get(2).value()));
        }
        if (form instanceof RadioConfig radio && radio.getLabels() != null) {
            for (String choice : radio.getLabels().values()) { // one choice may set several of them
                List<Token> set = words(choice);
                for (int i = 0; i + 3 < set.size(); i++) {
                    if (isVariable(set, i) && set.get(i + 3).kind() == TokenKind.EQ && (i == 0 || set.get(i - 1).kind() != TokenKind.DOT)) {
                        names.add(StringPool.computeIfAbsent(set.get(i + 2).value()));
                    }
                }
            }
        }
    }

    /** As the model itself reads it, which for example takes no notice of capital letters. */
    private static List<Token> words(@Nullable String text) throws IOException {
        return text == null ? List.of() : MolangLexer.tokenizeAll(text);
    }

    private static boolean isVariable(List<Token> words, int at) {
        return at + 2 < words.size() && words.get(at).kind() == TokenKind.IDENTIFIER && ("v".equals(words.get(at).value()) || "variable".equals(words.get(at).value()))
                && words.get(at + 1).kind() == TokenKind.DOT && words.get(at + 2).kind() == TokenKind.IDENTIFIER;
    }
}
