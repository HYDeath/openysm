package rip.ysm.gpu;

import com.elfmcys.yesstevemodel.client.gui.RadialRingRenderState;
import com.elfmcys.yesstevemodel.mixin.client.GuiGraphicsExtractorAccessor;
import net.minecraft.client.gui.GuiGraphicsExtractor;

public final class Pie {
    public static final float tau = (float) (Math.PI * 2.0);

    private Pie() {
    }

    /** Handed to the game, which draws the page later: what draws at once with GL is painted over (seen on OpenGL: a wheel without slices). */
    public static void draw(GuiGraphicsExtractor graphics, float centerX, float centerY, float innerRadius, float outerRadius, float startAngle, float endAngle, int argb) {
        if ((argb >>> 24) == 0 || outerRadius <= 0.0f || endAngle <= startAngle) return;
        ((GuiGraphicsExtractorAccessor) graphics).ysm$getGuiRenderState().addGuiElement(
                RadialRingRenderState.of(graphics.pose(), centerX, centerY, innerRadius, outerRadius, startAngle, endAngle, argb, null));
    }
}
