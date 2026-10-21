package com.gameplatform.plugin.stardew.console;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 控制台动作白名单。
 *
 * <p><b>为什么必须有白名单：</b>星露谷的 SMAPI 控制台不做权限分级，任何一条任意命令
 * 等价于「改金币、改日期、改天气、改玩家数据」。参考实现把终端做成自由输入框，
 * 它自己的安全评估把这条列为高危（无过滤、无独立权限位、无审计）。
 *
 * <p>这里反过来做：只允许**预定义的、有明确参数模式**的动作。不在表里的一律拒绝。
 */
public final class ConsoleActionRegistry {

    /**
     * 一个允许的动作。
     *
     * @param key           动作标识（前端用）
     * @param label         展示名
     * @param dangerous     是否需要前端二次确认
     * @param requiresAdmin 是否需要管理员权限位
     * @param argumentPattern 参数校验正则；无参数动作为 null
     * @param allowEmpty    有参数的动作是否允许空值（如 event 不指定事件名 = 默认推进）
     * @param argumentHint  参数说明
     */
    public record Action(String key, String label, boolean dangerous, boolean requiresAdmin,
                         Pattern argumentPattern, boolean allowEmpty, String argumentHint) {

        public boolean accepts(String argument) {
            if (argumentPattern == null) {
                // 无参数动作：不接受任何非空参数
                return argument == null || argument.isBlank();
            }
            if (argument == null || argument.isBlank()) {
                return allowEmpty;
            }
            return argumentPattern.matcher(argument).matches();
        }
    }

    /**
     * 允许的动作集。刻意保持精简——每增加一条都要问「它是否可能破坏存档」。
     */
    private static final Map<String, Action> ACTIONS = Map.of(
            "save", new Action("save", "立即存档", false, true, null, false, "无参数"),
            "reload", new Action("reload", "重新加载存档", true, true, null, false, "无参数"),
            "broadcast", new Action("broadcast", "游戏内广播", false, true,
                    Pattern.compile(".{1,200}"), false, "1-200 个字符的消息"),
            "event", new Action("event", "推进事件", true, true,
                    Pattern.compile("[A-Za-z0-9_]{0,40}"), true, "事件名（可空）")
    );

    /** 需要管理员权限的动作（与 requiresAdmin 对齐，供权限位检查复用）。 */
    private static final Set<String> ADMIN_ONLY = Set.copyOf(ACTIONS.keySet());

    private ConsoleActionRegistry() {
    }

    /**
     * 按 key 查找动作。大小写不敏感，但**不做模糊匹配**——
     * 「形似」的输入必须被拒绝，而不是被猜成最接近的动作。
     */
    public static Optional<Action> find(String key) {
        if (key == null || key.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(ACTIONS.get(key.trim().toLowerCase(Locale.ROOT)));
    }

    public static List<Action> all() {
        return List.copyOf(ACTIONS.values());
    }

    public static boolean requiresAdmin(String key) {
        return ADMIN_ONLY.contains(key == null ? "" : key.trim().toLowerCase(Locale.ROOT));
    }
}
