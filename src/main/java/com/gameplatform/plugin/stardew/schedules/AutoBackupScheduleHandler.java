package com.gameplatform.plugin.stardew.schedules;

import com.gameplatform.plugin.schedule.ScheduledTaskHandler;
import com.gameplatform.plugin.task.TaskContext;
import com.gameplatform.plugin.task.TaskPayload;
import com.gameplatform.plugin.task.TaskResult;
import com.gameplatform.plugin.stardew.saves.StardewSaveService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 定时自动备份处理器。
 *
 * <p>与任务中心的 {@code TaskHandler} 是<b>两套体系</b>（ADR-0011 平台约定）：
 * 定时计划无重试、无互斥键，并发由宿主保证——同一计划上一轮未完成时本轮记 SKIPPED。
 *
 * <p>Handler 必须无状态：实例 id 与操作者经 {@link TaskPayload} 传入。
 */
@Component
public class AutoBackupScheduleHandler implements ScheduledTaskHandler {

    private static final Logger log = LoggerFactory.getLogger(AutoBackupScheduleHandler.class);

    /** 与声明式计划的 handlerKey 必须一致。 */
    public static final String KEY = "autoBackup";

    private final StardewSaveService saveService;

    public AutoBackupScheduleHandler(StardewSaveService saveService) {
        this.saveService = saveService;
    }

    @Override
    public String getKey() {
        return KEY;
    }

    @Override
    public String getDisplayName() {
        return "星露谷自动备份";
    }

    /**
     * 备份可能因为存档较大而超过默认超时，放到 20 分钟。
     */
    @Override
    public long getDefaultTimeoutMs() {
        return 20 * 60 * 1000L;
    }

    @Override
    public TaskResult execute(TaskContext ctx, TaskPayload payload) {
        Long instanceId = payload.getLong("instanceId");
        if (instanceId == null) {
            return TaskResult.failure("payload 缺少 instanceId");
        }

        // 取消/超时要在动作前检查：备份可能耗时，用户可能在排队后取消了
        if (ctx.isCancelled()) {
            return TaskResult.failure("已取消");
        }
        if (ctx.isTimeout()) {
            return TaskResult.failure("已超时");
        }

        ctx.log("开始自动备份，实例 " + instanceId);
        try {
            String fileName = saveService.createBackup(instanceId, "scheduled");
            ctx.log("备份完成：" + fileName);
            return TaskResult.success(Map.of("fileName", fileName), "备份完成：" + fileName);
        } catch (RuntimeException e) {
            // 不吞异常原因——run 的 errorMessage 是唯一排查入口
            log.warn("实例 {} 自动备份失败：{}", instanceId, e.getMessage());
            return TaskResult.failure("备份失败：" + e.getMessage());
        }
    }
}
