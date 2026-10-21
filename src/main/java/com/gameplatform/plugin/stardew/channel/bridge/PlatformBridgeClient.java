package com.gameplatform.plugin.stardew.channel.bridge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gameplatform.plugin.stardew.channel.GameChannelException;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * 自研 bridge mod 的 HTTP 客户端（ADR-0009 通道 ② / ADR-0010）。
 *
 * <p>端点契约（与 {@code bridge/} 下的 C# 实现对应，改动必须两边同步）：
 * <ul>
 *   <li>{@code POST /platform/kick} {@code {playerName}}</li>
 *   <li>{@code POST /platform/ban} {@code {playerName}}</li>
 *   <li>{@code POST /platform/unban} {@code {playerName}}</li>
 *   <li>{@code POST /platform/event} {@code {eventName?}}</li>
 *   <li>{@code POST /platform/save}</li>
 *   <li>{@code POST /platform/backup} → {@code {fileName}}</li>
 *   <li>{@code GET  /platform/backup} → {@code {backups:[...]}}</li>
 *   <li>{@code POST /platform/backup/restore} {@code {fileName}}</li>
 * </ul>
 *
 * <p>鉴权复用上游同一把 API_KEY（ADR-0011 决策 5），不引入第二个密钥面。
 */
public class PlatformBridgeClient {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(15);

    private final String baseUrl;
    private final ApiKeyProvider apiKeyProvider;
    private final HttpClient httpClient;
    private final Duration timeout;

    public interface ApiKeyProvider {
        String apiKeyOf(long instanceId);
    }

    public PlatformBridgeClient(String baseUrl, ApiKeyProvider apiKeyProvider) {
        this(baseUrl, apiKeyProvider, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build(), DEFAULT_TIMEOUT);
    }

    PlatformBridgeClient(String baseUrl, ApiKeyProvider apiKeyProvider,
                         HttpClient httpClient, Duration timeout) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.apiKeyProvider = apiKeyProvider;
        this.httpClient = httpClient;
        this.timeout = timeout;
    }

    public void kick(long instanceId, String playerName) {
        post(instanceId, "/platform/kick", body("playerName", playerName));
    }

    public void ban(long instanceId, String playerName) {
        post(instanceId, "/platform/ban", body("playerName", playerName));
    }

    public void unban(long instanceId, String playerName) {
        post(instanceId, "/platform/unban", body("playerName", playerName));
    }

    public void triggerEvent(long instanceId, String eventName) {
        post(instanceId, "/platform/event", body("eventName", eventName));
    }

    public void saveNow(long instanceId) {
        saveNow(instanceId, false);
    }

    /**
     * 立即存档。
     *
     * <p>{@code force=true} 表示「已知有玩家在线，仍要存档」。上游的强制存档在
     * farmhand 在线时会破坏其状态，因此 bridge 侧默认拒绝（409）。
     * 平台侧**默认不强制**，只在用户明确确认后才传 true。
     */
    public void saveNow(long instanceId, boolean force) {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("force", force);
        post(instanceId, "/platform/save", payload);
    }

    /**
     * 创建备份，返回备份文件名。
     */
    public String createBackup(long instanceId) {
        JsonNode result = post(instanceId, "/platform/backup", MAPPER.createObjectNode());
        String fileName = result.path("fileName").asText("");
        if (fileName.isBlank()) {
            throw new GameChannelException(GameChannelException.Kind.BAD_RESPONSE,
                    "bridge 未返回备份文件名");
        }
        return fileName;
    }

    /**
     * 列出备份。
     */
    public JsonNode listBackups(long instanceId) {
        JsonNode result = send(instanceId, "/platform/backup", "GET", null);
        return result.path("backups");
    }

    /**
     * 从备份恢复。
     *
     * <p>在活世界下恢复必然损坏存档，因此 bridge 默认拒绝（409）。
     * 平台侧恢复流程总是先停实例再恢复，因此传 {@code force=true}；
     * 这个「先停后恢复」的顺序由服务层保证，不交给调用方。
     */
    public void restoreBackup(long instanceId, String fileName) {
        ObjectNode payload = body("fileName", fileName);
        payload.put("force", true);
        post(instanceId, "/platform/backup/restore", payload);
    }

    private ObjectNode body(String key, String value) {
        ObjectNode node = MAPPER.createObjectNode();
        if (value != null) {
            node.put(key, value);
        }
        return node;
    }

    private JsonNode post(long instanceId, String path, ObjectNode payload) {
        return send(instanceId, path, "POST", payload);
    }

    private JsonNode send(long instanceId, String path, String method, ObjectNode payload) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(timeout)
                .header("Accept", "application/json");

        if ("POST".equals(method)) {
            String json;
            try {
                json = MAPPER.writeValueAsString(payload == null ? MAPPER.createObjectNode() : payload);
            } catch (Exception e) {
                throw new GameChannelException(GameChannelException.Kind.BAD_RESPONSE, "请求体序列化失败", e);
            }
            builder.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json));
        } else {
            builder.GET();
        }

        String apiKey = apiKeyProvider.apiKeyOf(instanceId);
        if (apiKey != null && !apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }

        HttpResponse<String> response;
        try {
            response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (java.net.http.HttpTimeoutException e) {
            throw new GameChannelException(GameChannelException.Kind.TIMEOUT, "bridge 请求超时：" + path, e);
        } catch (java.io.IOException e) {
            throw new GameChannelException(GameChannelException.Kind.UNREACHABLE,
                    "无法连接 bridge（模组可能未安装或未重启）：" + baseUrl, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GameChannelException(GameChannelException.Kind.TIMEOUT, "bridge 请求被中断", e);
        }

        int code = response.statusCode();
        if (code == 401 || code == 403) {
            throw new GameChannelException(GameChannelException.Kind.UNAUTHORIZED,
                    "bridge 拒绝了 API 密钥");
        }
        if (code != 200) {
            throw new GameChannelException(GameChannelException.Kind.BAD_RESPONSE,
                    "bridge 返回 " + code + "：" + response.body());
        }

        try {
            JsonNode root = MAPPER.readTree(response.body());
            // bridge 用 success 字段表达业务结果
            if (root.has("success") && !root.path("success").asBoolean(false)) {
                throw new GameChannelException(GameChannelException.Kind.BAD_RESPONSE,
                        root.path("message").asText("bridge 执行失败"));
            }
            return root;
        } catch (GameChannelException e) {
            throw e;
        } catch (Exception e) {
            throw new GameChannelException(GameChannelException.Kind.BAD_RESPONSE,
                    "无法解析 bridge 响应", e);
        }
    }
}
