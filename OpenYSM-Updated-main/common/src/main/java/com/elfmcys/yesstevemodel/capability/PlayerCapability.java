package com.elfmcys.yesstevemodel.capability;

import com.elfmcys.yesstevemodel.client.animation.molang.struct.RoamingStruct;
import com.elfmcys.yesstevemodel.client.animation.molang.struct.RoamingSyncBatch;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import rip.ysm.compat.bettercombat.BetterCombatCompat;
import com.elfmcys.yesstevemodel.client.event.LocalPlayerBodyPolicy;
import rip.ysm.compat.firstperson.FirstPersonCompat;
import com.elfmcys.yesstevemodel.client.entity.PlayerEntityFrameState;
import com.elfmcys.yesstevemodel.client.entity.LivingAnimatable;
import com.elfmcys.yesstevemodel.client.model.ModelAssembly;
import com.elfmcys.yesstevemodel.client.entity.CustomPlayerEntity;
import com.elfmcys.yesstevemodel.client.gui.custom.PlainSwitches;
import com.elfmcys.yesstevemodel.geckolib3.geo.animated.AnimatedGeoModel;
import com.elfmcys.yesstevemodel.geckolib3.core.AnimatableEntity;
import com.elfmcys.yesstevemodel.geckolib3.core.event.predicate.AnimationEvent;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.util.StringPool;
import com.elfmcys.yesstevemodel.geckolib3.core.processor.IBone;
import com.elfmcys.yesstevemodel.molang.runtime.Int2FloatOpenHashMapStruct;
import com.elfmcys.yesstevemodel.molang.runtime.Struct;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.network.message.C2SCompleteFeedbackPacket;
import com.elfmcys.yesstevemodel.network.message.FeedbackData;
import dev.architectury.injectables.annotations.ExpectPlatform;
import it.unimi.dsi.fastutil.ints.Int2FloatMap;
import it.unimi.dsi.fastutil.ints.Int2FloatMaps;
import it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2FloatArrayMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;
import java.util.Set;

@Environment(EnvType.CLIENT)
public final class PlayerCapability extends CustomPlayerEntity {

    @ExpectPlatform
    public static Optional<PlayerCapability> get(Player player) {
        throw new AssertionError();
    }

    @ExpectPlatform
    public static Optional<PlayerCapability> get(Entity entity) {
        throw new AssertionError();
    }

    @ExpectPlatform
    public static void collectActiveModelIds(Set<String> out) {
        throw new AssertionError();
    }

    @ExpectPlatform
    public static void clearClientStore() {
        throw new AssertionError();
    }

    /** Settings are kept for this many models of one player. */
    private static final int MAX_MODELS_WITH_SETTINGS = 256;

    private final Int2ReferenceOpenHashMap<MolangVarHolder> molangVarsMap;

    private int currentModelHashId;

    private volatile Struct serverVarContainer;

    /** The names of the plain switches of the model; null when nobody has asked for them. */
    private int[] switches;

    private volatile String taczAction;
    private volatile long taczActionUntil;

    public PlayerCapability(Player player) {
        super(player, player instanceof LocalPlayer, true);
        this.molangVarsMap = new Int2ReferenceOpenHashMap<>(8);
    }

    @Override
    public PlayerEntityFrameState createPositionTracker(Player player) {
        return new PlayerEntityFrameState(player, player instanceof LocalPlayer);
    }

    @Override
    public PlayerEntityFrameState getPositionTracker() {
        return (PlayerEntityFrameState) super.getPositionTracker();
    }

    @Nullable
    public Struct getServerVarContainer() {
        return this.serverVarContainer;
    }

    public void setTaczAction(String action, long durationMillis) {
        this.taczAction = action;
        this.taczActionUntil = System.currentTimeMillis() + Math.max(1L, durationMillis);
    }

    public String getTaczAction() {
        String action = this.taczAction;
        if (action == null || System.currentTimeMillis() >= this.taczActionUntil) {
            this.taczAction = null;
            return null;
        }
        return action;
    }

    @Override
    public void onModelLoaded(ModelAssembly context) {
        super.onModelLoaded(context);
        this.currentModelHashId = getModelAssembly().getModelData().getHashId();
        this.switches = null;
    }

    @Override
    public void clearModel() {
        this.currentModelHashId = 0;
        super.clearModel();
    }

