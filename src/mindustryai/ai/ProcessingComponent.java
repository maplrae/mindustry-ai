package mindustryai.ai;

import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.ModSettings;

/**
 * 加工组件：把矿变成石墨和硅。
 *
 * 工厂按“材料就近”安放：
 * - 石墨压机贴着煤矿线放（1~2 格），煤线只要分一小段就能进料；
 * - 硅熔炉贴着沙线放，沙线分一小段，煤再看附近有没有矿线可分。
 *
 * 建筑离核心至少 3 格（核心周围留通道），产物用传送带送回核心。
 * 没有对应矿线时先不建——宁可等，也不要为了建工厂跨半个基地拉长线。
 */
public final class ProcessingComponent implements EconomyComponent {

    /** 建筑离核心至少几格。 */
    private static final int CORE_GAP = 3;
    /** 材料线离核心最多几格；再远就不算“就近”。 */
    private static final int LANE_RANGE = 30;
    /** 工厂离矿线最多几格：留出一格空位给支线，也避免工厂贴着主矿线把产物 dump 进去。 */
    private static final int BELT_GAP = 5;
    /** 熔炉要的两种料（沙、煤）两条矿线之间最多隔几格，才算“交汇处”。 */
    private static final int PAIR_GAP = 12;
    /** 压机预算：75 铜 + 30 铅，再加一条出料线；比熔炉先开工。 */
    private static final int PRESS_BUDGET_COPPER = 90;
    private static final int PRESS_BUDGET_LEAD = 30;
    /** 熔炉预算：30 铜 + 25 铅，再加出料线和沙线。 */
    private static final int SMELTER_BUDGET_COPPER = 50;
    private static final int SMELTER_BUDGET_LEAD = 25;
    /** 熔炉缺煤、附近矿线连续这么多轮分不出来时，才允许另开一条煤线。 */
    private static final int COAL_FALLBACK_ROUNDS = 20;
    /** 熔炉煤分线连续失败轮数；换地图/熔炉不存在/接上煤时清零。 */
    private static int smelterCoalStall;

    @Override
    public String name() {
        return "加工";
    }

    @Override
    public boolean enabled() {
        return ModSettings.PROCESSING_ENABLED;
    }

    @Override
    public boolean update(Team team, CoreBuild core) {
        if(!team.data().plans.isEmpty() || !MiningComponent.satisfied(team)){
            return false;
        }

        SimpleBrain.Box coreBox = SimpleBrain.box(core.tile.x, core.tile.y, core.block);

        // 石墨压机：贴着离核心最近的煤矿线放（预算比熔炉低，先开工）。
        if(SimpleBrain.structureBox(team, Blocks.graphitePress) == null){
            // 造价里铅也要查：只够铜时排上计划会因缺铅永远开不了工，占住队列把别的组件一起挡住。
            if(SimpleBrain.canAfford(team, PRESS_BUDGET_COPPER)
                    && SimpleBrain.coreStock(team, Items.lead) >= PRESS_BUDGET_LEAD){
                // 顺着最近的几格煤矿线挨个试：某一格旁边被占满不代表整条线都放不下。
                // avoidTransport=true：工厂四周不贴别的带子/路由器，避免产物被 dump 进矿线。
                for(SimpleBrain.Box lane : SimpleBrain.lanesNearCore(team, Items.coal, coreBox,
                        0, LANE_RANGE, 12)){
                    if(SimpleBrain.placeStructureNear(team, lane, coreBox, Blocks.graphitePress,
                            CORE_GAP, 1, BELT_GAP, true)){
                        return true;
                    }
                }
            }
            // 压机一时放不下也继续往下尝试熔炉，别让整个加工组件卡死。
        }else{
            if(!SimpleBrain.hasInput(team, coreBox, Items.graphite)){
                SimpleBrain.connectStructures(team, Blocks.graphitePress, coreBox);
                if(!team.data().plans.isEmpty()){
                    return true;
                }
                // 出料线一时接不上也先把料接上：压机先攒石墨，出料线下一轮再试。
            }
            // 压机的煤只从附近煤矿线分线：主干已经有煤线，再单开一条纯属重复吃铜。
            SimpleBrain.feedStructureNearby(team, Blocks.graphitePress, Items.coal);
            if(!team.data().plans.isEmpty()){
                return true;
            }
        }

        // 硅熔炉：优先放在“贴着发电机 + 贴着沙线”的位置；发电机旁被占满/离沙线太远时，
        // 贴着沙线放并用电力节点接电。煤是共用料，允许之后从附近煤矿线分线。
        if(SimpleBrain.structureBox(team, Blocks.siliconSmelter) == null){
            smelterCoalStall = 0;
            if(!SimpleBrain.canAfford(team, SMELTER_BUDGET_COPPER)
                    || SimpleBrain.coreStock(team, Items.lead) < SMELTER_BUDGET_LEAD){
                return false;
            }
            if(SimpleBrain.placePoweredStructure(team, Blocks.siliconSmelter, coreBox,
                    CORE_GAP, Items.sand, Items.coal)){
                return true;
            }
            return false;
        }
        if(!SimpleBrain.hasInput(team, coreBox, Items.silicon)){
            SimpleBrain.connectStructures(team, Blocks.siliconSmelter, coreBox);
            if(!team.data().plans.isEmpty()){
                return true;
            }
        }
        // 沙线是熔炉专属：分不到就开新线；煤是共用料，优先从附近矿线分。
        SimpleBrain.feedStructure(team, Blocks.siliconSmelter, Items.sand);
        if(!team.data().plans.isEmpty()){
            return true;
        }
        // 附近煤矿线可能就在 12 格内却走不通（Maze 实测煤带贴着核心，被核心/别的矿线
        // 围住，扫描到 2 格煤带但“没有可行路线”），只分线的话熔炉永远缺煤、硅 0。
        // 连续失败若干轮后允许像沙线一样另开一条煤线。
        if(SimpleBrain.feedStructureNearby(team, Blocks.siliconSmelter, Items.coal)){
            smelterCoalStall = 0;
        }else if(++smelterCoalStall >= COAL_FALLBACK_ROUNDS){
            smelterCoalStall = 0;
            SimpleBrain.feedStructure(team, Blocks.siliconSmelter, Items.coal);
        }
        if(!team.data().plans.isEmpty()){
            return true;
        }
        return false;
    }
}
