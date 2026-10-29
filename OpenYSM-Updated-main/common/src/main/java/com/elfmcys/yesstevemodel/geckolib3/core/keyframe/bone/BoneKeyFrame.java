package com.elfmcys.yesstevemodel.geckolib3.core.keyframe.bone;

import com.elfmcys.yesstevemodel.molang.runtime.ExpressionEvaluator;
import org.joml.Vector3f;

public abstract class BoneKeyFrame {

    public final float startTick;
    public final float totalTick;
    public final float endTick;
    public final Vector3v beginPoint;

    public BoneKeyFrame(float startTick, float totalTick, Vector3v beginPoint) {
        this.startTick = startTick;
        this.totalTick = totalTick;
        this.endTick = startTick + totalTick;
        this.beginPoint = beginPoint;
    }

    /**
     * Writes the sampled value into {@code out}. Keyframes are shared by every player using the
     * model, so implementations must not keep the result on the keyframe itself.
     */
    public abstract void evaluate(ExpressionEvaluator<?> evaluator, float percentCompleted, Vector3f out);

    public Vector3f evaluate(ExpressionEvaluator<?> evaluator, float percentCompleted) {
        Vector3f out = new Vector3f();
        evaluate(evaluator, percentCompleted, out);
        return out;
    }

    public float getStartTick() {
        return this.startTick;
    }

    public float getTotalTick() {
        return this.totalTick;
    }

    public float getEndTick() {
        return this.endTick;
    }

    // TODO 可能存在精度问题
    // https://github.com/TartaricAcid/TouhouLittleMaid/blob/1.20/src/main/java/com/github/tartaricacid/touhoulittlemaid/geckolib3/core/keyframe/bone/BoneKeyFrame.java#L38
    public static boolean isBegin(float percentCompleted) {
        return percentCompleted < 0.00001f;
    }

    public static boolean isEnd(float percentCompleted) {
        return percentCompleted > 0.99999f;
    }
}