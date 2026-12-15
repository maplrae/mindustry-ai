package mindustryai.ai;

import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.type.Item;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.ModSettings;

/**
 * 加工组件：把矿变成石墨和硅。
 *
 * 只管加工建筑本身和它们的输入线：
 * - 石墨压机：铜/煤 -> 石墨，接一条煤线；
 * - 硅熔炉：沙 + 煤 -> 硅，沙线、煤线各一条。
 *
 * 加工建筑一律贴着核心放，产物直接倒进核心，省掉一条出料线
 * （放置时的 {@code touch} 就是“必须紧贴参考矩形”）。
 *
 * 发电、工厂、炮塔、第二核心都不在这里；挖矿见 {@link MiningComponent}。
 * 默认关闭（{@link ModSettings#PROCESSING_ENABLED}），先把挖矿调稳再打开。
 */
public final class ProcessingComponent {

    /** 某种矿连续这么多轮放不下钻机，就不再等它，开始加工。 */
    private static final int STALL_GATE = 20;

    private ProcessingComponent() {
    }

    /** 一次只推进一件事：排上计划就返回，等现有工程建完再继续。 */
    public static void update(Team team, CoreBuild core) {
        if(!ModSettings.PROCESSING_ENABLED || !team.data().plans.isEmpty()
                || !SimpleBrain.hasOreNearCore(team, Items.coal)
                || !miningSatisfied(team)){
            return;
        }

        SimpleBrain.Box coreBox = SimpleBrain.box(core.tile.x, core.tile.y, core.block);

        // 石墨压机：贴着核心放，煤线接上就能出石墨。
        if(SimpleBrain.structureBox(team, Blocks.graphitePress) == null){
            SimpleBrain.placeStructure(team, coreBox, Blocks.graphitePress, true, 1, 3);
            if(!team.data().plans.isEmpty()){
                return;
            }
        }
        SimpleBrain.mineInputLine(team, Blocks.graphitePress, Items.coal);
        if(!team.data().plans.isEmpty()){
            return;
        }

        // 硅熔炉：沙 + 煤两条输入，同样贴着核心放。
        if(SimpleBrain.structureBox(team, Blocks.siliconSmelter) == null){
            SimpleBrain.placeStructure(team, coreBox, Blocks.siliconSmelter, true, 1, 4);
            if(!team.data().plans.isEmpty()){
                return;
            }
        }
        SimpleBrain.mineInputLine(team, Blocks.siliconSmelter, Items.sand);
        if(!team.data().plans.isEmpty()){
            return;
        }
        SimpleBrain.mineInputLine(team, Blocks.siliconSmelter, Items.coal);
    }

    /**
     * 挖矿组件先做完，加工再开工。
     *
     * 加工建筑要 75 铜 + 30 铅，而且派工是“先建筑、后传送带”：挖矿线还在排队时
     * 插进一台压机，三台工程单位会先去搬压机，矿线停在半路、铜钱花光，
     * 结果连铜钻都建不出来（Maze 实测核心铜一路 0）。
     *
     * 某种矿连续 {@link #STALL_GATE} 轮都放不下钻机（矿点太远、被挡）时算它“补不上”，
     * 不能让一种矿永远挡住加工。
     */
    private static boolean miningSatisfied(Team team) {
        for(Item item : new Item[]{Items.copper, Items.lead, Items.coal, Items.sand}){
            if(!SimpleBrain.hasOreNearCore(team, item)){
                continue;
            }
            if(SimpleBrain.countDrills(team, item, null) >= SimpleBrain.miningNeed(team, item)){
                continue;
            }
            if(SimpleBrain.miningStallRounds(item) > STALL_GATE){
                continue;
            }
            return false;
        }
        return true;
    }
}
