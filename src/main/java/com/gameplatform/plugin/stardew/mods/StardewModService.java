package com.gameplatform.plugin.stardew.mods;

import com.gameplatform.plugin.service.FileAccessService;
import com.gameplatform.plugin.service.InstanceFileService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 模组管理业务。
 *
 * <p>文件操作全部走平台的实例文件服务（docker 型实例自动路由到
 * {@code docker exec} / {@code docker cp}），不自行 shell 调用。
 *
 * <p>模组目录是 {@code /data/Mods}，相对 {@code workingDir=/data} 即 {@code Mods}。
 * 该路径依据上游 {@code start-game.sh} 的 {@code MODS_DEST_DIR}，不是猜测。
 */
@Service
public class StardewModService {

    private static final Logger log = LoggerFactory.getLogger(StardewModService.class);

    /**
     * 相对实例工作目录（{@code /data}）的模组目录。
     *
     * <p><b>实测确认</b>（{@code sdvd/server:1.5.0-preview.140} 的 {@code /startapp.sh}）：
     * {@code GAME_DEST_DIR="/data/game"}，游戏与 SMAPI 装在这里，用户模组是
     * {@code /data/game/Mods}。
     *
     * <p>⚠️ <b>不要改用 {@code Mods}（即 {@code /data/Mods}）</b>——那是启动脚本的暂存区：
     * {@code init_mods()} 每次启动都会 {@code rm -rf /data/Mods/smapi/} 再把
     * {@code $GAME_DEST_DIR/Mods/*} 拷进去，用户直接放进去的东西会凭空消失。
     *
     * <p>⚠️ <b>旧镜像（{@code sdvd/server:latest}，2026-01-07 构建）用的是
     * {@code /data/Stardew/Mods}</b>。那条发布线已停用（见 {@code docs/compatibility.md}），
     * 因此这里固定为新路径；若将来要同时支持两代镜像，需在此处按镜像版本分支。
     */
    public static final String MODS_DIR = "game/Mods";

    /** manifest 文件名。 */
    static final String MANIFEST_FILE = "manifest.json";

    /** SMAPI 自身的目录，不作为用户模组展示。 */
    private static final Set<String> HIDDEN_ENTRIES = Set.of("smapi", ".", "..");

    private final InstanceFileService fileService;

    public StardewModService(InstanceFileService fileService) {
        this.fileService = fileService;
    }

    /**
     * 列出模组。
     *
     * <p>容错：单个模组的 manifest 损坏只影响该条目，不中断整个列表。
     */
    public List<StardewMod> listMods(long instanceId, String currentApiVersion) {
        List<StardewMod> result = new ArrayList<>();

        List<FileAccessService.FileInfo> entries;
        try {
            entries = fileService.listFiles(instanceId, MODS_DIR);
        } catch (RuntimeException e) {
            // 模组目录不存在（首启前）不是错误，返回空列表
            log.debug("无法列出模组目录（实例 {}）：{}", instanceId, e.getMessage());
            return result;
        }

        for (FileAccessService.FileInfo entry : entries) {
            String folderName = entry.getName();
            if (folderName == null || folderName.isBlank()) {
                continue;
            }
            // 跳过 SMAPI 自身目录与隐藏目录（以点开头）：前者不是用户模组，
            // 后者是编辑器/系统残留，展示出来只会让用户困惑
            if (HIDDEN_ENTRIES.contains(folderName.toLowerCase()) || folderName.startsWith(".")) {
                continue;
            }
            if (!entry.isDirectory()) {
                continue;
            }

            String manifestJson = null;
            try {
                manifestJson = fileService.readTextFile(instanceId, MODS_DIR + "/" + folderName + "/" + MANIFEST_FILE);
            } catch (RuntimeException e) {
                log.debug("读取模组 {}/{} 的 manifest 失败：{}", MODS_DIR, folderName, e.getMessage());
            }

            StardewMod mod = ModManifestParser.parse(folderName, manifestJson, isBuiltIn(folderName));
            if (mod.minimumApiVersion() != null && !mod.minimumApiVersion().isBlank()) {
                Boolean compatible = ModManifestParser.isCompatibleWith(mod.minimumApiVersion(), currentApiVersion);
                mod = new StardewMod(mod.folderName(), mod.name(), mod.version(), mod.author(),
                        mod.description(), mod.builtIn(), mod.minimumApiVersion(), compatible, mod.problem());
            }
            result.add(mod);
        }
        return result;
    }

    /**
     * 删除模组。内置模组不可删除。
     *
     * <p>注意：删除只在实例重启后生效——SMAPI 在启动时加载模组。
     */
    public void deleteMod(long instanceId, String folderName) {
        ModNameValidator.requireValidFolderName(folderName);

        if (isBuiltIn(folderName)) {
            throw new IllegalArgumentException("内置模组不可删除：" + folderName);
        }
        String path = MODS_DIR + "/" + folderName;
        if (!fileService.exists(instanceId, path)) {
            throw new IllegalArgumentException("模组不存在：" + folderName);
        }
        fileService.deleteDirectory(instanceId, path, true);
        log.info("已删除实例 {} 的模组 {}（需重启实例生效）", instanceId, folderName);
    }

    /**
     * 读取模组配置（config.json）。
     */
    public String readModConfig(long instanceId, String folderName) {
        ModNameValidator.requireValidFolderName(folderName);
        String path = MODS_DIR + "/" + folderName + "/config.json";
        if (!fileService.exists(instanceId, path)) {
            return "";
        }
        return fileService.readTextFile(instanceId, path);
    }

    /**
     * 写入模组配置。写入前校验是合法 JSON——否则模组启动会崩，且现场看不出原因。
     */
    public void writeModConfig(long instanceId, String folderName, String json) {
        ModNameValidator.requireValidFolderName(folderName);
        if (!isValidJson(json)) {
            throw new IllegalArgumentException("配置内容不是合法 JSON，已拒绝写入");
        }
        fileService.writeTextFile(instanceId, MODS_DIR + "/" + folderName + "/config.json", json);
        log.info("已更新实例 {} 的模组 {} 配置（需重启实例生效）", instanceId, folderName);
    }

    /**
     * 判断是否内置模组。
     *
     * <p>上游镜像自带 SMAPI 与几个核心模组；本插件不维护白名单副本，
     * 而是以「目录是否位于只读的内置区」为准——当前实现按目录名兜底，
     * 待档 2 实测确认内置清单后再收紧。
     */
    boolean isBuiltIn(String folderName) {
        return BUILT_IN_FOLDERS.contains(folderName);
    }

    /**
     * 上游镜像自带的内置模组。清单来自上游 {@code /data/game/Mods} 的初始内容。
     * 这是唯一允许硬编码的名单；如有变化需随兼容矩阵更新。
     */
    private static final Set<String> BUILT_IN_FOLDERS = Set.of(
            "JunimoServer",
            "JunimoServer.Shared"
    );

    private static boolean isValidJson(String json) {
        if (json == null || json.isBlank()) {
            return false;
        }
        try {
            new com.fasterxml.jackson.databind.ObjectMapper().readTree(json);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
