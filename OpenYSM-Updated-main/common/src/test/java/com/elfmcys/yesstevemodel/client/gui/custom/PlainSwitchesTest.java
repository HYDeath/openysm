package com.elfmcys.yesstevemodel.client.gui.custom;

import com.elfmcys.yesstevemodel.client.gui.custom.configs.CheckboxConfig;
import com.elfmcys.yesstevemodel.client.gui.custom.configs.RadioConfig;
import com.elfmcys.yesstevemodel.client.gui.custom.configs.RangeConfig;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.storage.VariableStorage;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.util.StringPool;
import com.elfmcys.yesstevemodel.util.data.OrderedStringMap;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** N-1: what a figure on the end page takes over from the winner. */
class PlainSwitchesTest {

    private static List<String> names(AbstractConfig... forms) {
        return Arrays.stream(PlainSwitches.of(List.of(new ExtraAnimationButtons("id", "name", "", forms)))).mapToObj(StringPool::getString).toList();
    }

    private static RadioConfig radio(String value, String... choices) {
        return new RadioConfig("", "", value, new OrderedStringMap<>(choices.clone(), choices));
    }

    @Test
    void theVariablesOfTheSettings() {
        assertEquals(List.of("hat", "eyes", "tail_ys", "帽子"), names(new CheckboxConfig("", "", "v.hat"), new RangeConfig("", "", " variable.eyes; ", 1, 0, 5), new CheckboxConfig("", "", "V.Tail_YS"), new CheckboxConfig("", "", "v.帽子"), new CheckboxConfig("", "", "v.hat")));
    }

    @Test
    void whatAModelKeepsInRoamingTravelsByItself() {
        assertEquals(List.of(), names(new CheckboxConfig("", "", "v.roaming.hat"), radio("v.roaming.face", "v.roaming.face=1;", "v.roaming.face=2;")));
    }

    @Test
    void oneChoiceMaySetSeveral() {
        assertEquals(List.of("coat", "sleeve", "belt"), names(radio("v.coat", "v.coat=0;v.sleeve = 1;", "v.coat=1; variable.belt=v.other==2;", "t.x=1;")));
    }

    @Test
    void nothingElse() {
        assertEquals(List.of(), names(new CheckboxConfig("", "", "ysm.is_sneaking"), new CheckboxConfig("", "", "v.a.b"), new CheckboxConfig("", "", "v.a+v.b"), new CheckboxConfig("", "", null), radio("", "", "my_v.a=1;", "q.v.b=1;", "v.c.d=1;", "'v.e=1'")));
    }

    /** TACZ stops asking after one exception, for as long as the game runs. */
    @Test
    void aGroupWithoutFormsIsSkipped() {
        ExtraAnimationButtons whole = new ExtraAnimationButtons("id", "name", "", new AbstractConfig[]{new CheckboxConfig("", "", "v.hat")});
        assertArrayEquals(new int[]{StringPool.computeIfAbsent("hat")}, PlainSwitches.of(Arrays.asList(null, new ExtraAnimationButtons("id", "name", "", null), whole)));
        assertArrayEquals(new int[0], PlainSwitches.of(null));
    }

    @Test
    void aMissingFormIsSkipped() {
        assertEquals(List.of("hat"), names(null, new CheckboxConfig("", "", "v.hat")));
    }

    @Test
    void aRadioWithoutChoicesStillHasItsValue() {
        assertEquals(List.of("coat", "hat"), names(new RadioConfig("", "", "v.coat", null), new CheckboxConfig("", "", "v.hat")));
        assertEquals(List.of("coat", "sleeve"), names(new RadioConfig("", "", "v.coat", new OrderedStringMap<>(new String[]{"a", "b"}, new String[]{null, "v.sleeve=1;"}))));
    }

    @Test
    void aFormThatCannotBeReadIsSkipped() {
        AbstractConfig broken = new AbstractConfig("checkbox", "", "", "v.coat") {
            @Override
            public String getValue() {
                throw new IllegalStateException("odd text");
            }
        };
        assertEquals(List.of("hat"), names(broken, new CheckboxConfig("", "", "v.hat")));
    }

    @Test
    void oddTextDoesNoHarm() {
        for (String odd : new String[]{"", " ", ".", "v", "v.", "v..", "v.'", "'v.a", "&", "v.&", "|", "v.\uD83D", "\uD83D\uDE00", "v.\0", "\0", ").", "v.1", "v.1a=1;", "=v.", "1.", "v.true", "v.return=1;"}) {
            assertEquals(List.of("hat"), names(new CheckboxConfig("", "", odd), radio(odd, odd, odd + odd), new CheckboxConfig("", "", "v.hat")), odd);
        }
    }

    @Test
    void onlyWhatTheOtherOneHas() {
        VariableStorage winner = new VariableStorage(), shown = new VariableStorage();
        int hat = StringPool.computeIfAbsent("hat"), coat = StringPool.computeIfAbsent("coat"), mine = StringPool.computeIfAbsent("mine"), part = StringPool.computeIfAbsent("part");
        winner.setScoped(hat, 1f);
        winner.setScoped(part, new Object()); // belongs to that figure alone
        winner.setScoped(mine, 5f);
        shown.setScoped(hat, 0f);
        shown.setScoped(coat, 3f);
        shown.setScoped(mine, 2f);
        shown.copyFrom(winner, new int[]{hat, coat, part});
        assertEquals(1f, shown.getScoped(hat));
        assertEquals(3f, shown.getScoped(coat));
        assertEquals(2f, shown.getScoped(mine));
        assertNull(shown.getScoped(part));
        assertEquals(1f, winner.getScoped(hat));
    }
}
