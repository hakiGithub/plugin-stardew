package com.gameplatform.plugin.stardew.saves;

import com.gameplatform.plugin.service.InstanceQueryService;
import com.gameplatform.vo.InstanceVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 基于平台 {@link InstanceQueryService} 的实例生命周期操作。
 *
 * <p>平台状态码（{@code DeployAdapter.InstanceStatus}）：
 * STOPPED=0, RUNNING=1, STARTING=2, STOPPING=3, ERROR=4, INSTALLING=5, UPDATING=6,
 * NOT_INSTALLED=7。只有 RUNNING 才判定为「运行中」——其余状态都不阻塞恢复，
 * 因为 STARTING/STOPPING 很快会落到终态。
 */
@Component
public class PlatformInstanceLifecycle implements StardewSaveService.InstanceLifecycle {

    private static final Logger log = LoggerFactory.getLogger(PlatformInstanceLifecycle.class);

    /** DeployAdapter.InstanceStatus.RUNNING 的数字码。 */
    static final int RUN_STATUS_RUNNING = 1;

    private final InstanceQueryService instanceQueryService;

    public PlatformInstanceLifecycle(InstanceQueryService instanceQueryService) {
        this.instanceQueryService = instanceQueryService;
    }

    @Override
    public void stop(long instanceId) {
        log.info("停止实例 {} 以进行存档恢复", instanceId);
        if (!instanceQueryService.stopInstance(instanceId)) {
            throw new IllegalStateException("停止实例失败，已中止恢复");
        }
    }

    @Override
    public void start(long instanceId) {
        log.info("恢复后启动实例 {}", instanceId);
        if (!instanceQueryService.startInstance(instanceId)) {
            throw new IllegalStateException("启动实例失败，请手动检查");
        }
    }

    @Override
    public boolean isRunning(long instanceId) {
        InstanceVO instance = instanceQueryService.getInstanceStatus(instanceId);
        if (instance == null || instance.getRunStatus() == null) {
            // 状态未知时不假装已停——宁可让用户确认，也不要冒着损坏存档的风险
            throw new IllegalStateException("无法获取实例运行状态，请稍后重试");
        }
        return instance.getRunStatus() == RUN_STATUS_RUNNING;
    }
}
