package rip.ysm.folia;

import rip.ysm.security.YsmCrypt;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The client's half of the model sync with an empty cache, as in {@code ClientModelManager}. The released client (until 2026-12-29)
 * takes a hello only at step 1, and it adds up the lengths of the pieces without looking which part of the file they are. The one
 * after it takes a hello at any step and notes the parts.
 */
final class SyncClient {

    static final class Download {
        final String name;
        byte[] data;
        java.util.BitSet parts;
        int received;
        int pieces;
        boolean done;
        /** Failed: the server had nothing to send. */
        boolean empty;

        Download(String name) {
            this.name = name;
        }

        /** Every byte of the file is there. */
        boolean whole() {
            return done && !empty && parts.cardinality() == data.length;
        }
    }

    private final PluginHarness harness;
    /** Confirms what it gets, as clients since 2026-11 do. */
    boolean confirms;
    private long confirmed;
    private final boolean released;
    PluginHarness.FakePlayer player;
    volatile int step = 1;
    private byte[] key;
    private byte[] indexKey;
    /** What the last index listed, by file name. */
    final Map<String, Download> files = new LinkedHashMap<>();
    /** Everything this client has got completely, like its cache folder. */
    final Map<String, byte[]> cache = new ConcurrentHashMap<>();
    /** The names in {@link #cache}, in the order in which they were complete. */
    final List<String> order = new java.util.concurrent.CopyOnWriteArrayList<>();
    private int missing;
    volatile int rounds;
    volatile int finished;
    volatile int ignored;
    private volatile int answerToLose;
    private volatile int answerToHold;
    private byte[] held;
    private int answers;
    volatile byte[] lastIndex;
    /** How long the first piece took, in nanoseconds since the client was created; 0 while none came. */
    volatile long firstPieceAfter;
    private final long created = System.nanoTime();
    /** Runs before a piece is taken; may block, like a slow line. */
    volatile Runnable beforePiece = () -> { };

    SyncClient(PluginHarness harness, boolean released) {
        this.harness = harness;
        this.released = released;
    }

    /** Every player who joins from now on gets a client of its own. */
    static Map<java.util.UUID, SyncClient> forEverybody(PluginHarness harness, boolean released) {
        Map<java.util.UUID, SyncClient> clients = new ConcurrentHashMap<>();
        harness.modelSync = (player, data) -> {
            SyncClient client = clients.computeIfAbsent(player.id, id -> new SyncClient(harness, released));
            client.player = player;
            client.receive(data);
        };
        return clients;
    }

    /** Its answer number {@code number}, from 1 on, does not arrive. */
    void loseAnswer(int number) {
        answerToLose = number;
    }

    /** Its answer number {@code number}, from 1 on, only leaves with {@link #sendHeld}. */
    void holdAnswer(int number) {
        answerToHold = number;
    }

    void sendHeld() {
        harness.clientSends(player, held);
    }

    void receive(byte[] data) {
        if (step == 3) {
            beforePiece.run();
        }
        synchronized (this) {
            try {
                if (step == 1 || !released && isHello(data)) {
                    hello(YsmCrypt.decrypt(data, YsmCrypt.publicKey));
                } else if (step == 2) {
                    index(YsmCrypt.decrypt(data, indexKey));
                } else {
                    piece(YsmCrypt.decrypt(data, key));
                }
            } catch (Exception e) {
                ignored++;
                if (step == 2 && released) {
                    step = 1;
                }
            }
        }
    }

    private static boolean isHello(byte[] data) {
        try {
            byte[] text = YsmCrypt.decrypt(data, YsmCrypt.publicKey); // with a wrong key it is noise
            int type = 2 + (text[0] & 0x7F);
            return (text[0] & 0x80) != 0 && text[1] == 0 && text.length == type + 57 && text[type] == 1;
        } catch (Exception e) {
            return false;
        }
    }

    private void hello(byte[] text) throws Exception {
        confirmed = 0L;
        key = Arrays.copyOfRange(text, text.length - 56, text.length);
        YsmCrypt.EncryptedPacket answer = YsmCrypt.encrypt(payload(2, null), key, true);
        indexKey = answer.nextKey();
        step = 2;
        rounds++;
        answer(answer.data());
    }

