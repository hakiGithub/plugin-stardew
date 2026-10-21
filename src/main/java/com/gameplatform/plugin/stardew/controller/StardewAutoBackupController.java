package com.gameplatform.plugin.stardew.controller;

import com.gameplatform.plugin.schedule.ScheduleVO;
import com.gameplatform.plugin.stardew.schedules.AutoBackupScheduleService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 自动备份计划接口。
 *
 * <p>只管「配置」——真正的周期触发由平台的定时计划体系负责，
 * 运行历史在平台的「任务中心 → 定时计划」里看。
 */
@RestController
@RequestMapping("/api/plugin/stardew/auto-backup")
public class StardewAutoBackupController extends StardewControllerSupport {

    private final AutoBackupScheduleService scheduleService;

    public StardewAutoBackupController(AutoBackupScheduleService scheduleService) {
        this.scheduleService = scheduleService;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> current(@RequestParam("instanceId") long instanceId) {
        ScheduleVO schedule = scheduleService.findByInstance(instanceId);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("configured", schedule != null);
        if (schedule != null) {
            body.put("scheduleId", schedule.getId());
            body.put("name", schedule.getName());
            body.put("cron", schedule.getCron());
        }
        return ResponseEntity.ok(body);
    }

    /**
     * 配置或更新自动备份。
     *
     * @param body {@code intervalHours} 与 {@code keepCount}
     */
    @PostMapping
    public ResponseEntity<Map<String, Object>> configure(@RequestParam("instanceId") long instanceId,
                                                         @RequestBody Map<String, Object> body) {
        int intervalHours = asInt(body.get("intervalHours"), 6);
        int keepCount = asInt(body.get("keepCount"), 7);

        String scheduleId = scheduleService.configure(instanceId, intervalHours, keepCount);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("scheduleId", scheduleId);
        response.put("intervalHours", intervalHours);
        response.put("keepCount", keepCount);
        return ResponseEntity.ok(response);
    }

    /**
     * 关闭自动备份（停用而不是删除，保留运行历史）。
     */
    @PostMapping("/disable")
    public ResponseEntity<Void> disable(@RequestParam("instanceId") long instanceId) {
        scheduleService.disable(instanceId);
        return ResponseEntity.noContent().build();
    }

    /**
     * 立即触发一次备份，不必等下一个周期。
     */
    @PostMapping("/trigger")
    public ResponseEntity<Map<String, Object>> trigger(@RequestParam("instanceId") long instanceId) {
        String runId = scheduleService.triggerNow(instanceId);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("runId", runId);
        return ResponseEntity.ok(response);
    }

    private static int asInt(Object value, int fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("数值参数不合法：" + value);
        }
    }
}
