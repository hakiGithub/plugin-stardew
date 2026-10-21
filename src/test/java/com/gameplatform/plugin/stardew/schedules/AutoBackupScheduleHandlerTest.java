package com.gameplatform.plugin.stardew.schedules;

import com.gameplatform.plugin.stardew.channel.GameChannelException;
import com.gameplatform.plugin.stardew.console.StardewAuditService;
import com.gameplatform.plugin.stardew.saves.StardewSaveService;
import com.gameplatform.plugin.stardew.secret.InMemoryExtensionClient;
import com.gameplatform.plugin.stardew.testing.StubGameClient;
import com.gameplatform.plugin.task.TaskContext;
import com.gameplatform.plugin.task.TaskPayload;
import com.gameplatform.plugin.task.TaskResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 自动备份定时任务的行为契约。
 */
class AutoBackupScheduleHandlerTest {

    private static final long INSTANCE_ID = 7L;

    private List<String> calls;
    private AutoBackupScheduleHandler handler;
    private FakeTaskContext ctx;

    @BeforeEach
    void setUp() {
        calls = new ArrayList<>();

        StubGameClient client = new StubGameClient() {
            @Override
            public String createBackup(long instanceId) {
                if (instanceId == 999L) {
                    throw new GameChannelException(GameChannelException.Kind.UNREACHABLE, "实例未运行");
                }
                calls.add("backup:" + instanceId);
                return "auto-1.zip";
            }
        };

        StardewSaveService saveService = new StardewSaveService(
                client,
                new StardewAuditService(new InMemoryExtensionClient()),
                new StardewSaveService.InstanceLifecycle() {
                    @Override
                    public void stop(long instanceId) {
                    }

                    @Override
                    public void start(long instanceId) {
                    }

                    @Override
                    public boolean isRunning(long instanceId) {
                        return true;
                    }
                });

        handler = new AutoBackupScheduleHandler(saveService);
        ctx = new FakeTaskContext();
    }

    @Test
    @DisplayName("handlerKey 与声明一致（不一致会导致计划触发即 FAILED）")
    void keyMatchesDeclaration() {
        assertThat(handler.getKey()).isEqualTo(AutoBackupScheduleHandler.KEY);
        assertThat(AutoBackupScheduleHandler.KEY).isEqualTo("autoBackup");
        assertThat(handler.getDisplayName()).isNotBlank();
    }

    @Test
    @DisplayName("正常备份返回成功并带上文件名")
    void successfulBackup() {
        TaskResult result = handler.execute(ctx, payload(INSTANCE_ID));

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getMessage()).contains("auto-1.zip");
        assertThat(result.getData()).containsEntry("fileName", "auto-1.zip");
        assertThat(calls).containsExactly("backup:" + INSTANCE_ID);
        assertThat(ctx.logs).anyMatch(l -> l.contains("开始自动备份"));
    }

    @Test
    @DisplayName("缺少 instanceId 时失败，不调用备份")
    void missingInstanceIdFails() {
        TaskResult result = handler.execute(ctx, new TaskPayload(Map.of()));

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getMessage()).contains("instanceId");
        assertThat(calls).isEmpty();
    }

    @Test
    @DisplayName("备份抛异常时返回失败并带上原因（而不是让任务卡死）")
    void backupFailureIsReported() {
        TaskResult result = handler.execute(ctx, payload(999L));

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getMessage()).contains("实例未运行");
    }

    @Test
    @DisplayName("已取消时不执行备份")
    void cancelledSkipsWork() {
        ctx.cancelled = true;

        TaskResult result = handler.execute(ctx, payload(INSTANCE_ID));

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getMessage()).contains("取消");
        assertThat(calls).isEmpty();
    }

    @Test
    @DisplayName("已超时时不执行备份")
    void timeoutSkipsWork() {
        ctx.timedOut = true;

        TaskResult result = handler.execute(ctx, payload(INSTANCE_ID));

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getMessage()).contains("超时");
        assertThat(calls).isEmpty();
    }

    @Test
    @DisplayName("超时上限足以覆盖大存档")
    void timeoutAllowsLargeBackups() {
        assertThat(handler.getDefaultTimeoutMs()).isGreaterThanOrEqualTo(10 * 60 * 1000L);
    }

    private static TaskPayload payload(long instanceId) {
        return new TaskPayload(Map.of("instanceId", instanceId));
    }

    /** 记录日志的假 TaskContext。 */
    private static final class FakeTaskContext implements TaskContext {
        final List<String> logs = new ArrayList<>();
        boolean cancelled;
        boolean timedOut;

        @Override
        public String getTaskId() {
            return "run-1";
        }

        @Override
        public String getTaskType() {
            return "autoBackup";
        }

        @Override
        public String getSource() {
            return "stardew";
        }

        @Override
        public String getScopeKey() {
            return null;
        }

        @Override
        public void reportProgress(int percent, String message) {
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public boolean isTimeout() {
            return timedOut;
        }

        @Override
        public void log(String message) {
            logs.add(message);
        }

        @Override
        public void log(String level, String message) {
            logs.add(level + ":" + message);
        }
    }
}
