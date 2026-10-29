package com.elfmcys.yesstevemodel.geckolib3.core.keyframe.bone;

import com.elfmcys.yesstevemodel.molang.runtime.ExpressionEvaluator;
import org.joml.Vector3f;

public class TransitionKeyFrame extends BoneKeyFrame {

    private final Vector3v postPoint;

    public TransitionKeyFrame(float firstStartTick, Vector3v firstPoint, Vector3v postPoint) {
        super(0.0f, firstStartTick, firstPoint);
        this.postPoint = postPoint;
    }

    @Override
    public void evaluate(ExpressionEvaluator<?> evaluator, float percentCompleted, Vector3f out) {
        out.set(isEnd(percentCompleted) ? this.postPoint.eval(evaluator) : this.beginPoint.eval(evaluator));
    }

    public void evaluate(ExpressionEvaluator<?> evaluator, Vector3f out) {
        out.set(this.beginPoint.eval(evaluator));
    }
}