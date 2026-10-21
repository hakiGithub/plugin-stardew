package com.gameplatform.plugin.stardew;

/**
 * 星露谷菜单路径的唯一事实来源。
 *
 * <p>宿主 {@code getMenus()} 声明的 path 与前端子应用路由 path 必须完全一致，
 * 不一致即菜单点击白屏（ADR-0001）。因此两侧都从这里取值，不允许各写一份字面量。
 */
public final class StardewMenuPaths {

    /** 概览：健康状态、世界信息、在线人数。 */
    public static final String DASHBOARD = "/dashboard";

    /** 玩家：在线列表、farmhand 槽位、踢人/封禁。 */
    public static final String PLAYERS = "/players";

    /** 存档与备份：存档列表、创建备份、一步恢复。 */
    public static final String SAVES = "/saves";

    /** 模组：列出、上传、删除、配置编辑。 */
    public static final String MODS = "/mods";

    /** 日志与控制台：分类日志、白名单命令、审计。 */
    public static final String CONSOLE = "/console";

    private StardewMenuPaths() {
    }
}
