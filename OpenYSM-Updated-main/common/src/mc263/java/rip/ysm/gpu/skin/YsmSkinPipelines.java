package rip.ysm.gpu.skin;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

import java.util.List;

/**
 * The GPU skinning pipeline. Everything except the vertex stage is cloned from vanilla's {@code ENTITY_CUTOUT_CULL}
 * (bind groups, depth/colour state, culling), the fragment stage is vanilla's {@code core/entity}.
 * That keeps fog, lighting, overlay tint and alpha cutout identical to the CPU path, and the pipeline compatible with whatever
 * render pass vanilla hands to {@code FeatureRenderer.executeGroup}.
 */
public final class YsmSkinPipelines {
    /** Bone matrices as RGBA32F texels (7 per bone). */
    public static final BindGroupLayout BONES = BindGroupLayout.builder().withUniform("BoneData", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_FLOAT).build();
    /** Per-draw constants (tint, overlay, light). */
    public static final BindGroupLayout DRAW = BindGroupLayout.builder().withUniform("YsmDraw", UniformType.UNIFORM_BUFFER).build();

    /** Static mesh vertex: position(12) uv(8) normal(12) boneIndex(4). Matches the attribute names in ysm_skin.vsh. */
    public static final VertexFormat FORMAT = VertexFormat.builder(0)
            .addAttribute("Position", GpuFormat.RGB32_FLOAT)
            .addAttribute("UV0", GpuFormat.RG32_FLOAT)
            .addAttribute("Normal", GpuFormat.RGB32_FLOAT)
            .addAttribute("BoneIdx", GpuFormat.R32_UINT)
            .build();
    public static final int VERTEX_SIZE = 36;

    private static RenderPipeline cutoutCull;

    private YsmSkinPipelines() {
    }

    /** Equivalent of {@code RenderPipelines.ENTITY_CUTOUT_CULL} with the skinning vertex stage. */
    public static synchronized RenderPipeline cutoutCull() {
        if (cutoutCull == null) {
            cutoutCull = build(RenderPipelines.ENTITY_CUTOUT_CULL);
        }
        return cutoutCull;
    }

    private static RenderPipeline build(RenderPipeline base) {
        RenderPipeline.Builder builder = RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("yes_steve_model", "pipeline/ysm_skin_cutout_cull"))
                .withVertexShader(Identifier.fromNamespaceAndPath("yes_steve_model", "core/ysm_skin"))
                .withFragmentShader(Identifier.withDefaultNamespace("core/entity"))
                .withVertexBinding(0, FORMAT)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withCull(base.isCull())
                .withPolygonMode(base.getPolygonMode())
                .withShaderDefine("ALPHA_CUTOUT", 0.1F);
        if (base.getDepthStencilState() != null) {
            builder.withDepthStencilState(base.getDepthStencilState());
        }
        List<ColorTargetState> targets = base.getColorTargetStates();
        for (int i = 0; i < targets.size(); i++) {
            ColorTargetState target = targets.get(i);
            if (target != null) {
                builder.withColorTargetState(i, target);
            } else {
                builder.withUnusedColorTargetState(i);
            }
        }
        for (BindGroupLayout layout : base.getBindGroupLayouts()) {
            builder.withBindGroupLayout(layout);
        }
        builder.withBindGroupLayout(BONES).withBindGroupLayout(DRAW);
        return builder.build();
    }
}
