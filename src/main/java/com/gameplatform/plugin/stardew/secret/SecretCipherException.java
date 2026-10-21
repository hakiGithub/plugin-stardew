package com.gameplatform.plugin.stardew.secret;

/**
 * 密钥加解密失败。
 *
 * <p>抛出本异常而不是返回 null 或空串——静默降级会让「解不开」被误认为「没有密钥」，
 * 进而可能导致用空密钥访问实例（上游在无密钥时会放开全部鉴权）。
 */
public class SecretCipherException extends RuntimeException {

    public SecretCipherException(String message) {
        super(message);
    }

    public SecretCipherException(String message, Throwable cause) {
        super(message, cause);
    }
}
