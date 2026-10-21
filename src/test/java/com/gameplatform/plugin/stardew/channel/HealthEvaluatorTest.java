package com.gameplatform.plugin.stardew.channel;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 三级健康判定的状态机。
 *
 * <p>这是本项目从参考实现学到的最重要一条教训：进程活着不等于服务可用。
 */
class HealthEvaluatorTest {

    @Nested
    @DisplayName("第 1 级：进程")
    class ProcessLevel {

        @Test
        @DisplayName("进程不在就是 DOWN，无论其他信号多好")
        void processDownIsDown() {
            assertThat(HealthEvaluator.evaluate(false, true, "Farm", 1430, "ready"))
                    .isEqualTo(GameStatus.HealthLevel.DOWN);
            assertThat(HealthEvaluator.evaluate(false, false, "", 0, "starting"))
                    .isEqualTo(GameStatus.HealthLevel.DOWN);
        }
    }

    @Nested
    @DisplayName("第 2 级：服务健康")
    class ServiceLevel {

        @Test
        @DisplayName("进程在但健康检查失败 → 世界未加载")
        void unhealthyIsNotHealthy() {
            assertThat(HealthEvaluator.evaluate(true, false, "Farm", 1430, "ready"))
                    .isEqualTo(GameStatus.HealthLevel.LOADED_NO_WORLD);
        }
    }

    @Nested
    @DisplayName("第 3 级：世界加载——「假绿」的核心")
    class WorldLevel {

        @Test
        @DisplayName("进程在、服务健康，但世界名为空 → 世界未加载")
        void emptyFarmNameMeansNoWorld() {
            assertThat(HealthEvaluator.evaluate(true, true, "", 1430, "ready"))
                    .isEqualTo(GameStatus.HealthLevel.LOADED_NO_WORLD);
        }

        @Test
        @DisplayName("进程在、服务健康，但游戏内时间为 0 → 世界未加载")
        void zeroTimeMeansNoWorld() {
            assertThat(HealthEvaluator.evaluate(true, true, "Farm", 0, "ready"))
                    .isEqualTo(GameStatus.HealthLevel.LOADED_NO_WORLD);
        }

        @Test
        @DisplayName("农场名与时间都为空 → 世界未加载")
        void bothEmptyMeansNoWorld() {
            assertThat(HealthEvaluator.evaluate(true, true, "", 0, "ready"))
                    .isEqualTo(GameStatus.HealthLevel.LOADED_NO_WORLD);
        }

        @Test
        @DisplayName("农场名为空白字符同样视为未加载")
        void blankFarmNameMeansNoWorld() {
            assertThat(HealthEvaluator.evaluate(true, true, "   ", 1430, "ready"))
                    .isEqualTo(GameStatus.HealthLevel.LOADED_NO_WORLD);
        }

        @Test
        @DisplayName("三级全过才是 HEALTHY")
        void allGoodIsHealthy() {
            assertThat(HealthEvaluator.evaluate(true, true, "Farm", 1430, "ready"))
                    .isEqualTo(GameStatus.HealthLevel.HEALTHY);
        }
    }

    @Nested
    @DisplayName("联机状态")
    class ConnectionLevel {

        @Test
        @DisplayName("世界在但联机未就绪 → DEGRADED，不是健康")
        void notReadyIsDegraded() {
            for (String status : new String[]{"steamRelayPending", "reconnecting", "starting",
                    "steamSessionDown", "inviteUnavailable", ""}) {
                assertThat(HealthEvaluator.evaluate(true, true, "Farm", 1430, status))
                        .as("联机状态 %s 应为 DEGRADED", status)
                        .isEqualTo(GameStatus.HealthLevel.DEGRADED);
            }
        }
    }

    @Test
    @DisplayName("每个健康等级都有面向用户的解释文案")
    void everyLevelIsDescribed() {
        for (GameStatus.HealthLevel level : GameStatus.HealthLevel.values()) {
            assertThat(HealthEvaluator.describe(level)).isNotBlank();
        }
        // 「世界未加载」必须给出可操作的提示
        assertThat(HealthEvaluator.describe(GameStatus.HealthLevel.LOADED_NO_WORLD))
                .contains("重新加载存档");
    }
}
