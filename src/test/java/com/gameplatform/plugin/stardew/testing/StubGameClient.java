package com.gameplatform.plugin.stardew.testing;

import com.gameplatform.plugin.stardew.channel.GameChannelException;
import com.gameplatform.plugin.stardew.channel.GamePlayer;
import com.gameplatform.plugin.stardew.channel.GameStatus;
import com.gameplatform.plugin.stardew.channel.StardewGameClient;

import java.util.List;

/**
 * 测试用 {@link StardewGameClient} 基类：默认所有方法抛「未实现」。
 *
 * <p>存在的理由：{@code StardewGameClient} 会随着票据推进不断增加方法
 * （踢人、封禁、备份…）。若测试里都用匿名类逐一手写，每次加方法都要改遍所有测试。
 * 继承这个基类后，测试只覆写自己关心的那一个方法。
 */
public abstract class StubGameClient implements StardewGameClient {

    @Override
    public GameStatus getStatus(long instanceId) {
        throw notStubbed("getStatus");
    }

    @Override
    public List<GamePlayer> listPlayers(long instanceId) {
        throw notStubbed("listPlayers");
    }

    @Override
    public void reloadSave(long instanceId) {
        throw notStubbed("reloadSave");
    }

    @Override
    public void saveNow(long instanceId) {
        throw notStubbed("saveNow");
    }

    @Override
    public void broadcast(long instanceId, String message) {
        throw notStubbed("broadcast");
    }

    @Override
    public void triggerEvent(long instanceId, String eventName) {
        throw notStubbed("triggerEvent");
    }

    @Override
    public void kick(long instanceId, String playerName) {
        throw notStubbed("kick");
    }

    @Override
    public void ban(long instanceId, String playerName) {
        throw notStubbed("ban");
    }

    @Override
    public void unban(long instanceId, String playerName) {
        throw notStubbed("unban");
    }

    @Override
    public String createBackup(long instanceId) {
        throw notStubbed("createBackup");
    }

    @Override
    public List<BackupEntry> listBackups(long instanceId) {
        throw notStubbed("listBackups");
    }

    @Override
    public void restoreBackup(long instanceId, String fileName) {
        throw notStubbed("restoreBackup");
    }

    private static GameChannelException notStubbed(String method) {
        throw new UnsupportedOperationException("测试未桩化方法：" + method);
    }
}
