package com.gameplatform.plugin.stardew.mods;

/**
 * 模组的领域模型。
 *
 * <p>字段来自 SMAPI 的 {@code manifest.json}，但业务层只需要这几项。
 */
public record StardewMod(
        /** 目录名（模组的物理标识，删除时用它）。 */
        String folderName,

        /** manifest 中的显示名。 */
        String name,

        /** 版本号，原样保留字符串形式。 */
        String version,

        /** 作者。 */
        String author,

        /** 模组说明。 */
        String description,

        /** 是否为内置模组（内置不可删除）。 */
        boolean builtIn,

        /** manifest 声明的最低 SMAPI 版本，可能为空。 */
        String minimumApiVersion,

        /** 与当前游戏版本是否兼容；无法判断时为 null。 */
        Boolean compatible,

        /** manifest 解析失败时的原因；正常为 null。 */
        String problem
) {

    /**
     * 是否可删除：内置模组一律不可删。
     */
    public boolean deletable() {
        return !builtIn;
    }
}
