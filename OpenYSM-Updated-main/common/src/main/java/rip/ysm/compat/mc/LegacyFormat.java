package rip.ysm.compat.mc;

import net.minecraft.ChatFormatting;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.TextColor;

public final class LegacyFormat {
    private LegacyFormat() {
    }

    public static int packedColor(ChatFormatting formatting) {
        TextColor color = TextColor.fromLegacyFormat(formatting);
        int rgb = color == null ? 0xFFFFFF : color.getValue();
        return rgb | 0xFF000000;
    }

    public static boolean hasTranslation(String key) {
        String value = I18n.get(key);
        return value != null && !value.equals(key);
    }
}
