package com.gameplatform.plugin.stardew.controller;

import com.gameplatform.plugin.stardew.channel.GameChannelException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 插件控制器的公共异常映射基类。
 *
 * <p><b>为什么要有基类：</b>子容器的 {@code @ControllerAdvice} 对宿主的 DispatcherServlet
 * 不可见（plugin-dst 踩过这个坑），全局 advice 不会生效。因此每个控制器都必须自己继承
 * 这组 {@code @ExceptionHandler}，否则参数校验失败会变成 500。
 *
 * <p>映射原则：把异常分类成客户端错误（4xx）或上游/服务端错误（5xx），
 * 并带上可读的 {@code message}，让前端能直接展示。
 */
public abstract class StardewControllerSupport {

    @ExceptionHandler(GameChannelException.class)
    public ResponseEntity<Map<String, Object>> handleChannelFailure(GameChannelException e) {
        HttpStatus status = switch (e.getKind()) {
            case UNREACHABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case UNAUTHORIZED -> HttpStatus.UNAUTHORIZED;
            case TIMEOUT -> HttpStatus.GATEWAY_TIMEOUT;
            case BAD_RESPONSE -> HttpStatus.BAD_GATEWAY;
        };
        return error(status, e.getKind().name(), e.getMessage());
    }

    /**
     * 参数与状态校验失败：模组名非法、内置模组不可删、配置不是合法 JSON 等。
     * 这些是调用方的问题，应当是 400 而不是 500。
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException e) {
        return error(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", e.getMessage());
    }

    /**
     * 前置条件不满足：例如实例还没配置密钥。
     */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalState(IllegalStateException e) {
        return error(HttpStatus.CONFLICT, "CONFIGURATION", e.getMessage());
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", code);
        body.put("message", message);
        return ResponseEntity.status(status).body(body);
    }
}
