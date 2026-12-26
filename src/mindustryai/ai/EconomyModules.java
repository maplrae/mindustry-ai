package mindustryai.ai;

import mindustry.game.Team;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.ModSettings;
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

    /** 组件注册项：组件实现 + 对应的运行时开关 id。 */
    public record Entry(EconomyComponent component, BuildPreset.ComponentId id) {
    }

    private static final Entry[] COMPONENTS = {
            new Entry(new MiningComponent(), BuildPreset.ComponentId.BASIC_MINING),
            new Entry(new ProcessingComponent(), BuildPreset.ComponentId.BASIC_PROCESSING),
            new Entry(new PowerComponent(), BuildPreset.ComponentId.POWER),
            new Entry(new KilnComponent(), BuildPreset.ComponentId.ADVANCED_PROCESSING)
    };

    private EconomyModules() {
    }

    /** 按运行时开关顺序推进组件；关闭的组件跳过（返回 IDLE 语义），继续跑其余组件。 */
    public static void update(Team team, CoreBuild core) {
        for(Entry entry : COMPONENTS){
            if(!ModSettings.buildComponentEnabled(entry.id())){
                continue;
            }
            if(entry.component().enabled() && entry.component().update(team, core)){
                return;
            }
        }
    }

    /** 组件开关 id 是否启用（供测试/日志复用）。 */
    public static boolean componentEnabled(BuildPreset.ComponentId id) {
        return ModSettings.buildComponentEnabled(id);
    }

    /** 当前注册的组件（含 id），供日志/测试遍历。 */
    public static Entry[] entries() {
        return COMPONENTS.clone();
    }
}
