package com.elfmcys.yesstevemodel.client.upload;

import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.network.message.C2SModelUploadChunkPacket;
import com.elfmcys.yesstevemodel.network.message.C2SModelUploadFinishPacket;
import com.elfmcys.yesstevemodel.network.message.C2SModelUploadStartPacket;
import com.elfmcys.yesstevemodel.util.DigestUtil;

import net.minecraft.network.chat.Component;

import java.util.Arrays;
import java.util.concurrent.CopyOnWriteArrayList;

public final class ModelUploadSession {
    private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private static volatile ModelUploadSession instance;
    private static volatile boolean serverLimitsKnown = false;
    private static volatile int lastMaxTotalBytes = 16777216; // 16MB
    private static volatile int lastChunksPerTick = 4;
    private final String modelId;
    private final byte[] data;
    private final String sha256;
    private volatile State state = State.STARTING;
    private volatile long uploadId = 0L;
    private volatile int chunkSize = 32000;
    private volatile int chunksPerTick = 4;
    private volatile int nextOffset = 0;
    /** Bytes the server confirmed. Sending stays at most UNACKED_WINDOW_CHUNKS chunks ahead of this, so a slow
     *  connection is not flooded (a long queue would also delay keep-alives and get the player kicked). */
    private volatile int ackedBytes = 0;
    private static final int UNACKED_WINDOW_CHUNKS = 4;
    private volatile String message = "";

    private ModelUploadSession(String modelId, byte[] data) {
        this.modelId = modelId;
        this.data = data;
        this.sha256 = DigestUtil.sha256Hex(data);
    }

    public static ModelUploadSession getInstance() {
        return instance;
    }

    /** A text of the upload page in the language of the game. */
    public static String tr(String key, Object... values) {
        return Component.translatable("gui.yes_steve_model.upload." + key, values).getString();
    }

    /**
     * @param visibility 0 = public, 1 = private
     * @return an error message, or null when the upload started
     */
    public static synchronized String start(String modelId, byte[] data, int visibility, String game, String character, boolean noAdultContent) {
        if (instance != null && !instance.isTerminal()) {
            return tr("error.running");
        }
        if (data.length == 0) {
            return tr("error.empty");
        }
        if (serverLimitsKnown && data.length > lastMaxTotalBytes) {
            return tr("error.too_large", formatBytes(lastMaxTotalBytes));
        }
        if (!isYsmFile(data)) {
            return tr("error.not_ysm");
        }
        ModelUploadSession session = new ModelUploadSession(modelId, data);
        instance = session;
        notifyListeners();
        NetworkHandler.sendToServer(new C2SModelUploadStartPacket(modelId, data.length, session.sha256, visibility, game, character, noAdultContent));
        return null;
    }

    public static boolean hasServerLimits() {
        return serverLimitsKnown;
    }

    public static int getLastMaxTotalBytes() {
        return lastMaxTotalBytes;
    }

    public static int getLastChunksPerTick() {
        return lastChunksPerTick;
    }

