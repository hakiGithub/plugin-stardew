package com.gameplatform.plugin.stardew;

import org.pf4j.Plugin;
import org.pf4j.PluginWrapper;

/**
 * plugin-stardew 的 PF4J 生命周期入口。
 *
 * <p>只承担插件加载/卸载的日志与生命周期，业务逻辑一律放在
 * {@link StardewExtension} 与子容器中的 service/controller。
 */
public class StardewPlugin extends Plugin {

    public StardewPlugin(PluginWrapper wrapper) {
        super(wrapper);
    }

    @Override
    public void start() {
        log.info("plugin-stardew 启动");
    }

    @Override
    public void stop() {
        log.info("plugin-stardew 停止");
    }

    @Override
    public void delete() {
        log.info("plugin-stardew 卸载");
    }
}
