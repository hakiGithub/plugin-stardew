package com.gameplatform.plugin.stardew.mods;

import java.util.regex.Pattern;

/**
 * 模组目录名与路径的合法性校验。
 *
 * <p>这一层是安全边界，不是便利性检查。参考实现曾因「校验只拦一部分字符」而让换行符
 * 穿过存档名进入配置文件，形成注入链（其安全评估 H-4）。这里对所有名称一律从严。
 *
 * <p>规则：
 * <ul>
 *   <li>不允许空、空白、以点开头（含 {@code .} 与 {@code ..}）；</li>
 *   <li>不允许路径分隔符 {@code /} 与 {@code \}；</li>
 *   <li>不允许控制字符（含 {@code \r} {@code \n} {@code \0}）；</li>
 *   <li>不允许 Windows 保留字符 {@code <>:"|?*}；</li>
 *   <li>长度上限 100。</li>
 * </ul>
 */
public final class ModNameValidator {

    private static final int MAX_LENGTH = 100;
    private static final Pattern FORBIDDEN = Pattern.compile("[<>:\"|?*\\x00-\\x1F]");

    private ModNameValidator() {
    }

    /**
     * 校验通过返回 true。
     */
    public static boolean isValidFolderName(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        if (name.length() > MAX_LENGTH) {
            return false;
        }
        if (name.startsWith(".")) {
            return false;
        }
        if (name.contains("/") || name.contains("\\")) {
            return false;
        }
        if (FORBIDDEN.matcher(name).find()) {
            return false;
        }
        // 禁止首尾空白：既易混淆，也在某些文件系统上行为不一致
        if (!name.equals(name.strip())) {
            return false;
        }
        return true;
    }

    /**
     * 校验失败时抛出带原因的参数异常。
     */
    public static void requireValidFolderName(String name) {
        if (!isValidFolderName(name)) {
            throw new IllegalArgumentException(
                    "模组名称不合法：" + (name == null ? "null" : "'" + name + "'")
                            + "（不允许空值、以点开头、路径分隔符、控制字符或系统保留字符）");
        }
    }

    /**
     * 校验相对路径：逐段检查，不允许任何一段是 {@code ..} 或非法名称。
     */
    public static void requireSafeRelativePath(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("路径不能为空");
        }
        if (relativePath.startsWith("/") || relativePath.startsWith("\\")) {
            throw new IllegalArgumentException("路径必须是相对路径：" + relativePath);
        }
        for (String segment : relativePath.split("[/\\\\]")) {
            if ("..".equals(segment)) {
                throw new IllegalArgumentException("路径不允许包含上级目录引用：" + relativePath);
            }
            if (segment.isEmpty()) {
                continue; // 连续分隔符，跳过
            }
            if (!isValidFolderName(segment)) {
                throw new IllegalArgumentException("路径段不合法：" + segment);
            }
        }
    }
}
