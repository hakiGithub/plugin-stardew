package com.gameplatform.plugin.stardew.persistence;

import com.gameplatform.api.extension.AbstractExtension;
import com.gameplatform.plugin.extension.ExtensionModel;
import com.gameplatform.plugin.extension.Strategy;

import java.util.UUID;

/**
 * 控制台与危险动作的审计记录。
 *
 * <p>记录「谁、何时、对哪个实例、做了什么、结果如何」。
 * 参考实现的终端功能没有审计日志——出事后无法追溯是谁改的数据。
 *
 * <p>用模型隔离表存储，与密钥资源分开，避免审计数据被密钥清理逻辑误删。
 */
public class StardewAuditResource extends AbstractExtension<StardewAuditResource.AuditSpec> {

    /**
     * 生成唯一 name：{@code audit-<instanceId>-<时间戳>-<随机>}。
     * 带随机后缀是因为同一毫秒可能有多条记录。
     */
    public static String newName(long instanceId) {
        return "audit-" + instanceId + "-" + System.currentTimeMillis() + "-"
                + UUID.randomUUID().toString().substring(0, 8);
    }

    /** 审计内容。 */
    public static class AuditSpec {

        private Long instanceId;

        /** 动作标识，与 ConsoleActionRegistry 的 key 对应，如 kick / ban / save。 */
        private String action;

        /** 动作参数（已脱敏，不含密钥）。 */
        private String argument;

        /** 操作者。平台侧无用户体系时记为 "admin"。 */
        private String operator;

        /** 结果：SUCCESS / FAILED。 */
        private String result;

        /** 失败原因或补充说明。 */
        private String message;

        /** 发生时间（epoch millis）。 */
        private Long occurredAt;

        public Long getInstanceId() {
            return instanceId;
        }

        public void setInstanceId(Long instanceId) {
            this.instanceId = instanceId;
        }

        public String getAction() {
            return action;
        }

        public void setAction(String action) {
            this.action = action;
        }

        public String getArgument() {
            return argument;
        }

        public void setArgument(String argument) {
            this.argument = argument;
        }

        public String getOperator() {
            return operator;
        }

        public void setOperator(String operator) {
            this.operator = operator;
        }

        public String getResult() {
            return result;
        }

        public void setResult(String result) {
            this.result = result;
        }

        public String getMessage() {
            return message;
        }

        public void setMessage(String message) {
            this.message = message;
        }

        public Long getOccurredAt() {
            return occurredAt;
        }

        public void setOccurredAt(Long occurredAt) {
            this.occurredAt = occurredAt;
        }
    }
}
