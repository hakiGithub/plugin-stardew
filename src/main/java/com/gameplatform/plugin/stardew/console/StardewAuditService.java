package com.gameplatform.plugin.stardew.console;

import com.gameplatform.plugin.extension.ExtensionClient;
import com.gameplatform.plugin.stardew.persistence.StardewAuditResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 审计日志记录器。
 *
 * <p>设计取舍：审计写入失败**不能**让业务动作失败——但必须打日志报警。
 * 因为「踢人成功了但审计没写进去」比「因为审计失败而踢不了人」更可接受，
 * 运维场景下后者会让紧急处理被阻塞。
 */
@Service
public class StardewAuditService {

    private static final Logger log = LoggerFactory.getLogger(StardewAuditService.class);

    private final ExtensionClient extensionClient;

    public StardewAuditService(ExtensionClient extensionClient) {
        this.extensionClient = extensionClient;
    }

    /**
     * 记录一次动作。
     */
    public void record(long instanceId, String action, String argument,
                       String operator, boolean success, String message) {
        StardewAuditResource.AuditSpec spec = new StardewAuditResource.AuditSpec();
        spec.setInstanceId(instanceId);
        spec.setAction(action);
        spec.setArgument(sanitize(argument));
        spec.setOperator(operator == null || operator.isBlank() ? "admin" : operator);
        spec.setResult(success ? "SUCCESS" : "FAILED");
        spec.setMessage(sanitize(message));
        spec.setOccurredAt(System.currentTimeMillis());

        StardewAuditResource resource = new StardewAuditResource();
        resource.setName(StardewAuditResource.newName(instanceId));
        resource.setSpec(spec);
        resource.setStatus(success ? "SUCCESS" : "FAILED");

        try {
            extensionClient.create(resource);
        } catch (RuntimeException e) {
            // 审计失败不阻塞业务，但必须留下痕迹
            log.error("审计记录写入失败（实例 {} 动作 {} 结果 {}）：{}",
                    instanceId, action, spec.getResult(), e.getMessage(), e);
        }
    }

    /**
     * 脱敏：截断过长内容，避免审计表被大段文本撑爆。
     */
    private static String sanitize(String value) {
        if (value == null) {
            return null;
        }
        return value.length() > 500 ? value.substring(0, 500) + "…（已截断）" : value;
    }
}
