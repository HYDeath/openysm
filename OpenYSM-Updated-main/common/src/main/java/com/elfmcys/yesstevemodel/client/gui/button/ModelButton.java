package com.elfmcys.yesstevemodel.client.gui.button;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.capability.PlayerCapability;
import com.elfmcys.yesstevemodel.capability.StarModelsCapability;
import com.elfmcys.yesstevemodel.client.renderer.CustomPlayerRenderer;
import com.elfmcys.yesstevemodel.resource.models.Metadata;
import com.elfmcys.yesstevemodel.client.ClientModelManager;
import com.elfmcys.yesstevemodel.client.animation.AnimationTracker;
import com.elfmcys.yesstevemodel.client.entity.PlayerPreviewEntity;
import com.elfmcys.yesstevemodel.client.model.ModelAssembly;
import com.elfmcys.yesstevemodel.client.gui.ModelMetadataPresenter;
import com.elfmcys.yesstevemodel.client.upload.UploadManager;
import com.elfmcys.yesstevemodel.client.renderer.ModelPreviewRenderer;
import com.elfmcys.yesstevemodel.client.renderer.RendererManager;
import com.elfmcys.yesstevemodel.config.GeneralConfig;
import com.elfmcys.yesstevemodel.geckolib3.core.builder.Animation;
import com.elfmcys.yesstevemodel.client.upload.IResourceLocatable;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.util.FileTypeUtil;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import it.unimi.dsi.fastutil.objects.Object2ReferenceMap;
import net.minecraft.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

public class ModelButton extends Button {

    private static final Identifier ICON_TEXTURE = Identifier.fromNamespaceAndPath(YesSteveModel.MOD_ID, "texture/icon.png");

    public final boolean isStarred;

    private final int backgroundColor;

    public final ModelAssembly renderContext;

    public final PlayerPreviewEntity modelIdHolder;

    private final String modelId;

    private final String modelName;

    private final String authorName;

    private final double animationDuration;

    private final boolean disablePreviewRotation;

    private final Component displayName;

    @Nullable
    private final Consumer<String> selectionCallback;

    @Nullable
    private IResourceLocatable backgroundTexture;

    @Nullable
    private IResourceLocatable foregroundTexture;

    @Nullable
    private String cachedLanguage;

    @Nullable
    private List<Component> tooltipLines;

    @Nullable
    private List<Component> detailedTooltipLines;

    private long lastHoverTime;

    public ModelButton(int x, int y, boolean isAuthLocked, PlayerPreviewEntity playerPreviewEntity, ModelAssembly textureRegistry) {
        this(x, y, isAuthLocked, playerPreviewEntity, textureRegistry, null);
    }

    public ModelButton(int x, int y, boolean isAuthLocked, PlayerPreviewEntity playerPreviewEntity,
                       ModelAssembly textureRegistry, @Nullable Consumer<String> selectionCallback) {
        super(x, y, 52, 90, createDisplayName(playerPreviewEntity, textureRegistry), button -> {
        }, DEFAULT_NARRATION);
        this.selectionCallback = selectionCallback;
        this.backgroundTexture = null;
        this.foregroundTexture = null;
        this.tooltipLines = null;
        this.detailedTooltipLines = null;
        this.lastHoverTime = -1L;
        this.isStarred = isAuthLocked;
        this.backgroundColor = isAuthLocked ? 2130706432 : -12369342;
        this.renderContext = textureRegistry;
        this.modelIdHolder = playerPreviewEntity;
        this.disablePreviewRotation = textureRegistry.getModelData().getModelProperties().isDisablePreviewRotation();
        this.displayName = Component.literal(FileTypeUtil.getNameWithoutArchiveExtension(playerPreviewEntity.getModelId()));
        this.backgroundTexture = textureRegistry.getTextureRegistry().getGuiBackground() == null ? null : UploadManager.getOrCreateLocatableWithSize(textureRegistry.getTextureRegistry().getGuiBackground(), true, 200);
        this.foregroundTexture = textureRegistry.getTextureRegistry().getGuiForeground() == null ? null : UploadManager.getOrCreateLocatableWithSize(textureRegistry.getTextureRegistry().getGuiForeground(), true, 200);
        Object2ReferenceMap<String, Animation> object2ReferenceMapM3399xe6e508ff = textureRegistry.getAnimationBundle().getMainAnimations();
        if (object2ReferenceMapM3399xe6e508ff.containsKey("hover")) {
            this.modelId = "hover";
        } else {
            this.modelId = "empty";
        }
        if (object2ReferenceMapM3399xe6e508ff.containsKey("hover_fadeout")) {
            this.modelName = "hover_fadeout";
            this.animationDuration = object2ReferenceMapM3399xe6e508ff.get("hover_fadeout").animationLength * 50.0f;
        } else {
            this.modelName = "empty";
            this.animationDuration = 0.0d;
        }
        if (object2ReferenceMapM3399xe6e508ff.containsKey("focus")) {
            this.authorName = "focus";
        } else {
            this.authorName = "empty";
        }
    }

