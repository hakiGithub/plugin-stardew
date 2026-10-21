package com.gameplatform.plugin.stardew.channel;

import java.util.List;

/**
 * 星露谷实例控制通道的<b>业务语义接口</b>。
 *
 * <p>这是本项目唯一的业务依赖点（ADR-0004/0009）。业务层（service、controller）
 * 只调用这里的方法，不知道底下是 REST、bridge mod 还是容器命令。
 *
 * <p>好处：
 * <ul>
 *   <li>上游改 API 时只改适配器，业务代码不动；</li>
 *   <li>测试可以替换实现（桩服务或 mock），不必起容器。</li>
 * </ul>
 *
 * <p>所有方法在失败时抛 {@link GameChannelException}，并区分失败类别——
 * 不返回 null 或空集合来掩盖失败。
 */
public interface StardewGameClient {

    /**
     * 读取实例状态快照，含三级健康判定。
     */
    GameStatus getStatus(long instanceId);

    /**
     * 读取在线玩家列表。
     */
    List<GamePlayer> listPlayers(long instanceId);

    /**
     * 让实例重新加载当前存档。
     *
     * <p>用途：从 {@link GameStatus.HealthLevel#LOADED_NO_WORLD} 状态恢复。
     * 参考实现里这个动作只能靠人工进 VNC 完成，是它最常被抱怨的运维缺口之一。
     *
     * @throws GameChannelException 通道不可用或上游拒绝执行
     */
    void reloadSave(long instanceId);

    /**
     * 立即存档。
     */
    void saveNow(long instanceId);

    /**
     * 游戏内广播。
     *
     * @param message 1-200 字符的纯文本
     */
    void broadcast(long instanceId, String message);

    /**
     * 推进/触发事件。用于节日或强制过场卡住时的人工介入。
     *
     * @param eventName 事件名，可为空
     */
    void triggerEvent(long instanceId, String eventName);

    /**
     * 踢出玩家。
     *
     * <p>上游只有游戏内聊天命令 {@code !kick}，外部通道都调不到，因此走 bridge（ADR-0010）。
     */
    void kick(long instanceId, String playerName);

    /**
     * 封禁玩家。
     */
    void ban(long instanceId, String playerName);

    /**
     * 解封玩家。
     */
    void unban(long instanceId, String playerName);

    /**
     * 创建备份，返回备份文件名。
     */
    String createBackup(long instanceId);

    /**
     * 列出备份。返回每项至少含 {@code fileName} 与 {@code sizeBytes}。
     */
    List<BackupEntry> listBackups(long instanceId);

    /**
     * 从备份恢复。
     *
     * <p><b>调用方必须保证实例已停止</b>——在活世界下恢复会损坏存档。
     */
    void restoreBackup(long instanceId, String fileName);

    /**
     * 备份条目。字段来自 bridge 的响应契约。
     */
    record BackupEntry(String fileName, long sizeBytes, String modifiedUtc) {
    }
}