    @Override
    public void setCurrentModel(AnimatedGeoModel model) {
        super.setCurrentModel(model);
        MolangVarHolder varHolder = this.molangVarsMap.get(this.currentModelHashId);
        if (varHolder != null && varHolder.currentVars != null) {
            if (isLocalPlayerModel()) {
                this.serverVarContainer = new RoamingStruct(this.currentModelHashId, varHolder.currentVars);
                return;
            } else {
                this.serverVarContainer = new Int2FloatOpenHashMapStruct(varHolder.currentVars);
                return;
            }
        }
        this.serverVarContainer = null;
    }

    @Override
    public void reset() {
        this.taczAction = null;
        this.taczActionUntil = 0L;
        this.serverVarContainer = null;
        super.reset();
    }

    @Override
    public void applyHeadTracking(AnimationEvent<? extends AnimatableEntity<Player>> event, boolean wasAnimEvaluated) {
        super.applyHeadTracking(event, wasAnimEvaluated);
        AnimatedGeoModel model2 = getCurrentModel();
        if (model2 == null || !isLocalPlayerModel()) {
            return;
        }
        boolean eyeBody = LocalPlayerBodyPolicy.hideHeadForEyeBody();
        boolean thirdPersonBody = eyeBody || !event.isFirstPerson();
        if (thirdPersonBody && FirstPersonCompat.isLoaded()) {
            if (model2.viewLocatorBone() != null) {
                FirstPersonCompat.setCameraDistance(model2.viewLocatorBone().getPivotY() * getWidthScale());
            } else if (wasAnimEvaluated && !model2.headBones().isEmpty()) {
                IBone bone = model2.headBones().get(model2.headBones().size() - 1);
                FirstPersonCompat.setCameraDistance(bone == null ? 24.0f : bone.getPivotY() * getWidthScale());
            }
        }
        boolean hideHead = eyeBody || (thirdPersonBody && FirstPersonCompat.isLoaded() && FirstPersonCompat.shouldHideHead());
        if (hideHead && model2.allHeadBone() != null) {
            model2.allHeadBone().setHidden(true);
            LocalPlayerBodyPolicy.noteHeadHidden();
        }
    }

    @Override
    public void resetHeadTracking(boolean wasAnimEvaluated) {
        super.resetHeadTracking(wasAnimEvaluated);
        AnimatedGeoModel model2 = getCurrentModel();
        if (model2 != null && isLocalPlayerModel() && model2.allHeadBone() != null) {
            boolean hiddenByEyeBody = LocalPlayerBodyPolicy.consumeHeadHidden();
            if (FirstPersonCompat.isLoaded() || BetterCombatCompat.isLoaded() || hiddenByEyeBody) {
                model2.allHeadBone().setHidden(false);
            }
        }
    }

    public void updateMolangVars(int i, Int2FloatOpenHashMap int2FloatOpenHashMap) {
        MolangVarHolder varHolder = this.molangVarsMap.computeIfAbsent(i, i2 -> {
            return new MolangVarHolder();
        });
        if (isLocalPlayerModel()) {
            if (varHolder.currentVars == null) {
                varHolder.currentVars = int2FloatOpenHashMap;
                varHolder.applyPendingDeltas();
                if (i == this.currentModelHashId) {
                    this.serverVarContainer = new RoamingStruct(i, int2FloatOpenHashMap);
                    clearAnimationControllers();
                    return;
                }
                return;
            }
            return;
        }
        varHolder.currentVars = int2FloatOpenHashMap;
        varHolder.applyPendingDeltas();
        if (i == this.currentModelHashId) {
            this.serverVarContainer = new Int2FloatOpenHashMapStruct(int2FloatOpenHashMap);
        }
    }

    public boolean hasMolangVars(int i) {
        return this.molangVarsMap.containsKey(i);
    }

    private void applyMolangDelta(int i, Int2FloatMap int2FloatMap) {
        if (i == this.currentModelHashId && this.entity.getVehicle() != null && this.entity.getVehicle().getFirstPassenger() == this.entity) {
            VehicleCapability.get(this.entity.getVehicle()).ifPresent(cap -> {
                cap.updateFloatMap(int2FloatMap);
            });
        }
    }

    public void enqueueMolangDelta(int i, Int2FloatMap int2FloatMap) {
        if (!isLocalPlayerModel() && !int2FloatMap.isEmpty()) {
            if (this.molangVarsMap.size() >= MAX_MODELS_WITH_SETTINGS && !this.molangVarsMap.containsKey(i)) {
                return;
            }
            MolangVarHolder varHolder = this.molangVarsMap.computeIfAbsent(i, i2 -> {
                return new MolangVarHolder();
            });
            if (varHolder.currentVars != null) {
                Int2FloatOpenHashMapStruct.putAllLimited(varHolder.currentVars, int2FloatMap);
            } else {
                Int2FloatOpenHashMapStruct.putAllLimited(varHolder.pendingDeltas, int2FloatMap);
            }
            applyMolangDelta(i, int2FloatMap);
            if (i == this.currentModelHashId) {
                this.needsReset = true;
                this.lastTick = -1.0f;
                this.wasAnimationActiveLastTick = true;
            }
        }
    }

