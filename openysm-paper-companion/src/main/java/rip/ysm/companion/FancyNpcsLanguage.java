package rip.ysm.companion;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.logging.Logger;

/**
 * 把简体中文语言文件交给 FancyNpcs 使用，全程不改 FancyNpcs 一行源码。
 *
 * <p>FancyNpcs 的语言加载器（{@code de.oliver.fancylib.translations.Translator}）启动时只从自己的 jar 里
 * 释放 {@code default.yml}，其它 {@code *.yml} 会被读取但不会释放。所以中文文件必须由外部放进去：
 * 本类在启用时把 jar 内的 {@code languages/zh_cn.yml} 写到 {@code plugins/FancyNpcs/languages/}。</p>
 *
 * <p>只有文件不在、或者还是我们以前放的那一份时才写；管理员改过的保持原样。同时把
 * {@code plugins/FancyNpcs/config.yml} 的 {@code language} 指向 {@code zh_cn}（可用配置关掉这一步）。</p>
 */
final class FancyNpcsLanguage {

    /** 语言代码 = 文件名（不含 .yml），FancyNpcs 用它和 config.yml 的 language 对应。 */
    static final String LANGUAGE_CODE = "zh_cn";

    private static final String RESOURCE = "/languages/" + LANGUAGE_CODE + ".yml";

    /** 还没有记下放过什么的旧版本，放的都是这一份。 */
    private static final String FIRST_VERSION = "d8255fd3dc8b4d27f07bd5c69fbd9447e7d3285ce55fbe48b1c14017463146b9";

    private FancyNpcsLanguage() {
    }

    /**
     * @param fancyNpcsDataFolder FancyNpcs 的数据目录（plugins/FancyNpcs）
     * @param written             这里记着上次放进去的那一份的校验和
     * @param switchConfig       是否把 config.yml 的 language 改成 zh_cn
     * @return true 表示语言文件已就位
     */
    static boolean deploy(File fancyNpcsDataFolder, File written, boolean switchConfig, Logger logger) {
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
            String now = target.isFile() ? sha256(Files.readAllBytes(target.toPath())) : null;
            String wanted = sha256(incoming);
            if (now != null && !now.equals(wanted) && !now.equals(FIRST_VERSION) && !now.equals(readWritten(written))) {
                logger.info("[OpenYSM] " + target.getPath() + " 被改过，保持原样。想换回插件自带的那一份，删掉它再重启。");
            } else {
                if (!wanted.equals(now)) {
                    Files.write(target.toPath(), incoming);
                    logger.info("[OpenYSM] 已部署 FancyNpcs 简体中文语言文件: " + target.getPath());
                }
                if (!wanted.equals(readWritten(written))) {
                    Files.createDirectories(written.toPath().toAbsolutePath().getParent());
                    Files.writeString(written.toPath(), wanted);
                }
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

    private static String readWritten(File written) {
        try {
            return Files.readString(written.toPath()).strip();
        } catch (IOException e) {
            return "";
        }
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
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
