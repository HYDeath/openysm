package rip.ysm.render;

import com.mojang.blaze3d.vertex.VertexConsumer;

public final class VertexUv3 {
    private VertexUv3() {
    }

    public static void apply(VertexConsumer consumer, float u, float v) {
        consumer.setUv3(u, v);
    }
}
