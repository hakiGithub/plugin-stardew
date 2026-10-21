package com.gameplatform.plugin.stardew.deploy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 星露谷 {@code docker-compose} 部署配置节。
 *
 * <p>结构必须与平台 {@code games/*.yml} 的 {@code dockerCompose} 节完全同构
 * （{@code workingDir} / {@code composeTemplate} / {@code variables} /
 * {@code namedVolumes}），因为 ADR-0008 的合并语义是<b>整节替换、零转换</b>。
 *
 * <p>关键约束（均有 ADR 依据）：
 * <ul>
 *   <li>镜像版本默认钉死具体标签，不用 {@code latest}（ADR-0003）；</li>
 *   <li>不设置 {@code ALLOW_INSECURE_SETUP}，保留上游「无 API_KEY 即拒绝启动」的正向保护（ADR-0011）；</li>
 *   <li>{@code API_KEY} 必填、密码型、隐藏（ADR-0011）；</li>
 *   <li>Steam 账号标注「必须专用」（ADR-0008）。</li>
 * </ul>
 */
public final class StardewDeployConfig {

    /** 上游 JunimoServer 主镜像仓库。 */
    public static final String IMAGE_REPO = "sdvd/server";

    /** Steam 登录态侧车镜像仓库。 */
    public static final String STEAM_IMAGE_REPO = "sdvd/steam-service";

    /**
     * 默认镜像标签：钉死，不用 latest。
     * 与 {@code docs/compatibility.md} 的兼容矩阵保持一致（ADR-0003）。
     */
    public static final String DEFAULT_IMAGE_VERSION = "1.6.15";

    public static final String DEFAULT_GAME_PORT = "24642";
    public static final String DEFAULT_QUERY_PORT = "27015";
    public static final String DEFAULT_VNC_PORT = "5800";
    public static final String DEFAULT_API_PORT = "8080";

    private StardewDeployConfig() {
    }

    /**
     * 构建整节配置。返回的是可直接交给 {@code DeployConfigDeclaration} 的 Map。
     *
     * <p>{@code workingDir} 必须是 <b>{@code /data}</b>，不是 {@code /data/game}。
     * 依据上游 {@code start-game.sh}：{@code GAME_DEST_DIR=/data/game} 与
     * {@code MODS_DEST_DIR=/data/Mods} 是<b>平级</b>目录。若把工作目录设为
     * {@code /data/game}，{@code InstanceFileService} 的相对路径会解析到
     * {@code /data/game/Mods}（不存在），模组功能整体失效。
     */
    public static Map<String, Object> build() {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("workingDir", "/data");
        config.put("composeTemplate", composeTemplate());
        config.put("variables", variables());
        config.put("namedVolumes", List.of("sdv-game-data", "sdv-mods", "sdv-saves", "sdv-steam-session"));
        return config;
    }

    /**
     * compose 模板。
     *
     * <p>注意：{@code GAME_PORT} 与 {@code QUERY_PORT} 用 udp；API 端口<b>不映射到宿主机</b>——
     * 插件后端经容器网络/exec 访问，宿主机无需暴露（ADR-0009）。
     */
    static String composeTemplate() {
        return """
                services:
                  server:
                    image: ${IMAGE_REPO}:${IMAGE_VERSION}
                    container_name: ${CONTAINER_NAME}
                    stdin_open: true
                    tty: true
                    restart: unless-stopped
                    ports:
                      - "${GAME_PORT}:24642/udp"
                      - "${QUERY_PORT}:27015/udp"
                      - "${VNC_PORT}:5800"
                    volumes:
                      - sdv-game-data:/data/game
                      - sdv-mods:/data/Mods
                      - sdv-saves:/config/xdg/config/StardewValley
                      - ./diagnostics:/data/diagnostics
                    environment:
                      - USER_ID=1000
                      - GROUP_ID=1000
                      - API_ENABLED=true
                      - API_PORT=8080
                      - API_KEY=${API_KEY}
                      - STEAM_USERNAME=${STEAM_USERNAME}
                      - STEAM_PASSWORD=${STEAM_PASSWORD}
                      - VNC_PASSWORD=${VNC_PASSWORD}
                      - SERVER_NAME=${SERVER_NAME}
                    depends_on:
                      steam-auth:
                        condition: service_healthy

                  steam-auth:
                    image: ${STEAM_IMAGE_REPO}:${IMAGE_VERSION}
                    container_name: ${CONTAINER_NAME}-steam-auth
                    stdin_open: true
                    tty: true
                    restart: unless-stopped
                    expose:
                      - "3001"
                    volumes:
                      - sdv-steam-session:/data/steam-session

                volumes:
                  sdv-game-data:
                  sdv-mods:
                  sdv-saves:
                  sdv-steam-session:
                """;
    }

    static List<Map<String, Object>> variables() {
        return List.of(
                var("STEAM_USERNAME", "Steam 账号", "string", null, true, false,
                        "下载游戏文件所用账号。必须是专用账号：与你的游戏客户端共用会导致服务器被 Steam 登出，"
                                + "之后所有重连都会失败（即使邀请码没变）。"),
                var("STEAM_PASSWORD", "Steam 密码", "password", null, true, false,
                        "仅用于首次下载游戏文件。开启 Steam Guard 时需在首次启动后通过终端输入验证码。"),
                var("API_KEY", "API 密钥", "password", null, true, true,
                        "插件与游戏服务通信的密钥，由插件自动生成。留空将导致服务拒绝启动。"),
                var("GAME_PORT", "游戏端口", "integer", DEFAULT_GAME_PORT, false, false,
                        "玩家连接使用（UDP）。云主机需在安全组放行。"),
                var("QUERY_PORT", "查询端口", "integer", DEFAULT_QUERY_PORT, false, false,
                        "服务器查询使用（UDP）。"),
                var("VNC_PORT", "VNC 端口", "integer", DEFAULT_VNC_PORT, false, false,
                        "人工救火用的远程桌面端口。仅在需要处理节日卡死等情况时使用。"),
                var("VNC_PASSWORD", "VNC 口令", "password", null, false, true,
                        "留空则关闭 VNC。注意 VNC 协议口令上限为 8 位。"),
                var("SERVER_NAME", "服务器名称", "string", null, false, false,
                        "展示在状态中的名称，留空则使用存档中的农场名。"),
                var("IMAGE_VERSION", "镜像版本", "string", DEFAULT_IMAGE_VERSION, false, false,
                        "默认钉死到已验证版本，避免重启后游戏版本被意外升级。"),
                var("CONTAINER_NAME", "容器名称", "string", "sdv-server", false, true,
                        "Docker 容器名称，同一主机上多实例时需唯一。"),
                var("IMAGE_REPO", "主镜像仓库", "string", IMAGE_REPO, false, true,
                        "上游镜像仓库，一般无需修改。"),
                var("STEAM_IMAGE_REPO", "Steam 侧车镜像仓库", "string", STEAM_IMAGE_REPO, false, true,
                        "Steam 登录态侧车镜像仓库，一般无需修改。")
        );
    }

    private static Map<String, Object> var(String name, String label, String type, String defaultValue,
                                           boolean required, boolean hidden, String description) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("name", name);
        v.put("label", label);
        v.put("type", type);
        if (defaultValue != null) {
            v.put("defaultValue", defaultValue);
        }
        v.put("required", required);
        v.put("hidden", hidden);
        v.put("description", description);
        return v;
    }
}
