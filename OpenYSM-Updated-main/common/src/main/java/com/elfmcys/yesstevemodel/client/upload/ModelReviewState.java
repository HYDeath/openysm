package com.elfmcys.yesstevemodel.client.upload;

import com.elfmcys.yesstevemodel.client.ClientModelManager;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import com.elfmcys.yesstevemodel.network.message.C2SModelReviewPacket;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Client-side copy of the server's upload limits, game categories and (for reviewers) the pending
 * upload list. Filled by {@link com.elfmcys.yesstevemodel.network.message.S2CModelReviewPacket}.
 */
public final class ModelReviewState {
    private static final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private static volatile Info info;
    private static volatile List<Entry> entries = List.of();
    private static volatile String lastResult = "";
    private static volatile boolean lastResultOk = true;

    private ModelReviewState() {
    }

    /** Asks the server for limits/categories/reviewer flag. Old servers simply ignore it. */
    public static void requestInfo() {
        if (ClientModelManager.isOysmServer()) {
            NetworkHandler.sendToServer(C2SModelReviewPacket.info());
        }
    }

    public static void requestList() {
        if (ClientModelManager.isOysmServer()) {
            NetworkHandler.sendToServer(C2SModelReviewPacket.list());
        }
    }

    public static void approve(String id, String game, String character) {
        NetworkHandler.sendToServer(C2SModelReviewPacket.approve(id, game, character));
    }

    public static void reject(String id, String reason) {
        NetworkHandler.sendToServer(C2SModelReviewPacket.reject(id, reason));
    }

    /** Null until the server answered at least once on this connection. */
    public static Info info() {
        return info;
    }

    public static boolean isReviewer() {
        Info i = info;
        return i != null && i.reviewer();
    }

    public static List<Entry> entries() {
        return entries;
    }

    public static String lastResult() {
        return lastResult;
    }

    public static boolean lastResultOk() {
        return lastResultOk;
    }

    public static void clearLastResult() {
        lastResult = "";
    }

    public static void reset() {
        info = null;
        entries = List.of();
        lastResult = "";
        notifyListeners();
    }

    public static void onInfo(Info value) {
        info = value;
        // The server pushes the count when an upload arrives or is handled; refresh the list a review screen shows.
        if (value != null && value.reviewer() && value.pendingTotal() != entries.size()) {
            requestList();
        }
        notifyListeners();
    }

    public static void onList(List<Entry> value) {
        entries = value;
        notifyListeners();
    }

    public static void onResult(boolean ok, String message) {
        lastResultOk = ok;
        lastResult = message;
        notifyListeners();
    }

    public static void addListener(Runnable listener) {
        listeners.add(listener);
    }

    public static void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private static void notifyListeners() {
        for (Runnable listener : listeners) {
            listener.run();
        }
    }

    public record Info(boolean reviewer, boolean uploadEnabled, int maxBytes, int maxPending, int myPending,
                       int maxPrivate, int myPrivate, int pendingTotal, List<String> categories) {
    }

    public record Entry(String id, String modelId, String name, String uploader, boolean isPrivate,
                        String game, String character, int size, long submittedAt) {
    }
}
