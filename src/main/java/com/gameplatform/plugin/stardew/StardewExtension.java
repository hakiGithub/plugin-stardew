package com.gameplatform.plugin.stardew;

import com.gameplatform.plugin.extension.DeployConfigDeclaration;
import com.gameplatform.plugin.extension.GameEnhancementExtension;
import com.gameplatform.plugin.extension.PluginMenuDeclaration;
import com.gameplatform.plugin.stardew.deploy.StardewDeployConfig;
import org.pf4j.Extension;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 星露谷插件扩展点实现。
 *
 * <p>菜单是宿主唯一的菜单来源（ADR-0001 平台侧）：宿主不预置任何默认菜单，
 * 因此这里必须声明完整清单，且 path 与前端子应用路由严格一致。
 */
@Extension
public class StardewExtension implements GameEnhancementExtension {

    public static final String GAME_CODE = "stardew";
    public static final String GAME_NAME = "星露谷物语";
    public static final String VERSION = "1.0.0";
    public static final String BASE_PACKAGE = "com.gameplatform.plugin.stardew";

    @Override
    public String getGameCode() {
        return GAME_CODE;
    }

    @Override
    public String getGameName() {
        return GAME_NAME;
    }

    @Override
    public String getVersion() {
        return VERSION;
    }

    @Override
    public String getDescription() {
        return "星露谷物语无头服务器：一键部署、存档备份、玩家管理、模组与日志运维";
    }

    @Override
    public String getBasePackage() {
        return BASE_PACKAGE;
    }

    @Override
    public List<PluginMenuDeclaration> getMenus() {
        return List.of(
                PluginMenuDeclaration.builder()
                        .title("概览").path(StardewMenuPaths.DASHBOARD).icon("Odometer").order(1).build(),
                PluginMenuDeclaration.builder()
                        .title("玩家").path(StardewMenuPaths.PLAYERS).icon("User").order(2).build(),
                PluginMenuDeclaration.builder()
                        .title("存档与备份").path(StardewMenuPaths.SAVES).icon("FolderOpened").order(3).build(),
                PluginMenuDeclaration.builder()
                        .title("模组").path(StardewMenuPaths.MODS).icon("Box").order(4).build(),
                PluginMenuDeclaration.builder()
                        .title("日志与控制台").path(StardewMenuPaths.CONSOLE).icon("Monitor").order(5).build()
        );
    }

    @Override
    public List<DeployConfigDeclaration> getDeployConfigs() {
        // 星露谷不在 LinuxGSM 支持名单内，只可能落在 docker-compose 一种部署类型（ADR-0002）
        return List.of(new DeployConfigDeclaration("docker-compose", StardewDeployConfig.build()));
    }

    @Override
    public Map<String, Object> getManifest() {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("gameCode", GAME_CODE);
        manifest.put("gameName", GAME_NAME);
        manifest.put("version", VERSION);

        Map<String, String> apiEndpoints = new LinkedHashMap<>();
        String prefix = "/api/plugin/" + GAME_CODE;
        apiEndpoints.put("status", prefix + "/status");
        apiEndpoints.put("players", prefix + "/players");
        apiEndpoints.put("saves", prefix + "/saves");
        apiEndpoints.put("backups", prefix + "/backups");
        apiEndpoints.put("mods", prefix + "/mods");
        apiEndpoints.put("logs", prefix + "/logs");
        manifest.put("apiEndpoints", apiEndpoints);

        // ADR-0001：features 字段已废弃，宿主不再读取；菜单走 getMenus()
        return manifest;
    }
}
