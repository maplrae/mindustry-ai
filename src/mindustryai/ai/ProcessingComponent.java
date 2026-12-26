package mindustryai.ai;

import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.ModSettings;
import mindustryai.schedule.BuildState;
import mindustryai.schedule.ComponentPriority;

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
    /** 缺煤、附近矿线连续这么多轮分不出来时，才允许另开一条煤线。 */
    private static final int COAL_FALLBACK_ROUNDS = 20;
    /** 压机目标台数（2 台可明显提高石墨产量；第 2 台等第 1 台和熔炉就位后再建，避免抢煤饿死熔炉）。 */
    private static final int PRESS_TARGET = 2;
    /** 熔炉煤分线连续失败轮数；换地图/熔炉不存在/接上煤时清零。 */
    private static int smelterCoalStall;
    /** 压机煤分线连续失败轮数；压机不存在或接上煤时清零。 */
    private static int pressCoalStall;
    /** 每台压机上次排石墨出料线的时间（秒）：防止同一台压机每十几秒重铺一条 20~30 格长带把铜吃光。 */
    private static final java.util.Map<String, Float> pressLinkTimes = new java.util.HashMap<>();

    @Override
    public String name() {
        return "加工";
    }

    @Override
    public ComponentPriority.Kind kind() {
        return ComponentPriority.Kind.PROCESSING;
    }

    @Override
    public boolean enabled() {
        return ModSettings.buildComponentEnabled(mindustryai.schedule.BuildPreset.ComponentId.BASIC_PROCESSING);
    }

    @Override
    public BuildState update(Team team, CoreBuild core) {
        // 工单 08：不再自己判"队列非空就整轮让位"——能不能开新批次由管线的
        // 焦点批次闸门（FocusBatch.mayQueue）统一决定；这里只管自己的前置条件。
        if(!MiningComponent.satisfied(team)){
            return BuildState.IDLE;
        }

        SimpleBrain.Box coreBox = SimpleBrain.box(core.tile.x, core.tile.y, core.block);
        // QUEUED 只看**自己本轮新排的计划数**（spec:103）："队列非空"可能是别的组件排的，
        // 拿它冒充 QUEUED 会让管线在本组件提前收工、后面的组件永远轮不到。
        int before = team.data().plans.size;

        // 石墨压机：贴着离核心最近的煤矿线放（预算比熔炉低，先开工）。
        int pressCount = SimpleBrain.countStructures(team, Blocks.graphitePress);
        if(pressCount > 0){
            // 每台压机分别确认“石墨出料线 + 煤输入线”（connectStructureBox 内部会先顺流检查出料是否已通核心）。
            for(SimpleBrain.Box pressBox : SimpleBrain.structureBoxes(team, Blocks.graphitePress)){
                String key = pressBox.x0() + "," + pressBox.y0();
                float nowSec = arc.util.Time.time / 60f;
                Float last = pressLinkTimes.get(key);
                if(last != null && nowSec - last < 240f){
                    continue;
                }
                if(SimpleBrain.connectStructureBox(team, Blocks.graphitePress, pressBox, coreBox)){
                    pressLinkTimes.put(key, nowSec);
                }
                if(team.data().plans.size > before){
                    return BuildState.QUEUED;
                }
            }
            if(SimpleBrain.feedStructureNearby(team, Blocks.graphitePress, Items.coal)){
                pressCoalStall = 0;
            }else if(++pressCoalStall >= COAL_FALLBACK_ROUNDS){
                pressCoalStall = 0;
                SimpleBrain.feedStructure(team, Blocks.graphitePress, Items.coal);
            }
            if(team.data().plans.size > before){
                return BuildState.QUEUED;
            }
        }

        // 第 2 台压机：等第 1 台压机出料和煤都接好、熔炉也已建好后，铜铅宽裕时再建，
        // 避免两台压机同时抢一条煤线、把压机/熔炉一起饿成半饥饿。
        // 第 2 台压机：等第 1 台压机出料和煤都接好、熔炉也已建好后，核心石墨 ≥ 20 时再建
        // （实测比“铜≥110 就提前建”石墨多：提前建会跟熔炉/沙线抢铜和煤支线，600s 石墨 40 vs 47）。
        boolean buildSecondPress = pressCount > 0 && pressCount < PRESS_TARGET
                && SimpleBrain.structureBox(team, Blocks.siliconSmelter) != null
                && SimpleBrain.coreStock(team, Items.graphite) >= 20;
        if(pressCount == 0 || buildSecondPress){
            if(!buildSecondPress){
                pressCoalStall = 0;
            }
            if(SimpleBrain.canAfford(team, PRESS_BUDGET_COPPER)
                    && SimpleBrain.coreStock(team, Items.lead) >= PRESS_BUDGET_LEAD){
                for(SimpleBrain.Box lane : SimpleBrain.lanesNearCore(team, Items.coal, coreBox,
                        0, LANE_RANGE, 12)){
                    // 第 2 台压机别和第 1 台挤在同一段煤线上：候选参考点离已有压机太近就跳过，
                    // 否则两台压机上下叠放互相抢同一口煤，双双卡在 coal=1。
                    if(buildSecondPress && !laneFarFromExistingPress(team, lane)){
                        continue;
                    }
                    if(SimpleBrain.placeStructureNear(team, lane, coreBox, Blocks.graphitePress,
                            CORE_GAP, 1, BELT_GAP, true, Items.coal)){
                        return BuildState.QUEUED;
                    }
                }
            }
            // 压机一时放不下也继续往下尝试熔炉，别让整个加工组件卡死。
        }

        // 硅熔炉：优先放在“贴着发电机 + 贴着沙线”的位置；发电机旁被占满/离沙线太远时，
        // 贴着沙线放并用电力节点接电。煤是共用料，允许之后从附近煤矿线分线。
        if(SimpleBrain.structureBox(team, Blocks.siliconSmelter) == null){
            smelterCoalStall = 0;
            if(!SimpleBrain.canAfford(team, SMELTER_BUDGET_COPPER)
                    || SimpleBrain.coreStock(team, Items.lead) < SMELTER_BUDGET_LEAD){
                return BuildState.IDLE;
            }
            if(SimpleBrain.placePoweredStructure(team, Blocks.siliconSmelter, coreBox,
                    CORE_GAP, Items.sand, Items.coal)){
                return BuildState.QUEUED;
            }
            return BuildState.IDLE;
        }
        if(!SimpleBrain.hasInput(team, coreBox, Items.silicon)){
            SimpleBrain.connectStructures(team, Blocks.siliconSmelter, coreBox);
            if(team.data().plans.size > before){
                return BuildState.QUEUED;
            }
        }
        // 沙线是熔炉专属：分不到就开新线；煤是共用料，优先从附近矿线分。
        SimpleBrain.feedStructure(team, Blocks.siliconSmelter, Items.sand);
        if(team.data().plans.size > before){
            return BuildState.QUEUED;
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
        if(team.data().plans.size > before){
            return BuildState.QUEUED;
        }
        return BuildState.IDLE;
    }

    /** 这条煤线参考格离所有已建好的压机都至少隔 6 格（保证第 2 台压机去另一段煤线安家）。 */
    private static boolean laneFarFromExistingPress(Team team, SimpleBrain.Box lane) {
        for(SimpleBrain.Box p : SimpleBrain.structureBoxes(team, mindustry.content.Blocks.graphitePress)){
            int dx = Math.max(p.x0() - lane.x0(), lane.x0() - p.x1());
            int dy = Math.max(p.y0() - lane.y0(), lane.y0() - p.y1());
            if(Math.max(dx, dy) < 6){
                return false;
            }
        }
        return true;
    }
}
