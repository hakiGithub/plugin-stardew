package com.gameplatform.plugin.stardew.secret;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 插件自持的密钥加解密（AES-256-GCM）。
 *
 * <p>为什么不复用平台的 {@code AesUtil}：它位于平台 core 模块，插件 SDK 只依赖
 * {@code game-platform-api} + pf4j + jackson，插件拿不到；把 core 加进插件依赖会破坏
 * 范围隔离（ADR-0011）。因此这里用 JDK 自带实现，零新依赖。
 *
 * <p>密文格式：{@code base64( iv(12B) || ciphertext+tag )}，可安全存入 TEXT 列。
 */
public final class SecretCipher {

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String KEY_ALGORITHM = "AES";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final int API_KEY_ENTROPY_BYTES = 32;
    private static final int HINT_PREFIX_LENGTH = 4;

    private final SecretKeySpec key;
    private final SecureRandom random;

    private SecretCipher(SecretKeySpec key, SecureRandom random) {
        this.key = key;
        this.random = random;
    }

    /**
     * 用主密钥构造。主密钥可以是任意非空字符串，内部经 SHA-256 派生为 256 位密钥。
     */
    public static SecretCipher withMasterKey(String masterKey) {
        if (masterKey == null || masterKey.isBlank()) {
            throw new IllegalArgumentException("主密钥不能为空");
        }
        return new SecretCipher(new SecretKeySpec(deriveKey(masterKey), KEY_ALGORITHM), new SecureRandom());
    }

    /**
     * 加密。每次调用使用新的随机 IV，因此同一明文两次加密结果不同。
     */
    public String encrypt(String plainText) {
        if (plainText == null || plainText.isEmpty()) {
            throw new IllegalArgumentException("待加密内容不能为空");
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] cipherText = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));

            byte[] combined = new byte[IV_LENGTH + cipherText.length];
            System.arraycopy(iv, 0, combined, 0, IV_LENGTH);
            System.arraycopy(cipherText, 0, combined, IV_LENGTH, cipherText.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            // 不把明文或密钥带进异常消息
            throw new SecretCipherException("加密失败", e);
        }
    }

    /**
     * 解密。失败一律抛 {@link SecretCipherException}——绝不返回空值。
     */
    public String decrypt(String encryptedText) {
        if (encryptedText == null || encryptedText.isBlank()) {
            throw new IllegalArgumentException("待解密内容不能为空");
        }
        try {
            byte[] combined = Base64.getDecoder().decode(encryptedText);
            if (combined.length <= IV_LENGTH) {
                throw new SecretCipherException("密文长度不足");
            }
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, IV_LENGTH);
            byte[] cipherText = new byte[combined.length - IV_LENGTH];
            System.arraycopy(combined, IV_LENGTH, cipherText, 0, cipherText.length);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
        } catch (SecretCipherException e) {
            throw e;
        } catch (Exception e) {
            // 主密钥不匹配或密文被篡改都会走到这里；GCM 的 tag 校验保证不会返回部分明文
            throw new SecretCipherException("解密失败：主密钥不匹配或密文已损坏", e);
        }
    }

    /**
     * 生成一把高熵 API 密钥（32 字节 entropy，base64url 无填充）。
     */
    public static String generateApiKey(SecureRandom random) {
        byte[] raw = new byte[API_KEY_ENTROPY_BYTES];
        random.nextBytes(raw);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    /**
     * 生成便于人工识别的提示：前 4 位 + 长度。其余部分不可还原。
     */
    public static String hintOf(String apiKey) {
        if (apiKey == null || apiKey.isEmpty()) {
            throw new IllegalArgumentException("密钥不能为空");
        }
        String prefix = apiKey.substring(0, Math.min(HINT_PREFIX_LENGTH, apiKey.length()));
        return prefix + "…(" + apiKey.length() + " 位)";
    }

    private static byte[] deriveKey(String masterKey) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return digest.digest(masterKey.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JDK 缺少 SHA-256", e);
        }
    }

    @Override
    public String toString() {
        return "SecretCipher{}"; // 绝不输出密钥内容
    }
}
