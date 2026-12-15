package mindustryai.ai;

import mindustry.game.Team;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

/**
 * 经济组件：把经济拆成互不依赖的模块，每个模块只管一类建筑。
 *
 * 已有实现：
 * - {@link MiningComponent}：钻机 + 传送带，把矿送回核心；
 * - {@link PowerComponent}：燃烧发电机 + 煤线；
 * - {@link ProcessingComponent}：石墨压机、硅熔炉 + 输入/出料线；
 * - {@link KilnComponent}：玻璃窑炉 + 沙/铅线 + 出料。
 *
 * 每个组件自己判断开关、预算和前置条件；由 {@link EconomyModules} 按顺序调用。
 */
public interface EconomyComponent {

    /** 组件名，日志和调试用。 */
    String name();

    /** 是否启用（各自读 {@code ModSettings} 里的开关）。 */
    boolean enabled();

    /**
     * 推进一步。
     *
     * @return true 表示本轮排上了计划（或正在等自己的计划建完），
     *         后面的组件让路——一次只推进一件事，避免多台建筑同时抢铜。
     */
    boolean update(Team team, CoreBuild core);
}
