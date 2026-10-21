package com.gameplatform.plugin.stardew.players;

import com.gameplatform.plugin.stardew.channel.GamePlayer;
import com.gameplatform.plugin.stardew.channel.StardewGameClient;
import com.gameplatform.plugin.stardew.console.StardewAuditService;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 玩家管理业务。
 *
 * <p>踢人、封禁、解封只存在于上游的<b>游戏内聊天命令</b>（{@code !kick} / {@code !ban}），
 * 任何外部通道都调不到——因此走 bridge mod（ADR-0010）。
 *
 * <p>所有动作写审计：谁、何时、对谁、为什么、结果如何。
 */
@Service
public class StardewPlayerService {

    private final StardewGameClient gameClient;
    private final StardewAuditService auditService;

    public StardewPlayerService(StardewGameClient gameClient, StardewAuditService auditService) {
        this.gameClient = gameClient;
        this.auditService = auditService;
    }

    /**
     * 在线玩家列表。
     */
    public List<GamePlayer> listPlayers(long instanceId) {
        return gameClient.listPlayers(instanceId);
    }

    /**
     * 踢出玩家。
     *
     * @param alsoBan 是否同时封禁
     * @param reason  操作理由（写入审计）
     */
    public void kick(long instanceId, String playerName, boolean alsoBan, String reason, String operator) {
        requireName(playerName);
        String argument = playerName + (alsoBan ? "（同时封禁）" : "");

        try {
            gameClient.kick(instanceId, playerName);
            if (alsoBan) {
                gameClient.ban(instanceId, playerName);
            }
            auditService.record(instanceId, "kick", argument, operator, true,
                    appendReason("踢出成功", reason));
        } catch (RuntimeException e) {
            auditService.record(instanceId, "kick", argument, operator, false, e.getMessage());
            throw e;
        }
    }

    /**
     * 封禁玩家。
     */
    public void ban(long instanceId, String playerName, String reason, String operator) {
        requireName(playerName);
        try {
            gameClient.ban(instanceId, playerName);
            auditService.record(instanceId, "ban", playerName, operator, true, appendReason("封禁成功", reason));
        } catch (RuntimeException e) {
            auditService.record(instanceId, "ban", playerName, operator, false, e.getMessage());
            throw e;
        }
    }

    /**
     * 解封玩家。
     */
    public void unban(long instanceId, String playerName, String operator) {
        requireName(playerName);
        try {
            gameClient.unban(instanceId, playerName);
            auditService.record(instanceId, "unban", playerName, operator, true, "解封成功");
        } catch (RuntimeException e) {
            auditService.record(instanceId, "unban", playerName, operator, false, e.getMessage());
            throw e;
        }
    }

    private static void requireName(String playerName) {
        if (playerName == null || playerName.isBlank()) {
            throw new IllegalArgumentException("玩家名不能为空");
        }
        // 玩家名会进入 bridge 请求体与日志；拒绝控制字符以防日志注入
        if (playerName.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("玩家名包含非法字符");
        }
        if (playerName.length() > 64) {
            throw new IllegalArgumentException("玩家名过长");
        }
    }

    private static String appendReason(String base, String reason) {
        return reason == null || reason.isBlank() ? base : base + "；理由：" + reason;
    }
}
