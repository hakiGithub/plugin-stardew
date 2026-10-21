package com.gameplatform.plugin.stardew.testing;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 冒充上游 JunimoServer REST API 的桩服务（票 04，唯一的测试接缝）。
 *
 * <p>目的：让「controller → service → adapter → HTTP」整条链路在没有 docker、没有
 * Steam 账号的情况下也能被真实地验证。它返回的响应形状<b>照抄上游源码的模型定义</b>
 * （{@code ApiService.cs}），因此上游改结构时这里的夹具会先红。
 *
 * <p>这不是 mock 库意义上的 mock：它监听真实的 HTTP 端口，被测代码发真实请求。
 */
public class StubJunimoServer implements AutoCloseable {

    private final HttpServer server;
    private final Map<String, Handler> handlers = new ConcurrentHashMap<>();
    private volatile String expectedApiKey;
    private volatile boolean healthy = true;
    private volatile boolean frozen = false;

    public StubJunimoServer() {
        try {
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException("无法启动桩服务", e);
        }
        this.server.createContext("/", this::dispatch);
        this.server.start();
    }

    @FunctionalInterface
    public interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    /** 桩服务根 URL，形如 http://127.0.0.1:54321 */
    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /**
     * 要求请求必须带指定密钥；设为 null 表示不校验。
     */
    public void requireApiKey(String apiKey) {
        this.expectedApiKey = apiKey;
    }

    public void setHealthy(boolean healthy) {
        this.healthy = healthy;
    }

    public void setFrozen(boolean frozen) {
        this.frozen = frozen;
    }

    /**
     * 注册一个端点，返回固定 JSON 体。
     */
    public void respondJson(String path, String json) {
        handlers.put(path, exchange -> write(exchange, 200, json));
    }

    /**
     * 注册一个端点，返回指定状态码。
     */
    public void respondStatus(String path, int status) {
        handlers.put(path, exchange -> write(exchange, status, ""));
    }

    /**
     * 注册一个原样转发的端点处理器。
     */
    public void respond(String path, Handler handler) {
        handlers.put(path, handler);
    }

    /**
     * 预置一组符合上游模型结构的默认响应。
     */
    public void withDefaultEndpoints() {
        respond("/health", exchange -> {
            String body = "{\"status\":\"" + (healthy ? "ok" : "degraded")
                    + "\",\"timestamp\":\"2026-10-22T00:00:00Z\""
                    + ",\"lastTickMs\":16,\"pendingActions\":0,\"gameAvailable\":true"
                    + ",\"tickCount\":123456,\"isFrozen\":" + frozen + "}";
            write(exchange, 200, body);
        });

        respond("/status", exchange -> {
            String body = "{\"playerCount\":2,\"maxPlayers\":8"
                    + ",\"inviteCode\":\"S1A2B3C4\",\"steamRelayReady\":true"
                    + ",\"galaxyLobbyState\":\"connected\",\"steamSessionState\":\"connected\""
                    + ",\"authReadiness\":\"ok\",\"connectionStatusCode\":\"ready\""
                    + ",\"serverVersion\":\"1.4.1\",\"gameVersion\":\"1.6.15\""
                    + ",\"isOnline\":true,\"isReady\":true,\"dayTransitionComplete\":true"
                    + ",\"lastUpdated\":\"2026-10-22T00:00:00Z\""
                    + ",\"farmName\":\"TestFarm\",\"serverName\":\"我的农场\""
                    + ",\"startedAtUtc\":\"2026-10-22T00:00:00Z\""
                    + ",\"day\":12,\"season\":\"fall\",\"year\":3"
                    + ",\"timeOfDay\":1430,\"farmTypeKey\":\"standard\""
                    + ",\"isPaused\":false,\"tps\":60.0,\"sequence\":42}";
            write(exchange, 200, body);
        });

        respond("/players", exchange -> {
            String body = "{\"players\":["
                    + "{\"id\":1001,\"name\":\"Alice\",\"isOnline\":true,\"location\":\"Farm\"},"
                    + "{\"id\":1002,\"name\":\"Bob\",\"isOnline\":true,\"location\":\"Town\"}"
                    + "],\"sequence\":42}";
            write(exchange, 200, body);
        });
    }

    private void dispatch(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();

        String required = expectedApiKey;
        if (required != null) {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (auth == null || !auth.equals("Bearer " + required)) {
                write(exchange, 401, "{\"error\":\"unauthorized\"}");
                return;
            }
        }

        Handler handler = handlers.get(path);
        if (handler == null) {
            write(exchange, 404, "{\"error\":\"not found: " + path + "\"}");
            return;
        }
        handler.handle(exchange);
    }

    private static void write(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        } else {
            exchange.close();
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
