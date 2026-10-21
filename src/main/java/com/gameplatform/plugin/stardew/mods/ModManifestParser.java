package com.gameplatform.plugin.stardew.mods;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 解析 SMAPI 的 {@code manifest.json}。
 *
 * <p>容错原则：<b>一个模组的 manifest 损坏不应让整个模组列表失败</b>。
 * 解析失败时返回带 {@code problem} 的条目，让用户看到「这个模组有问题」，
 * 而不是整页报错。
 *
 * <p>SMAPI manifest 的必填字段是 {@code Name} / {@code Author} / {@code Version}
 * （PascalCase），可选 {@code MinimumApiVersion}、{@code Description}。字段名大小写
 * 在不同模组里并不总一致，这里大小写不敏感地取值。
 */
public final class ModManifestParser {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ModManifestParser() {
    }

    /**
     * 解析 manifest。
     *
     * @param folderName 模组目录名
     * @param json       manifest.json 内容，可为 null（文件不存在）
     * @param builtIn    是否内置模组
     */
    public static StardewMod parse(String folderName, String json, boolean builtIn) {
        if (json == null || json.isBlank()) {
            return broken(folderName, builtIn, "缺少 manifest.json");
        }
        try {
            JsonNode root = MAPPER.readTree(json);
            String name = text(root, "Name", "name");
            String author = text(root, "Author", "author");
            String version = text(root, "Version", "version");

            if (name.isBlank()) {
                return broken(folderName, builtIn, "manifest 缺少 Name 字段");
            }

            return new StardewMod(
                    folderName,
                    name,
                    version,
                    author,
                    text(root, "Description", "description"),
                    builtIn,
                    text(root, "MinimumApiVersion", "minimumApiVersion"),
                    null, // 兼容性由上层结合游戏版本判断
                    null);
        } catch (Exception e) {
            return broken(folderName, builtIn, "manifest.json 不是合法 JSON");
        }
    }

    /**
     * 判断 manifest 声明的最低 SMAPI 版本是否满足当前版本。
     *
     * <p>版本比较按点分段数值比较，忽略预发布后缀。任一方无法解析时返回 null（未知）。
     */
    public static Boolean isCompatibleWith(String minimumApiVersion, String currentApiVersion) {
        if (minimumApiVersion == null || minimumApiVersion.isBlank()
                || currentApiVersion == null || currentApiVersion.isBlank()) {
            return null;
        }
        int cmp = compareVersions(currentApiVersion, minimumApiVersion);
        return cmp >= 0;
    }

    static int compareVersions(String a, String b) {
        String[] pa = a.trim().split("[.\\-+]");
        String[] pb = b.trim().split("[.\\-+]");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = i < pa.length ? parseLeadingInt(pa[i]) : 0;
            int vb = i < pb.length ? parseLeadingInt(pb[i]) : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        return 0;
    }

    private static int parseLeadingInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            // 预发布段（如 "beta"）按 0 处理，不影响主版本比较
            return 0;
        }
    }

    private static StardewMod broken(String folderName, boolean builtIn, String problem) {
        return new StardewMod(folderName, folderName, "", "", "", builtIn, null, null, problem);
    }

    private static String text(JsonNode root, String primaryKey, String fallbackKey) {
        JsonNode node = root.get(primaryKey);
        if (node == null || node.isNull()) {
            node = root.get(fallbackKey);
        }
        return node == null || node.isNull() ? "" : node.asText("");
    }
}
