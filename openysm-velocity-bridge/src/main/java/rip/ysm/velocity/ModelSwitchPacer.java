package rip.ysm.velocity;

/**
 * Paces the answers to one player's model switches. Every client that sees the player loads the model it changes to, so a client that
 * switches quickly must not make them do that for every packet: the first few switches are answered at once, after that there is one answer
 * every third of a second. A switch in between only takes part in the next answer, which is built when it is sent and so always carries what
 * the player picked last.
 */
final class ModelSwitchPacer {

    /** Longest model id or texture name taken from a client. An id that the server itself lists may be longer. */
    static final int MAX_NAME_LENGTH = 128;

    static final double ANSWERS_PER_SECOND = 3.0d;
    static final double ANSWER_BURST = 3.0d;

    /** The player wears another model now. */
    static final int CHANGED = 1;
    /** A switch was refused: the player's client has to be put back. */
    static final int REFUSED = 2;

    private final TokenBucket answers;
    private int reasons;
    private boolean waiting;

    ModelSwitchPacer() {
        this(new TokenBucket(ANSWERS_PER_SECOND, ANSWER_BURST));
    }

    ModelSwitchPacer(TokenBucket answers) {
        this.answers = answers;
    }

    /**
     * Asks for an answer.
     *
     * @return 0 to answer now, the milliseconds to wait before answering, or -1 when an answer is already waiting
     */
    synchronized long request(int reason) {
        reasons |= reason;
        if (waiting) {
            return -1L;
        }
        long nanos = answers.reserve(1.0d);
        if (nanos <= 0L) {
            return 0L;
        }
        waiting = true;
        return nanos / 1_000_000L + 1L;
    }

    /** The answer is being sent: returns why. Call it before reading what the player wears, so that a later switch asks again. */
    synchronized int take() {
        int taken = reasons;
        reasons = 0;
        waiting = false;
        return taken;
    }
}
