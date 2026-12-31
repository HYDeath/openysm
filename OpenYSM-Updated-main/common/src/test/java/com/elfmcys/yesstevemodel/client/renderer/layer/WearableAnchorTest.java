package com.elfmcys.yesstevemodel.client.renderer.layer;

import com.elfmcys.yesstevemodel.geckolib3.geo.animated.AnimatedGeoModel;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel;
import com.elfmcys.yesstevemodel.resource.Models;
import com.elfmcys.yesstevemodel.resource.YSMClientMapper;
import com.mojang.blaze3d.vertex.PoseStack;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** C3: capes and elytra hang on the bones of the player who is drawn. */
class WearableAnchorTest {

    private static GeoModel model() {
        var raw = Models.of("Root", "", "UpBody", "Root", "Head", "UpBody");
        raw.mainEntity.mainModel.bones.get(1).pivot[1] = 12;
        raw.mainEntity.mainModel.bones.get(2).pivot[1] = 24;
        return YSMClientMapper.buildParsedBundle(raw, "test").getMainModelData().getModels().get(0);
    }

    private static Matrix4f place(AnimatedGeoModel player) {
        PoseStack pose = new PoseStack();
        assertEquals(WearableAnchor.Kind.BODY, WearableAnchor.place(pose, player, List.of(), true));
        return new Matrix4f(pose.last().pose());
    }

    private static void bend(AnimatedGeoModel player, float angle) {
        for (var bone : player.bones().values()) if (bone.getName().equals("UpBody")) bone.setRotationX(angle);
    }

    @Test
    void everyPlayerHasTheOwnPose() {
        GeoModel model = model();
        AnimatedGeoModel first = new AnimatedGeoModel(model), second = new AnimatedGeoModel(model);
        Matrix4f upright = place(first);
        bend(second, 0.8f);
        Matrix4f bent = place(second);
        assertFalse(bent.equals(upright, 1e-4f), "the second player got the pose of the first");
        assertTrue(place(first).equals(upright, 1e-6f));
        bend(first, 0.8f);
        assertTrue(place(first).equals(bent, 1e-6f));
    }

    @Test
    void aModelThatIsGoneIsNotKept() throws Exception {
        GeoModel model = model();
        place(new AnimatedGeoModel(model));
        WeakReference<GeoModel> gone = new WeakReference<>(model);
        model = null;
        for (int i = 0; i < 50 && gone.get() != null; i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertNull(gone.get());
    }
}
