package com.elfmcys.yesstevemodel.geckolib3.core.molang;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.renderer.AnimationDebugOverlay;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.binding.PrimaryBinding;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.value.IValue;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.value.FloatValue;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.value.MolangValue;
import com.elfmcys.yesstevemodel.molang.MolangEngine;
import com.elfmcys.yesstevemodel.molang.parser.ParseException;
import com.elfmcys.yesstevemodel.util.log.ChatLogger;
import net.minecraft.network.chat.Component;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class MolangParser {

    private static final Set<String> FAILED_EXPRESSIONS = ConcurrentHashMap.newKeySet();

    private final MolangEngine engine;

    private final PrimaryBinding primaryBinding;

    public MolangParser(Map<String, Object> map) {
        this.primaryBinding = new PrimaryBinding(map);
        this.engine = MolangEngine.fromCustomBinding(this.primaryBinding);
    }

    @SuppressWarnings("unused")
    public IValue parseExpression(String molangExpression, boolean isScript) {
        if (molangExpression != null && FAILED_EXPRESSIONS.contains(molangExpression)) {
            return FloatValue.ZERO;
        }
        try {
            return parseExpressionUnsafe(molangExpression, isScript);
        } catch (Exception e) {
            if (molangExpression != null) {
                FAILED_EXPRESSIONS.add(molangExpression);
            }
            if (AnimationDebugOverlay.isDebugActive()) {
                YesSteveModel.LOGGER.error("Failed to parse molang expression: {}", e.getMessage());
                ChatLogger.INSTANCE.logComponent(Component.translatable("error.yes_steve_model.parse_molang_exp").append(e.getMessage()));
            } else {
                YesSteveModel.LOGGER.debug("Failed to parse molang expression: {}", e.getMessage());
            }
            return FloatValue.ZERO;
        }
    }

    public IValue parseExpressionUnsafe(String molangExpression, boolean isScript) throws ParseException {
        molangExpression = unescapeHtmlEntities(molangExpression);
        try {
            return new MolangValue(this.engine.parse(isScript ? stripComments(molangExpression) : molangExpression), isScript);
        } catch (StackOverflowError e) {
            throw new ParseException("Expression is nested too deeply", null);
        } finally {
            this.primaryBinding.dispose();
        }
    }

    // Some model authors (or upstream tooling) store comparison operators as HTML entities such as
    // &lt; / &gt; inside Molang expressions, which the parser rejects as "Non closed expression".
    // Restore the common entities before parsing so these models work instead of falling back to 0.
    private static String unescapeHtmlEntities(String input) {
        if (input == null || input.indexOf('&') < 0) {
            return input;
        }
        return input
                .replace("&lt;", "<").replace("&lt", "<")
                .replace("&gt;", ">").replace("&gt", ">")
                .replace("&le;", "<=").replace("&ge;", ">=")
                .replace("&eq;", "==").replace("&ne;", "!=")
                .replace("&amp;", "&").replace("&amp", "&");
    }

    private static String stripComments(String input) {
        // 没有 / 直接返回
        if (input.indexOf('/') < 0) {
            return input;
        }

        final int len = input.length();
        StringBuilder resultBuilder = new StringBuilder(len);
        boolean inBlockComment = false;
        boolean inLineComment = false;
        boolean inStringLiteral = false;

        for (int i = 0; i < len; i++) {
            char currentChar = input.charAt(i);

            if (inStringLiteral) {
                if (currentChar == '\'') {
                    inStringLiteral = false;
                }
                resultBuilder.append(currentChar);

            } else if (inLineComment) {
                if (currentChar == '\r' || currentChar == '\n') {
                    inLineComment = false;
                    resultBuilder.append('\n');
                }

            } else if (inBlockComment) {
                if (currentChar == '*' && i + 1 < len) {
                    char nextChar = input.charAt(i + 1);
                    if (nextChar == '/') {
                        inBlockComment = false;
                        i++;
                    }
                }

            } else if (currentChar == '\'') {
                inStringLiteral = true;
                resultBuilder.append('\'');

            } else {
                if (currentChar == '/' && i + 1 < len) {
                    char nextChar = input.charAt(i + 1);

                    if (nextChar == '/') {
                        inLineComment = true;
                        i++;
                        continue;
                    }

                    if (nextChar == '*') {
                        inBlockComment = true;
                        i++;
                        continue;
                    }
                }

                resultBuilder.append(currentChar);
            }
        }

        return resultBuilder.toString();
    }

    public IValue toFloatValue(double d) {
        return new FloatValue((float) d);
    }

    public void reset() {
        this.primaryBinding.reset();
    }
}