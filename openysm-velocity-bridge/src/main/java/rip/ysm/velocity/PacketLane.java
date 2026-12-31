package rip.ysm.velocity;

import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * The packets of one player on one server connection, and what the backend and the bridge itself decide about the player's model,
 * handled one after another in the order they came. Every player has an own
 * lane, so nobody waits for somebody else. A lane that was closed takes nothing more and forgets what still waited.
 */
final class PacketLane {

    /** More than the 200 packets a client may send at once; whoever has this many waiting is not playing. */
    static final int MAX_WAITING = 512;

    /** The connection this lane belongs to, see {@code OpenYSMVelocityBridge.places}. */
    final long generation;
    private final Executor executor;
    private final Consumer<Throwable> onError;
    private final ArrayDeque<Runnable> waiting = new ArrayDeque<>();
    private boolean running;
    private boolean closed;

    PacketLane(long generation, Executor executor, Consumer<Throwable> onError) {
        this.generation = generation;
        this.executor = executor;
        this.onError = onError;
    }

    /** A packet of the client. */
    boolean add(Runnable task) {
        return add(task, false);
    }

    /**
     * @param ownTask not a packet of the client; it is taken however much the client sent
     * @return false when the task will not run: the lane is closed or full
     */
    boolean add(Runnable task, boolean ownTask) {
        synchronized (this) {
            if (closed || !ownTask && waiting.size() >= MAX_WAITING) {
                return false;
            }
            waiting.add(task);
            if (running) {
                return true;
            }
            running = true;
        }
        try {
            executor.execute(this::runAll);
            return true;
        } catch (RuntimeException e) { // the proxy is shutting down
            close();
            return false;
        }
    }

    synchronized void close() {
        closed = true;
        waiting.clear();
    }

    private void runAll() {
        while (true) {
            Runnable next;
            synchronized (this) {
                next = waiting.poll();
                if (next == null) {
                    running = false;
                    return;
                }
            }
            try {
                next.run();
            } catch (Throwable e) {
                onError.accept(e);
            }
        }
    }
}
