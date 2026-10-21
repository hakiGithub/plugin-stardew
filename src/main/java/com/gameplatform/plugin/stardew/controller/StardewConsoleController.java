package com.gameplatform.plugin.stardew.controller;

import com.gameplatform.plugin.stardew.channel.StardewGameClient;
import com.gameplatform.plugin.stardew.console.ConsoleActionRegistry;
import com.gameplatform.plugin.stardew.console.StardewAuditService;
import com.gameplatform.plugin.stardew.console.StardewLogService;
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
 * 日志与控制台接口。
 *
 * <p>控制台<b>不接受任意命令</b>，只接受 {@link ConsoleActionRegistry} 里预定义的动作。
 * 这是与参考实现最大的差异：它的终端是自由输入框，等价于任意命令注入。
 */
@RestController
@RequestMapping("/api/plugin/stardew")
public class StardewConsoleController extends StardewControllerSupport {

    private final StardewLogService logService;
    private final StardewGameClient gameClient;
    private final StardewAuditService auditService;

    public StardewConsoleController(StardewLogService logService,
                                    StardewGameClient gameClient,
                                    StardewAuditService auditService) {
        this.logService = logService;
        this.gameClient = gameClient;
        this.auditService = auditService;
    }

    @GetMapping("/logs")
    public ResponseEntity<Map<String, Object>> logs(@RequestParam("instanceId") long instanceId,
                                                    @RequestParam(value = "category", required = false) String category,
                                                    @RequestParam(value = "lines", defaultValue = "300") int lines,
                                                    @RequestParam(value = "search", required = false) String search) {
        StardewLogService.LogResult result = logService.read(instanceId, category, lines, search);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("lines", result.lines());
        body.put("source", result.source());
        body.put("available", result.available());
        body.put("message", result.message());
        return ResponseEntity.ok(body);
    }

    /**
     * 列出可执行的动作。前端据此渲染按钮，而不是给一个输入框。
     */
    @GetMapping("/console/actions")
    public ResponseEntity<Map<String, Object>> actions() {
        List<Map<String, Object>> actions = ConsoleActionRegistry.all().stream().map(a -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", a.key());
            item.put("label", a.label());
            item.put("dangerous", a.dangerous());
            item.put("requiresAdmin", a.requiresAdmin());
            item.put("argumentHint", a.argumentHint());
            return item;
        }).toList();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("actions", actions);
        return ResponseEntity.ok(body);
    }

    /**
     * 执行预定义动作。
     */
    @PostMapping("/console/execute")
    public ResponseEntity<Map<String, Object>> execute(@RequestParam("instanceId") long instanceId,
                                                       @RequestBody Map<String, String> request) {
        String actionKey = request.get("action");
        String argument = request.get("argument");
        String operator = request.get("operator");

        ConsoleActionRegistry.Action action = ConsoleActionRegistry.find(actionKey)
                .orElseThrow(() -> new IllegalArgumentException(
                        "不支持的动作：" + actionKey + "。控制台只接受预定义动作。"));

        if (!action.accepts(argument)) {
            auditService.record(instanceId, action.key(), argument, operator, false, "参数不合法");
            throw new IllegalArgumentException(
                    "参数不合法，期望：" + action.argumentHint());
        }

        try {
            switch (action.key()) {
                case "save" -> gameClient.saveNow(instanceId);
                case "reload" -> gameClient.reloadSave(instanceId);
                case "broadcast" -> gameClient.broadcast(instanceId, argument);
                case "event" -> gameClient.triggerEvent(instanceId, argument);
                default -> throw new IllegalArgumentException("未实现的动作：" + action.key());
            }
            auditService.record(instanceId, action.key(), argument, operator, true, "执行成功");

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", true);
            body.put("action", action.key());
            return ResponseEntity.ok(body);
        } catch (RuntimeException e) {
            auditService.record(instanceId, action.key(), argument, operator, false, e.getMessage());
            throw e;
        }
    }
}
