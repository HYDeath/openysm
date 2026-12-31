package rip.ysm.velocity;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Sends model files to the players who asked for them.
 *
 * <p>Every download has a turn of a few pieces and then goes to the back of the queue. No thread ever waits for
 * one player: a download whose line is full, whose speed limit is used up or whose player is between two servers comes back later.
 * So a few slow clients cannot keep everybody else from getting models.</p>
 */
final class ModelTransfers {

    enum LineState {
        READY,
        /** The client has not taken yet what is on its way. */
        FULL,
        /** On no server, or on one where nothing may be sent. The download waits. */
        AWAY,
        /** The player left, or this download is not wanted any more. */
        GONE
    }

    interface SendResult {
        /** @param sent how many of the packets went out, from the first one on; the others did not */
        void done(int sent, LineState state);
    }

    /** The connection of one player. */
    interface Line {
        /**
         * Sends the packets in this order until the line is not {@link LineState#READY}, and then calls {@code result} once. It has to
         * know for sure what the client gets: a released client counts bytes, so a piece sent twice leaves a hole in its file.
         */
        void send(List<byte[]> packets, SendResult result);
    }

    /** Makes the packet for a piece of a file. */
    interface Packer {
        byte[] pack(long hash1, long hash2, int fileSize, int offset, byte[] piece) throws Exception;
    }

    interface Library {
        Path file(String name);

        /** Writes a file that is not there again. False when that is not possible, which it has logged then. May take seconds. */
        boolean restore(String name);
    }

    static final int MAX_PIECE_SIZE = 30720;
    /** A client that takes nothing for so long is given up. */
    private static final long STALL_NANOS = TimeUnit.SECONDS.toNanos(60);
    private static final long FULL_RETRY_MILLIS = 20L;
    private static final long AWAY_RETRY_MILLIS = 50L;
    private static final long LONG_AWAY_RETRY_MILLIS = 1_000L;

    private final Executor threads;
    private final ScheduledExecutorService timer;
    private final TokenBucket everybody;
    private final Library library;
    private final int piecesPerTurn;
    private final Consumer<String> warn;
    /** Files that are being written again: others who want the same one come back later. */
    private final Set<String> restoring = ConcurrentHashMap.newKeySet();
    private final Set<Download> running = ConcurrentHashMap.newKeySet();

    ModelTransfers(Executor threads, ScheduledExecutorService timer, TokenBucket everybody, Library library, int piecesPerTurn, Consumer<String> warn) {
        this.threads = threads;
        this.timer = timer;
        this.everybody = everybody;
        this.library = library;
        this.piecesPerTurn = piecesPerTurn;
        this.warn = warn;
    }

    /** Sends these files, in this order. Without any it is over at once. */
    Download start(String playerName, Collection<String> files, Line line, Packer packer, double bytesPerSecond, Consumer<Boolean> end) {
        Download download = new Download(playerName, files, line, packer, new TokenBucket(bytesPerSecond, bytesPerSecond), end);
        if (files.isEmpty()) {
            download.end(true);
        } else {
            running.add(download);
            download.nextTurn();
        }
        return download;
    }

    /** A download that is not over yet has this file in it. */
    boolean isWanted(String file) {
        return running.stream().anyMatch(download -> download.wanted.contains(file));
    }

    /** One player's files. Its steps follow each other, on changing threads, so nothing in it is used by two threads at a time. */
    final class Download {
        private final String playerName;
        private final Set<String> wanted;
        private final ArrayDeque<String> files;
        private final Line line;
        private final Packer packer;
        private final TokenBucket own;
        private final Consumer<Boolean> end;
        /** Ready to go out; what the line did not take stays here. */
        private final List<byte[]> packets = new ArrayList<>();
        private FileChannel file;
        private String fileName;
        private int fileSize;
        private int pieceSize;
        private int offset;
        /** The rest of the open file cannot be read. */
        private boolean broken;
        private long lastProgress = System.nanoTime();
        private long awaySince;
        private volatile boolean ended;

        private Download(String playerName, Collection<String> files, Line line, Packer packer, TokenBucket own, Consumer<Boolean> end) {
            this.playerName = playerName;
            this.wanted = Set.copyOf(files);
            this.files = new ArrayDeque<>(files);
            this.line = line;
            this.packer = packer;
            this.own = own;
            this.end = end;
        }

        boolean ended() {
            return ended;
        }

        private void nextTurn() {
            try {
                threads.execute(this::turn);
            } catch (RejectedExecutionException e) {
                end(false); // the proxy is stopping
            }
        }

        private void later(long delay, TimeUnit unit) {
            try {
                timer.schedule(this::nextTurn, delay, unit);
            } catch (RejectedExecutionException e) {
                end(false);
            }
        }

