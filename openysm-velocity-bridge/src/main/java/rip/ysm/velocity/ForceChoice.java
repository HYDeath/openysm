package rip.ysm.velocity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * What an administrator typed behind {@code /ysmbridge force PLAYER}: the model and the texture that are meant, or what is wrong.
 *
 * @param modelId null: nothing is forced
 * @param text    about the model, or the whole answer when nothing is forced
 */
record ForceChoice(String modelId, String textureId, String text) {

    private static final int MOST_TEXTURES = 20;

    /**
     * @param words       a name may have spaces, so the longest one that is on the server counts
     * @param localModels players may wear models that only they have
     */
    static ForceChoice of(ModelIndex index, boolean localModels, List<String> words) {
        if (!index.isReady()) {
            return refused("模型列表还没有读好，没有强制。请稍后再试。");
        }
        ModelIndex.Listed listed = index.listed();
        for (int n = words.size(); n > 0; n--) {
            String id = String.join(" ", words.subList(0, n));
            String texture = String.join(" ", words.subList(n, words.size()));
            if (listed.byId().containsKey(id)) {
                return withTexture(id, texture, index.texturesOf(id));
            }
            if (listed.missing().contains(id)) {
                return refused("模型「" + id + "」的文件现在不能用，没有强制。原因见 /ysmbridge status。");
            }
        }
        String id = words.get(0);
        String texture = String.join(" ", words.subList(1, words.size()));
        if (id.equals("default")) { // part of the mod
            return forced(id, texture, "");
        }
        if (localModels) {
            return forced(id, texture, "。注意：服务器没有这个模型，只有自己电脑上有它的玩家看得到");
        }
        List<String> similar = similar(listed.byId().keySet(), id);
        return refused("服务器没有模型「" + cut(String.join(" ", words)) + "」，没有强制。"
                + (similar.isEmpty() ? "" : "名字相近的有：" + String.join("、", similar)));
    }

    /** @param textures the default one first; empty: they could not be read */
    private static ForceChoice withTexture(String id, String texture, List<String> textures) {
        if (textures.isEmpty()) {
            return forced(id, texture, "");
        }
        if (texture.isEmpty()) {
            return forced(id, textures.get(0), "（默认贴图）");
        }
        if (!textures.contains(texture)) {
            return refused("模型「" + id + "」没有贴图「" + cut(texture) + "」，没有强制。它的贴图：" + String.join("、", textures.subList(0, Math.min(MOST_TEXTURES, textures.size())))
                    + (textures.size() > MOST_TEXTURES ? " 等 " + textures.size() + " 张" : ""));
        }
        return forced(id, texture, "");
    }

    private static ForceChoice forced(String id, String texture, String more) {
        return new ForceChoice(id, texture, id + (texture.isEmpty() ? "" : " / " + texture) + more);
    }

    private static ForceChoice refused(String answer) {
        return new ForceChoice(null, null, answer);
    }

    private static String cut(String typed) {
        return typed.length() > 100 ? typed.substring(0, 100) + "…" : typed;
    }

    /** At most three: first those that have what was typed in their name, then those that differ in a few letters. */
    static List<String> similar(Collection<String> ids, String typed) {
        if (typed.length() > 100) {
            return List.of();
        }
        record Near(String id, int distance) { }
        String whole = typed.toLowerCase(Locale.ROOT);
        String last = lastPart(whole);
        List<Near> near = new ArrayList<>();
        for (String id : ids) {
            String name = id.toLowerCase(Locale.ROOT);
            int distance = !last.isEmpty() && lastPart(name).contains(last) ? 0
                    : Math.min(distance(name, whole), 1 + distance(lastPart(name), last));
            if (distance <= Math.max(1, last.length() / 3)) {
                near.add(new Near(id, distance));
            }
        }
        near.sort(Comparator.comparingInt(Near::distance).thenComparingInt(n -> n.id().length()).thenComparing(Near::id));
        return near.stream().limit(3).map(Near::id).toList();
    }

    private static String lastPart(String id) {
        return id.substring(id.lastIndexOf('/') + 1);
    }

    /** How many letters have to be changed, added or taken away. */
    private static int distance(String a, String b) {
        int[] row = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            row[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            int corner = row[0];
            row[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int above = row[j];
                row[j] = Math.min(Math.min(row[j], row[j - 1]) + 1, corner + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                corner = above;
            }
        }
        return row[b.length()];
    }
}
