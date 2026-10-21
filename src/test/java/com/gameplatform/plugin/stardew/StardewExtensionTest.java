package com.gameplatform.plugin.stardew;

import com.gameplatform.plugin.extension.DeployConfigDeclaration;
import com.gameplatform.plugin.extension.PluginMenuDeclaration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 票 02 的验收：插件元数据、菜单契约、部署模板结构。
 *
 * <p>这些断言直接对应票据的验收标准，避免退化。
 */
class StardewExtensionTest {

    private final StardewExtension extension = new StardewExtension();

    @Test
    @DisplayName("插件元数据符合平台命名约定")
    void metadata() {
        assertThat(extension.getGameCode()).isEqualTo("stardew");
        assertThat(extension.getGameName()).isEqualTo("星露谷物语");
        assertThat(extension.getVersion()).isEqualTo("1.0.0");
        assertThat(extension.getBasePackage()).isEqualTo("com.gameplatform.plugin.stardew");
    }

    @Test
    @DisplayName("声明五项菜单，path 非空且同插件内唯一")
    void menusAreValid() {
        List<PluginMenuDeclaration> menus = extension.getMenus();

        assertThat(menus).hasSize(5);
        assertThat(menus).allSatisfy(m -> {
            assertThat(m.getTitle()).isNotBlank();
            assertThat(m.getPath()).isNotBlank();
            assertThat(m.getRequireInstance()).isTrue();
        });

        List<String> paths = menus.stream().map(PluginMenuDeclaration::getPath).toList();
        assertThat(paths).doesNotHaveDuplicates();
        assertThat(paths).containsExactly(
                StardewMenuPaths.DASHBOARD,
                StardewMenuPaths.PLAYERS,
                StardewMenuPaths.SAVES,
                StardewMenuPaths.MODS,
                StardewMenuPaths.CONSOLE);
    }

    @Test
    @DisplayName("菜单 order 递增，与声明顺序一致")
    void menuOrderIsAscending() {
        List<Integer> orders = extension.getMenus().stream()
                .map(PluginMenuDeclaration::getOrder)
                .toList();
        assertThat(orders).containsExactly(1, 2, 3, 4, 5);
    }

    @Test
    @DisplayName("manifest 含 gameCode 且不含已废弃的 features 字段")
    void manifestHasNoDeprecatedFeatures() {
        Map<String, Object> manifest = extension.getManifest();

        assertThat(manifest).containsEntry("gameCode", "stardew");
        assertThat(manifest).doesNotContainKey("features");
    }

    @Test
    @DisplayName("manifest 声明的 API 端点全部在 /api/plugin/stardew/ 前缀下")
    void manifestApiEndpointsUsePluginPrefix() {
        @SuppressWarnings("unchecked")
        Map<String, String> endpoints = (Map<String, String>) extension.getManifest().get("apiEndpoints");

        assertThat(endpoints).isNotEmpty();
        assertThat(endpoints.values())
                .allSatisfy(path -> assertThat(path).startsWith("/api/plugin/stardew/"));
    }

    @Test
    @DisplayName("只声明 docker-compose 一种部署类型")
    void onlyDockerComposeDeployType() {
        List<DeployConfigDeclaration> declarations = extension.getDeployConfigs();

        assertThat(declarations).hasSize(1);
        assertThat(declarations.get(0).deployType()).isEqualTo("docker-compose");
    }

    @Test
    @DisplayName("部署配置节结构与被替换节同构")
    void deployConfigShape() {
        Map<String, Object> config = extension.getDeployConfigs().get(0).config();

        assertThat(config).containsKeys("workingDir", "composeTemplate", "variables", "namedVolumes");
        assertThat(config.get("workingDir")).isEqualTo("/data/game");
        assertThat((String) config.get("composeTemplate")).isNotBlank();
        assertThat((List<?>) config.get("variables")).isNotEmpty();
        assertThat((List<?>) config.get("namedVolumes")).isNotEmpty();
    }

    @Test
    @DisplayName("变量表包含必需的键，且 API_KEY 为必填密码型隐藏字段")
    void variablesContract() {
        Map<String, Object> config = extension.getDeployConfigs().get(0).config();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> variables = (List<Map<String, Object>>) config.get("variables");

        Map<String, Map<String, Object>> byName = variables.stream()
                .collect(Collectors.toMap(v -> (String) v.get("name"), v -> v));

        assertThat(byName).containsKeys(
                "STEAM_USERNAME", "STEAM_PASSWORD", "API_KEY",
                "GAME_PORT", "QUERY_PORT", "VNC_PASSWORD", "IMAGE_VERSION");

        Map<String, Object> apiKey = byName.get("API_KEY");
        assertThat(apiKey.get("type")).isEqualTo("password");
        assertThat(apiKey.get("required")).isEqualTo(true);
        assertThat(apiKey.get("hidden")).isEqualTo(true);
    }

    @Test
    @DisplayName("每个变量都有名称、标签、类型与说明")
    void everyVariableIsDescribed() {
        Map<String, Object> config = extension.getDeployConfigs().get(0).config();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> variables = (List<Map<String, Object>>) config.get("variables");

        assertThat(variables).allSatisfy(v -> {
            assertThat((String) v.get("name")).isNotBlank();
            assertThat((String) v.get("label")).isNotBlank();
            assertThat((String) v.get("type")).isNotBlank();
            assertThat((String) v.get("description")).isNotBlank();
        });
    }
}
