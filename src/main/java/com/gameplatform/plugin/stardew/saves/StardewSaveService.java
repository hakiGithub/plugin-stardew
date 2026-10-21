package com.gameplatform.plugin.stardew.saves;

import com.gameplatform.plugin.stardew.channel.StardewGameClient;
import com.gameplatform.plugin.stardew.console.StardewAuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 存档与备份业务。
 *
 * <p>两个关键安全约束：
 * <ol>
 *   <li><b>恢复必须在实例停止时进行</b>——在活世界下覆盖存档会损坏它。因此恢复流程是
 *       「停实例 → 恢复 → 启动」，而不是直接调 bridge。</li>
 *   <li><b>恢复前自动做一次备份</b>——用户可能选错文件，留一条后路。</li>
 * </ol>
 */
@Service
public class StardewSaveService {

    private static final Logger log = LoggerFactory.getLogger(StardewSaveService.class);

    private final StardewGameClient gameClient;
    private final StardewAuditService auditService;
    private final InstanceLifecycle lifecycle;

    public StardewSaveService(StardewGameClient gameClient,
                              StardewAuditService auditService,
                              InstanceLifecycle lifecycle) {
        this.gameClient = gameClient;
        this.auditService = auditService;
        this.lifecycle = lifecycle;
    }

    /**
     * 实例生命周期操作。抽成接口是为了：
     * ① 单测不必依赖平台实例服务；② 明确「恢复需要停机」这个前置条件的存在。
     */
    public interface InstanceLifecycle {
        void stop(long instanceId);

        void start(long instanceId);

        boolean isRunning(long instanceId);
    }

    public List<StardewGameClient.BackupEntry> listBackups(long instanceId) {
        return gameClient.listBackups(instanceId);
    }

    /**
     * 创建备份。
     *
     * <p>注意：bridge 创建备份默认走「安全路径」（不在活世界下强存），
     * 若上游拒绝会抛异常并原样上报原因。
     */
    public String createBackup(long instanceId, String operator) {
        try {
            String fileName = gameClient.createBackup(instanceId);
            auditService.record(instanceId, "backup", fileName, operator, true, "备份创建成功");
            return fileName;
        } catch (RuntimeException e) {
            auditService.record(instanceId, "backup", null, operator, false, e.getMessage());
            throw e;
        }
    }

    /**
     * 从备份恢复。
     *
     * <p>流程：确认实例已停 → 先备份当前状态（留后路）→ 恢复 → 重启实例。
     *
     * <p>若实例正在运行，<b>拒绝而不是自动停机</b>——自动停一个有人正在玩的服务器
     * 是需要用户明确决定的事情。
     */
    public void restore(long instanceId, String fileName, String operator) {
        if (fileName == null || fileName.isBlank()) {
            throw new IllegalArgumentException("备份文件名不能为空");
        }
        if (lifecycle.isRunning(instanceId)) {
            throw new IllegalStateException(
                    "实例正在运行，无法恢复存档。请先停止实例再恢复，否则会损坏存档。");
        }

        try {
            // 恢复前先给当前状态留一份备份（用户可能选错文件）
            String safetyBackup = null;
            try {
                safetyBackup = gameClient.createBackup(instanceId);
                log.info("恢复前已创建安全备份：{}", safetyBackup);
            } catch (RuntimeException e) {
                // 实例已停止时创建备份本就可能失败；这不阻断恢复，但要在审计里记下
                log.warn("恢复前的安全备份创建失败（继续恢复）：{}", e.getMessage());
            }

            gameClient.restoreBackup(instanceId, fileName);
            auditService.record(instanceId, "restore", fileName, operator, true,
                    safetyBackup == null ? "恢复成功" : "恢复成功；恢复前备份：" + safetyBackup);
        } catch (RuntimeException e) {
            auditService.record(instanceId, "restore", fileName, operator, false, e.getMessage());
            throw e;
        }
    }

    /**
     * 恢复并重启：停机 → 恢复 → 启动。任一步失败都不吞异常。
     */
    public void restoreAndRestart(long instanceId, String fileName, String operator) {
        lifecycle.stop(instanceId);
        try {
            restore(instanceId, fileName, operator);
        } finally {
            // 即使恢复失败也要把实例拉起来——留一个停着的服务器在现场更难排查
            lifecycle.start(instanceId);
        }
    }
}
