package com.gameplatform.plugin.stardew.saves;

import com.gameplatform.plugin.stardew.channel.GameChannelException;
import com.gameplatform.plugin.stardew.channel.StardewGameClient;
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
 * 存档与备份的行为契约。
 *
 * <p>最重要的一条：<b>实例运行中拒绝恢复</b>——在活世界下覆盖存档会损坏它。
 */
class StardewSaveServiceTest {

    private static final long INSTANCE_ID = 7L;

    private List<String> calls;
    private InMemoryExtensionClient extensionClient;
    private StubLifecycle lifecycle;
    private StardewSaveService service;

    @BeforeEach
    void setUp() {
        calls = new ArrayList<>();
        extensionClient = new InMemoryExtensionClient();
        lifecycle = new StubLifecycle();

        StubGameClient client = new StubGameClient() {
            @Override
            public List<BackupEntry> listBackups(long instanceId) {
                return List.of(
                        new BackupEntry("a.zip", 1024, "2026-10-22T00:00:00Z"),
                        new BackupEntry("b.zip", 2048, "2026-10-22T01:00:00Z"));
            }

            @Override
            public String createBackup(long instanceId) {
                calls.add("createBackup");
                return "safety-" + calls.size() + ".zip";
            }

            @Override
            public void restoreBackup(long instanceId, String fileName) {
                calls.add("restore:" + fileName);
            }
        };

        service = new StardewSaveService(client, new StardewAuditService(extensionClient), lifecycle);
    }

    @Test
    @DisplayName("列出备份")
    void listsBackups() {
        List<StardewGameClient.BackupEntry> backups = service.listBackups(INSTANCE_ID);

        assertThat(backups).hasSize(2);
        assertThat(backups.get(0).fileName()).isEqualTo("a.zip");
        assertThat(backups.get(0).sizeBytes()).isEqualTo(1024);
    }

    @Test
    @DisplayName("创建备份并写审计")
    void createBackupIsAudited() {
        String fileName = service.createBackup(INSTANCE_ID, "admin");

        assertThat(fileName).isNotBlank();
        List<StardewAuditResource.AuditSpec> audits = auditSpecs();
        assertThat(audits).hasSize(1);
        assertThat(audits.get(0).getAction()).isEqualTo("backup");
        assertThat(audits.get(0).getResult()).isEqualTo("SUCCESS");
    }

