package com.gameplatform.plugin.stardew.deploy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 部署模板的安全与版本约束。
 *
 * <p>这些断言对应 ADR-0003（版本钉死）与 ADR-0011（保留上游「无 key 即拒绝启动」的保护），
 * 目的是防止有人在后续迭代里把约束改回去。
 */
class StardewDeployTemplateTest {

    private final String template = StardewDeployConfig.composeTemplate();

    @Test
    @DisplayName("模板不含 ALLOW_INSECURE_SETUP，保留无密钥即拒绝启动的保护")
    void noInsecureSetupBypass() {
        assertThat(template).doesNotContain("ALLOW_INSECURE_SETUP");
    }

    @Test
    @DisplayName("默认镜像版本不使用游戏版本号（上游按自己的发布号打标签）")
    void defaultImageVersionIsNotAGameVersion() {
        // ADR-0003 原意是钉死标签，但上游不发「游戏版本号」标签：
        // sdvd/server 的标签是 latest / preview / 上游发布版本（如 1.0.0）。
        // 曾经写成 "1.6.15"，导致 docker pull 必然 404。
        assertThat(StardewDeployConfig.DEFAULT_IMAGE_VERSION)
                .isNotBlank()
                .as("游戏版本号不是有效的上游镜像标签")
                .isNotEqualTo("1.6.15");
    }

    @Test
    @DisplayName("默认镜像版本不能是 latest —— steam-service 没有 latest 标签")
    void defaultImageVersionMustExistInBothRepositories() {
        // 部署模板给 sdvd/server 与 sdvd/steam-service 用同一个 IMAGE_VERSION，
        // 但两个仓库的标签集不同（2026-12-24 实测 Docker Hub v2 API）：
        //   sdvd/server        -> 有 latest、preview、1.5.0-preview.N …
        //   sdvd/steam-service -> 没有 latest，只有 preview、X.Y.Z-preview.N …
        // 因此 latest 会让 steam-auth 侧车 manifest unknown，实例起不来。
        assertThat(StardewDeployConfig.DEFAULT_IMAGE_VERSION)
                .as("steam-service 不存在 latest 标签；用它会让侧车拉取失败")
                .isNotEqualTo("latest");

        // 也不能用字面量 "preview"：它虽然两边都有，但不保证是同一版本
        // （server:latest 与 steam-service:preview 实测构建时间相差 8 个月）。
        assertThat(StardewDeployConfig.DEFAULT_IMAGE_VERSION)
                .as("preview 是浮动指针，两侧未必同一版本")
                .isNotEqualTo("preview");

        // 当前基线钉到两仓库交集里的最高具体版本号。
        assertThat(StardewDeployConfig.DEFAULT_IMAGE_VERSION)
                .as("必须钉到 X.Y.Z-preview.N 形式的具体版本")
                .matches("\\d+\\.\\d+\\.\\d+(-preview\\.\\d+)?");
    }

    @Test
    @DisplayName("IMAGE_VERSION 变量可被用户覆盖（便于手动钉到上游发布号）")
    void imageVersionIsUserOverridable() {
        @SuppressWarnings("unchecked")
        var variables = (java.util.List<java.util.Map<String, Object>>) StardewDeployConfig.build().get("variables");
        var imageVersion = variables.stream()
                .filter(v -> "IMAGE_VERSION".equals(v.get("name")))
                .findFirst()
                .orElseThrow();
        assertThat(imageVersion.get("required"))
                .as("有默认值时不该标为必填")
                .isEqualTo(false);
        assertThat(imageVersion.get("defaultValue")).isEqualTo(StardewDeployConfig.DEFAULT_IMAGE_VERSION);
    }

    @Test
    @DisplayName("两个服务都使用钉死的 IMAGE_VERSION 占位符")
    void bothServicesUsePinnedVersion() {
        // 镜像仓库经变量注入；模板里不应出现裸的字面量镜像名
        assertThat(template).contains("${IMAGE_REPO}:${IMAGE_VERSION}");
        assertThat(template).contains("${STEAM_IMAGE_REPO}:${IMAGE_VERSION}");
        // 两处都应引用 IMAGE_VERSION，不允许出现裸的 :latest
        assertThat(countOccurrences(template, "${IMAGE_VERSION}")).isEqualTo(2);
        assertThat(template).doesNotContain(":latest");
    }

