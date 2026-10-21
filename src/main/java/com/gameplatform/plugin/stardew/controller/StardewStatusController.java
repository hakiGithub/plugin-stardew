package com.gameplatform.plugin.stardew.controller;

import com.gameplatform.plugin.stardew.channel.GameChannelException;
import com.gameplatform.plugin.stardew.service.StardewStatusService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 实例状态接口。
 *
 * <p>路径前缀 {@code /api/plugin/stardew/} 是平台硬约束（跨插件重复注册会抛冲突异常）。
 *
 * <p>注意：子容器的 {@code @ControllerAdvice} 对宿主 DispatcherServlet 不可见
 * （plugin-dst 踩过），因此异常处理写在本类内而不是全局 advice。
 */
@RestController
@RequestMapping("/api/plugin/stardew")
public class StardewStatusController {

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

    /**
     * 把通道异常翻译成可读的 HTTP 语义。
     *
     * <p>分类而非统一 500：运维需要区分「实例没起来」「密钥错了」「上游变了」。
     */
    @ExceptionHandler(GameChannelException.class)
    public ResponseEntity<Map<String, Object>> handleChannelFailure(GameChannelException e) {
        HttpStatus status = switch (e.getKind()) {
            case UNREACHABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case UNAUTHORIZED -> HttpStatus.UNAUTHORIZED;
            case TIMEOUT -> HttpStatus.GATEWAY_TIMEOUT;
            case BAD_RESPONSE -> HttpStatus.BAD_GATEWAY;
        };
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", e.getKind().name());
        body.put("message", e.getMessage());
        return ResponseEntity.status(status).body(body);
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalState(IllegalStateException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", "CONFIGURATION");
        body.put("message", e.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }
}
