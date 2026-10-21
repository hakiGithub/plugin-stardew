package com.gameplatform.plugin.stardew.console;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 白名单的行为契约。
 *
 * <p>核心命题：<b>任何不在表里的输入都必须被拒绝，不做模糊匹配、不做自动纠正</b>。
 * 一旦这里放松，控制台就退化成任意命令注入。
 */
class ConsoleActionRegistryTest {

    @ParameterizedTest
    @ValueSource(strings = {"save", "reload", "broadcast", "event"})
    @DisplayName("预定义动作可被找到")
    void knownActionsFound(String key) {
        assertThat(ConsoleActionRegistry.find(key)).isPresent();
    }

    @Test
    @DisplayName("大小写与空白被规范化")
    void normalizesCaseAndWhitespace() {
        assertThat(ConsoleActionRegistry.find("  SAVE  ")).isPresent();
        assertThat(ConsoleActionRegistry.find("Event")).isPresent();
    }

    @Test
    @DisplayName("尾部空白经 trim 后仍被识别——这是允许的规范化，不是模糊匹配")
    void trailingWhitespaceIsTrimmed() {
        assertThat(ConsoleActionRegistry.find("save ")).isPresent();
        assertThat(ConsoleActionRegistry.find(" save")).isPresent();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "kick",           // 不在白名单
            "sav",            // 形似但拼错
            "savex",          // 前缀相同但不是同一个动作
            "give 100 gold",  // 任意命令
            "player_setMoney 1000",
            "broadcast:test", // 带参数的拼接写法，不是合法动作名
            "SAVE;DROP",      // 注入尝试
    })
    @DisplayName("不在表里的输入一律拒绝，不做模糊匹配")
    void unknownActionsRejected(String key) {
        assertThat(ConsoleActionRegistry.find(key)).isEmpty();
    }

    @Test
    @DisplayName("空串与纯空白被拒绝")
    void emptyAndBlankRejected() {
        assertThat(ConsoleActionRegistry.find("")).isEmpty();
        assertThat(ConsoleActionRegistry.find("   ")).isEmpty();
    }

    @Test
    @DisplayName("null 与纯空白被拒绝")
    void nullAndBlankRejected() {
        assertThat(ConsoleActionRegistry.find(null)).isEmpty();
        assertThat(ConsoleActionRegistry.find("   ")).isEmpty();
    }

    @Test
    @DisplayName("消息动作拒绝超长输入")
    void broadcastRejectsTooLong() {
        ConsoleActionRegistry.Action broadcast = ConsoleActionRegistry.find("broadcast").orElseThrow();

        assertThat(broadcast.accepts("正常消息")).isTrue();
        assertThat(broadcast.accepts("a".repeat(200))).isTrue();
        assertThat(broadcast.accepts("a".repeat(201))).isFalse();
        assertThat(broadcast.accepts("")).isFalse();
        assertThat(broadcast.accepts(null)).isFalse();
    }

    @Test
    @DisplayName("事件名只接受字母数字下划线，拒绝命令注入字符")
    void eventNameRejectsInjection() {
        ConsoleActionRegistry.Action event = ConsoleActionRegistry.find("event").orElseThrow();

        assertThat(event.accepts("fall_festival")).isTrue();
        assertThat(event.accepts("")).isTrue();  // 空表示默认推进
        assertThat(event.accepts(null)).isTrue();
        assertThat(event.accepts("event; rm -rf /")).isFalse();
        assertThat(event.accepts("event`whoami`")).isFalse();
        assertThat(event.accepts("event\nsave")).isFalse();
        assertThat(event.accepts("a".repeat(41))).isFalse();
    }

    @Test
    @DisplayName("无参数动作不接受参数")
    void parameterlessActionsRejectArguments() {
        ConsoleActionRegistry.Action save = ConsoleActionRegistry.find("save").orElseThrow();

        assertThat(save.accepts(null)).isTrue();
        assertThat(save.accepts("")).isTrue();
        assertThat(save.accepts("extra")).isFalse();
    }

    @Test
    @DisplayName("危险动作被标注，供前端二次确认")
    void dangerousActionsAreMarked() {
        assertThat(ConsoleActionRegistry.find("reload").orElseThrow().dangerous()).isTrue();
        assertThat(ConsoleActionRegistry.find("event").orElseThrow().dangerous()).isTrue();
        assertThat(ConsoleActionRegistry.find("save").orElseThrow().dangerous()).isFalse();
    }

    @Test
    @DisplayName("所有动作都要求管理员权限")
    void allActionsRequireAdmin() {
        assertThat(ConsoleActionRegistry.all()).allSatisfy(a -> assertThat(a.requiresAdmin()).isTrue());
        // 不存在的动作不应被误判为需要权限
        assertThat(ConsoleActionRegistry.requiresAdmin("give")).isFalse();
    }
}
