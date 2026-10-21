package com.gameplatform.plugin.stardew.config;

import com.gameplatform.plugin.extension.ExtensionClient;
import com.gameplatform.plugin.stardew.channel.StardewGameClient;
import com.gameplatform.plugin.stardew.channel.rest.JunimoRestClient;
import com.gameplatform.plugin.stardew.secret.MasterKeyResolver;
import com.gameplatform.plugin.stardew.secret.SecretCipher;
import com.gameplatform.plugin.stardew.secret.StardewApiKeyService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;
import java.security.SecureRandom;

/**
 * 插件子容器的 Bean 装配。
 *
 * <p>运行在平台的插件 Spring 子容器里，宿主服务（{@link ExtensionClient}）由框架注入。
 */
@Configuration
public class StardewPluginConfiguration {

    /**
     * 插件数据目录，用于存放主密钥文件。
     */
    @Value("${stardew.dataDir:data/plugin-stardew}")
    private String dataDir;

    /**
     * 上游 API 基地址模板。{@code {instanceId}} 会被实例级配置替换。
     *
     * <p>默认经本机回环访问由 docker 映射的实例 API 端口；档 2 环境可按需覆盖。
     */
    @Value("${stardew.apiBaseUrl:http://127.0.0.1:8080}")
    private String apiBaseUrl;

    @Bean
    public SecureRandom secureRandom() {
        return new SecureRandom();
    }

    @Bean
    public SecretCipher secretCipher(SecureRandom secureRandom) {
        // 主密钥丢失时会抛异常 —— 插件启动失败是刻意的（ADR-0011）
        String masterKey = MasterKeyResolver.resolve(Path.of(dataDir), secureRandom);
        return SecretCipher.withMasterKey(masterKey);
    }

    @Bean
    public StardewApiKeyService apiKeyService(ExtensionClient extensionClient,
                                              SecretCipher secretCipher,
                                              SecureRandom secureRandom) {
        return new StardewApiKeyService(extensionClient, secretCipher, secureRandom);
    }

    @Bean
    public StardewGameClient stardewGameClient(StardewApiKeyService apiKeyService) {
        return new JunimoRestClient(apiBaseUrl, apiKeyService::resolveKey);
    }
}
