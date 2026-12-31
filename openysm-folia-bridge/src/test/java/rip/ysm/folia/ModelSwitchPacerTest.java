package rip.ysm.folia;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelSwitchPacerTest {

    private long millis;
    private final ModelSwitchPacer pacer = new ModelSwitchPacer(new TokenBucket(ModelSwitchPacer.ANSWERS_PER_SECOND, ModelSwitchPacer.ANSWER_BURST, () -> millis * 1_000_000L));
    private String worn = "";
    private String seen = "";
    private int answers;
    private long answerAt = -1L;

    private void pick(String model) {
        worn = model;
        long delay = pacer.request(ModelSwitchPacer.CHANGED);
        if (delay == 0L) {
            answer();
        } else if (delay > 0L) {
            assertEquals(-1L, answerAt, "only one answer may wait");
            answerAt = millis + delay;
        }
    }

    private void answer() {
        assertEquals(ModelSwitchPacer.CHANGED, pacer.take());
        seen = worn;
        answers++;
    }

    private void pass(int time) {
        for (int i = 0; i < time; i++) {
            millis++;
            if (millis == answerAt) {
                answerAt = -1L;
                answer();
            }
        }
    }

    @Test
    void aHundredSwitchesInASecondAreAHandfulOfAnswersAndTheLastOneWins() {
        for (int i = 0; i < 100; i++) {
            pick(i % 2 == 0 ? "a" : "b");
            pass(10);
        }
        assertTrue(answers >= 5 && answers <= 7, "answers in the first second: " + answers);
        pass(1000);
        assertEquals("b", seen);
        assertTrue(answers <= 7, "nothing is sent after the last pick has arrived: " + answers);
    }

    @Test
    void aLongFloodStaysAtThreeASecond() {
        for (int i = 0; i < 6000; i++) {
            pick("m" + i);
            pass(10);
        }
        assertTrue(answers <= 3 * 60 + 4, "answers in a minute: " + answers);
        pass(1000);
        assertEquals("m5999", seen);
    }

    @Test
    void switchingInTheMenuIsAnsweredAtOnce() {
        for (int i = 0; i < 40; i++) {
            pick("m" + i);
            assertEquals("m" + i, seen);
            pass(350);
        }
        pass(1000);
        pick("x");
        pick("y");
        pick("z");
        assertEquals("z", seen, "three quick clicks");
    }

    @Test
    void theReasonsOfMergedSwitchesAddUp() {
        for (int i = 0; i < 3; i++) {
            assertEquals(0L, pacer.request(ModelSwitchPacer.REFUSED));
            assertEquals(ModelSwitchPacer.REFUSED, pacer.take());
        }
        assertTrue(pacer.request(ModelSwitchPacer.REFUSED) > 0L);
        assertEquals(-1L, pacer.request(ModelSwitchPacer.CHANGED));
        assertEquals(-1L, pacer.request(0));
        assertEquals(ModelSwitchPacer.CHANGED | ModelSwitchPacer.REFUSED, pacer.take());
        assertTrue(pacer.request(0) > 0L);
        assertEquals(0, pacer.take());
    }
}