    public static String formatBytes(int bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format("%.1f KB", bytes / 1024.0);
        }
        return String.format("%.2f MB", bytes / (1024.0 * 1024.0));
    }

    public static synchronized void clearIfTerminal() {
        if (instance != null && instance.isTerminal()) {
            instance = null;
            notifyListeners();
        }
    }

    public static void addListener(Listener l) {
        listeners.add(l);
    }

    public static void removeListener(Listener l) {
        listeners.remove(l);
    }

    public static synchronized void onStartAck(long uploadId, byte status, int chunkSize, int maxTotalBytes, int chunksPerTick, String message) {
        if (maxTotalBytes > 0) {
            lastMaxTotalBytes = maxTotalBytes;
        }
        if (chunksPerTick > 0) {
            lastChunksPerTick = chunksPerTick;
        }
        serverLimitsKnown = true;
        ModelUploadSession s = instance;
        if (s == null || s.state != State.STARTING) {
            return;
        }
        if (status != 0) {
            // Quota and form errors come with a full sentence from the server; other codes need the generic text for context.
            s.fail(message.isEmpty() ? getRequestErrorText(status)
                    : status == 8 || status == 9 ? message : getRequestErrorText(status) + ": " + message);
            return;
        }
        s.uploadId = uploadId;
        s.chunkSize = Math.max(1, chunkSize);
        s.chunksPerTick = Math.max(1, chunksPerTick);
        s.state = State.UPLOADING;
        s.message = tr("uploading");
        notifyListeners();
    }

    public static synchronized void onResult(long uploadId, byte status, String modelId, long h1, long h2, String message) {
        ModelUploadSession s = instance;
        if (s == null || s.uploadId != uploadId) {
            return;
        }
        if (status == 0) {
            s.state = State.COMPLETED;
            s.message = message.isEmpty() ? tr("submitted") : message;
        } else {
            // "服务器拒绝了该模型: 服务器已有相同的模型…" and "服务器无法解析该模型: 无法解析该模型" said the same thing twice.
            String generic = getResponseErrorText(status);
            s.fail(message.isEmpty() || generic.contains(message) ? generic : status == 6 ? message : generic + ": " + message);
        }
        notifyListeners();
    }

    /** Server confirmed {@code received} bytes of upload {@code uploadId}. */
    public static synchronized void onAck(long uploadId, int received) {
        ModelUploadSession s = instance;
        if (s == null || s.uploadId != uploadId || s.state != State.UPLOADING) {
            return;
        }
        s.ackedBytes = Math.max(s.ackedBytes, Math.min(received, s.data.length));
        notifyListeners();
    }

    /** No server keeps what has come of an upload for a player who has left it. True when one was ended by that. */
    public static synchronized boolean leaveServer() {
        ModelUploadSession s = instance;
        if (s == null || s.isTerminal()) {
            return false;
        }
        s.fail(tr("error.left"));
        notifyListeners();
        return true;
    }

    public static void tickCurrent() {
        ModelUploadSession s = instance;
        if (s == null) {
            return;
        }
        s.tick();
    }

    private static void notifyListeners() {
        ModelUploadSession s = instance;
        for (Listener l : listeners) {
            l.onSessionUpdate(s);
        }
    }

    /**
     * Current .ysm files start with BOM + "YSGP"; older YSM exports (format v1/v2) start with "YSGP" + a big-endian
     * version int. The server reads all three, so accept all three here (same check as the bridge).
     */
    private static boolean isYsmFile(byte[] data) {
        if (data.length < 8) {
            return false;
        }
        if (data[0] == (byte) 0xEF && data[1] == (byte) 0xBB && data[2] == (byte) 0xBF
                && data[3] == 0x59 && data[4] == 0x53 && data[5] == 0x47 && data[6] == 0x50) {
            return true;
        }
        if (data[0] == 0x59 && data[1] == 0x53 && data[2] == 0x47 && data[3] == 0x50) {
            int version = ((data[4] & 0xFF) << 24) | ((data[5] & 0xFF) << 16) | ((data[6] & 0xFF) << 8) | (data[7] & 0xFF);
            return version == 1 || version == 2;
        }
        return false;
    }

    private static String getRequestErrorText(byte status) {
        return switch (status) {
            case 1 -> tr("refused.1");
            case 2 -> tr("refused.2");
            case 3 -> tr("refused.3");
            case 4 -> tr("refused.4");
            case 5 -> tr("refused.5");
            case 6 -> tr("refused.6");
            case 7 -> tr("refused.7");
            case 8 -> tr("refused.8");
            case 9 -> tr("refused.9");
            default -> tr("error.unknown", status);
        };
    }

    private static String getResponseErrorText(byte status) {
        return switch (status) {
            case 1 -> tr("failed.1");
            case 2 -> tr("failed.2");
            case 3 -> tr("failed.3");
            case 4 -> tr("failed.4");
            case 5 -> tr("failed.5");
            case 6 -> tr("failed.6");
            default -> tr("error.unknown", status);
        };
    }

    private synchronized void tick() {
        if (state != State.UPLOADING) {
            return;
        }
        int budget = Math.max(1, chunksPerTick);
        int window = Math.max(1, UNACKED_WINDOW_CHUNKS) * chunkSize;
        for (int i = 0; i < budget && nextOffset < data.length && nextOffset - ackedBytes < window; i++) {
            int end = Math.min(nextOffset + chunkSize, data.length);
            byte[] slice = Arrays.copyOfRange(data, nextOffset, end);
            NetworkHandler.sendToServer(new C2SModelUploadChunkPacket(uploadId, nextOffset, slice));
            nextOffset = end;
        }
        if (nextOffset >= data.length && ackedBytes >= data.length) {
            state = State.FINISHING;
            message = tr("checking");
            NetworkHandler.sendToServer(new C2SModelUploadFinishPacket(uploadId));
        }
        notifyListeners();
    }

    private void fail(String reason) {
        state = State.FAILED;
        message = reason;
    }

    public boolean isTerminal() {
        return state == State.COMPLETED || state == State.FAILED;
    }

    public State getState() {
        return state;
    }

    public String getModelId() {
        return modelId;
    }

    public int getTotalBytes() {
        return data.length;
    }

    /** Bytes the server has confirmed (what the progress bar shows). */
    public int getSentBytes() {
        return Math.min(ackedBytes, data.length);
    }

    public String getMessage() {
        return message;
    }

    public float getProgress() {
        if (data.length == 0) {
            return 1f;
        }
        if (state == State.COMPLETED) {
            return 1f;
        }
        return (float) getSentBytes() / data.length;
    }

    public enum State {STARTING, UPLOADING, FINISHING, COMPLETED, FAILED}

    public interface Listener {
        void onSessionUpdate(ModelUploadSession session);
    }
}
