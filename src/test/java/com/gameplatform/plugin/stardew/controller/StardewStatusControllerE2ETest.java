package com.gameplatform.plugin.stardew.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.plugin.stardew.channel.GameChannelException;
import com.gameplatform.plugin.stardew.channel.GameStatus;
import com.gameplatform.plugin.stardew.channel.StardewGameClient;
import com.gameplatform.plugin.stardew.channel.rest.JunimoRestClient;
import com.gameplatform.plugin.stardew.service.StardewStatusService;
import com.gameplatform.plugin.stardew.testing.StubJunimoServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 档 1 端到端：向控制器发真 HTTP，完整走 controller → service → adapter → 桩服务。
 *
 * <p>这是票 04 的核心验收：证明整条链路在没有 docker、没有 Steam 账号时也能被真实验证。
 */
class StardewStatusControllerE2ETest {

    private static final long INSTANCE_ID = 7L;
    private static final String API_KEY = "e2e-test-key";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private StubJunimoServer stub;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        stub = new StubJunimoServer();
        stub.withDefaultEndpoints();

        StardewGameClient client = new JunimoRestClient(stub.baseUrl(), id -> API_KEY);
        StardewStatusController controller = new StardewStatusController(new StardewStatusService(client));
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @AfterEach
    void tearDown() {
        stub.close();
    }

    @Test
    @DisplayName("健康实例返回完整状态与解释文案")
    void healthyInstance() throws Exception {
        mockMvc.perform(get("/api/plugin/stardew/status").param("instanceId", String.valueOf(INSTANCE_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status.health").value("HEALTHY"))
                .andExpect(jsonPath("$.status.farmName").value("TestFarm"))
                .andExpect(jsonPath("$.status.playerCount").value(2))
                .andExpect(jsonPath("$.status.season").value("fall"))
                .andExpect(jsonPath("$.status.timeOfDay").value(1430))
                .andExpect(jsonPath("$.healthText").value("运行正常"));
    }

    @Test
    @DisplayName("世界未加载时返回 LOADED_NO_WORLD 与可操作提示，玩家数为 null")
    void worldNotLoaded() throws Exception {
        stub.respond("/status", exchange -> {
            String body = "{\"playerCount\":0,\"maxPlayers\":8,\"connectionStatusCode\":\"starting\""
                    + ",\"isOnline\":true,\"farmName\":\"\",\"timeOfDay\":0,\"gameVersion\":\"1.6.15\"}";
            byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        mockMvc.perform(get("/api/plugin/stardew/status").param("instanceId", String.valueOf(INSTANCE_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status.health").value("LOADED_NO_WORLD"))
                .andExpect(jsonPath("$.status.playerCount").doesNotExist())
                .andExpect(jsonPath("$.healthText").value(
                        org.hamcrest.Matchers.containsString("重新加载存档")));
    }

    @Test
    @DisplayName("实例不可达时返回 503 与 UNREACHABLE")
    void unreachableReturns503() throws Exception {
        stub.close(); // 关掉桩，模拟实例没起来

        mockMvc.perform(get("/api/plugin/stardew/status").param("instanceId", String.valueOf(INSTANCE_ID)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("UNREACHABLE"));
    }

    @Test
    @DisplayName("密钥错误时返回 401 与 UNAUTHORIZED")
    void unauthorizedReturns401() throws Exception {
        stub.requireApiKey("correct-key");
        stub.withDefaultEndpoints();

        mockMvc.perform(get("/api/plugin/stardew/status").param("instanceId", String.valueOf(INSTANCE_ID)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
    }

    @Test
    @DisplayName("上游 5xx 时返回 502 与 BAD_RESPONSE")
    void badUpstreamReturns502() throws Exception {
        stub.respondStatus("/status", 503);

        mockMvc.perform(get("/api/plugin/stardew/status").param("instanceId", String.valueOf(INSTANCE_ID)))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("BAD_RESPONSE"));
    }

    @Test
    @DisplayName("缺少 instanceId 参数时返回 4xx，而不是 500")
    void missingInstanceId() throws Exception {
        mockMvc.perform(get("/api/plugin/stardew/status"))
                .andExpect(status().is4xxClientError());
    }

    @Test
    @DisplayName("重新加载存档：上游受理返回 204")
    void reloadSaveAccepted() throws Exception {
        stub.respondJson("/reload", "{\"success\":true}");

        mockMvc.perform(post("/api/plugin/stardew/reload-save")
                        .param("instanceId", String.valueOf(INSTANCE_ID)))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("重新加载存档：上游拒绝时返回 502 并带原因")
    void reloadSaveRejected() throws Exception {
        stub.respondJson("/reload", "{\"success\":false,\"message\":\"世界尚未加载，无法重新加载\"}");

        mockMvc.perform(post("/api/plugin/stardew/reload-save")
                        .param("instanceId", String.valueOf(INSTANCE_ID)))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value("世界尚未加载，无法重新加载"));
    }
}
