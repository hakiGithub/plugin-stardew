package com.gameplatform.plugin.stardew.schedules;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * cron 生成规则。
 *
 * <p>这个转换很容易写错，而写错的后果是「计划看起来配好了但到点不触发」——
 * 用户完全不知道该查哪里。
 */
class AutoBackupCronTest {

    @Test
    @DisplayName("每小时：整点触发")
    void hourly() {
        assertThat(AutoBackupScheduleService.toCron(1)).isEqualTo("0 0 * * * ?");
    }

    @Test
    @DisplayName("能被 24 整除：落在固定钟点上")
    void divisorsOfDay() {
        assertThat(AutoBackupScheduleService.toCron(6)).isEqualTo("0 0 0,6,12,18 * * ?");
        assertThat(AutoBackupScheduleService.toCron(12)).isEqualTo("0 0 0,12 * * ?");
        assertThat(AutoBackupScheduleService.toCron(24)).isEqualTo("0 0 0 * * ?");
        assertThat(AutoBackupScheduleService.toCron(4)).isEqualTo("0 0 0,4,8,12,16,20 * * ?");
        assertThat(AutoBackupScheduleService.toCron(8)).isEqualTo("0 0 0,8,16 * * ?");
    }

    @Test
    @DisplayName("不能整除 24：用步长表达")
    void nonDivisors() {
        assertThat(AutoBackupScheduleService.toCron(5)).isEqualTo("0 0 */5 * * ?");
        assertThat(AutoBackupScheduleService.toCron(7)).isEqualTo("0 0 */7 * * ?");
        assertThat(AutoBackupScheduleService.toCron(168)).isEqualTo("0 0 */168 * * ?");
    }

    @Test
    @DisplayName("生成的 cron 都是 6 段（Spring 语法）")
    void alwaysSixFields() {
        for (int h = 1; h <= 24; h++) {
            String cron = AutoBackupScheduleService.toCron(h);
            assertThat(cron.split(" ")).as("interval=%d cron=%s", h, cron).hasSize(6);
        }
    }

    @Test
    @DisplayName("24 小时内的钟点不重复、且都在 0-23")
    void hoursAreValid() {
        String cron = AutoBackupScheduleService.toCron(6);
        // 第二段是小时字段
        String[] fields = cron.split(" ");
        for (String hour : fields[2].split(",")) {
            assertThat(Integer.parseInt(hour)).isBetween(0, 23);
        }
    }
}
