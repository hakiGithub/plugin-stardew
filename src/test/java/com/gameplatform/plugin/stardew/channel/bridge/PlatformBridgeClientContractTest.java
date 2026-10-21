package com.gameplatform.plugin.stardew.channel.bridge;

import com.fasterxml.jackson.databind.JsonNode;
import com.gameplatform.plugin.stardew.channel.GameChannelException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * bridge 的跨语言契约测试（ADR-0010）。
 *
 * <p>这是 Java 侧与 C# 侧唯一共享的东西：HTTP 端点路径与 JSON 字段名。
 * 桩服务照抄 C# 实现的响应形状，一旦两侧漂移，这里先红。
 *
 * <p>字段名大小写尤其脆弱：C# 序列化用小驼峰（{@code fileName}），
 * 而反序列化是大小写不敏感的——只有一侧改了就很难在运行时发现。
 */
class PlatformBridgeClientContractTest {

    private static final long INSTANCE_ID = 7L;
    private static final String API_KEY = "bridge-contract-key";

    private BridgeStub stub;
    private PlatformBridgeClient client;

    @BeforeEach
    void setUp() throws IOException {
        stub = new BridgeStub();
        client = new PlatformBridgeClient(stub.baseUrl(), id -> API_KEY);
    }

    @AfterEach
    void tearDown() {
        stub.close();
    }

    @Test
    @DisplayName("踢人：路径、鉴权头、请求体字段都符合 C# 端契约")
    void kickContract() {
        client.kick(INSTANCE_ID, "Alice");

        assertThat(stub.lastPath()).isEqualTo("/platform/kick");
        assertThat(stub.lastMethod()).isEqualTo("POST");
        assertThat(stub.lastAuthorization()).isEqualTo("Bearer " + API_KEY);
        assertThat(stub.lastBody()).contains("\"playerName\"").contains("Alice");
    }

    @Test
    @DisplayName("封禁与解封使用各自路径")
    void banAndUnbanContract() {
        client.ban(INSTANCE_ID, "Bob");
        assertThat(stub.lastPath()).isEqualTo("/platform/ban");

        client.unban(INSTANCE_ID, "Bob");
        assertThat(stub.lastPath()).isEqualTo("/platform/unban");
    }

    @Test
    @DisplayName("事件：事件名经 eventName 字段传递")
    void eventContract() {
        client.triggerEvent(INSTANCE_ID, "fall_festival");

        assertThat(stub.lastPath()).isEqualTo("/platform/event");
        assertThat(stub.lastBody()).contains("\"eventName\"").contains("fall_festival");
    }

    @Test
    @DisplayName("存档：默认不带 force，明确要求时才带")
    void saveHonoursForceFlag() {
        client.saveNow(INSTANCE_ID);
        assertThat(stub.lastBody()).contains("\"force\":false");

        client.saveNow(INSTANCE_ID, true);
        assertThat(stub.lastBody()).contains("\"force\":true");
    }

    @Test
    @DisplayName("创建备份：解析小驼峰 fileName")
    void createBackupParsesFileName() {
        stub.respondWith("POST", "/platform/backup",
                "{\"success\":true,\"fileName\":\"save-20261022.zip\",\"serverDirectory\":\"/data/game\"}");

        String fileName = client.createBackup(INSTANCE_ID);

        assertThat(fileName).isEqualTo("save-20261022.zip");
    }

    @Test
    @DisplayName("创建备份但未返回 fileName 时报错，而不是返回空串")
    void createBackupWithoutFileNameFails() {
        stub.respondWith("POST", "/platform/backup", "{\"success\":true}");

        assertThatThrownBy(() -> client.createBackup(INSTANCE_ID))
                .isInstanceOf(GameChannelException.class)
                .hasMessageContaining("备份文件名");
    }

    @Test
    @DisplayName("列出备份：解析 backups 数组")
    void listBackupsParsesArray() {
        stub.respondWith("GET", "/platform/backup",
                "{\"success\":true,\"count\":2,\"backups\":["
                        + "{\"fileName\":\"a.zip\",\"sizeBytes\":1024,\"modifiedUtc\":\"2026-10-22T00:00:00Z\"},"
                        + "{\"fileName\":\"b.zip\",\"sizeBytes\":2048,\"modifiedUtc\":\"2026-10-22T01:00:00Z\"}]}");

        JsonNode backups = client.listBackups(INSTANCE_ID);

        assertThat(backups.isArray()).isTrue();
        assertThat(backups).hasSize(2);
        assertThat(backups.get(0).path("fileName").asText()).isEqualTo("a.zip");
        assertThat(backups.get(0).path("sizeBytes").asLong()).isEqualTo(1024);
    }

