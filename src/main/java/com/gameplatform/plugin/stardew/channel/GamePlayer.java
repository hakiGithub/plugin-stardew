package com.gameplatform.plugin.stardew.channel;

/**
 * 在线玩家的领域模型。
 *
 * <p>相比上游 {@code PlayerInfo}（id/name/isOnline/location），这里额外带上
 * {@code slot} 与 {@code joinedAt} 的位置——但两者都可能为 null：
 * 上游 {@code /players} 不返回槽位号，也不返回加入时间（首见时间刻意不上 wire）。
 * 需要时由本插件自行维护（见后续票据），此处如实声明为可空，不伪造。
 */
public record GamePlayer(
        long id,
        String name,
        boolean online,
        String location,
        /** 联机槽位号，上游不提供时为 null。 */
        Integer slot
) {
}
