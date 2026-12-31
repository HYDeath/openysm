package com.elfmcys.yesstevemodel.client.gui;

import com.elfmcys.yesstevemodel.client.gui.NpcPageLogic.Action;
import com.elfmcys.yesstevemodel.client.gui.NpcPageLogic.ActionNumbers;
import com.elfmcys.yesstevemodel.client.gui.NpcPageLogic.Answers;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The NPC pages must never change something else than the owner sees. */
class NpcPageLogicTest {

    /** As the bridge plugin sends it: by the alphabet. */
    private static final List<String> OFFERED = List.of("block_until_done", "console_command", "message", "send_to_server", "wait");

    @Test
    void anActionIsChangedFromWhatItIs() {
        assertEquals(new Action("message", "Hallo"), Action.parse("message|Hallo"));
        assertEquals(new Action("message", "a|b"), Action.parse("message|a|b"), "only the first bar parts type and text");
        assertEquals(new Action("block_until_done", ""), Action.parse("block_until_done|"));
        assertEquals(new Action("block_until_done", ""), Action.parse("block_until_done"));
    }

    @Test
    void aTypeThatTheServerDoesNotOfferStaysUntilItIsChangedAndCanBeReachedAgain() {
        String own = "player_command_as_op";
        String type = NpcPageLogic.nextType(OFFERED, own, own);
        assertEquals("block_until_done", type);
        for (int i = 0; i < OFFERED.size(); i++) type = NpcPageLogic.nextType(OFFERED, type, own);
        assertEquals(own, type);
        assertEquals("block_until_done", NpcPageLogic.nextType(OFFERED, "wait", ""), "a new action knows only what is offered");
        assertEquals("block_until_done", NpcPageLogic.nextType(OFFERED, "wait", "message"), "nothing is in the round twice");
        assertEquals("message", NpcPageLogic.nextType(List.of(), "message", ""));
    }

    @Test
    void aNewActionSaysSomething() {
        assertEquals("message", NpcPageLogic.typeOfNewAction(OFFERED));
        assertEquals("console_command", NpcPageLogic.typeOfNewAction(List.of("console_command", "wait")));
        assertEquals("message", NpcPageLogic.typeOfNewAction(List.of()));
    }

    @Test
    void anEmptyTextIsRefusedWhereOneIsNeeded() {
        for (String type : List.of("message", "player_command", "console_command", "player_command_as_op", "send_to_server", "wait",
                "need_item", "need_permission", "play_sound", "ysm_action_once", "of_another_plugin")) {
            assertNotNull(NpcPageLogic.checkActionValue(type, ""), type);
            assertNotNull(NpcPageLogic.checkActionValue(type, "  "), type);
        }
        assertNull(NpcPageLogic.checkActionValue("block_until_done", ""));
        assertNull(NpcPageLogic.checkActionValue("execute_random_action", ""));
        assertNull(NpcPageLogic.checkActionValue("message", "你好"));
        assertNull(NpcPageLogic.checkActionValue("wait", "3600"));
        assertNotNull(NpcPageLogic.checkActionValue("wait", "3601"), "the server takes no more");
    }

    @Test
    void everyRowThatIsShownIsShownWhole() {
        for (int available = 20; available < 400; available++) {
            int height = NpcPageLogic.wholeRows(available, 26, 2);
            assertEquals(0, (height + 2) % 28, "available " + available);
            assertTrue(height <= Math.max(available, 26) && height + 28 > available, "available " + available + " gives " + height);
        }
        assertEquals(110, NpcPageLogic.wholeRows(110, 26, 2), "four rows in the window the game starts with");
    }

    @Test
    void theRowBeingEditedIsFoundAgainAfterTheRowsWereMadeAnew() {
        assertTrue(NpcPageLogic.isEdited("scale", "", "scale", ""));
        assertFalse(NpcPageLogic.isEdited("displayName", "", "scale", ""));
        assertTrue(NpcPageLogic.isEdited("action.remove.RIGHT_CLICK", "2", "action.set.RIGHT_CLICK", "2"));
        assertFalse(NpcPageLogic.isEdited("action.remove.RIGHT_CLICK", "1", "action.set.RIGHT_CLICK", "2"));
        assertFalse(NpcPageLogic.isEdited("action.remove.LEFT_CLICK", "2", "action.set.RIGHT_CLICK", "2"));
        assertFalse(NpcPageLogic.isEdited("", "", "scale", ""));
    }

