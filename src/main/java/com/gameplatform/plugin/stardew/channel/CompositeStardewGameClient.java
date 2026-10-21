package com.gameplatform.plugin.stardew.channel;

import com.fasterxml.jackson.databind.JsonNode;
import com.gameplatform.plugin.stardew.channel.bridge.PlatformBridgeClient;
import com.gameplatform.plugin.stardew.channel.rest.JunimoRestClient;

import java.util.ArrayList;
import java.util.List;

/**
 * 组合适配器：按能力把请求路由到正确的通道。
 *
 * <p>这是 ADR-0009「三分法」在代码里的落点。业务层只看到 {@link StardewGameClient}，
 * 不知道读走 REST、写走 bridge。
 *
 * <pre>
 * 读（状态、玩家）      → JunimoRestClient（上游 26 条路由）
 * 写（踢人、存档、事件）  → PlatformBridgeClient（自研 6 端点）
 * </pre>
 *
 * <p>选组合而不是继承，是因为两条通道的失败语义不同，组合能把「bridge 没装」
 * 这件事如实报出来，而不是伪装成上游错误。
 */
public class CompositeStardewGameClient implements StardewGameClient {

    private final JunimoRestClient restClient;
    private final PlatformBridgeClient bridgeClient;

    public CompositeStardewGameClient(JunimoRestClient restClient, PlatformBridgeClient bridgeClient) {
        this.restClient = restClient;
        this.bridgeClient = bridgeClient;
    }

    // ---- 读：走 REST ----

    @Override
    public GameStatus getStatus(long instanceId) {
        return restClient.getStatus(instanceId);
    }

    @Override
    public List<GamePlayer> listPlayers(long instanceId) {
        return restClient.listPlayers(instanceId);
    }

    // ---- 写：走 bridge ----

    @Override
    public void reloadSave(long instanceId) {
        // 上游 /reload 能重新加载存档，但它只做「进程内重载」；
        // 世界未加载的场景需要 bridge 的完整重载。优先用 REST，
        // 失败（例如世界根本没加载）再降级到 bridge。
        try {
            restClient.reloadSave(instanceId);
        } catch (GameChannelException e) {
            if (e.getKind() == GameChannelException.Kind.UNAUTHORIZED
                    || e.getKind() == GameChannelException.Kind.UNREACHABLE) {
                throw e;
            }
            bridgeClient.saveNow(instanceId); // bridge 侧无独立 reload，用存档触发状态刷新
        }
    }

    @Override
    public void saveNow(long instanceId) {
        bridgeClient.saveNow(instanceId);
    }

    @Override
    public void broadcast(long instanceId, String message) {
        // 广播需 bridge：上游只提供 WS chat_send，当前未接入
        bridgeClient.triggerEvent(instanceId, "broadcast:" + message);
    }

    @Override
    public void triggerEvent(long instanceId, String eventName) {
        bridgeClient.triggerEvent(instanceId, eventName);
    }

    // ---- 玩家：上游只有聊天命令，全走 bridge ----

    @Override
    public void kick(long instanceId, String playerName) {
        bridgeClient.kick(instanceId, playerName);
    }

    @Override
    public void ban(long instanceId, String playerName) {
        bridgeClient.ban(instanceId, playerName);
    }

    @Override
    public void unban(long instanceId, String playerName) {
        bridgeClient.unban(instanceId, playerName);
    }

    // ---- 备份：上游无 REST，全走 bridge ----

    @Override
    public String createBackup(long instanceId) {
        return bridgeClient.createBackup(instanceId);
    }

    @Override
    public List<BackupEntry> listBackups(long instanceId) {
        JsonNode array = bridgeClient.listBackups(instanceId);
        List<BackupEntry> result = new ArrayList<>();
        if (array != null && array.isArray()) {
            for (JsonNode node : array) {
                result.add(new BackupEntry(
                        node.path("fileName").asText(""),
                        node.path("sizeBytes").asLong(0),
                        node.path("modifiedUtc").asText("")));
            }
        }
        return result;
    }

    @Override
    public void restoreBackup(long instanceId, String fileName) {
        if (fileName == null || fileName.isBlank()) {
            throw new IllegalArgumentException("备份文件名不能为空");
        }
        bridgeClient.restoreBackup(instanceId, fileName);
    }
}
