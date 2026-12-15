package mindustryai.ai;

import mindustry.game.Team;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

/**
 * 经济组件注册表：数组顺序就是优先级。
 *
 * 挖矿永远最先跑（没有矿什么都做不了）；然后是加工（石墨/硅是后面所有东西的材料）、
 * 发电（服务窑炉）、窑炉。后面的组件都要求挖矿目标已经满足、核心铜够预算才会开工。
 */
public final class EconomyModules {

    private static final EconomyComponent[] COMPONENTS = {
            new MiningComponent(),
            new ProcessingComponent(),
            new PowerComponent(),
            new KilnComponent()
    };

    private EconomyModules() {
    }

    public static void update(Team team, CoreBuild core) {
        for(EconomyComponent component : COMPONENTS){
            if(component.enabled() && component.update(team, core)){
                return;
            }
        }
    }
}
