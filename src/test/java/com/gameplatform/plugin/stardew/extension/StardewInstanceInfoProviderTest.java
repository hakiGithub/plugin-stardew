package com.gameplatform.plugin.stardew.extension;

import com.gameplatform.plugin.extension.InstanceDynamicInfo;
import com.gameplatform.plugin.stardew.channel.GameChannelException;
import com.gameplatform.plugin.stardew.channel.GameStatus;
import com.gameplatform.plugin.stardew.channel.StardewGameClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 实例动态信息供给的行为契约。
 *
 * <p>核心只有一条：<b>「不知道」必须返回 null，而不是 0</b>。
 */
class StardewInstanceInfoProviderTest {

    private static final long INSTANCE_ID = 7L;

    @Test
    @DisplayName("健康实例上报真实玩家数与上限")
    void healthyReportsCounts() {
        StardewInstanceInfoProvider provider = providerReturning(healthy(3, 8));

        InstanceDynamicInfo info = provider.getInstanceInfo(INSTANCE_ID);

        assertThat(info).isNotNull();
        assertThat(info.playerCount()).isEqualTo(3);
        assertThat(info.maxPlayerCount()).isEqualTo(8);
        assertThat(info.extras()).containsEntry("health", "HEALTHY")
                .containsEntry("farmName", "TestFarm");
    }

    @Test
    @DisplayName("世界未加载时返回 null，不返回 0")
    void noWorldReturnsNull() {
        GameStatus noWorld = new GameStatus(GameStatus.HealthLevel.LOADED_NO_WORLD,
                "", "", 0, "", 0, 0, 0, 8, 0, false, "", "starting", "1.6.15", null);

        InstanceDynamicInfo info = providerReturning(noWorld).getInstanceInfo(INSTANCE_ID);

        assertThat(info).as("世界未加载时不应显示 0 人在线").isNull();
    }

    @Test
    @DisplayName("实例未运行时返回 null")
    void downReturnsNull() {
        assertThat(providerReturning(GameStatus.down()).getInstanceInfo(INSTANCE_ID)).isNull();
    }

    @Test
    @DisplayName("通道失败时返回 null 而不是抛异常（列表场景不能被单个实例拖垮）")
    void channelFailureReturnsNull() {
        StardewGameClient failing = new StardewGameClient() {
            @Override
            public GameStatus getStatus(long instanceId) {
                throw new GameChannelException(GameChannelException.Kind.UNREACHABLE, "容器未运行");
            }

            @Override
            public List<com.gameplatform.plugin.stardew.channel.GamePlayer> listPlayers(long instanceId) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void reloadSave(long instanceId) {
                throw new UnsupportedOperationException();
            }
        };

        assertThat(new StardewInstanceInfoProvider(failing).getInstanceInfo(INSTANCE_ID)).isNull();
    }

    @Test
    @DisplayName("世界已加载但人数未知时返回 null")
    void unknownCountReturnsNull() {
        GameStatus degraded = new GameStatus(GameStatus.HealthLevel.DEGRADED,
                "TestFarm", "", 3, "fall", 12, 1430, null, 8, 60, false, "", "reconnecting", "1.6.15", null);

        assertThat(providerReturning(degraded).getInstanceInfo(INSTANCE_ID)).isNull();
    }

    private static GameStatus healthy(int players, int max) {
        return new GameStatus(GameStatus.HealthLevel.HEALTHY,
                "TestFarm", "我的农场", 3, "fall", 12, 1430, players, max, 60.0,
                false, "S1A2B3C4", "ready", "1.6.15", "2026-10-22T00:00:00Z");
    }

    private static StardewInstanceInfoProvider providerReturning(GameStatus status) {
        return new StardewInstanceInfoProvider(new StardewGameClient() {
            @Override
            public GameStatus getStatus(long instanceId) {
                return status;
            }

            @Override
            public List<com.gameplatform.plugin.stardew.channel.GamePlayer> listPlayers(long instanceId) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void reloadSave(long instanceId) {
                throw new UnsupportedOperationException();
            }
        });
    }
}
