package com.gameplatform.plugin.stardew;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 菜单路径的前后端一致性守卫。
 *
 * <p>后端 {@code StardewMenuPaths} 与前端 {@code MENU_PATHS} 是同一组路径的两份声明。
 * 一旦漂移，用户点击菜单会白屏——这是插件开发里最高频的故障。
 *
 * <p>本测试直接读取前端路由源文件并比对字面量，让漂移在 CI 里变红，
 * 而不是等到用户点菜单时才发现。
 */
class MenuPathConsistencyTest {

    private static final Path FRONTEND_ROUTER = Path.of("frontend", "src", "router", "index.js");

    @Test
    @DisplayName("前端路由声明的每个菜单路径都能在后端找到对应常量")
    void frontendPathsExistInBackend() throws IOException {
        List<String> backendPaths = backendPaths();
        for (String frontendPath : frontendPaths()) {
            assertThat(backendPaths)
                    .as("前端路由 path %s 在后端菜单声明中不存在", frontendPath)
                    .contains(frontendPath);
        }
    }

    @Test
    @DisplayName("后端声明的每个菜单路径都在前端路由中注册")
    void backendPathsExistInFrontend() throws IOException {
        List<String> frontendPaths = frontendPaths();
        for (String backendPath : backendPaths()) {
            assertThat(frontendPaths)
                    .as("后端菜单 path %s 未在前端路由注册（点击将白屏）", backendPath)
                    .contains(backendPath);
        }
    }

    @Test
    @DisplayName("两侧路径数量一致")
    void countsMatch() throws IOException {
        assertThat(frontendPaths()).hasSameSizeAs(backendPaths());
    }

    private static List<String> backendPaths() {
        return List.of(
                StardewMenuPaths.DASHBOARD,
                StardewMenuPaths.PLAYERS,
                StardewMenuPaths.SAVES,
                StardewMenuPaths.MODS,
                StardewMenuPaths.CONSOLE);
    }

    /**
     * 从 MENU_PATHS 对象字面量中提取路径值。
     */
    private static List<String> frontendPaths() throws IOException {
        assertThat(FRONTEND_ROUTER)
                .as("找不到前端路由文件，请确认前端源文件在预期位置")
                .exists();

        String source = Files.readString(FRONTEND_ROUTER, StandardCharsets.UTF_8);
        Matcher block = Pattern.compile("MENU_PATHS\\s*=\\s*\\{(.*?)}", Pattern.DOTALL).matcher(source);
        assertThat(block.find()).as("前端路由文件中未找到 MENU_PATHS 声明").isTrue();

        Matcher entries = Pattern.compile(":\\s*'([^']+)'").matcher(block.group(1));
        return entries.results().map(m -> m.group(1)).toList();
    }
}
