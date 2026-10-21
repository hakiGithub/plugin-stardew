package com.gameplatform.plugin.stardew.schedules;

import com.gameplatform.plugin.schedule.ScheduleVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 自动备份配置的行为契约。
 *
 * <p>重点是「改配置不会创建重复计划」——每次保存都新建一条计划会让用户的
 * 定时计划列表爆炸，而每份计划都会真的跑。
 */
class AutoBackupScheduleServiceTest {

    private static final long INSTANCE_ID = 7L;

    private FakeScheduleService scheduleService;
    private AutoBackupScheduleService service;

    @BeforeEach
    void setUp() {
        scheduleService = new FakeScheduleService();
        service = new AutoBackupScheduleService(scheduleService);
    }

    @Test
    @DisplayName("首次配置创建计划")
    void configureCreatesSchedule() {
        String id = service.configure(INSTANCE_ID, 6, 7);

        assertThat(id).isNotBlank();
        assertThat(scheduleService.created).hasSize(1);
        assertThat(scheduleService.created.get(0).cron).isEqualTo("0 0 0,6,12,18 * * ?");
        assertThat(scheduleService.created.get(0).handlerKey).isEqualTo(AutoBackupScheduleHandler.KEY);
        assertThat(scheduleService.created.get(0).payload)
                .containsEntry("instanceId", INSTANCE_ID)
                .containsEntry("keepCount", 7);
    }

    @Test
    @DisplayName("再次配置是更新而不是新建 —— 防止计划列表爆炸")
    void configureUpdatesExisting() {
        service.configure(INSTANCE_ID, 6, 7);
        service.configure(INSTANCE_ID, 12, 3);

        assertThat(scheduleService.created).hasSize(1);
        assertThat(scheduleService.updated).hasSize(1);
        assertThat(scheduleService.updated.get(0).getCron()).isEqualTo("0 0 0,12 * * ?");
    }

    @Test
    @DisplayName("不同实例互不影响")
    void perInstanceIsolation() {
        service.configure(1L, 6, 7);
        service.configure(2L, 12, 3);

        assertThat(scheduleService.created).hasSize(2);
    }

    @Test
    @DisplayName("间隔与保留份数越界被拒绝")
    void validatesBounds() {
        assertThatThrownBy(() -> service.configure(INSTANCE_ID, 0, 7))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("间隔");
        assertThatThrownBy(() -> service.configure(INSTANCE_ID, 200, 7))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.configure(INSTANCE_ID, 6, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("保留份数");
        assertThatThrownBy(() -> service.configure(INSTANCE_ID, 6, 500))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(scheduleService.created).isEmpty();
    }

    @Test
    @DisplayName("关闭是停用而不是删除，保留运行历史")
    void disableKeepsHistory() {
        String id = service.configure(INSTANCE_ID, 6, 7);

        service.disable(INSTANCE_ID);

        assertThat(scheduleService.disabled).containsExactly(id);
        assertThat(scheduleService.deleted).isEmpty();
    }

    @Test
    @DisplayName("未配置时关闭是幂等的，不报错")
    void disableWithoutScheduleIsNoop() {
        service.disable(INSTANCE_ID);

        assertThat(scheduleService.disabled).isEmpty();
    }

    @Test
    @DisplayName("立即触发需要有已配置的计划")
    void triggerRequiresSchedule() {
        assertThatThrownBy(() -> service.triggerNow(INSTANCE_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("尚未配置");
    }

    @Test
    @DisplayName("立即触发返回 runId")
    void triggerReturnsRunId() {
        String id = service.configure(INSTANCE_ID, 6, 7);

        String runId = service.triggerNow(INSTANCE_ID);

        assertThat(runId).isNotBlank();
        assertThat(scheduleService.triggered).containsExactly(id);
    }

    @Test
    @DisplayName("能查回已配置的状态")
    void findReturnsSchedule() {
        String id = service.configure(INSTANCE_ID, 6, 7);

        ScheduleVO found = service.findByInstance(INSTANCE_ID);

        assertThat(found).isNotNull();
        assertThat(found.getId()).isEqualTo(id);
        assertThat(found.getCron()).isEqualTo("0 0 0,6,12,18 * * ?");
    }

    /** 内存版 ScheduleService，只实现本票用到的部分。 */
    private static final class FakeScheduleService
            implements com.gameplatform.plugin.schedule.ScheduleService {

        final List<Created> created = new ArrayList<>();
        final List<com.gameplatform.plugin.schedule.ScheduleUpdateRequest> updated = new ArrayList<>();
        final List<String> disabled = new ArrayList<>();
        final List<String> deleted = new ArrayList<>();
        final List<String> triggered = new ArrayList<>();
        private final Map<String, ScheduleVO> store = new LinkedHashMap<>();
        private int seq = 0;

        record Created(String id, String name, String handlerKey, String cron, Map<String, Object> payload) {
        }

        @Override
        public String create(com.gameplatform.plugin.schedule.ScheduleCreateRequest request) {
            String id = "sched-" + (++seq);
            created.add(new Created(id, request.getName(), request.getHandlerKey(), request.getCron(),
                    request.getPayload()));

            ScheduleVO vo = new ScheduleVO();
            vo.setId(id);
            vo.setName(request.getName());
            vo.setCron(request.getCron());
            store.put(id, vo);
            return id;
        }

        @Override
        public void update(String id, com.gameplatform.plugin.schedule.ScheduleUpdateRequest request) {
            updated.add(request);
            ScheduleVO vo = store.get(id);
            if (vo != null) {
                vo.setName(request.getName());
                vo.setCron(request.getCron());
            }
        }

        @Override
        public void enable(String id) {
        }

        @Override
        public void disable(String id) {
            disabled.add(id);
        }

        @Override
        public void delete(String id) {
            deleted.add(id);
        }

        @Override
        public String trigger(String id) {
            triggered.add(id);
            return "run-1";
        }

        @Override
        public ScheduleVO get(String id) {
            return store.get(id);
        }

        @Override
        public com.gameplatform.common.result.PageResult<ScheduleVO> list(
                com.gameplatform.plugin.schedule.ScheduleQuery query) {
            return new com.gameplatform.common.result.PageResult<>(
                    new ArrayList<>(store.values()), 1L, 1, 100);
        }

        @Override
        public com.gameplatform.common.result.PageResult<com.gameplatform.plugin.schedule.ScheduleRunVO> listRuns(
                com.gameplatform.plugin.schedule.ScheduleRunQuery query) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<com.gameplatform.plugin.task.TaskLog> getRunLogs(String runId) {
            throw new UnsupportedOperationException();
        }
    }
}
