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

    /**
     * 按优先级排列的组件：四个经济组件在前，工单 07 的旧阶段适配器排在**最末位**
     * （只有前面组件都 IDLE 时才会推进旧阶段表；跳过 18/20/28/29 与 24 个军事阶段）。
     */
    private static final EconomyComponent[] COMPONENTS = {
            new MiningComponent(),
            new ProcessingComponent(),
            new PowerComponent(),
            new KilnComponent(),
            new LegacyStageAdapter()
    };

    private EconomyModules() {
    }

    /**
     * 按顺序推进组件：关闭的组件由 {@code enabled()} 返回 false 跳过（等同返回 IDLE），
     * 继续跑其余组件；任一组件排上了计划就结束本轮（一次只推进一件事）。
     *
     * @return 本轮是否有组件推进（排上计划 / 阶段前进 / 正在等自己的计划建完）；
     *         true 时调用方应结束本轮的其余兜底逻辑（与旧阶段表"推进一步即返回"一致）
     */
    public static boolean update(Team team, CoreBuild core) {
        boolean legacy = ModSettings.legacyPipeline();
        for(EconomyComponent component : COMPONENTS){
            // legacy-0.6 是迁移期旧路径对照档：只跑最末位的旧阶段适配器
            // （新经济组件不参与），保持 A/B 对照语义；Contract 阶段整个丢弃。
            if(legacy && !(component instanceof LegacyStageAdapter)){
                continue;
            }
            if(component.enabled() && component.update(team, core)){
                return true;
            }
        }
        return false;
    }
}
