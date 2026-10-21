package com.gameplatform.plugin.stardew.extension;

import com.gameplatform.plugin.extension.InstanceDynamicInfo;
import com.gameplatform.plugin.extension.InstanceInfoProvider;
import com.gameplatform.plugin.stardew.channel.GameChannelException;
import com.gameplatform.plugin.stardew.channel.GameStatus;
import com.gameplatform.plugin.stardew.channel.StardewGameClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 向平台供给星露谷实例的动态信息（ADR-0017）。
 *
 * <p><b>返回 null 的三种情况</b>——平台会降级为默认值，且不落库：
 * <ol>
 *   <li>实例不可达；</li>
 *   <li>鉴权失败（密钥问题应由概览页明确告知，不该显示成「0 人」）；</li>
 *   <li><b>世界未加载</b>——这是本插件的关键约束：此时上报 0 会让用户以为
 *       「服务器正常但没人玩」，而实际是「世界根本没起来」（ADR-0007）。</li>
 * </ol>
 *
 * <p>主应用按实例做 15s TTL 缓存并施加整体查询预算，本类不做二次缓存。
 */
@Component
public class StardewInstanceInfoProvider implements InstanceInfoProvider {

    private static final Logger log = LoggerFactory.getLogger(StardewInstanceInfoProvider.class);

    private final StardewGameClient gameClient;

    public StardewInstanceInfoProvider(StardewGameClient gameClient) {
        this.gameClient = gameClient;
    }

    @Override
    public InstanceDynamicInfo getInstanceInfo(long instanceId) {
        try {
            GameStatus status = gameClient.getStatus(instanceId);

            // 世界未加载时不给人数——0 和「未知」是完全不同的信息
            if (status.health() == GameStatus.HealthLevel.DOWN
                    || status.health() == GameStatus.HealthLevel.LOADED_NO_WORLD
                    || status.playerCount() == null) {
                return null;
            }

            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("health", status.health().name());
            extras.put("farmName", status.farmName());
            extras.put("season", status.season());
            extras.put("day", status.day());
            extras.put("year", status.year());
            extras.put("timeOfDay", status.timeOfDay());
            extras.put("tps", status.tps());

            return new InstanceDynamicInfo(status.playerCount(), status.maxPlayers(), extras);
        } catch (GameChannelException e) {
            // 列表场景下逐个实例报错会淹没日志；降级为 debug，概览页会给出明确错误
            log.debug("实例 {} 动态信息不可用（{}）：{}", instanceId, e.getKind(), e.getMessage());
            return null;
        }
    }
}
