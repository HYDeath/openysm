package rip.ysm.compat.mc;

import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;

/**
 * 26.x 原版把 {@code entityCutout}/{@code entityTranslucent} 改成了"不剔除背面"，
 * 背面剔除变体改名为 {@code entityCutoutCull}/{@code entityTranslucentCull}。
 * YSM 的顶点发射逻辑假定渲染类型会剔除背面（封闭方块只发正面，只有非封闭/镜像方块才补发反向背面），
 * 所以必须用带剔除的变体，否则"反向外壳描边"之类的模型（如 Doro）会被黑色外壳整个盖住。
 */
public final class McRenderTypes {
    private McRenderTypes() {
    }

    public static RenderType cutoutCull(Identifier texture) {
        return RenderTypes.entityCutoutCull(texture);
    }

    public static RenderType translucentCull(Identifier texture) {
        return RenderTypes.entityTranslucentCull(texture);
    }
}
