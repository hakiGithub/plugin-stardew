package com.gameplatform.plugin.stardew.channel.rest;

import com.gameplatform.plugin.stardew.channel.GameChannelException;
import com.gameplatform.plugin.stardew.channel.GamePlayer;
import com.gameplatform.plugin.stardew.channel.GameStatus;
import com.gameplatform.plugin.stardew.testing.StubJunimoServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.ServerSocket;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * REST 适配器对桩服务的端到端测试（票 04 档 1）。
 *
 * <p>真实 HTTP、真实 JSON 解析，只把「上游进程」换成桩。
 */
class JunimoRestClientTest {

    private static final long INSTANCE_ID = 7L;
    private static final String API_KEY = "test-api-key-0123456789";

    private StubJunimoServer stub;
    private JunimoRestClient client;

    @BeforeEach
    void setUp() {
        stub = new StubJunimoServer();
        stub.withDefaultEndpoints();
        client = new JunimoRestClient(stub.baseUrl(), instanceId -> API_KEY);
    }

    @AfterEach
    void tearDown() {
        stub.close();
    }

    @Test
    @DisplayName("解析 /status 与 /health，映射为领域模型")
    void getStatusMapsUpstreamFields() {
        GameStatus status = client.getStatus(INSTANCE_ID);

        assertThat(status.health()).isEqualTo(GameStatus.HealthLevel.HEALTHY);
        assertThat(status.farmName()).isEqualTo("TestFarm");
        assertThat(status.serverName()).isEqualTo("我的农场");
        assertThat(status.year()).isEqualTo(3);
        assertThat(status.season()).isEqualTo("fall");
        assertThat(status.day()).isEqualTo(12);
        assertThat(status.timeOfDay()).isEqualTo(1430);
        assertThat(status.playerCount()).isEqualTo(2);
        assertThat(status.maxPlayers()).isEqualTo(8);
        assertThat(status.tps()).isEqualTo(60.0);
        assertThat(status.paused()).isFalse();
        assertThat(status.inviteCode()).isEqualTo("S1A2B3C4");
        assertThat(status.gameVersion()).isEqualTo("1.6.15");
        assertThat(status.hasWorldLoaded()).isTrue();
    }

    @Test
    @DisplayName("解析 /players 列表")
    void listPlayersMapsUpstreamFields() {
        List<GamePlayer> players = client.listPlayers(INSTANCE_ID);

        assertThat(players).hasSize(2);
        assertThat(players.get(0).name()).isEqualTo("Alice");
        assertThat(players.get(0).location()).isEqualTo("Farm");
        assertThat(players.get(1).name()).isEqualTo("Bob");
        // 上游 /players 不提供槽位号，必须如实为 null 而不是编一个
        assertThat(players).allSatisfy(p -> assertThat(p.slot()).isNull());
    }

    @Test
    @DisplayName("世界未加载时在线人数为 null，不返回 0")
    void noWorldReportsNullPlayerCount() {
        stub.respond("/status", exchange -> {
            String body = "{\"playerCount\":0,\"maxPlayers\":8,\"connectionStatusCode\":\"starting\""
                    + ",\"isOnline\":true,\"farmName\":\"\",\"timeOfDay\":0,\"gameVersion\":\"1.6.15\"}";
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        GameStatus status = client.getStatus(INSTANCE_ID);

        assertThat(status.health()).isEqualTo(GameStatus.HealthLevel.LOADED_NO_WORLD);
        assertThat(status.playerCount()).as("世界未加载时不应显示 0 人在线").isNull();
    }

    @Test
    @DisplayName("健康检查报冻结时降级为世界未加载")
    void frozenGameLoopIsNotHealthy() {
        stub.setFrozen(true);

        GameStatus status = client.getStatus(INSTANCE_ID);

        assertThat(status.health()).isEqualTo(GameStatus.HealthLevel.LOADED_NO_WORLD);
    }

    @Test
    @DisplayName("联机状态非 ready 时为 DEGRADED")
    void notReadyIsDegraded() {
        stub.respond("/status", exchange -> {
            String body = "{\"playerCount\":1,\"maxPlayers\":8,\"connectionStatusCode\":\"reconnecting\""
                    + ",\"isOnline\":true,\"farmName\":\"TestFarm\",\"timeOfDay\":900,\"gameVersion\":\"1.6.15\"}";
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        assertThat(client.getStatus(INSTANCE_ID).health()).isEqualTo(GameStatus.HealthLevel.DEGRADED);
    }

    @Test
    @DisplayName("密钥错误时抛 UNAUTHORIZED，而不是返回空数据")
    void wrongApiKeyIsUnauthorized() {
        stub.requireApiKey("the-correct-key");
        stub.withDefaultEndpoints();

        assertThatThrownBy(() -> client.getStatus(INSTANCE_ID))
                .isInstanceOf(GameChannelException.class)
                .satisfies(e -> assertThat(((GameChannelException) e).getKind())
                        .isEqualTo(GameChannelException.Kind.UNAUTHORIZED));
    }

    @Test
    @DisplayName("密钥正确时正常工作")
    void correctApiKeyWorks() {
        stub.requireApiKey(API_KEY);
        stub.withDefaultEndpoints();

        assertThat(client.getStatus(INSTANCE_ID).health()).isEqualTo(GameStatus.HealthLevel.HEALTHY);
    }

    @Test
    @DisplayName("实例不可达时抛 UNREACHABLE")
    void unreachableInstance() throws Exception {
        int freePort;
        try (ServerSocket socket = new ServerSocket(0)) {
            freePort = socket.getLocalPort();
        }
        JunimoRestClient dead = new JunimoRestClient("http://127.0.0.1:" + freePort, id -> API_KEY);

        assertThatThrownBy(() -> dead.getStatus(INSTANCE_ID))
                .isInstanceOf(GameChannelException.class)
                .satisfies(e -> assertThat(((GameChannelException) e).getKind())
                        .isEqualTo(GameChannelException.Kind.UNREACHABLE));
    }

    @Test
    @DisplayName("上游返回 5xx 时抛 BAD_RESPONSE")
    void serverErrorIsBadResponse() {
        stub.respondStatus("/status", 500);

        assertThatThrownBy(() -> client.getStatus(INSTANCE_ID))
                .isInstanceOf(GameChannelException.class)
                .satisfies(e -> assertThat(((GameChannelException) e).getKind())
                        .isEqualTo(GameChannelException.Kind.BAD_RESPONSE));
    }

    @Test
    @DisplayName("/players 结构变化（缺 players 数组）时抛 BAD_RESPONSE")
    void changedPlayersShapeIsDetected() {
        stub.respondJson("/players", "{\"items\":[]}");

        assertThatThrownBy(() -> client.listPlayers(INSTANCE_ID))
                .isInstanceOf(GameChannelException.class)
                .satisfies(e -> {
                    GameChannelException gce = (GameChannelException) e;
                    assertThat(gce.getKind()).isEqualTo(GameChannelException.Kind.BAD_RESPONSE);
                    assertThat(gce.getMessage()).contains("结构可能已变化");
                });
    }

    @Test
    @DisplayName("非 JSON 响应时抛 BAD_RESPONSE")
    void nonJsonResponseIsDetected() {
        stub.respondJson("/status", "not-json-at-all");

        assertThatThrownBy(() -> client.getStatus(INSTANCE_ID))
                .isInstanceOf(GameChannelException.class)
                .satisfies(e -> assertThat(((GameChannelException) e).getKind())
                        .isEqualTo(GameChannelException.Kind.BAD_RESPONSE));
    }
}