    // ------------------------------------------------------------------ numbers of the actions

    private static final String UP = "action.moveUp.RIGHT_CLICK", DOWN = "action.moveDown.RIGHT_CLICK", SET = "action.set.RIGHT_CLICK",
            REMOVE = "action.remove.RIGHT_CLICK", ADD = "action.add.RIGHT_CLICK";

    private static void locked(ActionNumbers n, long now) {
        for (String key : List.of(UP, DOWN, SET, REMOVE)) assertFalse(n.mayBeSent(key, now), key);
        for (String key : List.of(ADD, "scale", "action.clear.RIGHT_CLICK")) assertTrue(n.mayBeSent(key, now), key + " carries no number");
    }

    private static void free(ActionNumbers n, long now) {
        for (String key : List.of(UP, DOWN, SET, REMOVE)) assertTrue(n.mayBeSent(key, now), key);
    }

    @Test
    void afterAMoveNothingWithANumberIsSentUntilTheNewListIsHere() {
        for (String key : List.of(UP, DOWN, REMOVE, "action.clear.RIGHT_CLICK")) {
            ActionNumbers n = new ActionNumbers();
            free(n, 0);
            n.sent(key, 0);
            locked(n, 1); // change it at once, move it twice, remove the next one
            n.answered(true);
            locked(n, 2); // the answer alone brings no numbers
            n.list();
            free(n, 3);
        }
    }

    @Test
    void whatChangesNoNumbersLocksNothing() {
        ActionNumbers n = new ActionNumbers();
        for (String key : List.of(ADD, SET, "scale", "glowing")) n.sent(key, 0);
        free(n, 1);
    }

    @Test
    void aRefusedMoveHasMovedNothing() {
        ActionNumbers n = new ActionNumbers();
        n.sent(UP, 0);
        n.answered(false);
        free(n, 1);
    }

    @Test
    void aListOrARefusalOfSomethingEarlierDoesNotCount() {
        ActionNumbers n = new ActionNumbers();
        n.sent("glowing", 0);
        n.sent("scale", 0);
        n.sent(UP, 0);
        n.list();
        locked(n, 1); // asked for before the move
        n.answered(true);
        n.list();
        locked(n, 1);
        n.answered(false); // the scale was refused, not the move
        locked(n, 1);
        n.answered(true);
        n.list();
        free(n, 1);
    }

    @Test
    void aLostAnswerLocksThePageForThreeSecondsOnly() {
        ActionNumbers n = new ActionNumbers();
        long start = Long.MAX_VALUE - 5; // nanoTime may be anything, also just before it turns over
        n.sent(UP, start);
        locked(n, start + ActionNumbers.PATIENCE_NANOS - 1);
        free(n, start + ActionNumbers.PATIENCE_NANOS);
        long later = start + 2 * ActionNumbers.PATIENCE_NANOS;
        n.sent(DOWN, later); // and the lost one is not waited for again
        n.answered(true);
        n.list();
        free(n, later + 1);
    }

    // ------------------------------------------------------------------ answers

    @Test
    void whatWasCreatedIsSelectedOnce() {
        Answers a = new Answers();
        a.sent(1);
        a.await("three", "new: ", false);
        assertEquals("", a.arrived(Set.of("one", "two")::contains), "a list from before the answer");
        assertTrue(a.answer(true, "saved").good());
        assertEquals("three", a.arrived(Set.of("one", "two", "three")::contains));
        assertEquals("new: ", a.note());
        assertEquals("", a.arrived(Set.of("one", "two", "three")::contains));
    }

    @Test
    void aRefusedCopyNeverSelectsTheNpcOfThatName() {
        Answers refused = new Answers();
        refused.sent(1);
        refused.await("one", "", false); // the list here is old: another admin made "one" a moment ago
        assertFalse(refused.answer(false, "there is one").good());
        assertEquals("", refused.arrived(Set.of("one", "two")::contains));

        Answers known = new Answers();
        known.sent(1);
        known.await("one", "", true);
        assertEquals("", known.arrived(Set.of("one", "two")::contains), "not even with a list that comes before the answer");
    }