    public void tickAnimations() {
        if (isLocalPlayerModel() && this.currentModelHashId != 0) {
            Struct struct = this.serverVarContainer;
            if (struct instanceof RoamingStruct roamingStruct) {
                if (roamingStruct.hasPendingChanges()) {
                    RoamingSyncBatch syncBatch = roamingStruct.consumePendingBoneData();
                    applyMolangDelta(syncBatch.modelHashId(), syncBatch.changedVariables());
                    String[] strArr = new String[syncBatch.changedVariables().size()];
                    float[] fArr = new float[syncBatch.changedVariables().size()];
                    int i = 0;
                    ObjectIterator it = Int2FloatMaps.fastIterable(syncBatch.changedVariables()).iterator();
                    while (it.hasNext()) {
                        Int2FloatMap.Entry entry = (Int2FloatMap.Entry) it.next();
                        String str = StringPool.getString(entry.getIntKey());
                        if (str.length() <= RoamingStruct.MAX_VAR_NAME_LENGTH) {
                            strArr[i] = str;
                            fArr[i] = entry.getFloatValue();
                        } else {
                            strArr[i] = StringPool.EMPTY;
                            fArr[i] = 0.0f;
                        }
                        i++;
                    }
                    NetworkHandler.sendToServer(new C2SCompleteFeedbackPacket(new FeedbackData(this.currentModelHashId, new Object2FloatArrayMap(strArr, fArr), null, this.entity.getId())));
                }
            }
        }
    }

    public void copyFrom(PlayerCapability playerCapability) {
        // The other one keeps its settings: it may be a player who is still here (a page that shows them).
        playerCapability.molangVarsMap.int2ReferenceEntrySet().forEach(entry -> this.molangVarsMap.put(entry.getIntKey(), entry.getValue().copy()));
        initModelWithTexture(playerCapability.getModelId(), playerCapability.currentTextureName);
        setForceDisabled(playerCapability.isForceDisabled());
        // The action the player is playing (or about to play) must survive the entity replacement.
        copyActionFrom(playerCapability);
    }

    /**
     * For a figure on a page that shows {@code other}: takes over what the settings of the model switched on there, such as a hat.
     * {@link #copyFrom} and the packets carry only what a model keeps in {@code v.roaming}. Does nothing unless both wear the same model
     * and have started with it, so it may be called again and again. Nothing is sent. TACZ calls it by this name.
     */
    public void copySwitchesFrom(PlayerCapability other) {
        if (other == null || other == this || !isModelReady() || !other.isModelReady() || getModelAssembly() == null || getModelAssembly() != other.getModelAssembly()) {
            return;
        }
        if (!hasStarted() || !other.hasStarted() || isAtWork() || other.isAtWork()) {
            return;
        }
        if (this.switches == null) {
            this.switches = PlainSwitches.of(getModelAssembly().getModelData().getModelProperties().getExtraAnimationButtons().values());
        }
        getEvaluationContext().copyVariables(other.getEvaluationContext(), this.switches);
    }

    @Override
    @NotNull
    public LivingAnimatable<Player>.TexturedModelWrapper buildRenderShape(ModelAssembly modelAssembly, boolean isActive) {
        return new TexturedModelWrapper(modelAssembly, isActive, false, false, 600);
    }

    private static class MolangVarHolder {

        public volatile Int2FloatOpenHashMap currentVars;

        /** Changes that came before the full settings did. */
        public final Int2FloatOpenHashMap pendingDeltas = new Int2FloatOpenHashMap(4);

        private MolangVarHolder() {
        }

        private MolangVarHolder copy() {
            MolangVarHolder copy = new MolangVarHolder();
            copy.currentVars = this.currentVars == null ? null : new Int2FloatOpenHashMap(this.currentVars);
            copy.pendingDeltas.putAll(this.pendingDeltas);
            return copy;
        }

        public void applyPendingDeltas() {
            Int2FloatOpenHashMapStruct.putAllLimited(this.currentVars, this.pendingDeltas);
            this.pendingDeltas.clear();
        }
    }
}