        private void turn() {
            try {
                if (packets.isEmpty()) {
                    int bytes = 0;
                    while (packets.size() < piecesPerTurn) {
                        if (file == null && !openNext()) {
                            break;
                        }
                        if (file != null) {
                            bytes += nextPiece();
                        }
                    }
                    if (packets.isEmpty()) {
                        if (files.isEmpty()) {
                            end(true);
                        } else {
                            later(100L, TimeUnit.MILLISECONDS); // the next file is being written
                        }
                        return;
                    }
                    long wait = Math.max(everybody.reserve(bytes), own.reserve(bytes));
                    if (wait > 1_000_000L) {
                        later(wait, TimeUnit.NANOSECONDS);
                        return;
                    }
                }
                line.send(List.copyOf(packets), this::sent);
            } catch (Throwable e) {
                warn.accept("Model download of " + playerName + " failed: " + e);
                end(false);
            }
        }

        private void sent(int count, LineState state) {
            long now = System.nanoTime();
            packets.subList(0, count).clear();
            if (count > 0 || state == LineState.AWAY) {
                lastProgress = now;
            }
            if (state != LineState.AWAY) {
                awaySince = 0L;
            } else if (awaySince == 0L) {
                awaySince = now;
            }
            if (state == LineState.GONE) {
                end(false);
            } else if (packets.isEmpty()) {
                nextTurn();
            } else if (state == LineState.AWAY) {
                later(now - awaySince < 10_000_000_000L ? AWAY_RETRY_MILLIS : LONG_AWAY_RETRY_MILLIS, TimeUnit.MILLISECONDS);
            } else if (now - lastProgress > STALL_NANOS) {
                warn.accept("Model download of " + playerName + " stopped: the client took nothing for 60 s");
                end(false);
            } else {
                later(FULL_RETRY_MILLIS, TimeUnit.MILLISECONDS);
            }
        }

        /** False when there is no next file, or not yet. */
        private boolean openNext() throws Exception {
            String name = files.peek();
            if (name == null) {
                return false;
            }
            if (!open(name)) {
                if (!restoring.add(name)) {
                    return false;
                }
                boolean there;
                try {
                    there = open(name) || library.restore(name) && open(name);
                } finally {
                    restoring.remove(name);
                }
                if (!there) {
                    packets.add(nothing(name));
                }
            }
            files.remove();
            return true;
        }

        /** A file of no bytes: the client notes that this one failed. Without it, it would wait for it for good. */
        private byte[] nothing(String name) throws Exception {
            return packer.pack(hash(name, 0), hash(name, 16), 0, 0, new byte[0]);
        }

        /** False when it is not there or cannot be read: then it is made again, or left out, and the other files go on. */
        private boolean open(String name) {
            FileChannel opened = null;
            long size;
            try {
                opened = FileChannel.open(library.file(name), StandardOpenOption.READ);
                size = opened.size();
                opened.read(ByteBuffer.allocate(1), 0L); // a folder can be opened as well
            } catch (IOException e) {
                size = 0L;
            }
            if (size <= 0L || size > Integer.MAX_VALUE) {
                close(opened);
                return false;
            }
            // Open until its last piece is out: the file may be replaced in between, and the client must get one version only.
            file = opened;
            fileName = name;
            fileSize = (int) size;
            int pieces = (int) ((size + MAX_PIECE_SIZE - 1L) / MAX_PIECE_SIZE);
            pieceSize = (int) ((size + pieces - 1L) / pieces);
            offset = 0;
            broken = false;
            return true;
        }

        private int nextPiece() throws Exception {
            ByteBuffer piece = ByteBuffer.allocate(Math.min(pieceSize, fileSize - offset));
            try {
                while (!broken && piece.hasRemaining()) {
                    if (file.read(piece, offset + piece.position()) < 0) {
                        throw new IOException("it became shorter");
                    }
                }
            } catch (IOException e) {
                warn.accept("The cache file " + fileName + " could not be read to its end while " + playerName + " was getting it: " + e);
                if (offset == 0) {
                    packets.add(nothing(fileName));
                    close();
                    return 0;
                }
                // The client has a part of the file already and waits until it has as many bytes as it was told, so it gets zeros for the
                // rest. A released client would keep such a file for good, but not when it does not begin like one.
                broken = true;
                packets.add(packer.pack(hash(fileName, 0), hash(fileName, 16), fileSize, 0, new byte[1]));
            }
            byte[] packet = packer.pack(hash(fileName, 0), hash(fileName, 16), fileSize, offset, piece.array());
            packets.add(packet);
            offset += piece.capacity();
            if (offset >= fileSize) {
                close();
            }
            return packet.length;
        }

        private void close() {
            FileChannel open = file;
            file = null;
            close(open);
        }

        private static void close(FileChannel open) {
            if (open != null) {
                try {
                    open.close();
                } catch (IOException ignored) {
                    // it was only read
                }
            }
        }

        private void end(boolean complete) {
            if (ended) {
                return;
            }
            ended = true;
            running.remove(this);
            close();
            end.accept(complete);
        }
    }

    private static long hash(String fileName, int from) {
        return Long.parseUnsignedLong(fileName.substring(from, from + 16), 16);
    }
}