    @Test
    void anAnswerThatNobodyHeardIsNotWaitedForLater() {
        Answers a = new Answers();
        a.sent(1);
        a.await("bad", "", false);
        assertTrue(a.returned(), "the wheel was open meanwhile, the page has to ask again");
        assertEquals("", a.arrived(Set.of("one")::contains));
        assertEquals("", a.arrived(Set.of("one", "bad")::contains), "made by somebody else much later");
        assertFalse(a.returned(), "asked once only");

        a.sent(1);
        a.await("good", "", false);
        assertTrue(a.returned());
        assertEquals("good", a.arrived(Set.of("one", "good")::contains), "it was created meanwhile");
    }

    @Test
    void nothingIsAskedAgainWhenEveryAnswerWasHeard() {
        Answers a = new Answers();
        assertFalse(a.returned());
        a.sent(2);
        a.answer(true, "saved");
        assertTrue(a.returned(), "one of two");
        a.sent(1);
        a.answer(true, "saved");
        assertFalse(a.returned());
    }

    @Test
    void goodNewsDoesNotCoverUpARefusal() {
        Answers a = new Answers();
        a.sent(3);
        assertTrue(a.answer(true, "saved").good());
        a.answer(false, "there is no such NPC");
        Answers.Shown last = a.answer(true, "saved");
        assertFalse(last.good());
        assertTrue(last.text().contains("there is no such NPC") && last.text().contains("1"), last.text());
        a.sent(1);
        assertEquals(new Answers.Shown(true, "saved"), a.answer(true, "saved"), "a new change begins anew");
        a.sent(1);
        assertEquals(new Answers.Shown(false, "no"), a.answer(false, "no"), "one alone is told in its own words");
        a.sent(1);
        assertEquals("", a.answer(false, null).text());
    }

    // ------------------------------------------------------------------ long answers

    /** Chinese 9 wide, the rest 6, as in the game. */
    private static String cut(String s, int width) {
        int w = 0, i = 0;
        while (i < s.length() && (w += s.charAt(i) < 127 ? 6 : 9) <= width) i++;
        return s.substring(0, i);
    }

    @Test
    void aLongAnswerIsReadWhole() {
        String said = "没有改：FancyNpcs 没读完 npcs.yml，存不了盘。请看控制台的报错（常见是两个 NPC 同名），改好后重启";
        for (int width : new int[]{300, 324, 407}) {
            List<String> lines = NpcPageLogic.lines(said, 2, width, 6, NpcPageLogicTest::cut);
            assertEquals(2, lines.size(), "width " + width);
            assertEquals(said.replace(" ", ""), String.join("", lines).replace(" ", ""), "width " + width);
            for (String line : lines) assertEquals(line, cut(line, width));
        }
        assertEquals(List.of("已保存"), NpcPageLogic.lines("已保存", 2, 300, 6, NpcPageLogicTest::cut));
        assertEquals(List.of(), NpcPageLogic.lines("", 2, 300, 6, NpcPageLogicTest::cut));
    }

    @Test
    void wordsStayWholeAndTheRestIsMarked() {
        assertEquals(List.of("请运行", "/npc fix"), NpcPageLogic.lines("请运行 /npc fix", 2, 48, 6, NpcPageLogicTest::cut));
        assertEquals(List.of("abcdefgh", "ijkl"), NpcPageLogic.lines("abcdefghijkl", 2, 48, 6, NpcPageLogicTest::cut), "a word longer than the line");
        List<String> cut = NpcPageLogic.lines("一二三四五六七八九十一二三四五", 2, 45, 6, NpcPageLogicTest::cut);
        assertEquals(List.of("一二三四五", "六七八九…"), cut);
        assertEquals(List.of("…"), NpcPageLogic.lines("一二", 2, 4, 6, NpcPageLogicTest::cut), "no room at all, and no endless loop");
    }
}
