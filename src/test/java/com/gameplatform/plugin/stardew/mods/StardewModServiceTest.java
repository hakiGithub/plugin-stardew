package com.gameplatform.plugin.stardew.mods;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 模组管理的行为契约。
 *
 * <p>重点验证两件事：损坏的模组不拖垮列表；内置模组与危险路径被拦截。
 */
class StardewModServiceTest {

    private static final long INSTANCE_ID = 7L;
    // 与生产代码保持一致：模组在 /data/Stardew/Mods（相对 /data）
    private static final String MODS = "Stardew/Mods";

    private FakeInstanceFileService fileService;
    private StardewModService service;

    @BeforeEach
    void setUp() {
        fileService = new FakeInstanceFileService();
        service = new StardewModService(fileService);
        fileService.addDirectory(MODS);
    }

    private void addMod(String folder, String manifestJson) {
        fileService.addDirectory(MODS + "/" + folder);
        if (manifestJson != null) {
            fileService.addFile(MODS + "/" + folder + "/manifest.json", manifestJson);
        }
    }

    @Test
    @DisplayName("列出模组并解析 manifest")
    void listsMods() {
        addMod("Automate", """
                {"Name":"Automate","Author":"Pathoschild","Version":"2.0.1",
                 "Description":"自动放置机器","MinimumApiVersion":"4.0.0"}
                """);

        List<StardewMod> mods = service.listMods(INSTANCE_ID, "4.5.2");

        assertThat(mods).hasSize(1);
        StardewMod mod = mods.get(0);
        assertThat(mod.folderName()).isEqualTo("Automate");
        assertThat(mod.name()).isEqualTo("Automate");
        assertThat(mod.version()).isEqualTo("2.0.1");
        assertThat(mod.author()).isEqualTo("Pathoschild");
        assertThat(mod.compatible()).isTrue();
    }

    @Test
    @DisplayName("manifest 损坏只影响该条目，不中断列表")
    void brokenManifestDoesNotBreakList() {
        addMod("Good", "{\"Name\":\"Good\",\"Version\":\"1.0.0\"}");
        addMod("Broken", "{ this is not json");
        addMod("NoManifest", null);

        List<StardewMod> mods = service.listMods(INSTANCE_ID, "4.5.2");

        assertThat(mods).hasSize(3);
        StardewMod broken = mods.stream().filter(m -> m.folderName().equals("Broken")).findFirst().orElseThrow();
        assertThat(broken.problem()).contains("不是合法 JSON");
        StardewMod missing = mods.stream().filter(m -> m.folderName().equals("NoManifest")).findFirst().orElseThrow();
        assertThat(missing.problem()).contains("缺少 manifest.json");
        // 好的那个不受影响
        assertThat(mods.stream().filter(m -> m.folderName().equals("Good")).findFirst().orElseThrow().problem()).isNull();
    }

    @Test
    @DisplayName("最低 API 版本高于当前版本时标记不兼容")
    void detectsIncompatibleMod() {
        addMod("FutureMod", "{\"Name\":\"FutureMod\",\"Version\":\"1.0\",\"MinimumApiVersion\":\"9.0.0\"}");

        List<StardewMod> mods = service.listMods(INSTANCE_ID, "4.5.2");

        assertThat(mods.get(0).compatible()).isFalse();
    }

    @Test
    @DisplayName("模组目录不存在时返回空列表，不抛异常")
    void missingModsDirectoryReturnsEmpty() {
        FakeInstanceFileService empty = new FakeInstanceFileService();

        assertThat(new StardewModService(empty).listMods(INSTANCE_ID, "4.5.2")).isEmpty();
    }

    @Test
    @DisplayName("隐藏目录（smapi、点开头）不出现在列表里")
    void skipsHiddenEntries() {
        addMod("smapi", "{\"Name\":\"smapi\"}");
        addMod(".hidden", "{\"Name\":\"hidden\"}");
        addMod("Real", "{\"Name\":\"Real\"}");

        List<StardewMod> mods = service.listMods(INSTANCE_ID, "4.5.2");

        assertThat(mods).extracting(StardewMod::folderName).containsExactly("Real");
    }

    @Test
    @DisplayName("内置模组不可删除")
    void builtInIsNotDeletable() {
        addMod("JunimoServer", "{\"Name\":\"JunimoServer\",\"Version\":\"1.4.1\"}");

        StardewMod mod = service.listMods(INSTANCE_ID, "4.5.2").get(0);
        assertThat(mod.builtIn()).isTrue();
        assertThat(mod.deletable()).isFalse();

        assertThatThrownBy(() -> service.deleteMod(INSTANCE_ID, "JunimoServer"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("内置模组不可删除");
    }

    @Test
    @DisplayName("自定义模组可删除")
    void customModIsDeletable() {
        addMod("Automate", "{\"Name\":\"Automate\"}");

        service.deleteMod(INSTANCE_ID, "Automate");

        assertThat(fileService.exists(INSTANCE_ID, MODS + "/Automate")).isFalse();
    }

    @Test
    @DisplayName("删除不存在的模组时报错")
    void deletingMissingModFails() {
        assertThatThrownBy(() -> service.deleteMod(INSTANCE_ID, "Ghost"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不存在");
    }

    @Test
    @DisplayName("路径穿越在删除时被拦截")
    void pathTraversalBlockedOnDelete() {
        for (String bad : new String[]{"../game", "..", "a/b", "a\\b", ".hidden", ""}) {
            assertThatThrownBy(() -> service.deleteMod(INSTANCE_ID, bad))
                    .as("应拒绝：%s", bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    @DisplayName("读取不存在的模组配置返回空串，不抛异常")
    void missingConfigReturnsEmpty() {
        addMod("Automate", "{\"Name\":\"Automate\"}");

        assertThat(service.readModConfig(INSTANCE_ID, "Automate")).isEmpty();
    }

    @Test
    @DisplayName("读写模组配置")
    void readsAndWritesConfig() {
        addMod("Automate", "{\"Name\":\"Automate\"}");
        fileService.addFile(MODS + "/Automate/config.json", "{\"enabled\":true}");

        assertThat(service.readModConfig(INSTANCE_ID, "Automate")).contains("enabled");

        service.writeModConfig(INSTANCE_ID, "Automate", "{\"enabled\":false}");

        assertThat(service.readModConfig(INSTANCE_ID, "Automate")).contains("false");
    }

    @Test
    @DisplayName("拒绝写入非法 JSON 的配置——否则模组启动会崩")
    void rejectsInvalidConfigJson() {
        addMod("Automate", "{\"Name\":\"Automate\"}");
        fileService.addFile(MODS + "/Automate/config.json", "{\"enabled\":true}");

        assertThatThrownBy(() -> service.writeModConfig(INSTANCE_ID, "Automate", "not json"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不是合法 JSON");

        // 原内容未被破坏
        assertThat(service.readModConfig(INSTANCE_ID, "Automate")).contains("true");
    }
}

