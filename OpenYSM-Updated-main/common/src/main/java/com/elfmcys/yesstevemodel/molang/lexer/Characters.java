package com.elfmcys.yesstevemodel.molang.lexer;

/**
 * Utility class holding utility static
 * methods for working with character
 * tokens
 */
public final class Characters {
    private Characters() {
    }

    public static boolean isDigit(final int c) {
        return Character.isDigit(c);
    }

    public static boolean isValidForWordStart(final int c) {
        // 不少模型作者用中文当变量名/备注词（如"头发水平速度物理"），非 ASCII 字母也按标识符处理，
        // 否则整条脚本会因为一个"无效标记"解析失败，变成常量 0。
        return ('a' <= c && c <= 'z') || ('A' <= c && c <= 'Z') || c == '_' || (c > 127 && Character.isLetter(c));
    }

    public static boolean isValidForWordContinuation(final int c) {
        return isValidForWordStart(c) || isDigit(c);
    }
}