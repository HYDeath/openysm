package com.elfmcys.yesstevemodel.client.gui;

import com.elfmcys.yesstevemodel.client.entity.PlayerPreviewEntity;
import com.elfmcys.yesstevemodel.geckolib3.core.AnimatableEntity;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * A page that draws models which nobody in sight has to wear. While it is open they are not put away to save memory, and what is missing of them
 * is asked for once a second.
 */
public interface ShowsModels {

    List<String> shownModels();

    /** For the pages that the NPC editor opens with its preview. That of a player is worn, and stays without this. */
    static List<String> ofPreview(AnimatableEntity<?> shown) {
        return shown instanceof PlayerPreviewEntity preview ? of(preview.getModelId()) : List.of();
    }

    /** Nothing as long as no model is chosen. */
    static List<String> of(@Nullable String modelId) {
        return modelId == null || modelId.isBlank() ? List.of() : List.of(modelId);
    }
}
