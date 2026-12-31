package rip.ysm.library;

import java.util.List;
import java.util.function.Supplier;

/** The model in the settings for players who have none of their own: what is wrong with it, as one line for the log. */
public final class DefaultModel {

    /** Written into new settings files. {@code misc/1_alex} has no such texture and nobody chose it, so nothing is said about it: clients take the one of the model. */
    private static final String TEXTURE_OF_NEW_FILES = "tartaric_acid";

    private DefaultModel() {
    }

    /**
     * Only for a list of models that has been read: before that, none is in it.
     *
     * @param listed   the server has the model
     * @param unusable its file is there, but could not be used
     * @param textures of this model; empty: not known
     * @return null: nothing is wrong
     */
    public static String problem(String model, String texture, boolean listed, boolean unusable, Supplier<List<String>> textures) {
        if (model == null || model.isBlank()) {
            return null;
        }
        if (!listed) {
            return "default-model-id=" + model + "：" + (unusable ? "这个模型的文件现在不能用，原因见上面的日志。" : "服务器没有这个模型。")
                    + "没有自己选模型的玩家，自己看到模组自带的默认模型，别人看到的是原版皮肤。";
        }
        if (texture == null || texture.isBlank() || texture.equals(TEXTURE_OF_NEW_FILES)) {
            return null;
        }
        List<String> names = textures.get();
        if (names.isEmpty() || names.stream().anyMatch(name -> name.equals(texture) || name.equalsIgnoreCase(texture + ".png"))) {
            return null;
        }
        return "default-texture-id=" + texture + "：模型 " + model + " 没有这张贴图，显示的是它自己的默认贴图。";
    }
}
