package com.gameplatform.plugin.stardew.schedules;

import com.gameplatform.plugin.schedule.ScheduleDeclaration;
import com.gameplatform.plugin.schedule.ScheduledTaskDeclarationExtension;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 声明式默认计划。
 *
 * <p>这里**刻意不声明任何默认计划**——星露谷的自动备份必须绑定具体实例
 * （payload 里需要 {@code instanceId}），而声明式计划是插件级的静态声明，
 * 无法为「尚未创建的实例」预先声明。
 *
 * <p>因此本插件走<b>编程式</b>路线：用户在某实例上开启自动备份时，
 * 由 {@link AutoBackupScheduleService#configure} 调用 {@code ScheduleService.create}
 * 创建带实例 payload 的计划。
 *
 * <p>保留这个空实现是为了显式表达「我们考虑过声明式，并决定不用」——
 * 避免后人误以为漏了。
 */
@Component
public class StardewScheduleDeclaration implements ScheduledTaskDeclarationExtension {

    @Override
    public List<ScheduleDeclaration> getScheduleDeclarations() {
        return List.of();
    }
}
