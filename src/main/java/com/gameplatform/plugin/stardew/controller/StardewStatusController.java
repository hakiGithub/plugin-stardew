package com.gameplatform.plugin.stardew.controller;

import com.gameplatform.plugin.stardew.service.StardewStatusService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 实例状态接口。
 *
 * <p>路径前缀 {@code /api/plugin/stardew/} 是平台硬约束（跨插件重复注册会抛冲突异常）。
 *
 * <p>异常映射继承自 {@link StardewControllerSupport}——子容器的全局 advice 不可见，
 * 因此必须由控制器自身提供。
 */
@RestController
@RequestMapping("/api/plugin/stardew")
public class StardewStatusController extends StardewControllerSupport {

    private final StardewStatusService statusService;

    public StardewStatusController(StardewStatusService statusService) {
        this.statusService = statusService;
    }

    @GetMapping("/status")
    public ResponseEntity<?> status(@RequestParam("instanceId") long instanceId) {
        StardewStatusService.StatusView view = statusService.getStatus(instanceId);
        return ResponseEntity.ok(view);
    }

    /**
     * 让实例重新加载当前存档——把「世界未加载」这个状态变成可自助修复的问题。
     */
    @PostMapping("/reload-save")
    public ResponseEntity<Void> reloadSave(@RequestParam("instanceId") long instanceId) {
        statusService.reloadSave(instanceId);
        return ResponseEntity.noContent().build();
    }
}