    private static MutableComponent createDisplayName(PlayerPreviewEntity previewEntity, ModelAssembly modelAssembly) {
        Metadata metadata2 = modelAssembly.getModelData().getExtraInfo();
        if (metadata2 == null || StringUtils.isBlank(metadata2.getName())) {
            return Component.literal(FileTypeUtil.getNameWithoutArchiveExtension(previewEntity.getModelId()));
        }
        return Component.literal(ModelMetadataPresenter.getLocalizedModelString(modelAssembly, "metadata.name", metadata2.getName()));
    }

    public Component getMessage() {
        if (GeneralConfig.SHOW_MODEL_ID_FIRST.get().booleanValue()) {
            return this.displayName;
        }
        return super.getMessage();
    }

    @Override
    public void onPress(InputWithModifiers input) {
        if (selectionCallback != null) {
            if (!isStarred && modelIdHolder.getModelAssembly() != null) {
                String texture = modelIdHolder.getWantedTextureName();
                selectionCallback.accept(modelIdHolder.getModelId() + "|" + (texture == null ? "" : texture));
            }
            return;
        }
        if (this.isStarred) {
            return;
        }
        LocalPlayer localPlayer = Minecraft.getInstance().player;
        if (localPlayer == null) {
            return;
        }
        try {
            PlayerCapability.get(localPlayer).ifPresent(this::switchPlayerToThisModel);
        } catch (Throwable failure) {
            YesSteveModel.LOGGER.error("[YSM] failed to switch model {}", this.modelIdHolder.getModelId(), failure);
        }
    }

    private void switchPlayerToThisModel(com.elfmcys.yesstevemodel.capability.PlayerCapability cap) {
        ModelAssembly assembly = this.modelIdHolder.getModelAssembly();
        if (assembly == null || assembly.getModelData() == null) {
            YesSteveModel.LOGGER.warn("[YSM] model is not ready to equip: {}", this.modelIdHolder.getModelId());
            return;
        }
        String textureName = safeTextureName();
        if (textureName == null) {
            YesSteveModel.LOGGER.warn("[YSM] model has no texture: {}", this.modelIdHolder.getModelId());
            return;
        }
        if (NetworkHandler.isClientConnected()) {
            if (cap.hasMolangVars(assembly.getModelData().getHashId())) {
                cap.initModelWithTexture(this.modelIdHolder.getModelId(), textureName);
                ClientModelManager.sendPick(cap.getModelId(), textureName);
                return;
            }
            ClientModelManager.sendPick(this.modelIdHolder.getModelId(), textureName);
            return;
        }
        cap.initModelWithTexture(this.modelIdHolder.getModelId(), textureName);
        ClientModelManager.sendPick(cap.getModelId(), textureName); // nothing is sent yet, but perhaps later
    }

    @Nullable
    private String safeTextureName() {
        try {
            String textureName = this.modelIdHolder.getWantedTextureName();
            return StringUtils.isBlank(textureName) ? null : textureName;
        } catch (RuntimeException failure) {
            YesSteveModel.LOGGER.warn("[YSM] model texture lookup failed: {}", this.modelIdHolder.getModelId(), failure);
            return null;
        }
    }

    public void extractContents(GuiGraphicsExtractor guiGraphics, int mouseX, int mouseY, float partialTick) {
        AnimationTracker c0117x8455a741Mo1262xaffeef43 = this.modelIdHolder.getAnimationStateMachine();
        if (isHovered()) {
            this.lastHoverTime = Util.getMillis();
            c0117x8455a741Mo1262xaffeef43.setPreviousAnimation(this.modelId);
        } else if (Util.getMillis() - this.lastHoverTime < this.animationDuration) {
            c0117x8455a741Mo1262xaffeef43.setPreviousAnimation(this.modelName);
        } else {
            c0117x8455a741Mo1262xaffeef43.setPreviousAnimation("empty");
        }
        if (isFocused()) {
            c0117x8455a741Mo1262xaffeef43.setQueuedAnimation(this.authorName);
        } else {
            c0117x8455a741Mo1262xaffeef43.setQueuedAnimation("empty");
        }
        Minecraft minecraft = Minecraft.getInstance();
        Font font = minecraft.font;
        int x = getX();
        int y = getY();
        guiGraphics.fillGradient(x, y, x + this.width, y + this.height, this.backgroundColor, this.backgroundColor);
        if (this.backgroundTexture != null) {
            guiGraphics.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, this.backgroundTexture.getResourceLocation().get(), x, y, 0.0f, 0.0f, this.width, this.height, this.width, this.height);
        }

