package com.gameplatform.plugin.stardew.controller;

import com.gameplatform.plugin.stardew.channel.StardewGameClient;
import com.gameplatform.plugin.stardew.saves.StardewSaveService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 存档与备份接口。
 */
@RestController
@RequestMapping("/api/plugin/stardew")
public class StardewSaveController extends StardewControllerSupport {

    private final StardewSaveService saveService;

    public StardewSaveController(StardewSaveService saveService) {
        this.saveService = saveService;
    }

    @GetMapping("/backups")
    public ResponseEntity<Map<String, Object>> list(@RequestParam("instanceId") long instanceId) {
        List<StardewGameClient.BackupEntry> backups = saveService.listBackups(instanceId);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("backups", backups);
        body.put("count", backups.size());
        return ResponseEntity.ok(body);
    }

    /**
     * 创建备份。
     */
    @PostMapping("/backups")
    public ResponseEntity<Map<String, Object>> create(@RequestParam("instanceId") long instanceId,
                                                      @RequestBody(required = false) Map<String, String> request) {
        String operator = request == null ? null : request.get("operator");
        String fileName = saveService.createBackup(instanceId, operator);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("fileName", fileName);
        return ResponseEntity.ok(body);
    }

    /**
     * 从备份恢复。
     *
     * <p>若要一并停机与重启，用 {@code restart=true}——服务层会保证顺序。
     */
    @PostMapping("/backups/restore")
    public ResponseEntity<Map<String, Object>> restore(@RequestParam("instanceId") long instanceId,
                                                       @RequestBody Map<String, Object> request) {
        String fileName = request.get("fileName") == null ? null : String.valueOf(request.get("fileName"));
        String operator = request.get("operator") == null ? null : String.valueOf(request.get("operator"));
        boolean restart = Boolean.TRUE.equals(request.get("restart"));

        if (restart) {
            saveService.restoreAndRestart(instanceId, fileName, operator);
        } else {
            saveService.restore(instanceId, fileName, operator);
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("fileName", fileName);
        body.put("restarted", restart);
        return ResponseEntity.ok(body);
    }
}
