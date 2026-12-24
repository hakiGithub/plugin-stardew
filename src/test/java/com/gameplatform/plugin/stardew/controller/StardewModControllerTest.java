package com.gameplatform.plugin.stardew.controller;

import com.gameplatform.plugin.stardew.mods.StardewModService;
import com.gameplatform.plugin.stardew.mods.FakeInstanceFileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 模组接口的 HTTP 契约。
 */
class StardewModControllerTest {

    private static final long INSTANCE_ID = 7L;
    // 与生产代码保持一致：模组在 /data/Stardew/Mods（相对 /data）
    // 引用生产常量：路径改过一次（Stardew/Mods -> game/Mods），
    // 若测试各写一份，改漏一处就会得到「测试全绿、线上全错」。
    private static final String MODS = com.gameplatform.plugin.stardew.mods.StardewModService.MODS_DIR;

    private FakeInstanceFileService fileService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        fileService = new FakeInstanceFileService();
        fileService.addDirectory(MODS);
        fileService.addDirectory(MODS + "/Automate");
        fileService.addFile(MODS + "/Automate/manifest.json",
                "{\"Name\":\"Automate\",\"Version\":\"2.0.1\",\"Author\":\"Pathoschild\"}");
        fileService.addDirectory(MODS + "/JunimoServer");
        fileService.addFile(MODS + "/JunimoServer/manifest.json",
                "{\"Name\":\"JunimoServer\",\"Version\":\"1.4.1\"}");

        mockMvc = MockMvcBuilders
                .standaloneSetup(new StardewModController(new StardewModService(fileService)))
                .build();
    }

    @Test
    @DisplayName("列表返回模组与「需重启生效」标记")
    void listReturnsMods() throws Exception {
        mockMvc.perform(get("/api/plugin/stardew/mods").param("instanceId", String.valueOf(INSTANCE_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(2))
                .andExpect(jsonPath("$.requiresRestartToApply").value(true))
                .andExpect(jsonPath("$.mods[?(@.folderName=='JunimoServer')].builtIn").value(true));
    }

    @Test
    @DisplayName("删除自定义模组返回 204")
    void deleteCustomMod() throws Exception {
        mockMvc.perform(delete("/api/plugin/stardew/mods/Automate")
                        .param("instanceId", String.valueOf(INSTANCE_ID)))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("删除内置模组被拒绝")
    void deleteBuiltInRejected() throws Exception {
        mockMvc.perform(delete("/api/plugin/stardew/mods/JunimoServer")
                        .param("instanceId", String.valueOf(INSTANCE_ID)))
                .andExpect(status().is4xxClientError());
    }

    @Test
    @DisplayName("读取无配置文件的模组返回 hasConfig=false")
    void readConfigWhenMissing() throws Exception {
        mockMvc.perform(get("/api/plugin/stardew/mods/Automate/config")
                        .param("instanceId", String.valueOf(INSTANCE_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasConfig").value(false));
    }

    @Test
    @DisplayName("写入合法配置返回 204")
    void writeValidConfig() throws Exception {
        mockMvc.perform(put("/api/plugin/stardew/mods/Automate/config")
                        .param("instanceId", String.valueOf(INSTANCE_ID))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"{\\\"enabled\\\":false}\"}"))
                .andExpect(status().isNoContent());
    }
}
