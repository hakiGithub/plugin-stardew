package com.gameplatform.plugin.stardew.channel.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.plugin.stardew.channel.GameChannelException;
import com.gameplatform.plugin.stardew.channel.GamePlayer;
import com.gameplatform.plugin.stardew.channel.GameStatus;
import com.gameplatform.plugin.stardew.channel.HealthEvaluator;
import com.gameplatform.plugin.stardew.channel.StardewGameClient;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 基于上游 REST API 的控制通道（ADR-0009 通道 ①）。
 *
 * <p>端点与字段依据上游源码 {@code mod/JunimoServer/Services/Api/ApiService.cs}（commit 4e4e4eb）：
 * <ul>
 *   <li>{@code GET /status} → {@code ServerStatus}</li>
 *   <li>{@code GET /players} → {@code PlayersResponse{players[], sequence}}</li>
 *   <li>{@code GET /health} → {@code HealthResponse{status, isFrozen, tickCount, ...}}</li>
 * </ul>
 *
 * <p>鉴权：{@code Authorization: Bearer <API_KEY>}。上游 {@code Env.cs} 注释里写的
 * {@code X-API-Key} 是过时信息，不要采信。
 */
public class JunimoRestClient implements StardewGameClient {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);

    private final String baseUrl;
    private final ApiKeyProvider apiKeyProvider;
    private final HttpClient httpClient;
    private final Duration timeout;

    /**
     * 按实例提供 API 密钥。由上层（密钥服务）实现，避免把持久化细节带进适配器。
     */
    public interface ApiKeyProvider {
        String apiKeyOf(long instanceId);
    }

    public JunimoRestClient(String baseUrl, ApiKeyProvider apiKeyProvider) {
        this(baseUrl, apiKeyProvider, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build(), DEFAULT_TIMEOUT);
    }

    JunimoRestClient(String baseUrl, ApiKeyProvider apiKeyProvider, HttpClient httpClient, Duration timeout) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.apiKeyProvider = apiKeyProvider;
        this.httpClient = httpClient;
        this.timeout = timeout;
    }

    @Override
    public GameStatus getStatus(long instanceId) {
        JsonNode status = getJson(instanceId, "/status");
        // /status 无鉴权也可访问，但我们要的是「世界是否真的加载」，需结合 /health
        boolean healthOk = fetchHealthOk(instanceId);

        String farmName = status.path("farmName").asText("");
        int timeOfDay = status.path("timeOfDay").asInt(0);
        String connectionStatusCode = status.path("connectionStatusCode").asText("");
        boolean processAlive = status.path("isOnline").asBoolean(true);

        GameStatus.HealthLevel level =
                HealthEvaluator.evaluate(processAlive, healthOk, farmName, timeOfDay, connectionStatusCode);

        Integer playerCount = status.path("playerCount").isMissingNode() || status.path("playerCount").isNull()
                ? null : status.path("playerCount").asInt();
        Integer maxPlayers = status.path("maxPlayers").isMissingNode() || status.path("maxPlayers").isNull()
                ? null : status.path("maxPlayers").asInt();

        return new GameStatus(
                level,
                farmName,
                status.path("serverName").asText(""),
                status.path("year").asInt(0),
                status.path("season").asText(""),
                status.path("day").asInt(0),
                timeOfDay,
                // 世界未加载时不报人数，避免「0 人在线」这种同样误导的信息（ADR-0007）
                level == GameStatus.HealthLevel.LOADED_NO_WORLD ? null : playerCount,
                maxPlayers,
                status.path("tps").asDouble(0),
                status.path("isPaused").asBoolean(false),
                status.path("inviteCode").asText(""),
                connectionStatusCode,
                status.path("gameVersion").asText(""),
                status.path("startedAtUtc").isNull() ? null : status.path("startedAtUtc").asText(null));
    }

    @Override
    public List<GamePlayer> listPlayers(long instanceId) {
        JsonNode root = getJson(instanceId, "/players");
        JsonNode players = root.path("players");
        if (!players.isArray()) {
            throw new GameChannelException(GameChannelException.Kind.BAD_RESPONSE,
                    "/players 响应缺少 players 数组，上游结构可能已变化");
        }

        List<GamePlayer> result = new ArrayList<>();
        for (JsonNode p : players) {
            result.add(new GamePlayer(
                    p.path("id").asLong(0),
                    p.path("name").asText(""),
                    p.path("isOnline").asBoolean(false),
                    p.path("location").asText(""),
                    // 上游 /players 不返回槽位号；这里如实为 null，不伪造
                    null));
        }
        return result;
    }

    @Override
    public void reloadSave(long instanceId) {
        // 上游：POST /reload（ApiService.cs 的 HandlePostReloadAsync）
        JsonNode result = sendJson(instanceId, "/reload", "POST");
        // 上游用 success 字段表达是否受理；缺失时不阻塞（不同版本字段可能不同）
        if (result.has("success") && !result.path("success").asBoolean(false)) {
            String message = result.path("message").asText("上游拒绝重新加载存档");
            throw new GameChannelException(GameChannelException.Kind.BAD_RESPONSE, message);
        }
    }

    @Override
    public void saveNow(long instanceId) {
        // 上游的强制存档只有 /test/force_save，生产环境 404。
        // 因此存档走 bridge mod 的 /platform/save；本适配器不实现，
        // 由 PlatformBridgeAdapter 承担（见 ADR-0009 通道 ②）。
        throw new GameChannelException(GameChannelException.Kind.BAD_RESPONSE,
                "存档动作需要 bridge mod 通道，当前适配器未提供");
    }

    @Override
    public void broadcast(long instanceId, String message) {
        // 上游广播可经 WS chat_send；当前实现尚未接入 WS，
        // 由 bridge mod 通道承担。
        throw new GameChannelException(GameChannelException.Kind.BAD_RESPONSE,
                "广播动作需要 bridge mod 通道，当前适配器未提供");
    }

    @Override
    public void triggerEvent(long instanceId, String eventName) {
        // 上游 !event 只是游戏内聊天命令，REST/FIFO/tmux 都调不到。
        // 必须由 bridge mod 提供（ADR-0010）。
        throw new GameChannelException(GameChannelException.Kind.BAD_RESPONSE,
                "事件推进需要 bridge mod 通道，当前适配器未提供");
    }

    // ---- 以下能力上游 REST 不提供，由 bridge 适配器承担（ADR-0009 通道 ②）----

    @Override
    public void kick(long instanceId, String playerName) {
        throw requiresBridge("踢人");
    }

    @Override
    public void ban(long instanceId, String playerName) {
        throw requiresBridge("封禁");
    }

    @Override
    public void unban(long instanceId, String playerName) {
        throw requiresBridge("解封");
    }

    @Override
    public String createBackup(long instanceId) {
        throw requiresBridge("创建备份");
    }

    @Override
    public List<BackupEntry> listBackups(long instanceId) {
        throw requiresBridge("列出备份");
    }

    @Override
    public void restoreBackup(long instanceId, String fileName) {
        throw requiresBridge("恢复备份");
    }

    private static GameChannelException requiresBridge(String capability) {
        return new GameChannelException(GameChannelException.Kind.BAD_RESPONSE,
                capability + "需要 bridge mod 通道，当前适配器未提供");
    }

    /**
     * 探测 /health。失败不抛出——世界是否加载由 /status 判定，
     * 健康端点不可用只说明「服务层还没起来」。
     */
    private boolean fetchHealthOk(long instanceId) {
        try {
            JsonNode health = getJson(instanceId, "/health");
            boolean ok = "ok".equalsIgnoreCase(health.path("status").asText(""));
            boolean frozen = health.path("isFrozen").asBoolean(false);
            return ok && !frozen;
        } catch (GameChannelException e) {
            if (e.getKind() == GameChannelException.Kind.UNAUTHORIZED) {
                // 鉴权问题不应被静默忽略——它会让 /status 也失败
                throw e;
            }
            return false;
        }
    }

    private JsonNode getJson(long instanceId, String path) {
        return sendJson(instanceId, path, "GET");
    }

    /**
     * 统一发送请求并解析 JSON。GET 与 POST 共用同一套失败分类。
     */
    private JsonNode sendJson(long instanceId, String path, String method) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(timeout)
                .header("Accept", "application/json");

        if ("POST".equals(method)) {
            builder.POST(HttpRequest.BodyPublishers.noBody());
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
            throw new GameChannelException(GameChannelException.Kind.TIMEOUT,
                    "请求上游超时：" + path, e);
        } catch (java.io.IOException e) {
            throw new GameChannelException(GameChannelException.Kind.UNREACHABLE,
                    "无法连接实例：" + baseUrl + "（容器可能未运行）", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GameChannelException(GameChannelException.Kind.TIMEOUT, "请求被中断：" + path, e);
        }

        int code = response.statusCode();
        if (code == 401 || code == 403) {
            throw new GameChannelException(GameChannelException.Kind.UNAUTHORIZED,
                    "实例拒绝了 API 密钥，请检查或重置密钥");
        }
        if (code != 200) {
            throw new GameChannelException(GameChannelException.Kind.BAD_RESPONSE,
                    "上游返回 " + code + "：" + path);
        }

        try {
            return MAPPER.readTree(response.body());
        } catch (Exception e) {
            throw new GameChannelException(GameChannelException.Kind.BAD_RESPONSE,
                    "无法解析上游响应：" + path, e);
        }
    }
}
