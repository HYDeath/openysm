package com.elfmcys.yesstevemodel.geckolib3.core.keyframe.bone;

import com.elfmcys.yesstevemodel.geckolib3.core.util.MathUtil;
import com.elfmcys.yesstevemodel.molang.runtime.ExpressionEvaluator;
import org.joml.Vector3f;

public class LinearKeyFrame extends BoneKeyFrame {

    private final Vector3v endPoint;

    private final Vector3v postPoint;

    public LinearKeyFrame(float startTick, float totalTick, Vector3v beginPoint, Vector3v endPoint, Vector3v postPoint) {
        super(startTick, totalTick, beginPoint);
        this.endPoint = endPoint;
        this.postPoint = postPoint;
    }

    @Override
    public void evaluate(ExpressionEvaluator<?> evaluator, float percentCompleted, Vector3f out) {
        if (isBegin(percentCompleted)) {
            out.set(this.beginPoint.eval(evaluator));
            return;
        }
        if (isEnd(percentCompleted)) {
            out.set(this.postPoint.eval(evaluator));
            return;
        }
        Vector3f begin = this.beginPoint.eval(evaluator);
        Vector3f end = this.endPoint.eval(evaluator);
        MathUtil.lerpValues(percentCompleted, begin, end, out);
    }
}