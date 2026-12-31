package com.elfmcys.yesstevemodel.network;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** N-8: a packet that is sent on the way to another server ends the connection. */
class WhileInGameTest {
    private final List<Runnable> later = new ArrayList<>();
    private final List<String> sent = new ArrayList<>();
    private boolean inGame = true;

    private void send(boolean onGameThread) {
        NetworkHandler.whileInGame(onGameThread, later::add, () -> inGame, () -> sent.add("packet"));
    }

    @Test
    void inAGameItGoesAtOnce() {
        send(true);
        assertEquals(List.of("packet"), sent);
        assertEquals(List.of(), later);
    }

    @Test
    void betweenTwoServersNothingIsSent() {
        inGame = false;
        send(true);
        assertEquals(List.of(), sent);
        inGame = true;
        assertEquals(List.of(), later); // and nothing follows on the next server
    }

    @Test
    void anotherThreadLeavesItToTheGame() {
        send(false);
        assertEquals(List.of(), sent);
        later.forEach(Runnable::run);
        assertEquals(List.of("packet"), sent);
    }

    /** The other thread saw a player, and the change of the server began before the packet was on its way. */
    @Test
    void whatCountsIsWhenItIsSent() {
        send(false);
        inGame = false;
        later.forEach(Runnable::run);
        assertEquals(List.of(), sent);
    }
}
