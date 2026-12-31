package com.elfmcys.yesstevemodel.client.entity;

import com.elfmcys.yesstevemodel.geckolib3.core.controller.controllers.PlayerAnimationController;
import com.elfmcys.yesstevemodel.client.animation.molang.MolangEventDispatcher;
import com.elfmcys.yesstevemodel.client.model.ModelAssembly;
import com.elfmcys.yesstevemodel.geckolib3.core.event.predicate.AnimationEvent;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.value.IValue;
import com.elfmcys.yesstevemodel.geckolib3.core.enums.AnimationState;
import com.elfmcys.yesstevemodel.molang.runtime.Struct;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.network.message.C2SPlayAnimationPacket;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

import java.util.List;

public abstract class CustomPlayerEntity extends LivingAnimatable<Player> implements RoamingPropertyHolder {

    public final boolean isLocalPlayer;

    public boolean isModelSwitching;

    public String selectedModelId;

    public boolean isDisabled;

    private List<IValue> syncIValues;

    @Nullable
    private String pendingModelSwitchId;

    public CustomPlayerEntity(Player player, boolean isLocalPlayer, boolean isActive) {
        super(player, isActive);
        this.isModelSwitching = false;
        this.selectedModelId = "idle";
        this.isDisabled = false;
        this.syncIValues = null;
        this.pendingModelSwitchId = null;
        this.isLocalPlayer = isLocalPlayer;
        if (player instanceof LocalPlayer) {
            markModelInitialized();
        }
    }

    @Override
    public void registerAnimationControllers() {
        getModelAssembly().getAnimationBundle().getPlayerControllerInstaller().accept(this);
    }

    @Override
    public void resetModel() {
        super.resetModel();
        this.syncIValues = null;
        this.pendingModelSwitchId = null;
    }

    @Override
    public void reset() {
        super.reset();
        this.isModelSwitching = false;
        this.selectedModelId = "idle";
        this.isDisabled = false;
    }

    @Override
    public boolean shouldSkipAnimation(AnimationEvent<?> event) {
        if (!this.isLocalPlayer) {
            return !com.elfmcys.yesstevemodel.client.renderer.ModelPreviewRenderer.isPreview();
        }
        return event.isFirstPerson();
    }

    @Override
    public boolean supportsAsync() {
        return this.isLocalPlayer;
    }

    @Override
    @Nullable
    public Struct getServerVarContainer() {
        return null;
    }

    public boolean isLocalPlayerModel() {
        return this.isLocalPlayer;
    }

    @Override
    public void onModelLoaded(ModelAssembly context) {
        super.onModelLoaded(context);
        this.syncIValues = context.getExpressionCache().getEvents().get(MolangEventDispatcher.SYNC);
        if (this.pendingModelSwitchId != null) {
            String modelSwitchId = this.pendingModelSwitchId;
            this.pendingModelSwitchId = null;
            requestModelSwitch(modelSwitchId);
        }
    }

    /**
     * When a model finishes loading, {@code refreshModel} applies the pending action in {@link #onModelLoaded} and only then
     * (re)builds the animation controllers, whose reset() cleared that action again. Anything that arrived while the model was
     * loading was lost, e.g. an NPC's standing animation for every viewer coming into range. Carry it over the rebuild.
     */
    @Override
    public void initAnimationControllers(@org.jetbrains.annotations.NotNull com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel model,
                                         it.unimi.dsi.fastutil.objects.Object2ReferenceMap<String, List<IValue>> events) {
        String action = currentOrPendingAction();
        super.initAnimationControllers(model, events);
        if (action != null && !action.isEmpty() && !"idle".equals(action)) {
            this.pendingModelSwitchId = null;
            requestModelSwitch(action);
        }
    }

    public void requestModelSwitch(String str) {
        if (!isModelReady()) {
            this.pendingModelSwitchId = str;
            this.isModelSwitching = false;
            return;
        }
        if (getAnimation(str) != null) {
            this.selectedModelId = str;
            this.isModelSwitching = true;
            this.isDisabled = true;
            return;
        }
        if (Boolean.getBoolean("ysm.debug.npc")) {
            com.elfmcys.yesstevemodel.YesSteveModel.LOGGER.info("[YSM][npc] action '{}' not found in the model; switch dropped", str);
        }
        this.isModelSwitching = false;
    }

    public void enableModel() {
        this.isDisabled = false;
    }

    public boolean isModelSwitching() {
        return this.isModelSwitching;
    }

    public boolean isDisabledState() {
        return this.isDisabled;
    }

    public String getSelectedModelId() {
        return this.selectedModelId;
    }

    /** The action playing now, or the one waiting for the model to finish loading; null when there is none. */
    @Nullable
    public String currentOrPendingAction() {
        return this.isModelSwitching ? this.selectedModelId : this.pendingModelSwitchId;
    }

    public void clearModelSwitch() {
        this.pendingModelSwitchId = null;
        this.isModelSwitching = false;
    }

    /**
     * Carries the action another capability is playing (or waiting to play once its model is ready)
     * over to this one. Used when the player entity object is replaced (respawn clone / dimension
     * change) so the action does not silently reset to the default pose.
     */
    public void copyActionFrom(CustomPlayerEntity other) {
        if (other == null || other == this) {
            return;
        }
        String action = other.isModelSwitching ? other.selectedModelId : other.pendingModelSwitchId;
        if (action != null && !action.isEmpty() && !"idle".equals(action)) {
            requestModelSwitch(action);
        }
    }

    @Override
    public void setupAnim(float seekTime, boolean isFirstPerson) {
        super.setupAnim(seekTime, isFirstPerson);
        getEvaluationContext().setRoamingProperties(getServerVarContainer());
    }

    @Override
    public void afterSetupAnim(float seekTime, boolean isFirstPerson) {
        super.afterSetupAnim(seekTime, isFirstPerson);
        if (this.isLocalPlayer && isFirstPerson && isModelSwitching() && getAnimationState(PlayerAnimationController.CAP_CONTROLLER_KEY) == AnimationState.IDLE) {
            clearModelSwitch();
            if (NetworkHandler.isClientConnected()) {
                NetworkHandler.sendToServer(C2SPlayAnimationPacket.createDefault());
            }
        }
    }

    public void executeAnimationExpression(FloatArrayList floatArrayList) {
        if (this.syncIValues != null) {
            executeExpression(MolangEventDispatcher.createExpression(this.syncIValues, floatArrayList), true, false, null);
        }
    }

    /** The same for a packet of another client. */
    public void executeRemoteAnimationExpression(FloatArrayList floatArrayList) {
        if (this.syncIValues != null) {
            executeRemoteExpression(MolangEventDispatcher.createExpression(this.syncIValues, floatArrayList));
        }
    }
}
