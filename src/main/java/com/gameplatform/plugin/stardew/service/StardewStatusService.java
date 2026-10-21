package com.gameplatform.plugin.stardew.service;

import com.gameplatform.plugin.stardew.channel.GameStatus;
import com.gameplatform.plugin.stardew.channel.HealthEvaluator;
import com.gameplatform.plugin.stardew.channel.StardewGameClient;
import org.springframework.stereotype.Service;

/**
 * 实例状态查询业务。
 *
 * <p>业务层只依赖 {@link StardewGameClient} 接口，不感知底层是 REST、bridge mod 还是容器命令
 * （ADR-0004/0009 的隔离层）。
 */
@Service
public class StardewStatusService {

    private final StardewGameClient gameClient;

    public StardewStatusService(StardewGameClient gameClient) {
        this.gameClient = gameClient;
    }

    /**
     * 读取状态并附带面向用户的健康解释。
     */
    public StatusView getStatus(long instanceId) {
        GameStatus status = gameClient.getStatus(instanceId);
        return new StatusView(status, HealthEvaluator.describe(status.health()));
    }

    /**
     * 触发重新加载存档（修复「世界未加载」）。
     */
    public void reloadSave(long instanceId) {
        gameClient.reloadSave(instanceId);
    }

    /**
     * 面向前端的状态视图：领域模型 + 解释文案。
     *
     * <p>{@code healthText} 的存在是为了让「世界未加载」不是干巴巴一个枚举值——
     * 用户需要知道该做什么。
     */
    public record StatusView(GameStatus status, String healthText) {
    }
}
