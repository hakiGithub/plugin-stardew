package com.gameplatform.plugin.stardew.secret;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 密钥加解密的行为契约。
 *
 * <p>只测外部行为：给定明文与密钥能还原、密钥不对就失败、密文不泄露明文。
 * 不测内部使用的具体算法参数。
 */
class SecretCipherTest {

    private static final String MASTER_KEY = "test-master-key-32-bytes-long-xxxx";

    @Test
    @DisplayName("加密后能原样解密")
    void roundTrip() {
        SecretCipher cipher = SecretCipher.withMasterKey(MASTER_KEY);
        String plain = "test-api-key-abcdefghijklmnopqrstuvwxyz012345";

        String encrypted = cipher.encrypt(plain);

        assertThat(encrypted).isNotEqualTo(plain);
        assertThat(cipher.decrypt(encrypted)).isEqualTo(plain);
    }

    @Test
    @DisplayName("同一明文两次加密得到不同密文（含随机 IV）")
    void encryptionIsNonDeterministic() {
        SecretCipher cipher = SecretCipher.withMasterKey(MASTER_KEY);
        String plain = "same-plaintext";

        String first = cipher.encrypt(plain);
        String second = cipher.encrypt(plain);

        assertThat(first).isNotEqualTo(second);
        // 但都能解回同一个明文
        assertThat(cipher.decrypt(first)).isEqualTo(plain);
        assertThat(cipher.decrypt(second)).isEqualTo(plain);
    }

    @Test
    @DisplayName("密文看起来是 Base64，且不含明文片段")
    void ciphertextDoesNotLeakPlaintext() {
        SecretCipher cipher = SecretCipher.withMasterKey(MASTER_KEY);
        String plain = "SUPER_SECRET_API_KEY_VALUE_123456";

        String encrypted = cipher.encrypt(plain);

        // 可安全存入 TEXT 列
        assertThat(Base64.getDecoder().decode(encrypted)).isNotEmpty();
        assertThat(encrypted).doesNotContain("SUPER_SECRET");
        assertThat(new String(Base64.getDecoder().decode(encrypted), StandardCharsets.UTF_8))
                .doesNotContain("SUPER_SECRET");
    }

    @Test
    @DisplayName("换了主密钥就解不开——不会静默返回错误内容")
    void wrongMasterKeyFails() {
        String encrypted = SecretCipher.withMasterKey(MASTER_KEY).encrypt("secret-value");

        SecretCipher other = SecretCipher.withMasterKey("a-completely-different-master-key-!!");

        assertThatThrownBy(() -> other.decrypt(encrypted))
                .isInstanceOf(SecretCipherException.class);
    }

    @Test
    @DisplayName("密文被篡改时解密失败，而不是返回部分明文")
    void tamperedCiphertextFails() {
        SecretCipher cipher = SecretCipher.withMasterKey(MASTER_KEY);
        String encrypted = cipher.encrypt("secret-value");

        byte[] raw = Base64.getDecoder().decode(encrypted);
        raw[raw.length - 1] ^= 0x01; // 翻转最后一字节
        String tampered = Base64.getEncoder().encodeToString(raw);

        assertThatThrownBy(() -> cipher.decrypt(tampered))
                .isInstanceOf(SecretCipherException.class);
    }

    @Test
    @DisplayName("生成的高熵密钥足够长且每次不同")
    void generatedKeysAreStrongAndUnique() {
        Set<String> generated = new HashSet<>();
        SecureRandom random = new SecureRandom();

        for (int i = 0; i < 50; i++) {
            String key = SecretCipher.generateApiKey(random);
            assertThat(key).hasSizeGreaterThanOrEqualTo(43); // 32 字节 base64url
            assertThat(generated.add(key)).as("生成的密钥不应重复").isTrue();
        }
    }

    @Test
    @DisplayName("密钥提示只暴露前 4 位与长度，不足以还原")
    void hintRevealsTooLittleToGuess() {
        String key = "abcdefghijklmnopqrstuvwxyz0123456789";

        String hint = SecretCipher.hintOf(key);

        assertThat(hint).startsWith("abcd");
        assertThat(hint).contains(String.valueOf(key.length()));
        // 关键：提示里不能出现中后段
        assertThat(hint).doesNotContain("efghij");
        assertThat(hint).doesNotContain("0123456789");
    }

    @Test
    @DisplayName("空值与异常主密钥被拒绝")
    void rejectsInvalidInput() {
        assertThatThrownBy(() -> SecretCipher.withMasterKey(""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SecretCipher.withMasterKey(null))
                .isInstanceOf(IllegalArgumentException.class);

        SecretCipher cipher = SecretCipher.withMasterKey(MASTER_KEY);
        assertThatThrownBy(() -> cipher.encrypt(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cipher.encrypt(""))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("密文不可打印时其 toString 也不泄露内容")
    void toStringDoesNotLeak() {
        SecretCipher cipher = SecretCipher.withMasterKey(MASTER_KEY);
        String encrypted = cipher.encrypt("do-not-leak-me");

        assertThat(encrypted).doesNotContain("do-not-leak-me");
        assertThat(String.valueOf(encrypted)).doesNotContain("do-not-leak-me");
    }
}