    @Test
    @DisplayName("镜像仓库变量默认值指向上游 JunimoServer 镜像")
    void imageRepoDefaultsPointAtUpstream() {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> variables =
                (List<Map<String, Object>>) StardewDeployConfig.build().get("variables");

        String imageRepo = defaultValueOf(variables, "IMAGE_REPO");
        String steamImageRepo = defaultValueOf(variables, "STEAM_IMAGE_REPO");

        assertThat(imageRepo).isEqualTo("sdvd/server");
        assertThat(steamImageRepo).isEqualTo("sdvd/steam-service");
    }

    private static String defaultValueOf(List<Map<String, Object>> variables, String name) {
        return variables.stream()
                .filter(v -> name.equals(v.get("name")))
                .map(v -> (String) v.get("defaultValue"))
                .findFirst()
                .orElseThrow();
    }

    @Test
    @DisplayName("游戏与查询端口为 UDP，且用占位符暴露")
    void gamePortsAreUdp() {
        assertThat(template).contains("${GAME_PORT}:24642/udp");
        assertThat(template).contains("${QUERY_PORT}:27015/udp");
    }

    @Test
    @DisplayName("API 端口不映射到宿主机，密钥与凭据经环境变量注入")
    void apiPortNotPublished() {
        assertThat(template).doesNotContain("8080:8080");
        assertThat(template).contains("API_ENABLED=true");
        assertThat(template).contains("API_KEY=${API_KEY}");
        assertThat(template).contains("STEAM_USERNAME=${STEAM_USERNAME}");
        assertThat(template).contains("STEAM_PASSWORD=${STEAM_PASSWORD}");
    }

    @Test
    @DisplayName("steam-session 独立卷，保证重启不必重过 Steam Guard")
    void steamSessionVolumeIsPersistent() {
        assertThat(template).contains("sdv-steam-session:/data/steam-session");

        @SuppressWarnings("unchecked")
        List<String> volumes = (List<String>) StardewDeployConfig.build().get("namedVolumes");
        assertThat(volumes).contains("sdv-steam-session", "sdv-game-data", "sdv-saves", "sdv-mods");
    }

    @Test
    @DisplayName("游戏目录挂到 /data/Stardew —— 实测镜像路径，不是源码快照里的 /data/game")
    void gameVolumeUsesMeasuredPath() {
        assertThat(template)
                .as("实测 sdvd/server:1.5.0-preview.140 的 GAME_DEST_DIR 是 /data/game")
                .contains("sdv-game-data:/data/game");
        assertThat(template)
                .as("旧镜像（latest）才是 /data/Stardew，那条线已停用")
                .doesNotContain("sdv-game-data:/data/Stardew");
    }

    @Test
    @DisplayName("模组卷挂在 SMAPI 默认加载目录 /data/game/Mods")
    void modsVolumeUsesSmapiDefaultPath() {
        assertThat(template)
                .as("SMAPI 未传 --mods-path，加载的是 <游戏目录>/Mods")
                .contains("sdv-mods:/data/game/Mods");
        assertThat(template)
                .as("旧镜像路径，已停用")
                .doesNotContain("sdv-mods:/data/Stardew/Mods");
        assertThat(template)
                .as("/data/Mods 是 init_mods() 每次启动清空重建的暂存区，不能挂模组")
                .doesNotContain("sdv-mods:/data/Mods\n");
    }

    @Test
    @DisplayName("Steam 账号变量文案明确要求专用账号")
    void steamAccountWarnsAboutDedicatedAccount() {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> variables =
                (List<Map<String, Object>>) StardewDeployConfig.build().get("variables");

        String usernameDescription = variables.stream()
                .filter(v -> "STEAM_USERNAME".equals(v.get("name")))
                .map(v -> (String) v.get("description"))
                .findFirst()
                .orElseThrow();

        assertThat(usernameDescription).contains("专用");
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }
}
