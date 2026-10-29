package rip.ysm.compat.mc;

import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;

/**
 * 26.1.2 同样把 {@code entityCutout} 改成了"不剔除背面"，带剔除的变体叫 {@code entityCutoutCull}。
 * 26.1.2 没有公开的 {@code entityTranslucentCull(Identifier)} 工厂方法，半透明仍用原来的类型。
 * 详见 mc263 版本的说明。
 */
public final class McRenderTypes {
    private McRenderTypes() {
    }

    public static RenderType cutoutCull(Identifier texture) {
        return RenderTypes.entityCutoutCull(texture);
    }

    public static RenderType translucentCull(Identifier texture) {
        return RenderTypes.entityTranslucent(texture);
    }
}