    private void index(byte[] text) throws Exception {
        lastIndex = text;
        int[] at = {0};
        YsmWire.skipGarbageHeader(text, at);
        if (YsmWire.readVarInt(text, at) != 3) {
            throw new IllegalStateException("not an index");
        }
        YsmWire.readVarLong(text, at);
        at[0] += 112;
        int count = YsmWire.readVarInt(text, at);
        files.clear();
        List<long[]> wanted = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            long hash1 = YsmWire.readVarLong(text, at);
            long hash2 = YsmWire.readVarLong(text, at);
            YsmWire.readUtf(text, at);
            at[0] += 3;
            String name = String.format("%016x%016x", hash1, hash2);
            if (!cache.containsKey(name) && files.put(name, new Download(name)) == null) {
                wanted.add(new long[]{hash1, hash2});
            }
        }
        missing = wanted.size();
        step = 3;
        answer(YsmCrypt.encrypt(payload(4, wanted), key, false).data());
        if (missing == 0) {
            step = 1;
            finished++;
        }
    }

    /**
     * Reads the end of the last index like {@code ContentSums} of the clients since 2026-12-29: the sum of each model by its file name.
     * Null when the server says nothing there. Fails when anything before it is not as the released client reads it.
     */
    Map<String, byte[]> contentSums() {
        byte[] text = lastIndex;
        int[] at = {0};
        YsmWire.skipGarbageHeader(text, at);
        YsmWire.readVarInt(text, at);
        YsmWire.readVarLong(text, at);
        at[0] += 112;
        List<String> names = new ArrayList<>();
        for (int i = YsmWire.readVarInt(text, at); i > 0; i--) {
            names.add(String.format("%016x%016x", YsmWire.readVarLong(text, at), YsmWire.readVarLong(text, at)));
            YsmWire.readUtf(text, at);
            at[0] += 3;
        }
        for (int i = YsmWire.readVarInt(text, at); i > 0; i--) {
            YsmWire.readUtf(text, at);
            if (YsmWire.readVarInt(text, at) != 0) {
                at[0] += YsmWire.readVarInt(text, at);
                for (int number = 0; number < 4; number++) {
                    YsmWire.readVarInt(text, at);
                }
            }
            if (YsmWire.readVarInt(text, at) != 0) {
                YsmWire.readUtf(text, at);
                YsmWire.readUtf(text, at);
            }
            for (int lang = YsmWire.readVarInt(text, at); lang > 0; lang--) {
                YsmWire.readUtf(text, at);
                for (int entries = YsmWire.readVarInt(text, at); entries > 0; entries--) {
                    YsmWire.readUtf(text, at);
                    YsmWire.readUtf(text, at);
                }
            }
        }
        if (YsmWire.readVarInt(text, at) != 0) {
            throw new IllegalStateException("the index does not end with a 0");
        }
        if (at[0] == text.length) {
            return null;
        }
        byte[] head = Arrays.copyOfRange(text, at[0], at[0] += 4);
        if (!Arrays.equals(head, new byte[]{0x59, 0x53, 0x4D, 0x48}) || YsmWire.readVarInt(text, at) != 1 || YsmWire.readVarInt(text, at) != names.size()
                || text.length - at[0] != names.size() * 32) {
            throw new IllegalStateException("not the sums of these models");
        }
        Map<String, byte[]> sums = new LinkedHashMap<>();
        for (String name : names) {
            sums.put(name, Arrays.copyOfRange(text, at[0], at[0] += 32));
        }
        return sums;
    }

    private void piece(byte[] text) {
        int[] at = {0};
        YsmWire.skipGarbageHeader(text, at);
        if (YsmWire.readVarInt(text, at) != 5) {
            throw new IllegalStateException("not a piece");
        }
        Download file = files.get(String.format("%016x%016x", YsmWire.readVarLong(text, at), YsmWire.readVarLong(text, at)));
        int total = YsmWire.readVarInt(text, at);
        int offset = YsmWire.readVarInt(text, at);
        int length = YsmWire.readVarInt(text, at);
        if (firstPieceAfter == 0L) {
            firstPieceAfter = System.nanoTime() - created;
        }
        if (confirms) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(77);
            out.write(1);
            YsmWire.writeVarLong(out, confirmed += length);
            harness.clientSends(player, out.toByteArray());
        }
        if (file.done && !released) {
            return;
        }
        if (file.data == null) {
            file.data = new byte[total];
            file.parts = new java.util.BitSet(total);
        }
        System.arraycopy(text, at[0], file.data, offset, length);
        file.parts.set(offset, offset + length);
        file.received += length;
        file.pieces++;
        if (released ? file.received >= total : file.parts.cardinality() == total) {
            file.done = true;
            file.empty = total == 0;
            if (file.whole()) {
                cache.put(file.name, file.data);
                order.add(file.name);
            }
            if (--missing <= 0) {
                step = 1;
                finished++;
            }
        }
    }

    private static byte[] payload(int type, List<long[]> wanted) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeGarbageHeader(out, 16, new byte[16]);
        out.write(type);
        YsmWire.writeVarInt(out, wanted == null ? 0 : wanted.size());
        if (wanted != null) {
            for (long[] hash : wanted) {
                YsmWire.writeVarLong(out, hash[0]);
                YsmWire.writeVarLong(out, hash[1]);
            }
        }
        return out.toByteArray();
    }

    private void answer(byte[] data) {
        if (++answers == answerToLose) {
            return;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(2);
        out.writeBytes(data);
        if (answers == answerToHold) {
            held = out.toByteArray();
            return;
        }
        harness.clientSends(player, out.toByteArray());
    }

    synchronized long wholeFiles() {
        return files.values().stream().filter(Download::whole).count();
    }

    synchronized String state() {
        return "step " + step + ", " + wholeFiles() + " of " + files.size() + " files whole, " + files.values().stream().filter(f -> f.done && !f.whole() && !f.empty).count()
                + " with holes, " + rounds + " rounds, " + finished + " finished, " + ignored + " packets ignored";
    }
}
