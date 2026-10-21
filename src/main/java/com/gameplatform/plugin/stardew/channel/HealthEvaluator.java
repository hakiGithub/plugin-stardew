package com.gameplatform.plugin.stardew.channel;

/**
 * 三级健康判定的纯逻辑。
 *
 * <p>抽成独立类是为了让它能被快速单测——状态机的边界（世界名空、时间 0、两者都空）
 * 用桩容器测会绕远路（spec 的 Testing Decisions）。
 */
public final class HealthEvaluator {

    private HealthEvaluator() {
    }

    /**
     * 综合三层信号得出健康等级。
     *
     * @param processAlive 容器/进程是否存在
     * @param healthOk     上游 /health 是否返回 ok 且游戏线程未冻结
     * @param farmName     农场名（世界加载的证据之一）
     * @param timeOfDay    游戏内时间（世界加载的证据之二），0 表示未加载
     * @param connectionStatusCode 上游联机状态码，ready 表示可正常加入
     */
    public static GameStatus.HealthLevel evaluate(boolean processAlive,
                                                  boolean healthOk,
                                                  String farmName,
                                                  int timeOfDay,
                                                  String connectionStatusCode) {
        if (!processAlive) {
            return GameStatus.HealthLevel.DOWN;
        }
        if (!healthOk) {
            // 进程在、服务不可用：仍在启动，或已卡死。这里归为未就绪而非健康。
            return GameStatus.HealthLevel.LOADED_NO_WORLD;
        }
        boolean worldLoaded = farmName != null && !farmName.isBlank() && timeOfDay > 0;
        if (!worldLoaded) {
            // 核心：进程活着、HTTP 也活着，但世界没加载。参考实现把它显示成健康（假绿）。
            return GameStatus.HealthLevel.LOADED_NO_WORLD;
        }
        if (!"ready".equals(connectionStatusCode)) {
            // 世界在，但联机层还不ready（重连中、中继未就绪等）
            return GameStatus.HealthLevel.DEGRADED;
        }
        return GameStatus.HealthLevel.HEALTHY;
    }

    /**
     * 面向用户的解释文案。
     *
     * <p>「世界未加载」必须解释清楚，否则用户只会看到一个黄灯而不知道该干什么。
     */
    public static String describe(GameStatus.HealthLevel level) {
        return switch (level) {
            case DOWN -> "服务器未运行";
            case LOADED_NO_WORLD -> "服务已启动，但世界尚未加载——可尝试重新加载存档";
            case DEGRADED -> "世界已加载，但联机状态异常，玩家可能无法加入";
            case HEALTHY -> "运行正常";
        };
    }
}
