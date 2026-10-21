package com.gameplatform.plugin.stardew.channel;

import java.util.List;

/**
 * 星露谷实例的运行时状态快照。
 *
 * <p>这是<b>插件自己的领域模型</b>，不是上游 DTO 的复刻。上游字段经适配器映射到这里，
 * 业务层不感知上游的命名与结构（ADR-0004/0009）。
 *
 * <p>字段选择只保留运维真正需要的部分：上游 {@code /status} 有 25 个字段，
 * 其中 {@code steamRelayReady}/{@code galaxyLobbyState}/{@code authReadiness} 等属于诊断信号，
 * 只在排障时用，不进领域模型。
 */
public record GameStatus(
        /** 三级健康判定的结果。 */
        HealthLevel health,

        /** 农场名。世界未加载时为空串。 */
        String farmName,

        /** 服务器自定义显示名，可能为空。 */
        String serverName,

        /** 游戏内年份。 */
        int year,

        /** 游戏内季节（spring/summer/fall/winter）。 */
        String season,

        /** 游戏内日期（1-28）。 */
        int day,

        /** 游戏内时间，24 小时制整数（如 1430 表示 14:30）。 */
        int timeOfDay,

        /** 在线玩家数。世界未加载时为 null——不返回 0，避免误导。 */
        Integer playerCount,

        /** 最大玩家数。 */
        Integer maxPlayers,

        /** 实测 TPS。 */
        double tps,

        /** 游戏时钟是否暂停。 */
        boolean paused,

        /** 邀请码，可能为空（大厅尚未形成）。 */
        String inviteCode,

        /** 联机连接状态码原值，用于诊断（ready/steamRelayPending/...）。 */
        String connectionStatusCode,

        /** 游戏版本，如 1.6.15。 */
        String gameVersion,

        /** 服务器进程启动时间（ISO 8601），未知为 null。 */
        String startedAtUtc
) {

    /**
     * 三级健康判定（ADR-0007）。
     *
     * <p>第 3 级是本项目的关键设计：把「进程活着但世界没加载」显式化为一个独立状态。
     * 参考实现只检查进程存在，于是这种状态被显示成健康，用户会被误导去等一个永远不会自己好的状态。
     */
    public enum HealthLevel {
        /** 进程不在。 */
        DOWN,
        /** 进程在、服务在，但世界尚未加载（近似「假绿」）。 */
        LOADED_NO_WORLD,
        /** 进程在、服务在、世界已加载且可连接。 */
        HEALTHY,
        /** 进程在、世界在，但有异常信号（游戏线程冻结或连接状态非 ready）。 */
        DEGRADED
    }

    /** 世界是否已加载：农场名与游戏内时间是最可靠的证据。 */
    public boolean hasWorldLoaded() {
        return farmName != null && !farmName.isBlank() && timeOfDay > 0;
    }

    public static GameStatus down() {
        return new GameStatus(HealthLevel.DOWN, "", "", 0, "", 0, 0,
                null, null, 0, false, "", "", "", null);
    }
}
