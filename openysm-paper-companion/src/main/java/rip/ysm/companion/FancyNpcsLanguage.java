package rip.ysm.companion;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.logging.Logger;

/**
 * 把简体中文语言文件交给 FancyNpcs 使用，全程不改 FancyNpcs 一行源码。
 *
 * <p>FancyNpcs 的语言加载器（{@code de.oliver.fancylib.translations.Translator}）启动时只从自己的 jar 里
 * 释放 {@code default.yml}，其它 {@code *.yml} 会被读取但不会释放。所以中文文件必须由外部放进去：
 * 本类在启用时把 jar 内的 {@code languages/zh_cn.yml} 写到 {@code plugins/FancyNpcs/languages/}。</p>
 *
 * <p>写文件是「内容有变才写」，避免每次重启都把管理员手工改过的版本冲掉。同时把
 * {@code plugins/FancyNpcs/config.yml} 的 {@code language} 指向 {@code zh_cn}（可用配置关掉这一步）。</p>
 */
final class FancyNpcsLanguage {

    /** 语言代码 = 文件名（不含 .yml），FancyNpcs 用它和 config.yml 的 language 对应。 */
    static final String LANGUAGE_CODE = "zh_cn";

    private static final String RESOURCE = "/languages/" + LANGUAGE_CODE + ".yml";

    private FancyNpcsLanguage() {
    }

    /**
     * @param fancyNpcsDataFolder FancyNpcs 的数据目录（plugins/FancyNpcs）
     * @param switchConfig       是否把 config.yml 的 language 改成 zh_cn
     * @return true 表示语言文件已就位
     */
    static boolean deploy(File fancyNpcsDataFolder, boolean switchConfig, Logger logger) {
        if (fancyNpcsDataFolder == null) {
            return false;
        }
        File languagesDir = new File(fancyNpcsDataFolder, "languages");
        if (!languagesDir.isDirectory() && !languagesDir.mkdirs()) {
            logger.warning("[OpenYSM] 无法创建 FancyNpcs 语言目录: " + languagesDir);
            return false;
        }
        File target = new File(languagesDir, LANGUAGE_CODE + ".yml");
        try (InputStream in = FancyNpcsLanguage.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                logger.warning("[OpenYSM] jar 内缺少 " + RESOURCE + "，中文语言未部署");
                return false;
            }
            byte[] incoming = in.readAllBytes();
            if (target.isFile() && java.util.Arrays.equals(Files.readAllBytes(target.toPath()), incoming)) {
                // 已经是最新的一份，什么都不做。
            } else {
                Files.copy(new java.io.ByteArrayInputStream(incoming), target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
                logger.info("[OpenYSM] 已部署 FancyNpcs 简体中文语言文件: " + target.getPath()
                        + "（如已改过该文件，本次为覆盖；自定义请另存为其它文件名）");
            }
        } catch (IOException e) {
            logger.warning("[OpenYSM] 写入 FancyNpcs 中文语言文件失败: " + e);
            return false;
        }
        if (switchConfig) {
            switchLanguage(fancyNpcsDataFolder, logger);
        }
        return true;
    }

    /** 把 config.yml 里的 {@code language} 改成 zh_cn；已经是就不动，保留其余注释与内容。 */
    private static void switchLanguage(File fancyNpcsDataFolder, Logger logger) {
        File config = new File(fancyNpcsDataFolder, "config.yml");
        if (!config.isFile()) {
            // FancyNpcs 还没生成 config.yml：它稍后会写默认值，那时再切会覆盖，所以留到下次启动。
            logger.info("[OpenYSM] 未找到 FancyNpcs config.yml，跳过语言切换（下次启动会再试）");
            return;
        }
        try {
            String text = Files.readString(config.toPath(), java.nio.charset.StandardCharsets.UTF_8);
            String replaced = replaceLanguageKey(text);
            if (!replaced.equals(text)) {
                Files.writeString(config.toPath(), replaced, java.nio.charset.StandardCharsets.UTF_8);
                logger.info("[OpenYSM] 已把 FancyNpcs config.yml 的 language 改为 " + LANGUAGE_CODE
                        + "，执行 /fancynpcs reload 生效");
            }
        } catch (IOException e) {
            logger.warning("[OpenYSM] 修改 FancyNpcs config.yml 失败: " + e);
        }
    }

    /**
     * 只替换顶层 {@code language:} 这一行的值。不引第三方 YAML 解析器，因为重写整个文件会丢掉注释，
     * 而 FancyNpcs 的 config.yml 注释很有用。
     */
    static String replaceLanguageKey(String text) {
        String[] lines = text.split("\n", -1);
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.startsWith("language:") && !line.startsWith("language_name:")) {
                int hash = line.indexOf('#');
                String trailing = hash >= 0 ? " " + line.substring(hash) : "";
                // 保留原缩进（顶层本就没有缩进，这里兼容 BOM 或极少数带空格的写法）。
                line = "language: " + LANGUAGE_CODE + trailing;
            }
            out.append(line);
            if (i < lines.length - 1) {
                out.append('\n');
            }
        }
        return out.toString();
    }
}