    @Test
    @DisplayName("恢复备份：总是带 force=true（服务层保证先停实例）")
    void restoreAlwaysForces() {
        stub.respondWith("POST", "/platform/backup/restore", "{\"success\":true}");

        client.restoreBackup(INSTANCE_ID, "a.zip");

        assertThat(stub.lastBody()).contains("\"fileName\"").contains("a.zip").contains("\"force\":true");
    }

    @Test
    @DisplayName("bridge 返回 success=false 时抛出带原因的异常")
    void failureResponseIsReported() {
        stub.respondWith("POST", "/platform/kick",
                "{\"success\":false,\"message\":\"玩家不在线\",\"code\":\"player_unknown\"}");

        assertThatThrownBy(() -> client.kick(INSTANCE_ID, "Ghost"))
                .isInstanceOf(GameChannelException.class)
                .hasMessageContaining("玩家不在线");
    }

    @Test
    @DisplayName("bridge 未安装（连接不上）时报「模组可能未安装」")
    void bridgeMissingIsDiagnosed() throws IOException {
        int freePort;
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            freePort = socket.getLocalPort();
        }
        PlatformBridgeClient dead = new PlatformBridgeClient("http://127.0.0.1:" + freePort, id -> API_KEY);

        assertThatThrownBy(() -> dead.saveNow(INSTANCE_ID))
                .isInstanceOf(GameChannelException.class)
                .satisfies(e -> {
                    GameChannelException gce = (GameChannelException) e;
                    assertThat(gce.getKind()).isEqualTo(GameChannelException.Kind.UNREACHABLE);
                    assertThat(gce.getMessage()).contains("模组可能未安装");
                });
    }

    @Test
    @DisplayName("密钥错误返回 UNAUTHORIZED")
    void unauthorizedIsReported() {
        stub.requireKey("different-key");

        assertThatThrownBy(() -> client.kick(INSTANCE_ID, "Alice"))
                .isInstanceOf(GameChannelException.class)
                .satisfies(e -> assertThat(((GameChannelException) e).getKind())
                        .isEqualTo(GameChannelException.Kind.UNAUTHORIZED));
    }

    /**
     * 冒充 C# 端的桩：默认对所有端点返回 success。
     */
    private static final class BridgeStub implements AutoCloseable {

        private final HttpServer server;
        private final List<String> bodies = new ArrayList<>();
        private String lastPath = "";
        private String lastMethod = "";
        private String lastAuthorization = "";
        private String requiredKey;

        BridgeStub() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", this::handle);
            server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void requireKey(String key) {
            this.requiredKey = key;
        }

        void respondWith(String method, String path, String body) {
            // 由 handle 里的固定表覆盖；简单起见用一次性标记
            overrides.put(method + " " + path, body);
        }

        private final java.util.Map<String, String> overrides = new java.util.HashMap<>();

        String lastPath() {
            return lastPath;
        }

        String lastMethod() {
            return lastMethod;
        }

        String lastAuthorization() {
            return lastAuthorization;
        }

        String lastBody() {
            return bodies.isEmpty() ? "" : bodies.get(bodies.size() - 1);
        }

        private void handle(HttpExchange exchange) throws IOException {
            lastPath = exchange.getRequestURI().getPath();
            lastMethod = exchange.getRequestMethod();
            lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");

            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            bodies.add(body);

            if (requiredKey != null) {
                if (!("Bearer " + requiredKey).equals(lastAuthorization)) {
                    write(exchange, 401, "{\"success\":false,\"message\":\"unauthorized\"}");
                    return;
                }
            }

            String override = overrides.get(lastMethod + " " + lastPath);
            if (override != null) {
                write(exchange, 200, override);
                return;
            }

            // 默认成功响应
            if ("/platform/backup".equals(lastPath) && "GET".equals(lastMethod)) {
                write(exchange, 200, "{\"success\":true,\"count\":0,\"backups\":[]}");
                return;
            }
            if ("/platform/backup".equals(lastPath)) {
                write(exchange, 200, "{\"success\":true,\"fileName\":\"default.zip\"}");
                return;
            }
            write(exchange, 200, "{\"success\":true}");
        }

        private static void write(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
