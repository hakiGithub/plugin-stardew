package com.gameplatform.plugin.stardew.secret;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 主密钥解析的行为契约。
 *
 * <p>这里守护的是「密钥丢失时绝不静默重建」——一旦静默重建，
 * 已存的全部密文将永久无法解开，而且现场没有任何报警。
 */
class MasterKeyResolverTest {

    @TempDir
    Path tempDir;

    private final SecureRandom random = new SecureRandom();

    @Test
    @DisplayName("首次调用生成密钥文件，再次调用复用同一个密钥")
    void generatesOnceThenReuses() {
        String first = MasterKeyResolver.resolve(tempDir, random);
        String second = MasterKeyResolver.resolve(tempDir, random);

        assertThat(first).isNotBlank();
        assertThat(second).isEqualTo(first);
        assertThat(tempDir.resolve("master.key")).exists();
    }

    @Test
    @DisplayName("生成的密钥存入文件后重启仍可用（能解开旧密文）")
    void survivesRestart() {
        String masterKey = MasterKeyResolver.resolve(tempDir, random);
        String encrypted = SecretCipher.withMasterKey(masterKey).encrypt("persisted-secret");

        // 模拟插件重启：重新解析主密钥
        String afterRestart = MasterKeyResolver.resolve(tempDir, random);

        assertThat(SecretCipher.withMasterKey(afterRestart).decrypt(encrypted))
                .isEqualTo("persisted-secret");
    }

    @Test
    @DisplayName("密钥文件为空时拒绝启动，不自动重建")
    void emptyKeyFileRefusesToStart() throws IOException {
        Path keyFile = tempDir.resolve("master.key");
        Files.writeString(keyFile, "   ", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> MasterKeyResolver.resolve(tempDir, random))
                .isInstanceOf(SecretCipherException.class)
                .hasMessageContaining("拒绝启动");

        // 关键：文件内容没有被改写
        assertThat(Files.readString(keyFile, StandardCharsets.UTF_8)).isEqualTo("   ");
    }

    @Test
    @DisplayName("密钥文件是目录等异常形态时拒绝启动，不自动重建")
    void unreadableKeyPathRefusesToStart() throws IOException {
        // 用目录占住密钥文件的位置，制造读取失败
        Files.createDirectory(tempDir.resolve("master.key"));

        assertThatThrownBy(() -> MasterKeyResolver.resolve(tempDir, random))
                .isInstanceOf(SecretCipherException.class)
                .hasMessageContaining("拒绝启动");
    }

    @Test
    @DisplayName("已有密钥文件内容被直接采用，不覆盖")
    void usesExistingContentVerbatim() throws IOException {
        Path keyFile = tempDir.resolve("master.key");
        Files.writeString(keyFile, "pre-existing-master-key", StandardCharsets.UTF_8);

        assertThat(MasterKeyResolver.resolve(tempDir, random)).isEqualTo("pre-existing-master-key");
        assertThat(Files.readString(keyFile, StandardCharsets.UTF_8)).isEqualTo("pre-existing-master-key");
    }
}
