package mindustryai.ai;

import mindustry.game.Team;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.schedule.BuildState;
import mindustryai.schedule.ComponentPriority;

/**
 * 经济组件：把经济拆成互不依赖的模块，每个模块只管一类建筑。
 *
 * 已有实现：
 * - {@link MiningComponent}：钻机 + 传送带，把矿送回核心（工单 08 接入三态契约）；
 * - {@link ProcessingComponent}：石墨压机、硅熔炉 + 输入/出料线；
 * - {@link PowerComponent}：燃烧发电机 + 煤线；
 * - {@link KilnComponent}：玻璃窑炉 + 沙/铅线 + 出料；
 * - {@link LegacyStageAdapter}：旧阶段表适配器（迁移期临时第 8 项，排最末位，票 24 删除）。
 *
 * 每个组件自己判断开关、预算和前置条件；由 {@link EconomyModules} 按优先级调用，
 * 并用 {@link mindustryai.schedule.FocusBatch} 的焦点批次闸门决定谁可以开新批次
 * （工单 08 废除"plans 非空即整轮 return"的全局硬闸）。
 */
public interface EconomyComponent {

    /** 组件名，日志和调试用。 */
    String name();

    /** 是否启用（各自读 {@code ModSettings} 里的开关）。 */
    boolean enabled();

    /**
     * 组件在管线优先级里的类别（静态序 + 动态提升的输入）。
     * 旧阶段适配器没有类别（返回 null），恒排最末位。
     */
    default ComponentPriority.Kind kind() {
        return null;
    }

    /**
     * 推进一步。
     *
     * @return {@link BuildState#QUEUED} 本轮排上了新计划（或推进了阶段），结束本轮管线遍历；
     *         {@link BuildState#BUSY} 焦点批次仍在施工，不再开新批次并结束本轮遍历；
     *         {@link BuildState#IDLE} 当前无需求/缺前置/买不起/本轮无成果，让位给后续组件。
     */
    BuildState update(Team team, CoreBuild core);
}
