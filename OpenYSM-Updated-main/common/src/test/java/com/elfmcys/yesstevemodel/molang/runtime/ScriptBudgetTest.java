package com.elfmcys.yesstevemodel.molang.runtime;

import com.elfmcys.yesstevemodel.geckolib3.core.molang.util.StringPool;
import com.elfmcys.yesstevemodel.molang.MolangEngine;
import com.elfmcys.yesstevemodel.molang.parser.ParseException;
import com.elfmcys.yesstevemodel.molang.parser.ast.Expression;
import com.elfmcys.yesstevemodel.molang.runtime.binding.StandardBindings;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScriptBudgetTest {

    private int rounds;

    private final MolangEngine engine = MolangEngine.fromCustomBinding(name -> switch (name) {
        case "loop" -> StandardBindings.LOOP_FUNC;
        case "count" -> (Function) (context, arguments) -> (float) ++this.rounds;
        case "pause" -> (Function) (context, arguments) -> {
            LockSupport.parkNanos(60_000_000L);
            return (float) ++this.rounds;
        };
        case "sleep" -> (Function) (context, arguments) -> {
            LockSupport.parkNanos(1_000_000L);
            return (float) ++this.rounds;
        };
        case "dice" -> (Function) (context, arguments) -> (float) context.takeSteps(arguments.getAsInt(context, 0));
        default -> null;
    });

    private final ExpressionEvaluator<Object> evaluator = ExpressionEvaluator.evaluator(new Object());

    private int run(String script) throws ParseException {
        this.rounds = 0;
        List<Expression> parsed = this.engine.parse(script);
        this.evaluator.evalAll(parsed, true);
        return this.rounds;
    }

    @Test
    void oneFullLoopIsUntouched() throws ParseException {
        assertEquals(1024, run("loop(1024,{count();});"));
        assertEquals(1024, run("loop(5000,{count();});"));
        assertEquals(961, run("loop(31,{loop(31,{count();});});"));
    }

    @Test
    void nestedLoopsShareOneNumber() throws ParseException {
        long start = System.nanoTime();
        int done = run("loop(1024,{loop(1024,{loop(1024,{count();});});}); count();");
        assertTrue(done > 3000 && done <= ScriptBudget.MAX_STEPS, "rounds " + done);
        assertTrue(System.nanoTime() - start < 1_000_000_000L);
    }

    @Test
    void aStoppedScriptDoesNotGoOnAndTheNextOneStartsAfresh() throws ParseException {
        run("loop(1024,{loop(1024,{1;});}); count(); count();");
        assertEquals(0, this.rounds);
        assertEquals(1000, run("loop(1000,{count();});"));
    }

    @Test
    void otherRepeatedWorkCountsAsWell() throws ParseException {
        assertEquals(1, run("dice(4000); count();"));
        assertEquals(0, run("dice(2000000000); count();"));
        assertEquals(0, run("dice(3000); dice(3000); count();"));
    }

    @Test
    void scriptsOfOtherPlayersShareOneAllowance() throws ParseException {
        this.evaluator.setRemoteAllowance(new RemoteAllowance());
        assertEquals(1024, run("loop(1024,{count();});"));
        int all = 0;
        long start = System.nanoTime();
        for (int i = 0; i < 100; i++) {
            all += run("loop(1024,{count();});");
        }
        double seconds = (System.nanoTime() - start) / 1.0e9d;
        assertTrue(all <= RemoteAllowance.PER_SECOND * (1.0d + seconds), all + " rounds in " + seconds + " s");
        assertEquals(1, run("count();"));
        this.evaluator.setRemoteAllowance(null);
        assertEquals(1024, run("loop(1024,{count();});"));
    }

    @Test
    void deepAndEndlessExpressionsAreRefusedInsteadOfOverflowingTheStack() throws ParseException {
        assertThrows(ParseException.class, () -> this.engine.parse("(".repeat(15000) + "1" + ")".repeat(15000)));
        assertThrows(ParseException.class, () -> this.engine.parse("-".repeat(30000) + "1"));
        assertThrows(ParseException.class, () -> this.engine.parse("1" + "+1".repeat(15000)));
        assertThrows(ParseException.class, () -> this.engine.parse("1" + "?1:1".repeat(7000)));
        assertEquals(1, this.engine.parse("0?1:".repeat(900) + "5").size());
        assertEquals(1, this.engine.parse("(".repeat(100) + "1" + ")".repeat(100)).size());
        assertEquals(1, this.engine.parse("1" + "+1".repeat(1000)).size());
    }

    @Test
    void aPauseOfTheGameDoesNotCutTheScriptsOfAJoiningPlayer() throws ParseException {
        this.evaluator.setRemoteAllowance(new RemoteAllowance());
        for (int i = 0; i < 128; i++) {
            assertEquals(i == 40 ? 4 : 3, run(i == 40 ? "count(); pause(); count(); dice(12); count();" : "count(); dice(12); count(); count();"), "script " + i);
        }
        assertEquals(1, run("loop(100,{1;}); count();"), "the pause took no time from scripts with loops either");
    }

    @Test
    void slowCallsOfOtherPlayersRunOutOfTime() throws ParseException {
        this.evaluator.setRemoteAllowance(new RemoteAllowance());
        assertTrue(run("loop(500,{sleep();});") < 100, "calls " + this.rounds);
        assertEquals(1, run("count();"));
        this.evaluator.setRemoteAllowance(null);
        assertEquals(120, run("loop(120,{sleep();});"), "scripts of the model itself have no clock");
    }

    @Test
    void allScriptsOfOneAnimationStepTogetherHaveALimitToo() throws ParseException {
        int all = 0;
        for (int i = 0; i < 100; i++) {
            all += run("loop(1024,{count();});");
        }
        assertTrue(all <= ScriptBudget.MAX_STEPS_PER_FRAME && all > ScriptBudget.MAX_STEPS_PER_FRAME - 1024, "rounds " + all);
    }

    @Test
    void structsStopGrowing() {
        HashMapStruct struct = new HashMapStruct();
        for (int i = 1; i <= 1000; i++) {
            struct.putProperty(i, 1.0f);
        }
        assertEquals(Struct.MAX_FIELDS, struct.size());
        struct.putProperty(1, 2.0f);
        assertEquals(2.0f, struct.getProperty(1));
        assertEquals(Struct.MAX_FIELDS, struct.copy().size());
    }

    @Test
    void anotherPlayerCannotBringInNamesWithoutEnd() {
        int[] left = {1};
        assertThrows(IllegalStateException.class, () -> StringPool.withNewNames(() -> left[0]-- > 0, () -> {
            StringPool.computeIfAbsent("budget-test-first");
            return StringPool.computeIfAbsent("budget-test-second");
        }));
        assertTrue(StringPool.getName("budget-test-first") != StringPool.NONE);
        assertEquals(StringPool.NONE, StringPool.getName("budget-test-second"));
        assertTrue(StringPool.computeIfAbsent("budget-test-second") != StringPool.NONE, "the limit ends with the packet");
    }
}
