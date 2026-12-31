package com.elfmcys.yesstevemodel.client;

import org.jetbrains.annotations.Nullable;

/**
 * What the client knows since it came to the server of now: whether that server has sent its list of models, and which model the player
 * picked in a menu before that. A server takes the first model that a client names there for the one the client started with, and puts
 * the stored one back; so such a pick is sent once more when the list has come to its end. Later picks are taken at once.
 */
final class ServerVisit {

    record Pick(String modelId, String textureId) {
    }

    /** The round of the model list that was the newest when the player left the server before: its end says nothing about this one. */
    @Nullable
    private Object roundBefore;

    private boolean listIsHere;

    @Nullable
    private Pick pick;

    void leave(Object newestRound) {
        this.roundBefore = newestRound;
        this.listIsHere = false;
        this.pick = null;
    }

    /** @param answered false when the client gave up waiting for a list that it had asked for */
    void roundIsOver(Object round, boolean answered) {
        this.listIsHere |= answered && round != this.roundBefore;
    }

    boolean listIsHere() {
        return this.listIsHere;
    }

    void picked(String modelId, String textureId) {
        this.pick = this.listIsHere ? null : new Pick(modelId, textureId);
    }

    /** The pick to send once more, one time. */
    @Nullable
    Pick takePick() {
        Pick taken = this.listIsHere ? this.pick : null;
        if (this.listIsHere) {
            this.pick = null;
        }
        return taken;
    }
}
