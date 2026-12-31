package rip.ysm.velocity;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the client of one player may ask of the server, and what may be passed on to others because of it. A client that is not
 * changed stays far below: a wheel or a key sends a few packets a second, the settings of a model one per drawn frame while a
 * slider is dragged (up to 340 bytes, mostly 40) and 20 lists a second of up to 250 bytes.
 *
 * <p>What is passed on is counted in bytes for all receivers together, so that one player costs the same however many are online.
 * Settings that are too much for that are not lost: the newest value of each one is kept and passed on a little later.</p>
 */
final class ClientBudget {

    private static final int MAX_GAMEPLAY_PACKET = 8 * 1024;
    /** A setting of an NPC may be a text of 4,096 characters, and each of them may be 3 bytes. */
    private static final int MAX_NPC_PACKET = 16 * 1024;
    /** What a packet costs a connection beside its payload. */
    private static final int PACKET_OVERHEAD = 60;
    static final int NPC_EDITOR = 29;
    private static final int SYNC = 18;
    static final int MAX_WAITING_SETTINGS = 64;
    static final long LATER_MILLIS = 100L;
    /** Nothing is given back (++): else a text of 8 KB that nearly fits is tried in millions of ways, on the thread of the connection. */
    private static final Pattern NUMBER_SETTING = Pattern.compile("\\s*+([A-Za-z_][\\w.]*+)\\s*+=\\s*+[-+]?[\\d.]++(?:[eE][-+]?\\d++)?+\\s*+;?+\\s*+");

    private final LongSupplier nanoClock;
    /** Animations, model changes and everything else that others see. */
    private final TokenBucket gameplay;
    /** What {@code ysm.sync} sends: a model may do so for every drawn frame, and that must not use up what the wheel needs. */
    private final TokenBucket syncs;
    private final TokenBucket settings;
    /** The answers of the model download. */
    private final TokenBucket download;
    /** Handshakes, requests to load again, uploads and reviews. */
    private final TokenBucket requests;
    private final TokenBucket settingBytes;
    private final TokenBucket otherBytes;
    private final TokenBucket syncBytes;
    private final Map<String, Waiting> waiting = new LinkedHashMap<>();
    private long laterPlannedAt;
    private boolean laterPlanned;

    private record Waiting(byte[] payload, int receivers, boolean toSelf) {
    }

    /** Passes a packet on to the others. */
    interface Relay {
        void send(byte[] payload, boolean toSelf);
    }

    ClientBudget() {
        this(System::nanoTime);
    }

    ClientBudget(LongSupplier nanoClock) {
        this.nanoClock = nanoClock;
        gameplay = new TokenBucket(100.0d, 200.0d, nanoClock);
        syncs = new TokenBucket(100.0d, 200.0d, nanoClock);
        settings = new TokenBucket(1_000.0d, 2_000.0d, nanoClock);
        download = new TokenBucket(2.0d, 20.0d, nanoClock);
        requests = new TokenBucket(10.0d, 20.0d, nanoClock);
        settingBytes = new TokenBucket(768.0d * 1024.0d, 3.0d * 1024.0d * 1024.0d, nanoClock);
        otherBytes = new TokenBucket(256.0d * 1024.0d, 1024.0d * 1024.0d, nanoClock);
        syncBytes = new TokenBucket(256.0d * 1024.0d, 1024.0d * 1024.0d, nanoClock);
    }

    /** False: the packet is not even looked at. Which packet has which number is the same for both plugins. */
    boolean allows(int packetId, int length) {
        return switch (packetId) {
            case SYNC -> length <= MAX_GAMEPLAY_PACKET && syncs.tryAcquire(1.0d);
            case 5, 7, 23, 24, 26 -> length <= MAX_GAMEPLAY_PACKET && gameplay.tryAcquire(1.0d);
            case NPC_EDITOR -> length <= MAX_NPC_PACKET && gameplay.tryAcquire(1.0d);
            case 15, 17 -> length <= MAX_GAMEPLAY_PACKET && settings.tryAcquire(1.0d);
            case 2 -> download.tryAcquire(1.0d);
            case 27, 52, 70, 73, 75 -> length <= MAX_GAMEPLAY_PACKET && requests.tryAcquire(1.0d);
            default -> true; // 72 and 77 cost less than counting them; nothing happens with other numbers
        };
    }

    /** Something other than a setting or {@code ysm.sync} that so many players are to get. */
    boolean allowsRelay(int bytes, int receivers) {
        return otherBytes.tryAcquire(Math.min((double) bytes * receivers, 1024.0d * 1024.0d));
    }

    boolean allowsSyncRelay(int bytes, int receivers) {
        return syncBytes.tryAcquire(Math.min((double) bytes * receivers, 1024.0d * 1024.0d));
    }

    /**
     * Passes a setting on, or keeps it until {@link #sendWaiting}. Later ones never overtake earlier ones, except that a newer value
     * takes the place of an older one of the same setting.
     *
     * @return true when {@link #sendWaiting} has to be called after {@link #LATER_MILLIS}
     */
    synchronized boolean setting(String name, byte[] payload, int receivers, boolean toSelf, Relay relay) {
        if (waiting.isEmpty() && acquire(payload, receivers)) {
            relay.send(payload, toSelf);
            return false;
        }
        waiting.remove(name);
        waiting.put(name, new Waiting(payload, receivers, toSelf));
        if (waiting.size() > MAX_WAITING_SETTINGS) {
            Iterator<String> oldest = waiting.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
        return plan();
    }

    /** Returns true when it has to be called once more after {@link #LATER_MILLIS}. */
    synchronized boolean sendWaiting(Relay relay) {
        laterPlanned = false;
        List<String> sent = new ArrayList<>();
        for (Map.Entry<String, Waiting> next : waiting.entrySet()) {
            Waiting setting = next.getValue();
            if (!acquire(setting.payload, setting.receivers)) {
                break;
            }
            relay.send(setting.payload, setting.toSelf);
            sent.add(next.getKey());
        }
        sent.forEach(waiting::remove);
        return !waiting.isEmpty() && plan();
    }

    /** The player is on another server now, where all settings are sent anew. */
    synchronized void forgetWaiting() {
        waiting.clear();
        laterPlanned = false;
    }

    private boolean plan() {
        long now = nanoClock.getAsLong();
        if (laterPlanned && now - laterPlannedAt < 20L * LATER_MILLIS * 1_000_000L) {
            return false; // else whoever was to call sendWaiting is gone
        }
        laterPlanned = true;
        laterPlannedAt = now;
        return true;
    }

    private boolean acquire(byte[] payload, int receivers) {
        return settingBytes.tryAcquire(Math.min((payload.length + PACKET_OVERHEAD) * (double) receivers, 3.0d * 1024.0d * 1024.0d));
    }

    /** What a script sets, when all it does is to give one variable a number; else the script itself. */
    static String settingOf(String script) {
        Matcher number = NUMBER_SETTING.matcher(script);
        return number.matches() ? number.group(1) : script;
    }
}
