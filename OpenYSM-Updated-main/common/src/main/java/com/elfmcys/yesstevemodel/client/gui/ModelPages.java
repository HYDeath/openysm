package com.elfmcys.yesstevemodel.client.gui;

import java.util.List;

/** Which models have a card on a page of the model screen: ten cards on a page, the folders come first. */
final class ModelPages {

    static final int CARDS = 10;

    private ModelPages() {
    }

    static List<String> cards(List<String> models, int folders, int page) {
        int from = Math.max(0, page * CARDS - folders);
        int to = Math.min(models.size(), (page + 1) * CARDS - folders);
        return from < to ? List.copyOf(models.subList(from, to)) : List.of();
    }
}
