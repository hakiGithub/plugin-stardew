package com.gameplatform.plugin.stardew.secret;

import com.gameplatform.plugin.extension.ExtensionClient;
import com.gameplatform.plugin.stardew.persistence.StardewApiKeyResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.SecureRandom;
import java.util.Optional;

/**
 * API 密钥的生成、加密存储、读取与轮换（ADR-0011）。
 *
 * <p>对外只暴露两类操作：
 * <ul>
 *   <li>{@link #issueKeyIfAbsent}——实例首次配置时保证有一把密钥；</li>
 *   <li>{@link #resolveKey}——内部调用上游时取明文（<b>仅供后端使用</b>）。</li>
 * </ul>
 *
 * <p><b>任何返回值面向前端的路径都不得包含密钥明文</b>，前端只能拿到 {@link KeyView}。
 */
public class StardewApiKeyService {

    private static final Logger log = LoggerFactory.getLogger(StardewApiKeyService.class);

    private final ExtensionClient extensionClient;
    private final SecretCipher cipher;
    private final SecureRandom random;

    public StardewApiKeyService(ExtensionClient extensionClient, SecretCipher cipher, SecureRandom random) {
        this.extensionClient = extensionClient;
        this.cipher = cipher;
        this.random = random;
    }

    /**
     * 保证实例有一把密钥。已存在则原样返回视图，不重新生成。
     *
     * @return 面向前端的密钥视图（只含提示，不含明文）
     */
    public KeyView issueKeyIfAbsent(long instanceId) {
        Optional<StardewApiKeyResource> existing = find(instanceId);
        if (existing.isPresent()) {
            return KeyView.of(existing.get().getSpec());
        }

        String plain = SecretCipher.generateApiKey(random);
        StardewApiKeyResource.ApiKeySpec spec = new StardewApiKeyResource.ApiKeySpec();
        spec.setInstanceId(instanceId);
        spec.setApiKeyCipher(cipher.encrypt(plain));
        spec.setApiKeyHint(SecretCipher.hintOf(plain));
        spec.setCreatedAt(System.currentTimeMillis());

        StardewApiKeyResource resource = new StardewApiKeyResource();
        resource.setName(StardewApiKeyResource.nameOf(instanceId));
        resource.setSpec(spec);
        resource.setStatus("ACTIVE");
        extensionClient.create(resource);

        log.info("已为实例 {} 生成 API 密钥（提示：{}）", instanceId, spec.getApiKeyHint());
        return KeyView.of(spec);
    }

    /**
     * 轮换密钥：生成新钥、覆盖密文、记录轮换时间。
     *
     * <p>调用方需提示用户「需重启实例才生效」——上游在启动时读取 API_KEY。
     *
     * @return 面向前端的新密钥视图
     */
    public KeyView rotate(long instanceId) {
        StardewApiKeyResource resource = find(instanceId).orElseThrow(
                () -> new IllegalStateException("实例 " + instanceId + " 尚无密钥，无法轮换"));

        String plain = SecretCipher.generateApiKey(random);
        StardewApiKeyResource.ApiKeySpec spec = resource.getSpec();
        spec.setApiKeyCipher(cipher.encrypt(plain));
        spec.setApiKeyHint(SecretCipher.hintOf(plain));
        spec.setRotatedAt(System.currentTimeMillis());

        extensionClient.update(resource);
        log.info("已轮换实例 {} 的 API 密钥（提示：{}）", instanceId, spec.getApiKeyHint());
        return KeyView.of(spec);
    }

    /**
     * 取明文密钥，供后端访问上游实例使用。
     *
     * <p><b>绝不可将此值返回给前端或写入日志。</b>
     */
    public String resolveKey(long instanceId) {
        StardewApiKeyResource resource = find(instanceId).orElseThrow(
                () -> new IllegalStateException("实例 " + instanceId + " 没有 API 密钥，请先完成实例配置"));
        String encrypted = resource.getSpec().getApiKeyCipher();
        if (encrypted == null || encrypted.isBlank()) {
            throw new SecretCipherException("实例 " + instanceId + " 的密钥密文为空");
        }
        return cipher.decrypt(encrypted);
    }

    /**
     * 实例删除时清理密钥。
     */
    public void deleteKey(long instanceId) {
        find(instanceId).ifPresent(r -> extensionClient.deleteById(StardewApiKeyResource.class, r.getId()));
    }

    /**
     * 面向前端的密钥视图：只有提示，没有明文。
     */
    public record KeyView(String hint, Long createdAt, Long rotatedAt) {
        static KeyView of(StardewApiKeyResource.ApiKeySpec spec) {
            return new KeyView(spec.getApiKeyHint(), spec.getCreatedAt(), spec.getRotatedAt());
        }
    }

    private Optional<StardewApiKeyResource> find(long instanceId) {
        return extensionClient.get(StardewApiKeyResource.class, StardewApiKeyResource.nameOf(instanceId));
    }
}
