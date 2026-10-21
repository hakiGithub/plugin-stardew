package com.gameplatform.plugin.stardew.players;

import com.gameplatform.plugin.stardew.channel.GameChannelException;
import com.gameplatform.plugin.stardew.channel.GamePlayer;
import com.gameplatform.plugin.stardew.console.StardewAuditService;
import com.gameplatform.plugin.stardew.persistence.StardewAuditResource;
import com.gameplatform.plugin.stardew.secret.InMemoryExtensionClient;
import com.gameplatform.plugin.stardew.testing.StubGameClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 玩家管理的行为契约。
 *
 * <p>重点：每个动作都留下审计；失败也要留痕。
 */
class StardewPlayerServiceTest {

    private static final long INSTANCE_ID = 7L;

    private List<String> calls;
    private InMemoryExtensionClient extensionClient;
    private StardewPlayerService service;

    @BeforeEach
    void setUp() {
        calls = new ArrayList<>();
        extensionClient = new InMemoryExtensionClient();

        StubGameClient client = new StubGameClient() {
            @Override
            public List<GamePlayer> listPlayers(long instanceId) {
                return List.of(
                        new GamePlayer(1L, "Alice", true, "Farm", null),
                        new GamePlayer(2L, "Bob", true, "Town", null));
            }

            @Override
            public void kick(long instanceId, String playerName) {
                if ("Ghost".equals(playerName)) {
                    throw new GameChannelException(GameChannelException.Kind.BAD_RESPONSE, "玩家不在线");
                }
                calls.add("kick:" + playerName);
            }

            @Override
            public void ban(long instanceId, String playerName) {
                calls.add("ban:" + playerName);
            }

            @Override
            public void unban(long instanceId, String playerName) {
                calls.add("unban:" + playerName);
            }
        };

        service = new StardewPlayerService(client, new StardewAuditService(extensionClient));
    }

    @Test
    @DisplayName("列出在线玩家")
    void listsPlayers() {
        List<GamePlayer> players = service.listPlayers(INSTANCE_ID);

        assertThat(players).hasSize(2);
        assertThat(players.get(0).name()).isEqualTo("Alice");
    }

    @Test
    @DisplayName("踢人成功并写审计")
    void kickWritesAudit() {
        service.kick(INSTANCE_ID, "Alice", false, "刷屏", "admin");

        assertThat(calls).containsExactly("kick:Alice");
        assertThat(auditSpecs()).hasSize(1);
        StardewAuditResource.AuditSpec spec = auditSpecs().get(0);
        assertThat(spec.getAction()).isEqualTo("kick");
        assertThat(spec.getResult()).isEqualTo("SUCCESS");
        assertThat(spec.getMessage()).contains("刷屏");
    }

    @Test
    @DisplayName("同时封禁：先踢后封")
    void kickWithBan() {
        service.kick(INSTANCE_ID, "Bob", true, "捣乱", "admin");

        assertThat(calls).containsExactly("kick:Bob", "ban:Bob");
        assertThat(auditSpecs().get(0).getArgument()).contains("同时封禁");
    }

    @Test
    @DisplayName("踢人失败也写审计（失败留痕比留白有用）")
    void failedKickIsAudited() {
        assertThatThrownBy(() -> service.kick(INSTANCE_ID, "Ghost", false, null, "admin"))
                .isInstanceOf(GameChannelException.class);

        assertThat(auditSpecs()).hasSize(1);
        assertThat(auditSpecs().get(0).getResult()).isEqualTo("FAILED");
        assertThat(auditSpecs().get(0).getMessage()).contains("玩家不在线");
    }

    @Test
    @DisplayName("封禁与解封分别记录")
    void banAndUnban() {
        service.ban(INSTANCE_ID, "Bob", "外挂", "admin");
        service.unban(INSTANCE_ID, "Bob", "admin");

        assertThat(calls).containsExactly("ban:Bob", "unban:Bob");
        assertThat(auditSpecs()).extracting(StardewAuditResource.AuditSpec::getAction)
                .containsExactly("ban", "unban");
    }

    @Test
    @DisplayName("空玩家名被拒绝，且不触达游戏")
    void blankNameRejected() {
        assertThatThrownBy(() -> service.kick(INSTANCE_ID, "  ", false, null, "admin"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(calls).isEmpty();
    }

    @Test
    @DisplayName("含控制字符的玩家名被拒绝（防日志注入）")
    void controlCharactersRejected() {
        assertThatThrownBy(() -> service.ban(INSTANCE_ID, "Bob\nFAKE LOG LINE", null, "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("非法字符");
        assertThat(calls).isEmpty();
    }

    @Test
    @DisplayName("超长玩家名被拒绝")
    void tooLongNameRejected() {
        assertThatThrownBy(() -> service.ban(INSTANCE_ID, "a".repeat(65), null, "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("过长");
    }

    @Test
    @DisplayName("审计写入失败不阻塞业务动作")
    void auditFailureDoesNotBlockAction() {
        // 用会抛异常的 ExtensionClient 模拟审计写入失败
        StardewAuditService failingAudit = new StardewAuditService(new InMemoryExtensionClient() {
            @Override
            public <T extends com.gameplatform.api.extension.AbstractExtension<?>> void create(T extension) {
                throw new IllegalStateException("存储不可用");
            }
        });
        StardewPlayerService serviceWithFailingAudit = new StardewPlayerService(
                new StubGameClient() {
                    @Override
                    public void ban(long instanceId, String playerName) {
                        calls.add("ban:" + playerName);
                    }
                },
                failingAudit);

        // 不应抛异常
        serviceWithFailingAudit.ban(INSTANCE_ID, "Bob", null, "admin");

        assertThat(calls).containsExactly("ban:Bob");
    }

    private List<StardewAuditResource.AuditSpec> auditSpecs() {
        return extensionClient.allStored().stream()
                .filter(e -> e instanceof StardewAuditResource)
                .map(e -> ((StardewAuditResource) e).getSpec())
                .toList();
    }
}
