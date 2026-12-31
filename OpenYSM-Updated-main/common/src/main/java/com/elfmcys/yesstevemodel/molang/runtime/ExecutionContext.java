package com.elfmcys.yesstevemodel.molang.runtime;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.molang.parser.ast.Expression;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public interface ExecutionContext<TEntity> {
    TEntity entity();

    @Nullable
    Object eval(@NotNull Expression expression2);

    @Nullable
    Object evalAll(@NotNull Iterable<Expression> iterable, boolean z);

    /**
     * To be asked before anything a script can repeat as often as it likes: takes up to {@code wanted} steps from what the running script may
     * still do and returns how many there were. Fewer than wanted means the script is being stopped.
     */
    default int takeSteps(int wanted) {
        return Math.max(wanted, 0);
    }

    @Nullable
    default Object evalSafe(@NotNull Expression expression2) {
        try {
            return eval(expression2);
        } catch (Exception e) {
            YesSteveModel.LOGGER.debug("Failed to evaluate molang expression.", e);
            return null;
        }
    }

    @Nullable
    default Object evalAllSafe(@NotNull Iterable<Expression> iterable, boolean z) {
        try {
            return evalAll(iterable, z);
        } catch (Exception e) {
            YesSteveModel.LOGGER.debug("Failed to evaluate molang expression.", e);
            return null;
        }
    }
}