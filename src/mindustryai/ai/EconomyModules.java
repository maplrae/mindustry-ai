package mindustryai.ai;

import mindustry.game.Team;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.schedule.BuildPreset;

/**
 * 经济组件注册表：数组顺序就是优先级。
 *
 * 挖矿永远最先跑（没有矿什么都做不了）；然后是加工（石墨/硅是后面所有东西的材料）、
 * 发电（服务窑炉）、窑炉。后面的组件都要求挖矿目标已经满足、核心铜够预算才会开工。
 *
 * 工单 06：每个组件对应一个 {@link BuildPreset.ComponentId}；关闭的组件直接跳过（等同返回 IDLE），
 * 让位给后续组件继续跑。{@code /ai build off} 仍是建造急停（在 SimpleBrain 入口统一拦）。
 */
public final class EconomyModules {

    /** 按优先级排列的经济组件（组件自身的 {@code enabled()} 读运行时开关）。 */
    private static final EconomyComponent[] COMPONENTS = {
            new MiningComponent(),
            new ProcessingComponent(),
            new PowerComponent(),
            new KilnComponent()
    };

    private EconomyModules() {
    }

    /**
     * 按顺序推进组件：关闭的组件由 {@code enabled()} 返回 false 跳过（等同返回 IDLE），
     * 继续跑其余组件；任一组件排上了计划就结束本轮（一次只推进一件事）。
     */
    public static void update(Team team, CoreBuild core) {
        for(EconomyComponent component : COMPONENTS){
            if(component.enabled() && component.update(team, core)){
                return;
            }
        }
    }
}
