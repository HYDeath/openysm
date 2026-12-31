package com.elfmcys.yesstevemodel.client.upload;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** N-8: an upload that runs when the player goes to another server. */
class UploadLeavesServerTest {
    private final List<ModelUploadSession.State> told = new ArrayList<>();
    private final ModelUploadSession.Listener listener = session -> {
        if (session != null) { // null: there is no upload any more
            told.add(session.getState());
        }
    };

    private static void present(ModelUploadSession session) throws Exception {
        Field instance = ModelUploadSession.class.getDeclaredField("instance");
        instance.setAccessible(true);
        instance.set(null, session);
    }

    private static ModelUploadSession started() throws Exception {
        Constructor<ModelUploadSession> made = ModelUploadSession.class.getDeclaredConstructor(String.class, byte[].class);
        made.setAccessible(true);
        ModelUploadSession session = made.newInstance("mine", new byte[100]);
        present(session);
        return session;
    }

    @AfterEach
    void none() throws Exception {
        ModelUploadSession.removeListener(listener);
        present(null);
    }

    @Test
    void itEndsAndSaysWhy() throws Exception {
        ModelUploadSession session = started();
        ModelUploadSession.onStartAck(7, (byte) 0, 10, 0, 1, "");
        assertEquals(ModelUploadSession.State.UPLOADING, session.getState());
        ModelUploadSession.addListener(listener);
        assertTrue(ModelUploadSession.leaveServer());
        assertEquals(ModelUploadSession.State.FAILED, session.getState());
        assertTrue(session.getMessage().contains("upload.error.left"));
        assertEquals(List.of(ModelUploadSession.State.FAILED), told);
        ModelUploadSession.tickCurrent(); // sends nothing any more
        ModelUploadSession.clearIfTerminal(); // and the player may start again
        assertNull(ModelUploadSession.getInstance());
    }

    @Test
    void alsoBeforeTheServerHasAnswered() throws Exception {
        ModelUploadSession session = started();
        assertTrue(ModelUploadSession.leaveServer());
        ModelUploadSession.onStartAck(7, (byte) 0, 10, 0, 1, ""); // an answer that comes too late
        assertEquals(ModelUploadSession.State.FAILED, session.getState());
    }

    @Test
    void whatIsOverStaysAsItIs() throws Exception {
        assertFalse(ModelUploadSession.leaveServer());
        ModelUploadSession session = started();
        ModelUploadSession.onStartAck(7, (byte) 0, 10, 0, 1, "");
        ModelUploadSession.onResult(7, (byte) 0, "mine", 0, 0, "");
        assertFalse(ModelUploadSession.leaveServer());
        assertEquals(ModelUploadSession.State.COMPLETED, session.getState());
    }
}