    @Test
    @DisplayName("实例运行中拒绝恢复 —— 这是防止损坏存档的核心约束")
    void restoreRejectedWhileRunning() {
        lifecycle.running = true;

        assertThatThrownBy(() -> service.restore(INSTANCE_ID, "a.zip", "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("实例正在运行")
                .hasMessageContaining("损坏存档");

        // 关键：没有调用任何恢复动作
        assertThat(calls).noneMatch(c -> c.startsWith("restore:"));
    }

    @Test
    @DisplayName("实例已停时恢复，且恢复前先做安全备份")
    void restoreCreatesSafetyBackupFirst() {
        lifecycle.running = false;

        service.restore(INSTANCE_ID, "a.zip", "admin");

        // 顺序：先备份（留后路），再恢复
        assertThat(calls).containsExactly("createBackup", "restore:a.zip");

        StardewAuditResource.AuditSpec audit = auditSpecs().get(0);
        assertThat(audit.getAction()).isEqualTo("restore");
        assertThat(audit.getResult()).isEqualTo("SUCCESS");
        assertThat(audit.getMessage()).contains("恢复前备份");
    }

    @Test
    @DisplayName("安全备份失败不阻断恢复，但审计里留痕")
    void safetyBackupFailureDoesNotBlockRestore() {
        lifecycle.running = false;
        StardewSaveService serviceWithFailingBackup = new StardewSaveService(
                new StubGameClient() {
                    @Override
                    public String createBackup(long instanceId) {
                        throw new GameChannelException(GameChannelException.Kind.BAD_RESPONSE, "备份失败");
                    }

                    @Override
                    public void restoreBackup(long instanceId, String fileName) {
                        calls.add("restore:" + fileName);
                    }
                },
                new StardewAuditService(extensionClient),
                lifecycle);

        serviceWithFailingBackup.restore(INSTANCE_ID, "a.zip", "admin");

        assertThat(calls).containsExactly("restore:a.zip");
        assertThat(auditSpecs().get(0).getResult()).isEqualTo("SUCCESS");
        // 没有安全备份时消息里不该假装有
        assertThat(auditSpecs().get(0).getMessage()).doesNotContain("恢复前备份");
    }

    @Test
    @DisplayName("恢复失败时写失败审计并抛异常")
    void failedRestoreIsAudited() {
        lifecycle.running = false;
        StardewSaveService failing = new StardewSaveService(
                new StubGameClient() {
                    @Override
                    public String createBackup(long instanceId) {
                        return "safety.zip";
                    }

                    @Override
                    public void restoreBackup(long instanceId, String fileName) {
                        throw new GameChannelException(GameChannelException.Kind.BAD_RESPONSE, "文件损坏");
                    }
                },
                new StardewAuditService(extensionClient),
                lifecycle);

        assertThatThrownBy(() -> failing.restore(INSTANCE_ID, "bad.zip", "admin"))
                .isInstanceOf(GameChannelException.class);

        StardewAuditResource.AuditSpec audit = auditSpecs().get(0);
        assertThat(audit.getResult()).isEqualTo("FAILED");
        assertThat(audit.getMessage()).contains("文件损坏");
    }

    @Test
    @DisplayName("恢复并重启：停机 → 恢复 → 启动")
    void restoreAndRestartSequence() {
        lifecycle.running = true; // 运行中也应能走「恢复并重启」流程

        service.restoreAndRestart(INSTANCE_ID, "a.zip", "admin");

        assertThat(lifecycle.events).containsExactly("stop", "start");
        assertThat(calls).containsExactly("createBackup", "restore:a.zip");
    }

    @Test
    @DisplayName("恢复失败时仍把实例拉起来 —— 留一个停着的服务器更难排查")
    void instanceIsStartedEvenIfRestoreFails() {
        lifecycle.running = true;
        StardewSaveService failing = new StardewSaveService(
                new StubGameClient() {
                    @Override
                    public String createBackup(long instanceId) {
                        return "safety.zip";
                    }

                    @Override
                    public void restoreBackup(long instanceId, String fileName) {
                        throw new GameChannelException(GameChannelException.Kind.BAD_RESPONSE, "文件损坏");
                    }
                },
                new StardewAuditService(extensionClient),
                lifecycle);

        assertThatThrownBy(() -> failing.restoreAndRestart(INSTANCE_ID, "bad.zip", "admin"))
                .isInstanceOf(GameChannelException.class);

        assertThat(lifecycle.events).containsExactly("stop", "start");
    }

    @Test
    @DisplayName("空文件名被拒绝")
    void blankFileNameRejected() {
        assertThatThrownBy(() -> service.restore(INSTANCE_ID, "  ", "admin"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private List<StardewAuditResource.AuditSpec> auditSpecs() {
        return extensionClient.allStored().stream()
                .filter(e -> e instanceof StardewAuditResource)
                .map(e -> ((StardewAuditResource) e).getSpec())
                .toList();
    }

    /** 记录 stop/start 调用顺序的假生命周期。 */
    private static final class StubLifecycle implements StardewSaveService.InstanceLifecycle {
        final List<String> events = new ArrayList<>();
        boolean running;

        @Override
        public void stop(long instanceId) {
            events.add("stop");
            running = false;
        }

        @Override
        public void start(long instanceId) {
            events.add("start");
            running = true;
        }

        @Override
        public boolean isRunning(long instanceId) {
            return running;
        }
    }
}
