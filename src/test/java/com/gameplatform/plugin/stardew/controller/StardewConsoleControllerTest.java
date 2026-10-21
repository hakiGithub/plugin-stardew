package com.gameplatform.plugin.stardew.controller;

import com.gameplatform.plugin.stardew.channel.GameStatus;
import com.gameplatform.plugin.stardew.console.StardewAuditService;
import com.gameplatform.plugin.stardew.console.StardewLogService;
import com.gameplatform.plugin.stardew.mods.FakeInstanceFileService;
import com.gameplatform.plugin.stardew.secret.InMemoryExtensionClient;
import com.gameplatform.plugin.stardew.testing.StubGameClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 控制台的 HTTP 契约——重点验证白名单在接口层确实生效。
 */
class StardewConsoleControllerTest {

    private static final long INSTANCE_ID = 7L;

    private FakeInstanceFileService fileService;
    private List<String> executed;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        fileService = new FakeInstanceFileService();
        executed = new ArrayList<>();

        StubGameClient client = new StubGameClient() {
            @Override
            public GameStatus getStatus(long instanceId) {
                return GameStatus.down();
            }

            @Override
            public void saveNow(long instanceId) {
                executed.add("save");
            }

            @Override
            public void reloadSave(long instanceId) {
                executed.add("reload");
            }

            @Override
            public void broadcast(long instanceId, String message) {
                executed.add("broadcast:" + message);
            }

            @Override
            public void triggerEvent(long instanceId, String eventName) {
                executed.add("event:" + eventName);
            }
        };

        StardewConsoleController controller = new StardewConsoleController(
                new StardewLogService(fileService),
                client,
                new StardewAuditService(new InMemoryExtensionClient()));

        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    @DisplayName("动作清单只暴露预定义动作")
    void actionsListIsClosed() throws Exception {
        mockMvc.perform(get("/api/plugin/stardew/console/actions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.actions.length()").value(4))
                .andExpect(jsonPath("$.actions[?(@.key=='save')].dangerous").value(false))
                .andExpect(jsonPath("$.actions[?(@.key=='reload')].dangerous").value(true));
    }

    @Test
    @DisplayName("执行白名单内动作成功")
    void executesWhitelistedAction() throws Exception {
        mockMvc.perform(post("/api/plugin/stardew/console/execute")
                        .param("instanceId", String.valueOf(INSTANCE_ID))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"save\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        org.assertj.core.api.Assertions.assertThat(executed).containsExactly("save");
    }

    @Test
    @DisplayName("任意命令被拒绝，且不会触达游戏")
    void rejectsArbitraryCommand() throws Exception {
        mockMvc.perform(post("/api/plugin/stardew/console/execute")
                        .param("instanceId", String.valueOf(INSTANCE_ID))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"give 100 gold\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_ARGUMENT"));

        org.assertj.core.api.Assertions.assertThat(executed).isEmpty();
    }

    @Test
    @DisplayName("参数不合法的动作被拒绝")
    void rejectsInvalidArgument() throws Exception {
        mockMvc.perform(post("/api/plugin/stardew/console/execute")
                        .param("instanceId", String.valueOf(INSTANCE_ID))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"event\",\"argument\":\"ev; rm -rf /\"}"))
                .andExpect(status().isBadRequest());

        org.assertj.core.api.Assertions.assertThat(executed).isEmpty();
    }

    @Test
    @DisplayName("日志分类过滤返回匹配行")
    void logsFilterByCategory() throws Exception {
        fileService.addDirectory("logs");
        fileService.addFile("logs/SMAPI-latest.txt",
                "[INFO] started\n[ERROR] something broke\n[INFO] fine");

        mockMvc.perform(get("/api/plugin/stardew/logs")
                        .param("instanceId", String.valueOf(INSTANCE_ID))
                        .param("category", "error"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.lines.length()").value(1))
                .andExpect(jsonPath("$.lines[0]").value("[ERROR] something broke"));
    }

    @Test
    @DisplayName("日志文件不存在时返回 available=false 而非报错")
    void missingLogIsNotAnError() throws Exception {
        mockMvc.perform(get("/api/plugin/stardew/logs")
                        .param("instanceId", String.valueOf(INSTANCE_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.lines.length()").value(0));
    }
}