        guiGraphics.enableScissor(x, y, x + this.width, (y + this.height) - 20);

        try {
            ModelPreviewRenderer.submitLivingEntityPreview(
                    guiGraphics,
                    x, y, x + this.width, y + 76,
                    30,
                    minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false),
                    this.modelIdHolder,
                    this.disablePreviewRotation,
                    true
            );
        } catch (Throwable failure) {
            YesSteveModel.LOGGER.error("[YSM] skipped broken model preview {}", this.modelIdHolder.getModelId(), failure);
        } finally {
            guiGraphics.disableScissor();
        }

        if (this.foregroundTexture != null) {
            guiGraphics.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, this.foregroundTexture.getResourceLocation().get(), x, y, 0.0f, 0.0f, this.width, this.height, this.width, this.height);
        }

        List listSplit = font.split(getMessage(), 45);
        if (listSplit.size() > 1) {
            guiGraphics.centeredText(font, (FormattedCharSequence) listSplit.get(0), x + (this.width / 2), (y + this.height) - 19, 0xFFF3F0E0);
            guiGraphics.centeredText(font, (FormattedCharSequence) listSplit.get(1), x + (this.width / 2), (y + this.height) - 10, 0xFFF3F0E0);
        } else {
            guiGraphics.centeredText(font, getMessage(), x + (this.width / 2), (y + this.height) - 15, 0xFFF3F0E0);
        }

        if (!this.isStarred && isHoveredOrFocused()) {
            guiGraphics.fillGradient(x, y + 1, x + 1, (y + this.height) - 1, -790560, -790560);
            guiGraphics.fillGradient(x, y, x + this.width, y + 1, -790560, -790560);
            guiGraphics.fillGradient((x + this.width) - 1, y + 1, x + this.width, (y + this.height) - 1, -790560, -790560);
            guiGraphics.fillGradient(x, (y + this.height) - 1, x + this.width, y + this.height, -790560, -790560);
        }

        if (this.isStarred) {
            guiGraphics.fillGradient(x, y, x + this.width, y + this.height, -1625152990, -1625152990);
        }
        if (minecraft.player != null) {
            StarModelsCapability.get(minecraft.player).ifPresent(cap -> {
                if (cap.containsModel(this.modelIdHolder.getModelId())) {
                    guiGraphics.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, ICON_TEXTURE, (x + this.width) - 14, y, 16.0f, 0.0f, 16, 16, 256, 256);
                }
            });
        }

    }

    /** The game breaks no lines of a hint; what a model says about itself can be wider than the page. */
    private static void showHint(GuiGraphicsExtractor guiGraphics, List<Component> hint, int mouseX, int mouseY) {
        Font font = Minecraft.getInstance().font;
        int width = guiGraphics.guiWidth() - 24;
        List<FormattedCharSequence> lines = new ArrayList<>();
        hint.forEach(line -> lines.addAll(font.split(line, width)));
        int most = Math.max(1, (guiGraphics.guiHeight() - 12) / 10);
        if (lines.size() > most) {
            lines.subList(most - 1, lines.size()).clear();
            lines.add(FormattedCharSequence.forward("…", Style.EMPTY));
        }
        guiGraphics.setTooltipForNextFrame(font, lines, mouseX, mouseY);
    }

    public void renderTooltip(GuiGraphicsExtractor guiGraphics, Screen screen, int mouseX, int mouseY) {
        if (isHovered()) {
            String selected = Minecraft.getInstance().getLanguageManager().getSelected();
            if (!Objects.equals(this.cachedLanguage, selected)) {
                this.cachedLanguage = selected;
                this.detailedTooltipLines = null;
                this.tooltipLines = null;
            }
            if (rip.ysm.compat.mc.McClient.isKeyDown(InputConstants.KEY_LSHIFT) || rip.ysm.compat.mc.McClient.isKeyDown(InputConstants.KEY_RSHIFT)) {
                if (this.detailedTooltipLines == null) {
                    this.detailedTooltipLines = ModelMetadataPresenter.buildModelTooltip(this.renderContext, selected, this.modelIdHolder.getModelId(), true);
                }
                showHint(guiGraphics, this.detailedTooltipLines, mouseX, mouseY);
            } else {
                if (this.tooltipLines == null) {
                    this.tooltipLines = ModelMetadataPresenter.buildModelTooltip(this.renderContext, selected, this.modelIdHolder.getModelId(), false);
                }
                showHint(guiGraphics, this.tooltipLines, mouseX, mouseY);
            }
        }
    }

    public boolean clicked(double mouseX, double mouseY) {
        return !this.isStarred && this.active && this.visible && this.isMouseOver(mouseX, mouseY);
    }
}