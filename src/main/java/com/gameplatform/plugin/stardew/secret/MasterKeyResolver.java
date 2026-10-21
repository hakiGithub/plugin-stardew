package com.gameplatform.plugin.stardew.secret;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Set;

/**
 * 解析插件主密钥。
 *
 * <p>优先级（ADR-0011）：
 * <ol>
 *   <li>环境变量 {@value #ENV_MASTER_KEY}——便于容器化部署与统一注入；</li>
 *   <li>插件数据目录下的密钥文件（首次自动生成，权限收紧到属主可读写）。</li>
 * </ol>
 *
 * <p><b>关键行为：</b>如果密钥文件存在但无法读取或内容为空，<b>抛异常拒绝启动</b>，
 * 绝不自动重新生成。否则「密钥丢失」会被静默处理成「全新的空密钥」，
 * 导致所有已存密文永久无法解开，而且没有任何报警。
 */
public final class MasterKeyResolver {

    /** 用于注入主密钥的环境变量名。 */
    public static final String ENV_MASTER_KEY = "STARDEW_PLUGIN_SECRET";

    private static final Logger log = LoggerFactory.getLogger(MasterKeyResolver.class);
    private static final String KEY_FILE_NAME = "master.key";
    private static final int GENERATED_MASTER_KEY_BYTES = 32;

    private MasterKeyResolver() {
    }

    /**
     * 解析主密钥。无可用来源时在 {@code dataDir} 下生成并落盘。
     *
     * @param dataDir 插件数据目录（必须可写）
     * @throws SecretCipherException 密钥文件存在但不可读/为空
     */
    public static String resolve(Path dataDir, SecureRandom random) {
        String fromEnv = System.getenv(ENV_MASTER_KEY);
        if (fromEnv != null && !fromEnv.isBlank()) {
            log.info("使用环境变量 {} 提供的主密钥", ENV_MASTER_KEY);
            return fromEnv;
        }

        Path keyFile = dataDir.resolve(KEY_FILE_NAME);
        if (Files.exists(keyFile)) {
            return readExisting(keyFile);
        }
        return createNew(keyFile, random);
    }

    private static String readExisting(Path keyFile) {
        try {
            String content = Files.readString(keyFile, StandardCharsets.UTF_8).trim();
            if (content.isEmpty()) {
                throw new SecretCipherException(
                        "主密钥文件为空：" + keyFile + "。拒绝启动——自动重建会导致已存密钥永久无法解密。");
            }
            log.info("已从密钥文件加载主密钥：{}", keyFile);
            return content;
        } catch (IOException e) {
            throw new SecretCipherException(
                    "无法读取主密钥文件：" + keyFile + "。拒绝启动——自动重建会导致已存密钥永久无法解密。", e);
        }
    }

    private static String createNew(Path keyFile, SecureRandom random) {
        byte[] raw = new byte[GENERATED_MASTER_KEY_BYTES];
        random.nextBytes(raw);
        String key = Base64.getEncoder().encodeToString(raw);

        try {
            Files.createDirectories(keyFile.getParent());
            Files.writeString(keyFile, key, StandardCharsets.UTF_8);
            restrictPermissions(keyFile);
            log.warn("首次生成插件主密钥并落盘：{}（请备份该文件，丢失将无法解密已存 API 密钥）", keyFile);
            return key;
        } catch (IOException e) {
            throw new UncheckedIOException("无法写入主密钥文件：" + keyFile, e);
        }
    }

    /**
     * 收紧权限到属主可读写。非 POSIX 文件系统（如 Windows）静默跳过。
     */
    private static void restrictPermissions(Path keyFile) {
        try {
            Files.setPosixFilePermissions(keyFile, Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException e) {
            log.debug("当前文件系统不支持 POSIX 权限，跳过权限收紧：{}", keyFile);
        } catch (IOException e) {
            log.warn("收紧密钥文件权限失败：{}", keyFile, e);
        }
    }
}
