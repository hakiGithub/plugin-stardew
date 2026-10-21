package com.gameplatform.plugin.stardew.schedules;

import com.gameplatform.plugin.schedule.ScheduleCreateRequest;
import com.gameplatform.plugin.schedule.ScheduleQuery;
import com.gameplatform.plugin.schedule.ScheduleService;
import com.gameplatform.plugin.schedule.ScheduleUpdateRequest;
import com.gameplatform.plugin.schedule.ScheduleVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 自动备份计划的配置业务。
 *
 * <p>每个实例一个计划，payload 里带 {@code instanceId}。计划名以实例区分，
 * 便于在平台的定时计划 tab 里辨认。
 *
 * <p>不实现自己的调度器——用平台的定时计划体系（ADR-0011 平台约定），
 * 好处是运行历史、并发跳过、插件热重载暂停都由宿主处理。
 */
@Service
public class AutoBackupScheduleService {

    private static final Logger log = LoggerFactory.getLogger(AutoBackupScheduleService.class);

    /** 计划名前缀，用于在平台列表里识别本插件的计划。 */
    static final String NAME_PREFIX = "星露谷自动备份 - 实例 ";

    private final ScheduleService scheduleService;

    public AutoBackupScheduleService(ScheduleService scheduleService) {
        this.scheduleService = scheduleService;
    }

    /**
     * 为实例设置自动备份。
     *
     * @param instanceId 实例 id
     * @param intervalHours 间隔小时数，1-168
     * @param keepCount 保留份数，1-100
     */
    public String configure(long instanceId, int intervalHours, int keepCount) {
        if (intervalHours < 1 || intervalHours > 168) {
            throw new IllegalArgumentException("间隔必须在 1-168 小时之间");
        }
        if (keepCount < 1 || keepCount > 100) {
            throw new IllegalArgumentException("保留份数必须在 1-100 之间");
        }

        String cron = toCron(intervalHours);
        String name = NAME_PREFIX + instanceId;
        Map<String, Object> payload = Map.of(
                "instanceId", instanceId,
                "keepCount", keepCount);

        // 已有本实例的计划则更新，否则创建
        ScheduleVO existing = findByInstance(instanceId);
        if (existing != null) {
            // ScheduleUpdateRequest 只有 setter（无 builder）：只能改 name / cron / payload
            ScheduleUpdateRequest update = new ScheduleUpdateRequest();
            update.setName(name);
            update.setCron(cron);
            update.setPayload(payload);
            scheduleService.update(existing.getId(), update);
            scheduleService.enable(existing.getId());
            log.info("已更新实例 {} 的自动备份计划：每 {} 小时", instanceId, intervalHours);
            return existing.getId();
        }

        String id = scheduleService.create(ScheduleCreateRequest.builder()
                .name(name)
                .handlerKey(AutoBackupScheduleHandler.KEY)
                .cron(cron)
                .payload(payload)
                .enabled(true)
                .build());
        log.info("已创建实例 {} 的自动备份计划：每 {} 小时", instanceId, intervalHours);
        return id;
    }

    /**
     * 关闭自动备份（停用而不是删除，保留历史）。
     */
    public void disable(long instanceId) {
        ScheduleVO existing = findByInstance(instanceId);
        if (existing == null) {
            return;
        }
        scheduleService.disable(existing.getId());
        log.info("已停用实例 {} 的自动备份计划", instanceId);
    }

    /**
     * 立即触发一次备份（不需要等到下一个周期）。
     */
    public String triggerNow(long instanceId) {
        ScheduleVO existing = findByInstance(instanceId);
        if (existing == null) {
            throw new IllegalStateException("该实例尚未配置自动备份");
        }
        return scheduleService.trigger(existing.getId());
    }

    /**
     * 查找本实例的计划。
     *
     * <p>{@code list} 返回分页结果，取第一页足够——本插件每个实例最多一个备份计划。
     */
    public ScheduleVO findByInstance(long instanceId) {
        List<ScheduleVO> schedules = scheduleService.list(ScheduleQuery.builder().build()).getRecords();
        if (schedules == null) {
            return null;
        }
        String target = NAME_PREFIX + instanceId;
        return schedules.stream()
                .filter(s -> target.equals(s.getName()))
                .findFirst()
                .orElse(null);
    }

    /**
     * 小时数转 6 位 Spring cron。
     *
     * <p>只在能被 24 整除时用「每 N 小时的固定钟点」，否则退化为「从 0 点起每 N 小时」。
     * 这样「每 6 小时」会落在 0/6/12/18 点，符合直觉。
     */
    static String toCron(int intervalHours) {
        if (intervalHours == 1) {
            return "0 0 * * * ?";
        }
        if (24 % intervalHours == 0) {
            StringBuilder hours = new StringBuilder();
            for (int h = 0; h < 24; h += intervalHours) {
                if (hours.length() > 0) {
                    hours.append(',');
                }
                hours.append(h);
            }
            return "0 0 " + hours + " * * ?";
        }
        // 不能整除 24：从 0 点开始按间隔推进（Spring 不支持步长跨天，用步长表达）
        return "0 0 */" + intervalHours + " * * ?";
    }
}
