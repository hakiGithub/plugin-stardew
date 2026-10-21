package com.gameplatform.plugin.stardew.secret;

import com.gameplatform.api.extension.AbstractExtension;
import com.gameplatform.plugin.stardew.persistence.StardewApiKeyResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * API 密钥生命周期的行为契约（ADR-0011）。
 *
 * <p>最核心的断言只有一条：<b>密钥明文永远不出现在持久化内容与对外视图中</b>。
 */
class StardewApiKeyServiceTest {

    private static final long INSTANCE_ID = 42L;
    private static final String MASTER_KEY = "master-key-for-tests-0123456789abcdef";

    private InMemoryExtensionClient extensionClient;
    private SecretCipher cipher;
    private StardewApiKeyService service;

    @BeforeEach
    void setUp() {
        extensionClient = new InMemoryExtensionClient();
        cipher = SecretCipher.withMasterKey(MASTER_KEY);
        service = new StardewApiKeyService(extensionClient, cipher, new SecureRandom());
    }

    @Test
    @DisplayName("首次配置生成密钥，且重复调用不会重新生成")
    void issueIsIdempotent() {
        StardewApiKeyService.KeyView first = service.issueKeyIfAbsent(INSTANCE_ID);
        String firstResolved = service.resolveKey(INSTANCE_ID);

        StardewApiKeyService.KeyView second = service.issueKeyIfAbsent(INSTANCE_ID);

        assertThat(second.hint()).isEqualTo(first.hint());
        assertThat(service.resolveKey(INSTANCE_ID)).isEqualTo(firstResolved);
        assertThat(extensionClient.allStored()).hasSize(1);
    }

    @Test
    @DisplayName("生成的密钥足够长")
    void issuedKeyIsStrong() {
        service.issueKeyIfAbsent(INSTANCE_ID);

        assertThat(service.resolveKey(INSTANCE_ID)).hasSizeGreaterThanOrEqualTo(43);
    }

    @Test
    @DisplayName("落库内容里没有明文，只有密文与提示")
    void storedContentHasNoPlaintext() {
        service.issueKeyIfAbsent(INSTANCE_ID);
        String plain = service.resolveKey(INSTANCE_ID);

        List<AbstractExtension<?>> stored = extensionClient.allStored();
        assertThat(stored).hasSize(1);

        StardewApiKeyResource resource = (StardewApiKeyResource) stored.get(0);
        StardewApiKeyResource.ApiKeySpec spec = resource.getSpec();

        assertThat(spec.getApiKeyCipher()).isNotBlank().isNotEqualTo(plain);
        // 密文解回来是明文（证明存的是它），但字段本身不含明文
        assertThat(spec.getApiKeyCipher()).doesNotContain(plain);
        assertThat(cipher.decrypt(spec.getApiKeyCipher())).isEqualTo(plain);
    }

    @Test
    @DisplayName("面向视图只暴露前缀提示，不含明文")
    void viewNeverContainsPlaintext() {
        StardewApiKeyService.KeyView view = service.issueKeyIfAbsent(INSTANCE_ID);
        String plain = service.resolveKey(INSTANCE_ID);

        assertThat(view.hint()).isNotBlank();
        assertThat(view.hint()).doesNotContain(plain);
        assertThat(view.hint()).isEqualTo(SecretCipher.hintOf(plain));
        // record 的 toString 也不应泄露
        assertThat(view.toString()).doesNotContain(plain);
    }

    @Test
    @DisplayName("轮换后旧密钥失效、新密钥可用，并记录轮换时间")
    void rotateReplacesKey() {
        service.issueKeyIfAbsent(INSTANCE_ID);
        String oldKey = service.resolveKey(INSTANCE_ID);

        StardewApiKeyService.KeyView rotated = service.rotate(INSTANCE_ID);
        String newKey = service.resolveKey(INSTANCE_ID);

        assertThat(newKey).isNotEqualTo(oldKey);
        assertThat(rotated.rotatedAt()).isNotNull();
        assertThat(rotated.hint()).isEqualTo(SecretCipher.hintOf(newKey));
    }

    @Test
    @DisplayName("未配置就取密钥会失败，而不是返回空串")
    void resolveWithoutKeyFails() {
        assertThatThrownBy(() -> service.resolveKey(INSTANCE_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("没有 API 密钥");
    }

    @Test
    @DisplayName("主密钥丢失时取密钥失败并明确报错，绝不返回空串")
    void lostMasterKeyFailsLoudly() {
        service.issueKeyIfAbsent(INSTANCE_ID);

        // 模拟：插件重启后主密钥变成另一个值
        StardewApiKeyService afterRestart = new StardewApiKeyService(
                extensionClient,
                SecretCipher.withMasterKey("a-different-master-key-after-restart!!"),
                new SecureRandom());

        assertThatThrownBy(() -> afterRestart.resolveKey(INSTANCE_ID))
                .isInstanceOf(SecretCipherException.class);
    }

    @Test
    @DisplayName("删除实例时清理密钥")
    void deleteRemovesKey() {
        service.issueKeyIfAbsent(INSTANCE_ID);

        service.deleteKey(INSTANCE_ID);

        assertThat(extensionClient.allStored()).isEmpty();
    }

    @Test
    @DisplayName("不同实例的密钥互不相同")
    void keysArePerInstance() {
        service.issueKeyIfAbsent(1L);
        service.issueKeyIfAbsent(2L);

        assertThat(service.resolveKey(1L)).isNotEqualTo(service.resolveKey(2L));
    }
}
