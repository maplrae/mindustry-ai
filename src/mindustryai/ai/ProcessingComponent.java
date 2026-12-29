package mindustryai.ai;

import arc.util.Log;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.ModSettings;
import mindustryai.schedule.BuildState;
import mindustryai.schedule.ComponentPriority;
import mindustryai.schedule.CopperBudget;
import mindustryai.schedule.ProcessingTargets;

/**
 * 加工组件：把矿变成石墨和硅（工单 10：压机 ×2 + 熔炉 ×2）。
 *
 * 工厂按“材料就近”安放：
 * - 石墨压机贴着煤矿线放（1~2 格），煤线只要分一小段就能进料；
 * - 硅熔炉贴着沙线放，沙线分一小段，煤再看附近有没有矿线可分。
 *
 * 建筑离核心至少 3 格（核心周围留通道），产物用传送带送回核心。
 * 没有对应矿线时先不建——宁可等，也不要为了建工厂跨半个基地拉长线。
 *
 * 台数规则（spec:96，判定在纯 Java 的 {@link ProcessingTargets}）：
 * - 压机目标 1→2：第 2 台门槛 = 首台就位 + 熔炉已建 + 核心石墨 ≥20 + 离旧压机 ≥6 格；
 * - 熔炉目标 1→2（收编旧阶段 30–34）：首台就位即补第 2 台；
 * - 目标台数连续 20 轮放不下就停手（不无限重试，也不抢后面组件的预算）。
 *
 * 预算（spec:109/110）：非基础采矿组件的每批新计划必须过 {@link CopperBudget} 的
 * 30 铜底线（CORE_CHAIN 档，铜在涨可 3/4 放宽）：扣掉本批铜耗与 heldCu 后核心仍须 ≥30 铜。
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
    /** 压机预算：75 铜（官方造价）+ 15 供线余量、30 铅（官方造价）。 */
    private static final int PRESS_BUDGET_COPPER = 90;
    private static final int PRESS_BUDGET_LEAD = 30;
    /** 熔炉预算：30 铜（官方造价）+ 15 供线余量、25 铅（官方造价）。 */
    private static final int SMELTER_BUDGET_COPPER = 45;
    private static final int SMELTER_BUDGET_LEAD = 25;
    /** 一条供料/出料支线的粗估铜耗（传送带 1 铜/格 + 路由器 3 铜，按短支线估 8）。 */
    private static final int LINK_ESTIMATE_COPPER = 8;
    /** 缺煤、附近矿线连续这么多轮分不出来时，才允许另开一条煤线。 */
    private static final int COAL_FALLBACK_ROUNDS = 20;
    /**
     * 目标台数连续放不下时的节流：连续 {@link #TARGET_STALL_ROUNDS} 轮放置失败后，
     * 暂停 {@link #TARGET_RETRY_ROUNDS} 轮再重试（不是永久放弃——地图空地/铜库存会变）。
     */
    private static final int TARGET_STALL_ROUNDS = 20;
    private static final int TARGET_RETRY_ROUNDS = 20;
    /** 熔炉煤分线连续失败轮数；换地图/熔炉不存在/接上煤时清零。 */
    private static int smelterCoalStall;
    /** 压机煤分线连续失败轮数；压机不存在或接上煤时清零。 */
    private static int pressCoalStall;
    /** 第 2 台压机连续放不下轮数；建成/换地图清零。 */
    private static int secondPressStall;
    /** 第 2 台熔炉连续放不下轮数；建成/换地图清零。 */
    private static int secondSmelterStall;
    /** 上面四个计数所属队伍；换队时清零（简单防跨队污染）。 */
    private static Team stallTeam;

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
        if(stallTeam != team){
            stallTeam = team;
            secondPressStall = 0;
            secondSmelterStall = 0;
        }

        SimpleBrain.Box coreBox = SimpleBrain.box(core.tile.x, core.tile.y, core.block);
        // QUEUED 只看**自己本轮新排的计划数**（spec:103）："队列非空"可能是别的组件排的，
        // 拿它冒充 QUEUED 会让管线在本组件提前收工，后面的组件永远轮不到。
        int before = team.data().plans.size;

        // 石墨压机：贴着离核心最近的煤矿线放（预算比熔炉低，先开工）。
        int pressCount = SimpleBrain.countStructures(team, Blocks.graphitePress);
        if(pressCount > 0){
            // 每台压机分别确认“石墨出料线 + 煤输入线”（connectStructureBox 内部会先顺流检查出料是否已通核心）。
            for(SimpleBrain.Box pressBox : SimpleBrain.structureBoxes(team, Blocks.graphitePress)){
                // 已接通由 OutputReach 顺流判定；失败由 RetryBackoff 按 30s→60s→120s 退避，
                // 不再用 240 秒硬冷却，也不靠“上次成功时间”猜状态。
                SimpleBrain.connectStructureBox(team, Blocks.graphitePress, pressBox, coreBox);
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

        // 第 2 台压机：spec:96 的数值门槛（首台就位、熔炉已建、核心石墨 ≥20）走 ProcessingTargets，
        // 位置门槛「离旧压机 ≥6 格」在候选循环里用 laneFarFromExistingPress 判。
        boolean buildSecondPress = pressCount >= 1
                && ProcessingTargets.secondPressReady(pressCount,
                SimpleBrain.structureBox(team, Blocks.siliconSmelter) != null,
                SimpleBrain.coreStock(team, Items.graphite))
                && !ProcessingTargets.coolingDown(secondPressStall, TARGET_STALL_ROUNDS, TARGET_RETRY_ROUNDS);
        if(pressCount == 0 || buildSecondPress){
            if(buildSecondPress){
                pressCoalStall = 0;
            }
            if(pressCountBudget(team, PRESS_BUDGET_COPPER, PRESS_BUDGET_LEAD)){
                boolean placed = false;
                for(SimpleBrain.Box lane : SimpleBrain.lanesNearCore(team, Items.coal, coreBox,
                        0, LANE_RANGE, 12)){
                    // 第 2 台压机别和第 1 台挤在同一段煤线上：候选参考点离已有压机太近就跳过，
                    // 否则两台压机上下叠放互相抢同一口煤，双双卡在 coal=1。
                    if(buildSecondPress && !laneFarFromExistingPress(team, lane)){
                        continue;
                    }
                    if(SimpleBrain.placeStructureNear(team, lane, coreBox, Blocks.graphitePress,
                            CORE_GAP, 1, BELT_GAP, true, Items.coal)){
                        placed = true;
                        break;
                    }
                }
                if(team.data().plans.size > before){
                    secondPressStall = 0;
                    return BuildState.QUEUED;
                }
                if(buildSecondPress && !placed){
                    secondPressStall = ProcessingTargets.advanceStall(secondPressStall, TARGET_STALL_ROUNDS,
                            TARGET_RETRY_ROUNDS);
                }
            }
            // 预算不足不记 stall：钱够了自然会试，别把计数耗在等钱的轮次上。
            // 压机一时放不下也继续往下尝试熔炉，别让整个加工组件卡死。
        }

        // 硅熔炉：优先放在“贴着发电机 + 贴着沙线”的位置；发电机旁被占满/离沙线太远时，
        // 贴着沙线放并用电力节点接电。煤是共用料，允许之后从附近煤矿线分线。
        int smelterCount = SimpleBrain.countStructures(team, Blocks.siliconSmelter);
        if(smelterCount == 0){
            smelterCoalStall = 0;
            if(!smelterBudget(team)){
                return BuildState.IDLE;
            }
            if(SimpleBrain.placePoweredStructure(team, Blocks.siliconSmelter, coreBox,
                    CORE_GAP, Items.sand, Items.coal)){
                return BuildState.QUEUED;
            }
            return BuildState.IDLE;
        }

        // 第 2 台硅熔炉（工单 10：收编旧阶段 32，首台就位即补第 2 台）。
        if(ProcessingTargets.secondSmelterReady(smelterCount)
                && !ProcessingTargets.coolingDown(secondSmelterStall, TARGET_STALL_ROUNDS,
                TARGET_RETRY_ROUNDS)){
            if(!smelterBudget(team)){
                // 预算不足不算「放不下」：钱够了自然会试，别把 stall 计数耗在等钱的轮次上。
            }else if(SimpleBrain.placePoweredStructure(team, Blocks.siliconSmelter, coreBox,
                    CORE_GAP, Items.sand, Items.coal)){
                secondSmelterStall = 0;
                return BuildState.QUEUED;
            }else{
                // 预算已过但落位失败：才记一次「放不下」。
                secondSmelterStall = ProcessingTargets.advanceStall(secondSmelterStall,
                        TARGET_STALL_ROUNDS, TARGET_RETRY_ROUNDS);
            }
        }

        // 熔炉硅出料线同样走“顺流已通判定 + 失败退避”，不再用 hasInput(core) 当替身。
        for(SimpleBrain.Box smelterBox : SimpleBrain.structureBoxes(team, Blocks.siliconSmelter)){
            SimpleBrain.connectStructureBox(team, Blocks.siliconSmelter, smelterBox, coreBox);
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

    /** 压机这一批的预算检查（含铜、铅与 30 铜底线）。 */
    private static boolean pressCountBudget(Team team, int copperBudget, int leadBudget) {
        return SimpleBrain.canAfford(team, copperBudget)
                && SimpleBrain.coreStock(team, Items.lead) >= leadBudget
                && budgetAllows(team, copperBudget + LINK_ESTIMATE_COPPER);
    }

    /** 熔炉这一批的预算检查（含铜、铅与 30 铜底线）。 */
    private static boolean smelterBudget(Team team) {
        return SimpleBrain.canAfford(team, SMELTER_BUDGET_COPPER)
                && SimpleBrain.coreStock(team, Items.lead) >= SMELTER_BUDGET_LEAD
                && budgetAllows(team, SMELTER_BUDGET_COPPER + LINK_ESTIMATE_COPPER);
    }

    /**
     * 本批新计划的 30 铜底线检查（spec:109/110，纯 Java {@link CopperBudget}）。
     *
     * 基础加工属 CORE_CHAIN 档：铜在涨时成本可放宽到 3/4；扣掉本批铜耗与
     * heldCu（核心外建筑里积压的铜）后，核心预期剩余必须 ≥30 铜。
     *
     * @param batchCopper 本批铜耗（建筑成本 + 供线粗估）
     */
    private static boolean budgetAllows(Team team, int batchCopper) {
        if(Vars.state.rules.infiniteResources || team.rules().infiniteResources){
            return true;
        }
        int held = 0;
        for(mindustry.gen.Building building : team.data().buildings){
            if(building.items != null && !(building instanceof CoreBuild)){
                held += building.items.get(Items.copper);
            }
        }
        return CopperBudget.check(CopperBudget.Tier.CORE_CHAIN, batchCopper,
                SimpleBrain.coreCopper(team), held, SimpleBrain.copperGrowing(team), false) == null;
    }

    /** 这条煤线参考格离所有已有压机都至少隔 6 格（spec:96「离旧压机 ≥6 格」）。 */
    private static boolean laneFarFromExistingPress(Team team, SimpleBrain.Box lane) {
        for(SimpleBrain.Box p : SimpleBrain.structureBoxes(team, mindustry.content.Blocks.graphitePress)){
            int dx = Math.max(p.x0() - lane.x0(), lane.x0() - p.x1());
            int dy = Math.max(p.y0() - lane.y0(), lane.y0() - p.y1());
            if(!ProcessingTargets.farEnoughFromOldPress(Math.max(dx, dy))){
                return false;
            }
        }
        return true;
    }

}
