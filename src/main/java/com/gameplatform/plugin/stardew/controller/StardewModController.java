package com.gameplatform.plugin.stardew.controller;

import com.gameplatform.plugin.stardew.mods.StardewMod;
import com.gameplatform.plugin.stardew.mods.StardewModService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模组管理接口。
 *
 * <p>路径前缀受平台约束，固定为 {@code /api/plugin/stardew/}。
 */
@RestController
@RequestMapping("/api/plugin/stardew/mods")
public class StardewModController extends StardewControllerSupport {

    private final StardewModService modService;

    public StardewModController(StardewModService modService) {
        this.modService = modService;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> list(@RequestParam("instanceId") long instanceId,
                                                    @RequestParam(value = "apiVersion", required = false) String apiVersion) {
        List<StardewMod> mods = modService.listMods(instanceId, apiVersion);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("mods", mods);
        body.put("count", mods.size());
        // 装/删模组后必须重启实例才生效，前端据此给出提示
        body.put("requiresRestartToApply", true);
        return ResponseEntity.ok(body);
    }

    @DeleteMapping("/{folderName}")
    public ResponseEntity<Void> delete(@RequestParam("instanceId") long instanceId,
                                       @PathVariable("folderName") String folderName) {
        modService.deleteMod(instanceId, folderName);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{folderName}/config")
    public ResponseEntity<Map<String, Object>> readConfig(@RequestParam("instanceId") long instanceId,
                                                          @PathVariable("folderName") String folderName) {
        Map<String, Object> body = new LinkedHashMap<>();
        String content = modService.readModConfig(instanceId, folderName);
        body.put("folderName", folderName);
        body.put("content", content);
        body.put("hasConfig", !content.isEmpty());
        return ResponseEntity.ok(body);
    }

    @PutMapping("/{folderName}/config")
    public ResponseEntity<Void> writeConfig(@RequestParam("instanceId") long instanceId,
                                            @PathVariable("folderName") String folderName,
                                            @RequestBody Map<String, String> request) {
        modService.writeModConfig(instanceId, folderName, request.get("content"));
        return ResponseEntity.noContent().build();
    }
}
