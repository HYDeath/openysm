package com.elfmcys.yesstevemodel.client.entity;

import com.elfmcys.yesstevemodel.client.model.ModelAssembly;
import com.elfmcys.yesstevemodel.util.UnsafeUtil;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** N-9: what a server is told about the texture while the model is still loading. */
class WantedTextureTest {

    /** Its model is not loaded, so what is drawn is a texture of another one. */
    private static final class Figure extends CustomPlayerEntity {
        private Figure() {
            super(null, false, false);
        }

        @Override
        public String getCurrentTextureName() {
            return "of another model";
        }

        @Override
        public GeoEntity.ModelWrapper buildRenderShape(ModelAssembly modelAssembly, boolean isDefault) {
            return null;
        }
    }

    private static Figure wearing(String texture) throws Exception {
        Figure figure = (Figure) UnsafeUtil.getUnsafe().allocateInstance(Figure.class); // there is no player here to make one for
        figure.setCurrentTexture(texture);
        assertFalse(figure.isModelReady());
        return figure;
    }

    @Test
    void theChosenOneIsKnownBeforeTheModelIsLoaded() throws Exception {
        assertEquals("skin_white", wearing("skin_white").getWantedTextureName());
    }

    @Test
    void withoutAChoiceItIsWhatIsDrawn() throws Exception {
        assertEquals("of another model", wearing(null).getWantedTextureName());
        assertEquals("of another model", wearing("").getWantedTextureName());
    }
}
