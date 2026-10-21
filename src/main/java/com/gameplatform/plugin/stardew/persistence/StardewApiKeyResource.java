package com.gameplatform.plugin.stardew.persistence;

import com.gameplatform.api.extension.AbstractExtension;
import com.gameplatform.plugin.extension.ExtensionModel;
import com.gameplatform.plugin.extension.Strategy;

/**
 * 实例 ↔ API 密钥绑定（ADR-0011）。
 *
 * <p>存的是<b>密文</b>，不是密钥本身。属性名 {@code apiKeyCipher} 有意用 "cipher" 后缀，
 * 让任何读到这段代码的人都清楚这里不是明文。
 *
 * <p>采用模型隔离存储：每个模型独立表，隔离粒度最细。
 *
 * <p>数据类手写访问器而不使用 Lombok：独立仓库构建时注解处理器易受 JDK 版本影响，
 * 而本插件的数据类数量很少，手写更稳妥（见 docs/build.md）。
 */
public class StardewApiKeyResource extends AbstractExtension<StardewApiKeyResource.ApiKeySpec> {

    /**
     * 按实例 id 定位，name 形如 {@code instance-<instanceId>}。
     */
    public static String nameOf(long instanceId) {
        return "instance-" + instanceId;
    }

    /** 业务数据。字段全部可空以便反序列化。 */
    public static class ApiKeySpec {

        /** 实例 id。冗余存一份，便于按实例查询而不用解析 name。 */
        private Long instanceId;

        /** 加密后的 API 密钥。禁止任何路径以明文写入此字段。 */
        private String apiKeyCipher;

        /** 便于人工识别的前缀 + 长度提示，形如 {@code abcd…(43 位)}。 */
        private String apiKeyHint;

        /** 密钥创建时间（epoch millis）。 */
        private Long createdAt;

        /** 最近一次轮换时间（epoch millis），未轮换为 null。 */
        private Long rotatedAt;

        public Long getInstanceId() {
            return instanceId;
        }

        public void setInstanceId(Long instanceId) {
            this.instanceId = instanceId;
        }

        public String getApiKeyCipher() {
            return apiKeyCipher;
        }

        public void setApiKeyCipher(String apiKeyCipher) {
            this.apiKeyCipher = apiKeyCipher;
        }

        public String getApiKeyHint() {
            return apiKeyHint;
        }

        public void setApiKeyHint(String apiKeyHint) {
            this.apiKeyHint = apiKeyHint;
        }

        public Long getCreatedAt() {
            return createdAt;
        }

        public void setCreatedAt(Long createdAt) {
            this.createdAt = createdAt;
        }

        public Long getRotatedAt() {
            return rotatedAt;
        }

        public void setRotatedAt(Long rotatedAt) {
            this.rotatedAt = rotatedAt;
        }

        /**
         * 有意排除密文与提示，避免日志或调试输出泄露密钥信息。
         */
        @Override
        public String toString() {
            return "ApiKeySpec{instanceId=" + instanceId
                    + ", createdAt=" + createdAt
                    + ", rotatedAt=" + rotatedAt + '}';
        }
    }
}
