package mindustryai.ai;

import arc.math.geom.Geometry;
import arc.math.geom.Point2;
import arc.struct.IntSeq;
import arc.struct.Seq;
import arc.util.Interval;
import arc.util.Log;
import arc.util.Nullable;
import arc.util.Time;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.content.Liquids;
import mindustry.entities.Units;
import mindustry.game.Team;
import mindustry.game.Teams.BlockPlan;
import mindustry.gen.Building;
import mindustry.type.Item;
import mindustry.type.ItemStack;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.ConstructBlock.ConstructBuild;
import mindustry.world.blocks.distribution.ItemBridge;
import mindustry.world.blocks.storage.CoreBlock;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustry.world.blocks.production.Drill.DrillBuild;
import mindustry.world.blocks.units.UnitFactory;
import mindustry.world.blocks.units.UnitFactory.UnitFactoryBuild;
import mindustry.world.meta.BlockFlag;
import mindustry.world.meta.BlockGroup;
import mindustryai.Difficulty;
import mindustryai.ModSettings;
import mindustryai.act.Actuator;
import mindustryai.act.BeltLedger;
import mindustryai.brain.BeltFlow;
import mindustryai.brain.BuildSituation;
import mindustryai.brain.DrillSites;
import mindustryai.brain.GridPathfinder;
import mindustryai.brain.LayoutPlanner;
import mindustryai.brain.LayoutTactics;
import mindustryai.brain.MiningField;
import mindustryai.brain.Reachability;
import mindustryai.freebuild.FreeBuilder;
import mindustryai.log.JsonlLog;
import mindustryai.observe.Observer;
import mindustryai.observe.TeamSnapshot;
import mindustryai.schedule.OutputReach;
import mindustryai.schedule.RetryBackoff;
import mindustryai.schedule.WarnThrottle;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/**
 * 内置规则 AI 的建造顺序。
 *
 * M2：铜矿线 -> 铅矿线 -> 石墨压机 -> 硅熔炉 -> 燃烧发电 -> 电网 -> 地面工厂 -> 散射炮。
 * M3：第二发电机 -> 维修器 -> 电网扩展 -> 分矿 -> 扩建核心 -> 分矿矿线。
 * M3 补丁：空军工厂、T2 重构器、电弧炮。
 * M3 补丁2：第二铜/铅线、第二压机/熔炉、玻璃窑炉、水泵与蒸汽发电、
 *           电池组、前推电网与前线电弧炮群、钛矿线。
 * 0.4.6：双管炮与铜弹药线、第二地面/空军工厂、多钻头与气动钻机、
 *        第二 T2 重构器；并按局势（受袭/敌空军/缺电/缺料）插队补建。
 *
 * 所有动作都经过 Actuator，真实扣材料、真实建造。为了加快建造节奏，
 * 每次推进只隔 20 tick，并且一次可以批量下单多台建筑；施工仍然由真实
 * 工程单位完成（并发工程单位从 1 台提高到 3 台）。
 */
public final class SimpleBrain {

    /** 三个节流器跟随当前队伍切换，所以不是 final。 */
    private static Interval timer = new Interval(2);
    /** 远距离分矿的 BFS 很贵，单独用 60 tick 的节流。 */
    private static Interval heavyTimer = new Interval(2);
    /** 局势采样与反应式建造单独节流，避免每拍都扫敌我建筑。 */
    private static Interval reactionTimer = new Interval(2);
    /** 钻机升级要扫全队建筑，单独用 60 tick 的节流。 */
    private static Interval upgradeTimer = new Interval(2);
    /** 队列空但阶段不推进的连续次数，用来触发物流兜底。 */
    private static int stuckTicks;
    /** 当前经济状态机阶段，供 HUD 与日志显示。 */
    private static Phase phase = Phase.BOOTSTRAP;
    /** 本拍是否因为地图上没有对应矿而卡住；用来快速跳过该阶段。 */
    private static boolean noOreThisRound;
    /** 缺矿警告每阶段只记一次。 */
    private static boolean noOreLogged;
    /** 台账清理节流：20 秒一次，避免传送带台账只增不减。 */
    private static Interval pruneTimer = new Interval(2);
    /** 工单 09：连接/分线失败后的指数退避（30s→60s→120s），失败期间不再每轮重试。 */
    private static RetryBackoff linkBackoff = new RetryBackoff();
    /** 工单 09：同坐标同原因告警限频（任意 30 游戏秒内 ≤4 次），避免刷屏。 */
    private static WarnThrottle routeWarnThrottle = new WarnThrottle();

    /** 游戏 tick（60 tick = 1 游戏秒）。退避/限频必须和 DeadlockRules 用同一把钟（Vars.state.tick）。 */
    private static long gameTick(){
        return Vars.state == null ? 0L : (long)Vars.state.tick;
    }

    /** 当前轮次的可达区域：工程单位走不过去的地方不排工地。 */
    private static boolean[] reachable;
    private static int reachableRound = -1;
    private static @Nullable Team reachableTeam;
    /** 纯挖矿模式：某种矿连续多轮找不到新钻机位置时放弃，避免卡死。 */
    private static int[] miningStalls = new int[256];
    /** 每种矿这一轮停顿只记一次“附近无可达矿”日志，避免刷屏。 */
    private static boolean[] miningStallLogged = new boolean[256];
    /** 核心周围有没有某种矿的缓存：矿不会变，核心不动就不用每轮重扫 30 格。 */
    private static HashMap<Integer, Boolean> oreNearCore = new HashMap<>();
    private static int oreCoreX = Integer.MIN_VALUE, oreCoreY = Integer.MIN_VALUE;

    private static final int SEARCH_RADIUS = 30;
    /**
     * 近处找不到矿时的搜索半径，以及“最后再远一点”的半径。
     *
     * Fork/Maze/Fortress 这类地图上，煤/沙常在核心 30 格以外；只扫 30 格会被判成
     * “地图上没有这种矿”，阶段直接跳过，压机/熔炉建好也没料。
     * 一级一级放宽：30 → 60 → 90，近处有矿时不会多扫。
     */
    private static final int MAX_SEARCH_RADIUS = 60;
    private static final int FAR_SEARCH_RADIUS = 90;
    /**
     * 最后一级搜索半径。
     *
     * Fork/Maze 这些 default 地图的矿是开局随机生成的，偶尔铅/煤会落到 90 格以外；
     * 这时宁可拉一条长线，也不能让压机永远缺铅（整条经济链会断在这里）。
     * 只有前三级一个候选都没有时才会扫这一圈。
     */
    private static final int EXTREME_SEARCH_RADIUS = 130;
    private static final int MAX_PATH = 160;
    private static final int MAX_CHAIN_ATTEMPTS = 256;
    /**
     * 一次建造更新里最多做多少次 A* 布线。
     *
     * 之前没有任何上限：目标接不上时，一次更新会对着同一个矿点跑几百次布线，
     * 每次都是“下钻机 -> 铺带失败 -> 撤回”，日志里出现过单次更新 395 条计划。
     */
    private static final int ROUTE_BUDGET = 48;
    /** 同一个钻机位置失败后隔多少轮再试，避免每 20 tick 重撞同一堵墙。 */
    private static final int CHAIN_RETRY_ROUNDS = 15;
    /** 传送带压住一格其它有价矿的额外代价：绕 4 格以内都比压矿更划算。 */
    private static final int OTHER_ORE_ROUTE_COST = 4;
    /** 能直接并入已有主干的位置加分：一台路由器换掉一整条传送带，约等于 1.5 格矿的收益。 */
    private static final int MERGE_BONUS = 150;
    /** 新钻机最多离已有带子多少格还能直接并进去；再远就不如自己铺一条。 */
    private static final int BELT_JOIN_RADIUS = 12;
    /** 并线时最多铺几格短线。 */
    private static final int BELT_JOIN_MAX = 14;
    /**
     * 同一个并入点附近最多并几台钻机。
     *
     * 理论上一条带子能带 8 台机械钻（`BeltFlow.drillsPerLane`），但侧面进料要求带子接近空；
     * 几台钻机都往同一格倒料会形成热点，带子一满就都不收，钻机全塞成 10/10
     * （Maze 实测 4 台铜钻塞满、带上积 137 个铜）。所以并入点单独限一个小数字。
     */
    private static final int BELT_JOIN_DRILLS = 4;
    /** 从已有主干分线时，最远在多远的主干格上建路由器（熔炉常在核心对面，16 格不够）。 */
    private static final int BELT_BRANCH_RADIUS = 24;
    /** 分线支线最多几格。熔炉放在发电机旁时，沙线/煤线可能在核心另一侧，还要绕开其它带子，放宽到 32 格。 */
    private static final int BELT_BRANCH_MAX = 32;
    /**
     * 已经有这种矿的钻机时，新矿线的回本时间上限（秒）。
     *
     * 回本 =（钻机 12 铜 + 每格 1 铜）÷ 每秒产出。117 格的煤线要 300 多秒才回本，
     * 铜全砸进去、别的组件全停，不如先等近处矿点或复用已有主干。
     * 首条线没有例外限制——没有它这种矿就是 0。
     */
    private static final float MAX_LINE_PAYBACK = 240f;
    /** 桥带只跨近处障碍；源和目标太远时用普通传送带绕，不许拿桥链横穿基地。 */
    private static final float BRIDGE_MAX_SPAN = 16f;
    private static final int PLAN_LIMIT = 64;
    private static final int MAX_STAGE_ATTEMPTS = 300;
    /** 一次推进最多批量下单几台建筑。 */
    private static final int BATCH = 4;

    /** 同时施工的工程单位数量；建造速度主要靠这个提高。 */
    private static final int BUILDER_TARGET = 3;

    private static final int GENERATOR_TARGET = 2;
    /** T2/空军/电弧炮需要更多电力，燃烧发电机扩到 6 台。 */
    private static final int POWER_EXPANSION_TARGET = 6;
    private static final int ARC_TARGET = 6;
    private static final int MENDER_TARGET = 2;
    private static final int POWER_NODE_TARGET = 3;
    private static final int BATTERY_TARGET = 3;
    /** 前期防守用的双管炮数量。 */
    private static final int DUO_TARGET = 4;
    /** 第二座地面/空军工厂、第二台 T2 重构器。 */
    private static final int FACTORY_TARGET = 2;
    private static final int RECONSTRUCTOR_TARGET = 2;
    /** 局势反应从散射炮阶段之后才启用，避免干扰前期的固定顺序。 */
    private static final int REACTIVE_STAGE = 13;
    /** 局势补电最多补到这么多台燃烧发电机，防止缺电时无限扩张。 */
    private static final int POWER_CAP = 12;
    /** 局势补产线的钻头总数上限，防止长时间缺料时把矿区铺满。 */
    private static final int DRILL_CAP = 16;
    /** 局势补产线时熔炉/压机的上限，避免长期缺料时无限加机器。 */
    private static final int ECONOMY_SMELTER_CAP = 4;
    private static final int ECONOMY_PRESS_CAP = 4;
    /** 前推电网最多推进到离核心多少格。 */
    private static final float FRONT_DISTANCE = 12f;
    /** 煤线一次铺 2 台钻头，压机/熔炉才不会断料。 */
    private static final int COAL_LINE_DRILLS = 2;
    /** 硅熔炉要 2 沙/次，沙线一次铺 3 台钻头。 */
    private static final int SAND_LINE_DRILLS = 3;
    /** 纯挖矿模式的钻机目标：铜/铅 4 台，煤/沙 3 台（煤基准见 baseDrills）。 */
    private static final int MINING_COPPER_TARGET = 4;
    private static final int MINING_LEAD_TARGET = 4;
    private static final int MINING_COAL_TARGET = 3;
    private static final int MINING_SAND_TARGET = 3;
    /** 建压机之前至少要几台铅钻：压机 30 铅、熔炉 25 铅，2 台约 37 秒能凑够。 */
    private static final int MINING_GATE_LEAD = 2;
    /** 收益视角的库存目标与补齐时间：缺多少、多久补齐，决定要几台钻机。 */
    private static final int COPPER_STOCK = 150;
    private static final int LEAD_STOCK = 80;
    private static final int COAL_STOCK = 80;
    private static final int SAND_STOCK = 80;
    private static final float REFILL_SECONDS = 120f;
    /** 单种矿最多几台钻机，避免库存长期不足时把矿区铺满。 */
    private static final int MAX_DRILLS_PER_ORE = 6;
    /** 路由器枢纽建成后，再补几台钻头一起喂它。 */
    private static final int HUB_EXTRA_DRILLS = 2;
    /** 核心石墨存到这个数才把机械钻机升级成气动钻机，避免抢占前期建设材料。 */
    private static final int UPGRADE_GRAPHITE_RESERVE = 100;
    /** 每轮最多升级几台，避免一次把石墨花光。 */
    private static final int UPGRADE_BATCH = 2;
    /** 太阳能板目标数量。单块 0.12 电力，主要用来补电网待机损耗。 */
    private static final int SOLAR_TARGET = 8;
    /** Lancer 目标数量。2x2、6 电力、无弹药，后期对地远程炮塔。 */
    private static final int LANCER_TARGET = 2;
    /** 前线防御墙目标数量，中段留门给己方地面单位出入。 */
    private static final int WALL_TARGET = 10;

    /** 阶段名表与组件归属的单一事实来源在 StageGates（纯 Java，可离线测试）。 */
    private static final String[] STAGE_NAMES = mindustryai.schedule.StageGates.NAMES;

    // 静态工作区：update() 时由当前队伍的状态换入，所有建造逻辑仍然只写这些字段。
    private static int stage;
    private static int stageAttempts;
    /** 队伍历史上同时拥有的核心峰值，用于判断核心是否被拆掉。 */
    private static int peakCores;
    /** 核心区扫描结果缓存：核心区由地图决定，一局只需要扫一次。 */
    private static int[] coreZones;
    private static int coreZoneX = Integer.MIN_VALUE, coreZoneY = Integer.MIN_VALUE;
    /** 最近水面缓存：抽水泵需要真实水面，重复扫描很贵。 */
    private static int waterPacked = -1;
    private static int waterCoreX = Integer.MIN_VALUE, waterCoreY = Integer.MIN_VALUE;
    private static boolean waterScanned;
    /** 钛矿扫描缓存。 */
    private static boolean titaniumFound;
    private static int titaniumCoreX = Integer.MIN_VALUE, titaniumCoreY = Integer.MIN_VALUE;
    /** 最近一次局势判断结果，给 HUD 显示。 */
    private static BuildSituation.Need situation = BuildSituation.Need.NONE;
    /** 建造更新轮次，用来给失败位置设置“隔几轮再试”。 */
    private static int attemptRound;
    /** 本轮还剩多少次布线额度。 */
    private static int routeBudget;
    /** 工单 08：当前队伍的焦点批次（由 TeamState 换入换出）。 */
    private static mindustryai.schedule.FocusBatch focusBatch =
            new mindustryai.schedule.FocusBatch();
    /** 钻机位置 -> 可以重试的轮次；短时间内在同一处反复失败不再重撞。 */
    private static HashMap<Long, Integer> chainFailures = new HashMap<>();
    /** 最近一次布局网络决策，给 HUD 显示。 */
    private static @Nullable Team layoutTeam;
    private static @Nullable LayoutTactics.Strategy layoutStrategy;
    private static float layoutConfidence;
    private static boolean layoutNetwork;
    private static long layoutLoggedAt;

    /**
     * 单支队伍的建造进度与扫描缓存。
     *
     * 所有建造逻辑仍然按单队顺序执行，只是每支队伍各有一份状态；
     * update() 进入时把该队状态换进静态工作区，结束时再存回去。
     */
    private static final class TeamState {
        final Interval timer = new Interval(2);
        final Interval heavyTimer = new Interval(2);
        final Interval reactionTimer = new Interval(2);
        final Interval upgradeTimer = new Interval(2);
        final Interval pruneTimer = new Interval(2);
        int stage;
        int stageAttempts;
        int stuckTicks;
        Phase phase = Phase.BOOTSTRAP;
        boolean noOreLogged;
        int peakCores;
        int[] coreZones;
        int coreZoneX = Integer.MIN_VALUE, coreZoneY = Integer.MIN_VALUE;
        int waterPacked = -1;
        int waterCoreX = Integer.MIN_VALUE, waterCoreY = Integer.MIN_VALUE;
        boolean waterScanned;
        boolean titaniumFound;
        int titaniumCoreX = Integer.MIN_VALUE, titaniumCoreY = Integer.MIN_VALUE;
        BuildSituation.Need situation = BuildSituation.Need.NONE;
        int attemptRound;
        int routeBudget;
        /** 工单 09：本队的连接失败退避与告警限频状态（按队隔离，换入换出）。 */
        RetryBackoff linkBackoff = new RetryBackoff();
        WarnThrottle routeWarnThrottle = new WarnThrottle();
        /** 工单 08：每队一个焦点批次（管谁可以开新批次，替代 plans 非空硬闸）。 */
        mindustryai.schedule.FocusBatch focusBatch = new mindustryai.schedule.FocusBatch();
        int[] miningStalls = new int[256];
        boolean[] miningStallLogged = new boolean[256];
        HashMap<Integer, Boolean> oreNearCore = new HashMap<>();
        int oreCoreX = Integer.MIN_VALUE, oreCoreY = Integer.MIN_VALUE;
        HashMap<Long, Integer> chainFailures = new HashMap<>();

        void load() {
            SimpleBrain.timer = timer;
            SimpleBrain.heavyTimer = heavyTimer;
            SimpleBrain.reactionTimer = reactionTimer;
            SimpleBrain.upgradeTimer = upgradeTimer;
            SimpleBrain.pruneTimer = pruneTimer;
            SimpleBrain.stage = stage;
            SimpleBrain.stageAttempts = stageAttempts;
            SimpleBrain.stuckTicks = stuckTicks;
            SimpleBrain.phase = phase;
            SimpleBrain.noOreLogged = noOreLogged;
            SimpleBrain.peakCores = peakCores;
            SimpleBrain.coreZones = coreZones;
            SimpleBrain.coreZoneX = coreZoneX;
            SimpleBrain.coreZoneY = coreZoneY;
            SimpleBrain.waterPacked = waterPacked;
            SimpleBrain.waterCoreX = waterCoreX;
            SimpleBrain.waterCoreY = waterCoreY;
            SimpleBrain.waterScanned = waterScanned;
            SimpleBrain.titaniumFound = titaniumFound;
            SimpleBrain.titaniumCoreX = titaniumCoreX;
            SimpleBrain.titaniumCoreY = titaniumCoreY;
            SimpleBrain.situation = situation;
            SimpleBrain.attemptRound = attemptRound;
            SimpleBrain.routeBudget = routeBudget;
            SimpleBrain.linkBackoff = linkBackoff;
            SimpleBrain.routeWarnThrottle = routeWarnThrottle;
            SimpleBrain.focusBatch = focusBatch;
            SimpleBrain.chainFailures = chainFailures;
            SimpleBrain.miningStalls = miningStalls;
            SimpleBrain.miningStallLogged = miningStallLogged;
            SimpleBrain.oreNearCore = oreNearCore;
            SimpleBrain.oreCoreX = oreCoreX;
            SimpleBrain.oreCoreY = oreCoreY;
        }

        void save() {
            this.stage = SimpleBrain.stage;
            this.stageAttempts = SimpleBrain.stageAttempts;
            this.stuckTicks = SimpleBrain.stuckTicks;
            this.phase = SimpleBrain.phase;
            this.noOreLogged = SimpleBrain.noOreLogged;
            this.peakCores = SimpleBrain.peakCores;
            this.coreZones = SimpleBrain.coreZones;
            this.coreZoneX = SimpleBrain.coreZoneX;
            this.coreZoneY = SimpleBrain.coreZoneY;
            this.waterPacked = SimpleBrain.waterPacked;
            this.waterCoreX = SimpleBrain.waterCoreX;
            this.waterCoreY = SimpleBrain.waterCoreY;
            this.waterScanned = SimpleBrain.waterScanned;
            this.titaniumFound = SimpleBrain.titaniumFound;
            this.titaniumCoreX = SimpleBrain.titaniumCoreX;
            this.titaniumCoreY = SimpleBrain.titaniumCoreY;
            this.situation = SimpleBrain.situation;
            this.attemptRound = SimpleBrain.attemptRound;
            this.routeBudget = SimpleBrain.routeBudget;
            this.linkBackoff = SimpleBrain.linkBackoff;
            this.routeWarnThrottle = SimpleBrain.routeWarnThrottle;
            this.focusBatch = SimpleBrain.focusBatch;
            this.chainFailures = SimpleBrain.chainFailures;
            this.miningStalls = SimpleBrain.miningStalls;
            this.miningStallLogged = SimpleBrain.miningStallLogged;
            this.oreNearCore = SimpleBrain.oreNearCore;
            this.oreCoreX = SimpleBrain.oreCoreX;
            this.oreCoreY = SimpleBrain.oreCoreY;
        }
    }

    /** 每支队伍一份状态；双方托管时要求两队同时推进各自的建造顺序。 */
    private static final HashMap<Team, TeamState> states = new HashMap<>();

    private SimpleBrain() {
    }

    private static TeamState state(Team team) {
        return states.computeIfAbsent(team, key -> new TeamState());
    }

    public static void reset() {
        states.clear();
        copperSamples.clear();
        BeltLedger.resetAll();
        new TeamState().load();
    }

    /** 只清掉一支队伍的状态，其它队伍继续推进。 */
    public static void reset(Team team) {
        states.remove(team);
        copperSamples.remove(team);
        BeltLedger.reset(team);
    }

    public static String stageName(Team team) {
        TeamState state = states.get(team);
        int index = state == null ? 0 : state.stage;
        return index >= mindustryai.schedule.StageGates.STAGE_COUNT ? "维护" : STAGE_NAMES[index];
    }

    /** 当前经济状态机阶段（启动/经济/工业/军事/扩张/维持）。 */
    public static String phaseName(Team team) {
        TeamState state = states.get(team);
        return (state == null ? Phase.BOOTSTRAP : state.phase).title;
    }

    /** 当前局势判断，供 HUD 显示“AI 现在最想补什么”。 */
    public static String situationName(Team team) {
        TeamState state = states.get(team);
        return (state == null ? BuildSituation.Need.NONE : state.situation).title;
    }

    /** 当前布局策略，供 HUD 显示“这一轮布线是怎么选的”。 */
    public static String layoutName(Team team) {
        if(layoutStrategy == null || layoutTeam != team){
            return LayoutTactics.ready() ? "待规划" : "训练中";
        }
        return layoutStrategy.title + (layoutNetwork
                ? "·网络 " + Math.round(layoutConfidence * 100f) + "%"
                : "·规则");
    }

    public static boolean completed(Team team) {
        TeamState state = states.get(team);
        return state != null && state.stage >= mindustryai.schedule.StageGates.STAGE_COUNT;
    }

    /** 每 20 tick 推进一次建造阶段，允许一次批量下单，不再“建一个停一下”。 */
    public static void update(Team team) {
        TeamState state = state(team);
        state.load();
        try{
            updateActive(team);
        }catch(Throwable error){
            Log.err("[mindustry-ai] @ 建造更新出错", team.name, error);
        }finally{
            state.save();
        }
    }

    private static void updateActive(Team team) {

        // `/ai build off`：完全停掉建造决策，军队和现有建筑照常运行。
        if(!ModSettings.buildEnabled()){
            return;
        }

        if(!timer.get(0, 20f / Difficulty.current().economy)){
            return;
        }

        TeamSnapshot snapshot = Observer.snapshot(team);
        if(snapshot.core == null){
            return;
        }

        // 新一轮：重算布线额度，并推进失败重试计数的轮次。
        attemptRound++;
        routeBudget = ROUTE_BUDGET;
        updateReachability(team, snapshot.core);
        Actuator.tickDispatch(team);

        peakCores = Math.max(peakCores, team.cores().size);

        // 显式状态机：阶段表每推进一格就重新算一次大阶段，切换时记日志。
        Phase nextPhase = Phase.of(stage, mindustryai.schedule.StageGates.STAGE_COUNT);
        if(nextPhase != phase){
            Log.info("[mindustry-ai] @ 经济状态：@ -> @", team.name, phase.title, nextPhase.title);
            JsonlLog.event("phase-change", "team", team.name, "from", phase.title,
                    "to", nextPhase.title, "stage", stage);
            phase = nextPhase;
        }

        // 只接管场上已有工程单位（核心原生 Alpha/Beta 或工厂真实产出的单位）施工，
        // 不再免费生成 Poly；材料消耗和施工时间仍然是真实的。
        Actuator.adoptBuilders(team);
        if(Actuator.countBuilders(team) == 0){
            return;
        }

        if(!ModSettings.economyOnly()){
            ensureFactoryProduction(team);
            // 局势反应：被打、被空袭、缺电、缺料时插队补建，不打断主线阶段。
            ensureReactive(team, snapshot.core);
        }
        // 石墨有余量时，把早期铺的机械钻机原地升级成气动钻机（钻速约 1.5 倍）。
        if(upgradeTimer.get(0, 60f)){
            maybeUpgradeDrills(team, snapshot.core);
        }
        // 每 20 秒清一次传送带台账，长时间游戏也不会只增不减。
        if(pruneTimer.get(0, 1200f)){
            BeltLedger.prune(team);
        }
        // 清掉已经建不成的计划：旧计划一直留在队列里时，工程单位会反复跳过它，
        // 后来的传送带只能绕着这些“幽灵工地”布线，基地越铺越乱。
        reconcilePlans(team);

        // 压机/熔炉是整条经济链的咽喉：计划被 reconcilePlans 清掉或被拆后，
        // 阶段表已经走过去了、不会再回头补，这里每轮兜底一次。
        if(!ModSettings.economyOnly() && !ModSettings.militaryEnabled()
                && ensureKeyStructures(team, snapshot.core)){
            return;
        }

        // 工单 08：废除"plans 非空即整轮 return"的全局硬闸。
        // 谁可以开新批次由 EconomyModules 的焦点批次闸门决定（FocusBatch.mayQueue）：
        // 没有在途计划 → 任何组件可开批；焦点批次剩 ≤6 或完成度 ≥70% → 放行；
        // 否则只有焦点组件自己能继续补齐、紧急组件可插队。
        // LegacyStageAdapter 排在注册表最末位，只有前面组件都 IDLE 时才推进旧阶段，
        // 并跳过 18/20/28/29、30~34 与 24 个军事阶段——新管线与旧阶段表互不双轨抢料。
        mindustryai.schedule.BuildState pipeline = EconomyModules.update(team, snapshot.core);
        if(pipeline != mindustryai.schedule.BuildState.IDLE || !team.data().plans.isEmpty()){
            stuckTicks = 0;
            return;
        }

        // economy-only：新经济组件管线独占，交由组件自己补料（不跑 maintain / FreeBuilder /
        // unstickLogistics 这些旧阶段兜底，避免绕过组件开关和预算）。
        if(ModSettings.economyOnly()){
            return;
        }

        // 维护期：旧阶段全部跑完（或被适配器跳过）后，交给 maintain + FreeBuilder。
        if(stage >= mindustryai.schedule.StageGates.STAGE_COUNT){
            maintain(team, snapshot.core);
            // 维护期用通用模块库自由补太阳能/维修器，位置随地图变化。
            FreeBuilder.ensure(team, snapshot.core);
            return;
        }

        // 物流兜底：队列空了、组件也没排新计划时，只用核心材料补建造（补矿线），
        // 绝不让核心直接出料——核心物资只能用于建造。
        if(++stuckTicks > 15){
            stuckTicks = 0;
            unstickLogistics(team);
        }
    }

    /**
     * 纯挖矿模式的关键建筑兜底：压机、熔炉。
     *
     * 阶段表只在对应阶段建它们；计划被清理或被敌人拆掉后不会回头补，
     * 经济链就永远断在“没石墨/没硅”。这里每轮检查一次，缺了就重新排队。
     *
     * @return 本轮是否刚排上了一个关键建筑
     */
    private static boolean ensureKeyStructures(Team team, CoreBuild core) {
        if(stage < 2){
            return false;
        }
        Box coreBox = box(core.tile.x, core.tile.y, core.block);
        if(structureBox(team, Blocks.graphitePress) == null){
            return placeStructure(team, coreBox, Blocks.graphitePress, true, 1, 3);
        }
        if(stage >= 4 && structureBox(team, Blocks.siliconSmelter) == null){
            return placeStructure(team, coreBox, Blocks.siliconSmelter, true, 1, 4);
        }
        return false;
    }

    /** 推进到下一阶段；新阶段重新给旧位置一次机会。 */
    private static void nextStage() {
        stage++;
        stageAttempts = 0;
        noOreLogged = false;
        chainFailures.clear();
    }

    // ---------------- 工单 07：LegacyStageAdapter 的包内适配入口 ----------------

    /** 当前旧阶段号（供 LegacyStageAdapter 读取/推进）。 */
    static int legacyStage() {
        return stage;
    }

    /** 工单 08：当前队伍的焦点批次（EconomyModules 用它决定谁可以开新批次）。 */
    static mindustryai.schedule.FocusBatch focusBatch() {
        return focusBatch;
    }

    /**
     * 工单 08：焦点批次摘要（无头采样/调试用）：{@code owner:remaining/total}；无焦点返回 null。
     */
    public static @Nullable String focusSummary(Team team) {
        mindustryai.schedule.FocusBatch batch = state(team).focusBatch;
        if(!batch.active()){
            return null;
        }
        mindustryai.schedule.ComponentPriority.Kind owner = batch.owner();
        return (owner == null ? "-" : owner.name().toLowerCase())
                + ":" + batch.remaining() + "/" + batch.submittedTotal();
    }

    /**
     * 工单 08：撤回本轮新排的全部计划（整批回滚）。
     *
     * 单批规模超上限时用：建筑和它的供料传送带一起撤，不能只撤建筑——
     * 只撤钻机会留下一串没有产出的传送带（孤带）。
     *
     * @param team        队伍
     * @param plansBefore 本轮开始时的队列长度（该位置之前的计划保留）
     */
    static void rollbackPlansFrom(Team team, int plansBefore) {
        while(team.data().plans.size > plansBefore){
            int last = team.data().plans.size - 1;
            Actuator.remove(team, team.data().plans.get(last));
        }
    }

    /**
     * 工单 08：登记本轮新排的计划到焦点批次（焦点批次靠它算自己的剩余量）。
     *
     * @param focus       当前焦点批次
     * @param plansBefore 本轮开始时的队列长度（之前的不算本批次）
     */
    static void noteFocusPlans(Team team, mindustryai.schedule.FocusBatch focus,
                               int plansBefore) {
        if(focus == null || !focus.active()){
            return;
        }
        int index = 0;
        for(BlockPlan plan : team.data().plans){
            if(index++ < plansBefore){
                continue;
            }
            focus.notePlan(packPlan(plan.x, plan.y));
        }
    }

    /** 计划坐标打包（负坐标安全）。 */
    static long packPlan(int x, int y) {
        return ((long)x << 32) ^ (y & 0xffffffffL);
    }

    /** 这个坐标上还有没有在途计划（焦点批次算自己的剩余量用）。 */
    static boolean planStillQueued(Team team, long packed) {
        int x = (int)(packed >> 32);
        int y = (int)(packed & 0xffffffffL);
        for(BlockPlan plan : team.data().plans){
            if(plan.x == x && plan.y == y){
                return true;
            }
        }
        return false;
    }

    /**
     * 本轮新排的**建筑**数量（不含传送带）：单批规模上限按建筑数算——
     * 一条 40 格矿线是 1 台钻机 + 40 个传送带计划，按计划数算会把整条线截断。
     */
    static int countNewBuildings(Team team, int plansBefore) {
        int buildings = 0;
        int index = 0;
        for(BlockPlan plan : team.data().plans){
            if(index++ < plansBefore){
                continue;
            }
            if(plan.block == null || plan.block.group == BlockGroup.transportation){
                continue;
            }
            buildings++;
        }
        return buildings;
    }
    /** 直接设置旧阶段号（适配器跳过已迁移/禁用阶段用）。 */
    static void setLegacyStage(int value) {
        stage = Math.max(0, value);
        stageAttempts = 0;
        noOreLogged = false;
        chainFailures.clear();
    }

    /** 执行当前旧阶段（供 LegacyStageAdapter 调用；不含阶段跳过判定）。 */
    static boolean runLegacyStage(Team team, CoreBuild core) {
        return runStage(team, core);
    }

    /** 阶段失败次数（适配器按 MAX_STAGE_ATTEMPTS 跳过）。 */
    static int legacyStageAttempts() {
        return stageAttempts;
    }

    static void bumpLegacyStageAttempts() {
        stageAttempts++;
    }

    static int legacyMaxStageAttempts() {
        return MAX_STAGE_ATTEMPTS;
    }

    /** 旧阶段名（日志/JSONL）。 */
    static String legacyStageName(int value) {
        return STAGE_NAMES[value];
    }

    /** 记录阶段完成（与 runStage 的 nextStage 等价）。 */
    static void advanceLegacyStage() {
        nextStage();
    }

    /** 阶段推进失败时标记 noOre（缺矿跳过）。 */
    static boolean legacyNoOre() {
        return noOreThisRound;
    }

    static void resetLegacyNoOre() {
        noOreThisRound = false;
    }

    /** 重阶段节流：true 表示本轮可以扫（与旧实现同一 60 tick 节拍）。 */
    static boolean legacyHeavyReady() {
        return heavyTimer.get(0, 60f);
    }

    /**
     * 该阶段对应的组件开关是否允许运行（无归属阶段始终允许）。
     * 工单 06：阶段→组件的归属在纯 Java {@link mindustryai.schedule.StageGates} 里（可离线测试）；
     * 关闭对应组件时该阶段跳过（等同返回 IDLE 让位）。
     */
    private static boolean stageAllowedBySwitches(int value) {
        return mindustryai.schedule.StageGates.allowed(value, ModSettings::buildComponentEnabled);
    }

    private static boolean runStage(Team team, CoreBuild core) {
        if(!stageAllowedBySwitches(stage)){
            return true;
        }

        Box coreBox = box(core.tile.x, core.tile.y, core.block);

        return switch(stage){
            case 0 -> mineToBox(team, Items.copper, coreBox);
            case 1 -> mineToBox(team, Items.lead, coreBox);
            case 2 -> ensureStructure(team, coreBox, Blocks.graphitePress, true, 1, 3);
            case 3 -> mineLine(team, Items.coal,
                    structureBox(team, Blocks.graphitePress), COAL_LINE_DRILLS) > 0;
            case 4 -> ensureStructure(team, coreBox, Blocks.siliconSmelter, true, 1, 4);
            case 5 -> mineLine(team, Items.sand,
                    structureBox(team, Blocks.siliconSmelter), SAND_LINE_DRILLS) > 0;
            case 6 -> mineLine(team, Items.coal,
                    structureBox(team, Blocks.siliconSmelter), COAL_LINE_DRILLS) > 0;
            case 7 -> ensureStructure(team, fallback(structureBox(team, Blocks.siliconSmelter), core),
                    Blocks.combustionGenerator, true, 1, 2);
            case 8 -> mineToBox(team, Items.coal, structureBox(team, Blocks.combustionGenerator));
            case 9 -> hasBuilding(team, Blocks.siliconSmelter)
                    && hasBuilding(team, Blocks.combustionGenerator)
                    && ensureStructure(team, fallback(structureBox(team, Blocks.siliconSmelter), core),
                    Blocks.powerNode, false, 2, 4);
            case 10 -> ensureStructure(team, fallback(structureBox(team, Blocks.powerNode), core),
                    Blocks.groundFactory, true, 1, 3);
            // 工厂需要真实物流：铅线 + 从硅熔炉接一条传送带，否则永远不会出兵。
            case 11 -> mineToBox(team, Items.lead, structureBox(team, Blocks.groundFactory));
            case 12 -> connectStructures(team, Blocks.siliconSmelter,
                    structureBox(team, Blocks.groundFactory));
            case 13 -> ensureStructure(team, coreBox, Blocks.scatter, false, 4, 8)
                    && ensureStructureCount(team, Blocks.duo, 2, coreBox, false, 2, 6);
            // 散射炮要铅，双管要铜；两条弹药线一起接。
            case 14 -> mineInputLine(team, Blocks.scatter, Items.lead)
                    && feedTurrets(team, Blocks.duo, Items.copper);
            // M3：电力扩容 -> 电网扩展 -> 维修覆盖 -> 远距离分矿（票 08：远矿由基础采矿
            // 组件在 130 格内统一处理，旧 mineDistant 双轨已删除）-> 第二核心 -> 分矿矿线
            case 15 -> ensureGenerators(team, core, GENERATOR_TARGET);
            case 16 -> ensurePowerNodes(team, core);
            case 17 -> ensureStructureCount(team, Blocks.mender, MENDER_TARGET,
                    fallback(structureBox(team, Blocks.powerNode), core), true, 2, 5);
            case 18 -> true; // 旧远距离分矿阶段：票 08 起由基础采矿组件接管，适配器也跳过它
            case 19 -> ensureSpareCore(team, core);
            case 20 -> mineSpareCore(team, core);
            // M3 补丁：扩电 -> 空军 -> T2 重构 -> 电弧炮
            case 21 -> ensureGenerators(team, core, POWER_EXPANSION_TARGET);
            case 22 -> ensureStructure(team, powerReference(team, core),
                    Blocks.airFactory, false, 2, 6);
            case 23 -> connectStructures(team, Blocks.siliconSmelter,
                    structureBox(team, Blocks.airFactory));
            case 24 -> ensureStructure(team, powerReference(team, core),
                    Blocks.additiveReconstructor, false, 2, 6);
            case 25 -> connectStructures(team, Blocks.siliconSmelter,
                    structureBox(team, Blocks.additiveReconstructor));
            case 26 -> connectStructures(team, Blocks.graphitePress,
                    structureBox(team, Blocks.additiveReconstructor));
            case 27 -> ensureStructuresNearNodes(team, Blocks.arc, 2);
            // M3 补丁2：把硅/铅/铜/石墨做成双线，并补上水、钛和电池。
            case 28 -> mineToBox(team, Items.copper, coreBox);
            case 29 -> mineToBox(team, Items.lead, coreBox);
            case 30 -> ensureStructureCount(team, Blocks.graphitePress, 2, coreBox, false, 2, 6);
            case 31 -> mineInputLine(team, Blocks.graphitePress, Items.coal);
            case 32 -> ensureStructureCount(team, Blocks.siliconSmelter, 2, coreBox, false, 2, 6);
            case 33 -> mineInputLine(team, Blocks.siliconSmelter, Items.sand);
            case 34 -> mineInputLine(team, Blocks.siliconSmelter, Items.coal);
            case 35 -> ensureKiln(team);
            case 36 -> kilnInput(team, core, Items.sand);
            case 37 -> kilnInput(team, core, Items.lead);
            case 38 -> kilnOutput(team, core);
            case 39 -> ensurePump(team, core);
            case 40 -> ensureSteamGenerator(team, core);
            // 蒸汽发电机烧煤 + 水，两条输入都要接。
            case 41 -> mineInputLine(team, Blocks.steamGenerator, Items.coal);
            case 42 -> ensureWaterPipe(team, core);
            case 43 -> ensureStructuresNearNodes(team, Blocks.battery, BATTERY_TARGET);
            case 44 -> ensureFrontPower(team, core);
            case 45 -> ensureFrontArcs(team, core);
            case 46 -> ensureTitaniumLine(team, core);
            // 0.4.6：先造双管炮并接铜弹药，再扩工厂、钻头与 T2。
            case 47 -> ensureStructureCount(team, Blocks.duo, DUO_TARGET, coreBox, false, 2, 6);
            case 48 -> feedTurrets(team, Blocks.duo, Items.copper);
            case 49 -> ensureStructureCount(team, Blocks.groundFactory, FACTORY_TARGET,
                    powerReference(team, core), false, 2, 6);
            case 50 -> feedFactories(team, Blocks.groundFactory, Items.silicon, Items.lead);
            case 51 -> ensureStructureCount(team, Blocks.airFactory, FACTORY_TARGET,
                    powerReference(team, core), false, 2, 6);
            case 52 -> feedFactories(team, Blocks.airFactory, Items.silicon);
            case 53 -> ensureDrillCount(team, Items.copper, minerTarget(MINING_COPPER_TARGET), coreBox)
                    && ensureDrillCount(team, Items.lead, minerTarget(MINING_LEAD_TARGET), coreBox);
            case 54 -> ensureDrillCount(team, Items.coal, minerTarget(MINING_COAL_TARGET), coreBox)
                    && ensureDrillCount(team, Items.sand, minerTarget(MINING_SAND_TARGET), coreBox);
            case 55 -> ensurePneumaticDrill(team, Items.copper, coreBox)
                    && ensurePneumaticDrill(team, Items.lead, coreBox);
            case 56 -> ensureStructureCount(team, Blocks.additiveReconstructor,
                    RECONSTRUCTOR_TARGET, powerReference(team, core), false, 2, 6);
            case 57 -> feedReconstructors(team);
            // 0.4.18：太阳能补电网待机损耗，Lancer 补后期对地火力，最后围一圈前线墙。
            // 先确认电网节点还在，节点被拆光时先补节点，太阳能/Lancer 才有地方接电。
            case 58 -> ensurePowerNodes(team, core)
                    && ensureStructuresNearNodes(team, Blocks.solarPanel, SOLAR_TARGET);
            case 59 -> ensurePowerNodes(team, core)
                    && ensureStructuresNearNodes(team, Blocks.lancer, LANCER_TARGET);
            case 60 -> ensureFrontWalls(team, core);
            default -> true;
        };
    }

    private static Box fallback(@Nullable Box box, CoreBuild core) {
        return box != null ? box : box(core.tile.x, core.tile.y, core.block);
    }

    /** 新建筑的电力参考点：优先贴着离核心最近的已有电力节点。 */
    private static Box powerReference(Team team, CoreBuild core) {
        Box best = null;
        float bestDistance = Float.MAX_VALUE;

        for(Box candidate : structureBoxes(team, Blocks.powerNode)){
            float dx = centerX(candidate) - core.tile.x;
            float dy = centerY(candidate) - core.tile.y;
            float distance = dx * dx + dy * dy;
            if(distance < bestDistance){
                bestDistance = distance;
                best = candidate;
            }
        }

        return fallback(best, core);
    }

    private static boolean ensureStructure(Team team, Box reference, Block block,
                                           boolean touch, int minRadius, int maxRadius) {
        if(structureBox(team, block) != null){
            return true;
        }
        return placeStructure(team, reference, block, touch, minRadius, maxRadius);
    }

    private static boolean ensureStructureCount(Team team, Block block, int target, Box reference,
                                                boolean touch, int minRadius, int maxRadius) {
        int missing = target - countStructures(team, block);
        if(missing <= 0){
            return true;
        }

        // 一次批量下 3~4 台，不再建一台等一拍。
        placeStructures(team, reference, block, touch, minRadius, maxRadius,
                Math.min(missing, BATCH));
        return countStructures(team, block) >= target;
    }

    static boolean placeStructure(Team team, Box reference, Block block,
                                          boolean touch, int minRadius, int maxRadius) {
        return placeStructures(team, reference, block, touch, minRadius, maxRadius, 1) > 0;
    }

    /**
     * 贴着所有已有的电力节点放建筑。
     * 一个节点的四边很快会被电弧炮、维修器、电池占满，分散到多个节点能避免互相抢位置。
     */
    private static boolean ensureStructuresNearNodes(Team team, Block block, int target) {
        int missing = target - countStructures(team, block);
        if(missing <= 0){
            return true;
        }

        Seq<Box> nodes = structureBoxes(team, Blocks.powerNode);
        if(nodes.isEmpty()){
            return false;
        }

        for(Box node : nodes){
            if(missing <= 0){
                break;
            }
            missing -= placeStructures(team, node, block, true, 1, 3, Math.min(missing, BATCH));
        }

        // 节点四周被电弧炮/维修器占满时，放宽到节点供电范围内继续找位置。
        if(missing > 0){
            for(Box node : nodes){
                if(missing <= 0){
                    break;
                }
                missing -= placeStructures(team, node, block, false, 2, 4, Math.min(missing, BATCH));
            }
        }

        return countStructures(team, block) >= target;
    }

    /** 在参考建筑周围批量下单同一建筑，返回实际加入队列的数量。 */
    static int placeStructures(Team team, Box reference, Block block,
                                       boolean touch, int minRadius, int maxRadius, int maxCount) {
        int rx = centerX(reference);
        int ry = centerY(reference);
        int placed = 0;

        for(int radius = minRadius; radius <= maxRadius && placed < maxCount; radius++){
            for(int dx = -radius; dx <= radius && placed < maxCount; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius){
                        continue;
                    }

                    int x = rx + dx, y = ry + dy;
                    if(!Build.validPlaceIgnoreUnits(block, team, x, y, 0, true, true)){
                        continue;
                    }
                    if(Actuator.overlapsPlanned(team, block, x, y)){
                        continue;
                    }

                    Box candidate = box(x, y, block);
                    if(touch && !touches(candidate, reference)){
                        continue;
                    }
                    // 工程单位走不过去的位置不排工地，避免所有 builder 卡在同一个不可达计划上。
                    if(!reachableNear(candidate)){
                        continue;
                    }
                    // 重构器不要贴着陆军/空军工厂：挡住出兵口会让工厂看起来像被“升级”掉了，
                    // 也会让新单位一出生就被塞进重构器。
                    if(block == Blocks.additiveReconstructor && nearFactory(team, candidate)){
                        continue;
                    }
                    if(Actuator.queue(team, block, x, y, 0)){
                        Log.info("[mindustry-ai] @ 规划 @ (@, @)", team.name, block.name, x, y);
                        placed++;
                        if(placed >= maxCount){
                            break;
                        }
                    }
                }
            }
        }

        return placed;
    }

    /** 候选位置是否紧贴已有的陆军/空军工厂（留出一格间距）。 */
    private static boolean nearFactory(Team team, Box candidate) {
        for(Box factory : structureBoxes(team, Blocks.groundFactory)){
            if(within(candidate, factory, 1)){
                return true;
            }
        }
        for(Box factory : structureBoxes(team, Blocks.airFactory)){
            if(within(candidate, factory, 1)){
                return true;
            }
        }
        return false;
    }

    /** 两个矩形在给定间距内是否相交（margin=1 表示只隔一格也算近）。 */
    private static boolean within(Box a, Box b, int margin) {
        return a.x0 <= b.x1 + margin && a.x1 >= b.x0 - margin
                && a.y0 <= b.y1 + margin && a.y1 >= b.y0 - margin;
    }

    /**
     * 在目标附近找矿，规划一条“钻机 + 传送带 -> 目标建筑”的完整链。
     * 失败时不留下任何计划，下一轮可以安全重试。
     */
    private static boolean mineToBox(Team team, Item item, @Nullable Box target) {
        return mineToBox(team, item, target, Blocks.mechanicalDrill);
    }

    /**
     * 同一目标一次铺多台钻头（煤/沙线专用）。
     * 每台都是独立的“钻机 + 单物品传送带”，材料真实扣除；
     * 任意一台失败就停止，返回成功铺下的台数。
     */
    private static int mineToBoxMultiple(Team team, Item item, @Nullable Box target, int count) {
        return mineToBoxMultiple(team, item, target, count, Blocks.mechanicalDrill);
    }

    private static int mineToBoxMultiple(Team team, Item item, @Nullable Box target,
                                         int count, Block drill) {
        return mineField(team, item, target, drill, count);
    }

    /**
     * 煤/沙线优先上气动钻机（2x2、4 格矿，钻速约为机械的 1.5 倍）；
     * 石墨不够、位置不合适时退回机械钻机，之后再由 {@link #maybeUpgradeDrills} 升级。
     */
    private static int mineLine(Team team, Item item, @Nullable Box target, int count) {
        if(target == null){
            return 0;
        }

        // 地图上根本没有这种矿（或附近没有可达矿）时，别把 300 次重试耗光，直接标记本阶段跳过；
        // 具体原因已在 hasOreNearCore 里按矿种记过一次日志。
        if(!hasOreNearCore(team, item)){
            noOreThisRound = true;
            return 0;
        }

        int placed = mineToBoxMultiple(team, item, target, count, Blocks.pneumaticDrill);
        if(placed < count){
            // 石墨还不够时，至少先把机械钻机铺起来。
            placed += mineToBoxMultiple(team, item, target, count - placed, Blocks.mechanicalDrill);
        }
        return placed;
    }

    /** 核心周围有没有这种矿；只判定“地图上有没有”，所以用最大搜索半径。 */
    static boolean hasOreNearCore(Team team, Item item) {
        CoreBuild core = team.core();
        if(core == null){
            return true;
        }

        int cx = core.tile.x, cy = core.tile.y;
        // 矿脉不会变，只有核心换位置（被拆/扩建）才需要重扫。
        if(cx != oreCoreX || cy != oreCoreY){
            oreCoreX = cx;
            oreCoreY = cy;
            oreNearCore.clear();
        }
        Boolean cached = oreNearCore.get((int)item.id);
        if(cached != null){
            return cached;
        }

        boolean found = false;
        scan:
        for(int radius = 2; radius <= EXTREME_SEARCH_RADIUS; radius++){
            for(int dx = -radius; dx <= radius; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius){
                        continue;
                    }
                    Tile tile = Vars.world.tile(cx + dx, cy + dy);
                    // 墙/灌木/悬崖上的矿格放不下钻机，也不能算“地图上有这种矿”；
                    // 工程单位走不到的矿同样采不了（Maze 上大量矿脉压在墙上）。
                    if(tile != null && tile.drop() == item && !tile.solid()
                            && isReachable(cx + dx, cy + dy)){
                        found = true;
                        break scan;
                    }
                }
            }
        }

        if(!found){
            // 结果写进缓存，所以同一核心位置只会记一次，不会每轮刷屏。
            Log.warn("[mindustry-ai] @ 附近无可达矿：核心 @ 格内没有可达的 @ 矿（可能隔着深水/悬崖或地图没有该矿），跳过相关阶段",
                    team.name, EXTREME_SEARCH_RADIUS, item.name);
            JsonlLog.event("no-reachable-ore", "team", team.name, "item", item.name,
                    "radius", EXTREME_SEARCH_RADIUS, "coreX", cx, "coreY", cy);
            // 工单 04：Canyon 降级检查的预期信号（未开 serverTest 时为空操作）。
            mindustryai.server.DeadlockDetector.noteNoReachableOre(team, item.name);
        }
        oreNearCore.put((int)item.id, found);
        return found;
    }

    /**
     * 把机械钻机原地升级成气动钻机（铜/铅/煤/沙都升级）。
     *
     * 机械钻机与气动钻机同属 drills 组、同为 2x2，游戏允许直接在原位置替换，
     * 所以这里只往 TeamData.plans 里下单，施工仍然由真实工程单位完成。
     * 只有核心石墨攒到 {@link #UPGRADE_GRAPHITE_RESERVE} 才动手，免得抢走
     * 压机/熔炉/工厂的启动材料。
     */
    private static void maybeUpgradeDrills(Team team, CoreBuild core) {
        if(core.items.get(Items.graphite) < UPGRADE_GRAPHITE_RESERVE
                || team.data().plans.size >= PLAN_LIMIT){
            return;
        }

        // 已经排进队列、还没施工完的升级也算配额，避免一轮把石墨全花掉。
        int budget = UPGRADE_BATCH - pendingUpgrades(team);
        if(budget <= 0){
            return;
        }

        int upgraded = 0;
        for(Building building : team.data().buildings){
            if(upgraded >= budget || team.data().plans.size >= PLAN_LIMIT){
                break;
            }
            if(!(building instanceof DrillBuild drill)
                    || building.block != Blocks.mechanicalDrill){
                continue;
            }
            if(Actuator.queue(team, Blocks.pneumaticDrill, building.tile.x, building.tile.y, 0)){
                upgraded++;
                JsonlLog.event("drill-upgrade", "team", team.name, "item", drill.dominantItem.name,
                        "x", building.tile.x, "y", building.tile.y);
            }
        }

        if(upgraded > 0){
            Log.info("[mindustry-ai] @ 钻机升级：@ 台机械钻机 -> 气动钻机", team.name, upgraded);
        }
    }

    /** 队列里已经排着、还没施工完的“机械钻机原地升级”数量。 */
    private static int pendingUpgrades(Team team) {
        int pending = 0;
        for(BlockPlan plan : team.data().plans){
            if(plan.block != Blocks.pneumaticDrill){
                continue;
            }
            Building existing = Vars.world.build(plan.x, plan.y);
            if(existing != null && existing.block == Blocks.mechanicalDrill){
                pending++;
            }
        }
        return pending;
    }

    /**
     * 收益视角的钻机数量：基准台数 + 库存修正。
     *
     * - 基准台数是“维持这条经济链”的最低产能：铜要供给所有建造，所以最高；
     * - 库存离目标越远，就按“缺口 ÷ 期望补齐时间 ÷ 单台产出”多加几台；
     * - 库存远超目标（≥ 两倍）时收掉一台，把铜省给建筑和更缺的矿；
     * - 上限 {@link #MAX_DRILLS_PER_ORE}，避免库存长期不足时把矿区铺满。
     *
     * `/ai miners N` 仍然可以强制覆盖。
     */
    static int miningNeed(Team team, Item item) {
        int override = ModSettings.targetMiners();
        if(override > 0){
            return override;
        }
        CoreBuild core = team.core();
        int stock = core == null ? 0 : core.items.get(item);
        int desired = desiredStock(item);
        int base = baseDrills(item);

        // 库存已经很充足：不再扩张，留基准少一台维持即可。
        // 煤不在这里减：库存高常常只是煤堵在主干上没进工厂（工厂断煤时煤反而攒在核心），
        // 2 台机械钻 0.8/s 喂不饱两台发电机+熔炉+压机，压煤库存必须保住基准 3 台。
        if(stock >= desired * 2 && item != Items.coal){
            return Math.max(1, base - 1);
        }

        int missing = Math.max(0, desired - stock);
        float rate = missing / REFILL_SECONDS;
        int byStock = (int)Math.ceil(rate / BeltFlow.MECH_RATE);
        return Math.min(MAX_DRILLS_PER_ORE, Math.max(base, byStock));
    }

    /** 维持经济链的最低钻机数（铜要供给所有建造）。 */
    private static int baseDrills(Item item) {
        if(item == Items.copper){
            return MINING_COPPER_TARGET;
        }
        if(item == Items.lead){
            return MINING_GATE_LEAD;
        }
        if(item == Items.coal){
            // 煤同时喂燃烧发电机（每台 0.5/s）、熔炉（1.5/s）和压机（1.33/s）：
            // 按需求定为 6 台（铜钻基准保持 4 台不动；窑炉 60 石墨门槛防止吃光石墨）。
            return 6;
        }
        return 2;
    }

    /** 每种矿希望攒到的库存。 */
    private static int desiredStock(Item item) {
        if(item == Items.copper){
            return COPPER_STOCK;
        }
        if(item == Items.lead){
            return LEAD_STOCK;
        }
        if(item == Items.coal){
            return COAL_STOCK;
        }
        if(item == Items.sand){
            return SAND_STOCK;
        }
        return 40;
    }

    /** 这种矿连续多少轮放不下钻机（见 {@link #ensureMining}），给别的组件判断“是不是该放弃”。 */
    static int miningStallRounds(Item item) {
        return miningStalls[item.id];
    }

    /** 补钻机；连续几轮一个位置都排不进去时放弃这种矿，继续后面的矿种。 */
    static boolean ensureMining(Team team, Item item, int target, Box box) {
        int before = countDrills(team, item, null);
        boolean ok = ensureDrillCount(team, item, target, box);
        if(!ok && countDrills(team, item, null) <= before){
            int stall = ++miningStalls[item.id];
            if(stall > 6 && !miningStallLogged[item.id]
                    && team.data().plans.isEmpty()
                    && affordableDrill(team, Blocks.mechanicalDrill)){
                // 队列空、材料也够却连续排不上钻机：才是矿点不可达/矿格不足/线路不通，而不是被在建计划或缺材料卡住。
                miningStallLogged[item.id] = true;
                Log.warn("[mindustry-ai] @ 附近无可达矿：@ 连续 @ 轮放不下钻机（可能隔着深水/悬崖、矿格不足或线路不通），暂时跳过",
                        team.name, item.name, stall);
                JsonlLog.event("mining-stall", "team", team.name, "item", item.name, "rounds", stall);
            }
            return stall > 6;
        }
        miningStalls[item.id] = 0;
        miningStallLogged[item.id] = false;
        return ok;
    }

    /**
     * 核心里的材料够不够开始建这台钻机。
     *
     * 必须按完整造价判断：原版工程单位要等材料齐了才开工。以前只查“每种至少 1 个”，
     * 石墨只有 1~9 时也会排气动钻机（要 10 石墨），计划占住队列又永远开不了工，
     * 后面的压机/熔炉全被挡住（Fork 实测两台气动钻机卡了 150 秒）。
     */
    private static boolean affordableDrill(Team team, Block drill) {
        if(Vars.state.rules.infiniteResources || team.rules().infiniteResources){
            return true;
        }
        CoreBuild core = team.core();
        if(core == null){
            return false;
        }
        for(ItemStack stack : drill.requirements){
            if(!core.items.has(stack.item, stack.amount)){
                return false;
            }
        }
        return true;
    }

    private static boolean mineToBox(Team team, Item item, @Nullable Box target, Block drill) {
        return mineField(team, item, target, drill, 1) > 0;
    }

    /**
     * 矿田思路：一次规划最多 count 台钻机，先把位置选好再逐台接带。
     *
     * 与旧实现的区别：
     * - 旧版每台钻机单独贪心，前一台可能把后一台的出带口堵死；
     * - 新版先收集所有可用位置，按分数选出彼此留出一格间隙的一组钻机，
     *   再依次布线；某台接不上时继续下一台，失败的格子下一轮重试。
     */
    private static int mineField(Team team, Item item, @Nullable Box target, Block drill, int count) {
        if(target == null || count <= 0){
            return 0;
        }
        // 材料不够的钻机别排：气动钻机要石墨，没石墨时会排上一堆永远开不了工的计划，
        // 把队列占死（阶段推进要求队列为空），煤线/沙线反而一直铺不出来。
        if(!affordableDrill(team, drill)){
            return 0;
        }

        int footprint = drill.size * drill.size;
        DrillSites.Mode mode = DrillSites.fromSetting(ModSettings.drillMode());
        int minOre = mode == DrillSites.Mode.EFFICIENCY
                ? DrillSites.minOre(mode, footprint) : footprint;

        // 先在近处找；一台都放不下时再一级一级放宽。
        // Fork/Maze/Fortress 上煤/沙常在 30 格以外，只扫近处会整条经济链断料。
        int placed = mineFieldPass(team, item, target, drill, minOre, mode, count, SEARCH_RADIUS);
        if(placed == 0){
            placed = mineFieldPass(team, item, target, drill, minOre, mode, count, MAX_SEARCH_RADIUS);
        }
        if(placed == 0){
            placed = mineFieldPass(team, item, target, drill, minOre, mode, count, FAR_SEARCH_RADIUS);
        }
        if(placed == 0){
            placed = mineFieldPass(team, item, target, drill, minOre, mode, count,
                    EXTREME_SEARCH_RADIUS);
        }

        // 产量优先：满覆盖放不下时退而求其次，允许只盖住一半矿。
        if(mode == DrillSites.Mode.OUTPUT && placed < count && footprint > 2){
            int relaxed = Math.max(1, footprint / 2);
            int radius = placed == 0 ? EXTREME_SEARCH_RADIUS : MAX_SEARCH_RADIUS;
            placed += mineFieldPass(team, item, target, drill, relaxed, mode, count - placed, radius);
        }
        return placed;
    }

    /** 收集候选、选出一组互不冲突的钻机位置，再逐台接带。 */
    private static int mineFieldPass(Team team, Item item, Box target, Block drill,
                                     int minOre, DrillSites.Mode mode, int count, int radius) {
        if(count <= 0){
            return 0;
        }

        List<MiningField.Site> candidates = collectDrillSites(team, item, target, drill, minOre,
                mode, count, radius);
        // 多选几个候选：排第一的位置布线可能被墙/已有带子挡住（Maze 走廊很窄），
        // 只试一个的话会把其它能接上的矿点全部错过，每轮都撞同一堵墙。
        int want = Math.max(count, 4);
        List<MiningField.Site> selected = MiningField.select(candidates, want, drill.size);

        int placed = 0;
        int attempts = 0;
        for(MiningField.Site site : selected){
            if(placed >= count || attempts++ >= MAX_CHAIN_ATTEMPTS
                    || team.data().plans.size >= PLAN_LIMIT){
                break;
            }

            Box source = box(site.x(), site.y(), drill);

            // 先试直接并到附近已有的同物品带子上：不用路由器，也不用再铺一条长线。
            if(joinBelt(team, item, site.x(), site.y(), drill)){
                placed++;
                continue;
            }

            LayoutPlanner.Result plan = planConveyor(team, item, target, source);
            if(plan == null){
                // 本轮布线额度用完，位置本身没失败，留给下一轮。
                break;
            }
            if(!plan.ok){
                markChainFailed(item, site.x(), site.y());
                continue;
            }
            // 一条线要一次铺到底才有意义：核心铜不够钻机 + 整条线时先不排，
            // 铺到一半没钱就是“核心 0 铜、线不通、铜也回不来”的死锁。
            if(!affordableLine(team, drill, plan.length)){
                continue;
            }
            // 已经有这种矿的钻机（哪怕塞满堵住了）：超长线先不铺（几百秒才回本，
            // 铜不如留给别处）。这里必须数“所有钻机”，否则堵住的钻机被算成 0 台，
            // 就会再拉一条几十格甚至上百格的新线（实测 Fork 拉了一条 98 格沙线）。
            if(countDrillsRaw(team, item, null) > 0
                    && !BeltFlow.worthBuilding(drillRate(drill), 1, plan.length,
                    MAX_LINE_PAYBACK)){
                continue;
            }
            if(queueChain(team, item, site.x(), site.y(), plan, drill)){
                placed++;
            }else{
                markChainFailed(item, site.x(), site.y());
            }
        }
        return placed;
    }

    /**
     * 在目标周围收集所有可用的钻机位置，按“覆盖矿数 − 压住其它矿 − 连接距离”打分。
     * 这里只做地形/建筑校验，不布线；选点交给 {@link MiningField}。
     */
    private static List<MiningField.Site> collectDrillSites(Team team, Item item, Box target,
                                                            Block drill, int minOre,
                                                            DrillSites.Mode mode, int count,
                                                            int searchRadius) {
        int cx = centerX(target);
        int cy = centerY(target);
        int footprint = drill.size * drill.size;

        List<MiningField.Site> candidates = new ArrayList<>();
        HashSet<Long> seen = new HashSet<>();
        int bestScore = DrillSites.INVALID;
        // 目标已经接了这种矿的料线时，优先挑能直接并进主干的位置，省掉一整条传送带。
        boolean allowMerge = hasInput(team, target, item);

        for(int radius = 1; radius <= searchRadius; radius++){
            // 只要一台钻机时：这一圈的上界都不如已找到的位置，更远的圈只会更差，直接收工。
            if(count <= 1 && bestScore != DrillSites.INVALID
                    && DrillSites.upperBound(mode, footprint, radius) + MERGE_BONUS <= bestScore){
                break;
            }

            for(int dx = -radius; dx <= radius; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius){
                        continue;
                    }

                    Tile tile = Vars.world.tile(cx + dx, cy + dy);
                    if(tile == null || tile.drop() != item || tile.solid()){
                        continue;
                    }

                    for(int ox = 0; ox < drill.size; ox++){
                        for(int oy = 0; oy < drill.size; oy++){
                            int px = tile.x - ox, py = tile.y - oy;
                            if(!seen.add(((long)px << 32) ^ (py & 0xffffffffL))){
                                continue;
                            }
                            if(chainFailedRecently(item, px, py)){
                                continue;
                            }
                            if(!Build.validPlaceIgnoreUnits(drill, team, px, py, 0, true, true)){
                                continue;
                            }
                            // 不在已有建筑上“换钻机”：validPlaceIgnoreUnits 允许同组替换，
                            // 会把气动钻机计划排到已有机械钻机头上（绕过升级余量，计划还可能卡死队列）。
                            if(areaOccupied(px, py, drill)){
                                continue;
                            }
                            if(!canQueue(team, drill, px, py, 0)){
                                continue;
                            }
                            // 工程单位到不了的矿点直接跳过，否则会排一堆永远建不成的计划。
                            if(!reachableNear(box(px, py, drill))){
                                continue;
                            }

                            int ore = countOre(px, py, drill, item);
                            if(ore < minOre){
                                continue;
                            }
                            // 钻机只产覆盖最多的那种矿。沙矿旁边压着 3 格废料时，
                            // 这台钻机会产废料——既挖不到沙，还白花 12 铜。
                            if(drillOutput(drill, px, py) != item){
                                continue;
                            }
                            int other = countOtherOre(px, py, drill, item);
                            int distance = Math.abs(px + drill.size / 2 - cx)
                                    + Math.abs(py + drill.size / 2 - cy);
                            int score = DrillSites.score(mode, ore, other, distance, footprint);
                            if(score != DrillSites.INVALID){
                                if(allowMerge && mergeSpot(team, item, px, py, drill) != null){
                                    score += MERGE_BONUS;
                                }
                                candidates.add(new MiningField.Site(px, py, score));
                                bestScore = Math.max(bestScore, score);
                            }
                        }
                    }
                }
            }

            // 候选够挑就收工：放宽到 60 格时整圈整圈扫下来很贵，够 count 台钻机用就行。
            // 至少留 24 个候选，给最多 4 个的距离修正和布线失败留替换余地。
            if(candidates.size() >= Math.max(count * 8, 24)){
                break;
            }
        }

        return candidates;
    }

    /** 钻机占地下方压住了多少格其它有价值的矿（沙是低优先级，不算）。 */
    private static int countOtherOre(int x, int y, Block block, Item item) {
        int count = 0;
        for(int tx = x + block.sizeOffset; tx < x + block.sizeOffset + block.size; tx++){
            for(int ty = y + block.sizeOffset; ty < y + block.sizeOffset + block.size; ty++){
                Tile tile = Vars.world.tile(tx, ty);
                if(tile == null){
                    continue;
                }
                Item drop = tile.drop();
                if(drop != null && drop != item && !drop.lowPriority){
                    count++;
                }
            }
        }
        return count;
    }

    /** 电力扩容：保证地图上有足够多的发电机，并给缺煤的发电机接上煤线。 */
    private static boolean ensureGenerators(Team team, CoreBuild core, int target) {
        Seq<Box> generators = structureBoxes(team, Blocks.combustionGenerator);

        if(generators.size < target){
            Box reference = generators.isEmpty()
                    ? box(core.tile.x, core.tile.y, core.block)
                    : generators.peek();
            placeStructures(team, reference, Blocks.combustionGenerator, true, 1, 4,
                    Math.min(target - generators.size, BATCH));
            return false;
        }

        return feedGenerators(team);
    }

    /** 给所有缺煤的发电机补线；多台相邻时共用一个路由器。 */
    private static boolean feedGenerators(Team team) {
        Seq<Box> need = new Seq<>();
        for(Box generator : structureBoxes(team, Blocks.combustionGenerator)){
            if(!hasInput(team, generator, Items.coal)){
                need.add(generator);
            }
        }
        if(need.isEmpty()){
            return true;
        }

        // 人类摆法：多台发电机围着一个路由器，只给路由器接一条煤线。
        if(feedCluster(team, need, Items.coal)){
            return true;
        }
        return mineLine(team, Items.coal, need.first(), COAL_LINE_DRILLS) > 0;
    }

    /**
     * 用路由器给多台相邻建筑供料，省掉“每台机器各开一口矿”。
     *
     * 只用 1x1 路由器，不用 2x2 分配器：路由器便宜、1 格就能塞进设备缝隙。
     * 一台路由器最多贴 3 台设备，设备更多时分第二个路由器。
     */
    private static boolean feedCluster(Team team, Seq<Box> need, Item item) {
        boolean any = false;
        Seq<Box> remaining = need;

        for(int round = 0; round < 2 && remaining.size >= 2; round++){
            if(!tryHub(team, remaining, item, Blocks.router)){
                break;
            }
            any = true;

            // 重新收集还没接上料的设备，交给下一个路由器。
            Seq<Box> left = new Seq<>();
            for(Box box : remaining){
                if(!hasInput(team, box, item)){
                    left.add(box);
                }
            }
            remaining = left;
        }

        return any;
    }

    private static boolean tryHub(Team team, Seq<Box> need, Item item, Block hub) {
        HubSpot spot = findHubSpot(team, need, hub, item);
        if(spot == null){
            return false;
        }
        if(!Actuator.queue(team, hub, spot.x, spot.y, 0)){
            return false;
        }

        if(!feedFromDrill(team, item, spot.box)){
            // 接不上料就撤掉路由器，避免占着位置却不出货。
            removePlannedAt(team, spot.x, spot.y);
            return false;
        }

        // 煤/沙消耗大：一个路由器只接一条线喂不饱几台机器，再补几条矿线。
        int extra = item == Items.coal ? HUB_EXTRA_DRILLS : item == Items.sand ? HUB_EXTRA_DRILLS : 0;
        int added = 0;
        for(int i = 0; i < extra; i++){
            if(team.data().plans.size >= PLAN_LIMIT || mineLine(team, item, spot.box, 1) == 0){
                break;
            }
            added++;
        }

        Log.info("[mindustry-ai] @ 规划 @ 供料枢纽：@ (@, @)，服务 @ 台，补矿线 @ 条",
                team.name, hub.name, spot.x, spot.y, spot.served, added + 1);
        JsonlLog.event("hub-plan", "team", team.name, "block", hub.name,
                "item", item.name, "x", spot.x, "y", spot.y, "served", spot.served);
        return true;
    }

    private static @Nullable HubSpot findHubSpot(Team team, Seq<Box> need, Block hub, Item item) {
        for(Box box : need){
            for(int x = box.x0 - hub.size; x <= box.x1; x++){
                for(int y = box.y0 - hub.size; y <= box.y1; y++){
                    if(!canPlaceHub(team, hub, x, y, item)){
                        continue;
                    }

                    Box spot = box(x, y, hub);
                    int served = 0;
                    for(Box other : need){
                        if(touches(other, spot)){
                            served++;
                        }
                    }
                    if(served >= 2){
                        return new HubSpot(x, y, spot, served);
                    }
                }
            }
        }
        return null;
    }

    private static boolean canPlaceHub(Team team, Block hub, int x, int y, Item item) {
        return Build.validPlaceIgnoreUnits(hub, team, x, y, 0, true, true)
                && !Actuator.overlapsPlanned(team, hub, x, y)
                // 路由器会把收到的物品倒给所有能接的邻居；
                // 旁边有别的物品的传送带时，那些物品就会被倒进去混带。
                && !pollutingNeighbor(team, x, y, hub, item);
    }

    /**
     * 一个 1x1/2x2 的分发建筑四周，有没有“别的物品”的传送带。
     *
     * 台账里没有记录的带（别人手铺的）也按会污染处理：宁可少一个摆放点，
     * 也不要把铜倒进石墨线里。
     */
    private static boolean pollutingNeighbor(Team team, int x, int y, Block block, Item item) {
        int x0 = x + block.sizeOffset, y0 = y + block.sizeOffset;
        int x1 = x0 + block.size - 1, y1 = y0 + block.size - 1;

        for(int tx = x0 - 1; tx <= x1 + 1; tx++){
            for(int ty = y0 - 1; ty <= y1 + 1; ty++){
                if(tx >= x0 && tx <= x1 && ty >= y0 && ty <= y1){
                    continue;
                }
                Building neighbor = Vars.world.build(tx, ty);
                if(neighbor == null || neighbor.team != team
                        || neighbor.block.group != BlockGroup.transportation){
                    continue;
                }
                // 交叉器没有物品归属，台账也查不到；保守当成“会串味”，不让分发建筑贴着它。
                Item carried = BeltLedger.itemAt(team, tx, ty);
                if(carried != item){
                    return true;
                }
            }
        }
        return false;
    }

    private record HubSpot(int x, int y, Box box, int served) {
    }

    /**
     * 地面工厂造好后会自动选择第一个可生产单位，但这里再兜底一次：
     * 某些建造路径不会触发 created()，currentPlan 为 -1 时工厂不会接收材料。
     */
    private static void ensureFactoryProduction(Team team) {
        if(!ModSettings.factoryEnabled()){
            return;
        }
        for(Building building : team.data().buildings){
            if(building instanceof UnitFactoryBuild factory
                    && factory.currentPlan == -1){
                UnitFactory block = (UnitFactory)factory.block;

                for(int i = 0; i < block.plans.size; i++){
                    if(block.plans.get(i).unit.unlockedNow()){
                        factory.currentPlan = i;
                        Log.info("[mindustry-ai] @ 地面工厂开始生产 @", team.name,
                                block.plans.get(i).unit.name);
                        JsonlLog.event("factory-plan", "team", team.name,
                                "unit", block.plans.get(i).unit.name);
                        break;
                    }
                }
            }
        }
    }

    /**
     * 把生产建筑（如硅熔炉）的产物用传送带接到目标建筑。
     * 与 mineToBox 的区别是不需要钻机，只铺传送带。
     */
    static boolean connectStructures(Team team, Block sourceBlock, @Nullable Box target) {
        if(target == null){
            return false;
        }

        Box source = structureBox(team, sourceBlock);
        if(source == null){
            return false;
        }

        // 工单 09：统一走 connectStructureBox 的"顺流已通判定 + 失败退避"。
        return connectStructureBox(team, sourceBlock, source, target);
    }

    /** 把指定的一台压机（同一 block 可能有第 2 台）的产物用传送带连到 target（核心）。 */
    static boolean connectStructureBox(Team team, Block sourceBlock, Box source, @Nullable Box target) {
        if(source == null || target == null){
            return false;
        }
        long backoffKey = RetryBackoff.pairKey(source.x0, source.y0, target.x0, target.y0);
        // 出料是否已通到核心要用“顺流往下游走”判断：hasInput(source, 产物) 查的是
        // “朝向压机吹的带”，而压机出料带全部朝外走，那条判断永远为 false，会让 AI
        // 每隔冷却时间就重铺一条 20~30 格的新石墨线，白白吃掉一百多铜（Passage 实测）。
        if(outputReachesBox(team, sourceBlock, source, target)){
            linkBackoff.recordSuccess(backoffKey);
            return true;
        }
        boolean linked = connectBoxes(team, outputItem(sourceBlock), source, target, Blocks.conveyor,
                "连接 " + sourceBlock.name + "@" + source.x0 + "," + source.y0 + " -> "
                        + target.x0 + "," + target.y0);
        if(linked){
            linkBackoff.recordSuccess(backoffKey);
            return true;
        }
        return false;
    }

    /**
     * 从 source（工厂）四邻已建成/计划中的非原料传送带出发顺流追踪（经过路由器扩散，
     * 经过交叉器沿进入方向直行，经桥带跳到链接端），能流进 target（核心）即认为出料已接通。
     * 判定逻辑在纯 Java 的 {@link OutputReach}（工单 09，可离线测试）。
     */
    private static boolean outputReachesBox(Team team, Block sourceBlock, Box source, Box target) {
        Item product = outputItem(sourceBlock);
        OutputReach.Grid grid = new OutputReach.Grid(){
            @Override
            public OutputReach.Kind kind(int x, int y){
                // 计划优先：新线穿过已有传送带时，交点会排一个“交叉器”计划；
                // 在它建成前 Vars.world.build 仍是旧传送带，必须按计划当成交叉器看，
                // 否则顺流追踪会沿着旧带子的方向拐走，把刚排好的出料线误判成没通
                // （Maze 实测：硅熔炉 14 格线刚排好就再次报“没有可行路线”）。
                BlockPlan plan = plannedAt(team, x, y);
                if(plan != null && plan.block != null){
                    Block pb = plan.block;
                    if(pb == Blocks.conveyor){
                        return OutputReach.Kind.CONVEYOR;
                    }
                    if(pb == Blocks.router || pb == Blocks.distributor){
                        return OutputReach.Kind.ROUTER;
                    }
                    if(pb == Blocks.junction){
                        return OutputReach.Kind.JUNCTION;
                    }
                    if(pb == Blocks.itemBridge){
                        return OutputReach.Kind.BRIDGE;
                    }
                    // 计划里是非运输建筑：这一格即将变成墙（例如压机/熔炉占位），
                    // 不能退回看旧传送带，否则会把将被覆盖的线误判成仍可通行。
                    return OutputReach.Kind.NONE;
                }
                Block b = transportBlockAt(team, x, y);
                if(b == Blocks.conveyor){
                    return OutputReach.Kind.CONVEYOR;
                }
                if(b == Blocks.router || b == Blocks.distributor){
                    return OutputReach.Kind.ROUTER;
                }
                if(b == Blocks.junction){
                    return OutputReach.Kind.JUNCTION;
                }
                if(b == Blocks.itemBridge){
                    return OutputReach.Kind.BRIDGE;
                }
                return OutputReach.Kind.NONE;
            }

            @Override
            public int rotation(int x, int y){
                // 同样计划优先：计划中的传送带朝向以计划为准，旧传送带只是将被替换。
                BlockPlan plan = plannedAt(team, x, y);
                if(plan != null && plan.block != null){
                    return plan.block == Blocks.conveyor ? plan.rotation : -1;
                }
                Integer rot = builtBeltRotation(team, x, y);
                return rot == null ? -1 : rot;
            }

            @Override
            public boolean bridgeLink(int x, int y, int[] out){
                Building built = Vars.world.build(x, y);
                if(built instanceof ItemBridge.ItemBridgeBuild bridge && bridge.team == team
                        && bridge.link >= 0){
                    int lx = Point2.x(bridge.link), ly = Point2.y(bridge.link);
                    Building other = Vars.world.build(lx, ly);
                    // 游戏 linkValid(checkDouble=true) 要求对端不能再链回本格；
                    // 互链的桥两端的 hadValidLink 都是 false，不会传送物品。
                    boolean reciprocal = other instanceof ItemBridge.ItemBridgeBuild ob
                            && ob.link == built.tile.pos();
                    if(!reciprocal && transportBlockAt(team, lx, ly) == Blocks.itemBridge){
                        out[0] = lx;
                        out[1] = ly;
                        return true;
                    }
                }
                for(BlockPlan plan : team.data().plans){
                    if(plan.block == Blocks.itemBridge && plan.x == x && plan.y == y
                            && plan.config instanceof Point2 rel){
                        int lx = x + rel.x, ly = y + rel.y;
                        if(transportBlockAt(team, lx, ly) == Blocks.itemBridge){
                            out[0] = lx;
                            out[1] = ly;
                            return true;
                        }
                    }
                }
                return false;
            }

            @Override
            public boolean carriesProduct(int x, int y){
                return beltCarries(team, x, y, product);
            }
        };
        return OutputReach.reaches(grid,
                new OutputReach.Rect(source.x0, source.y0, source.x1, source.y1),
                new OutputReach.Rect(target.x0, target.y0, target.x1, target.y1));
    }

    private static @Nullable Block transportBlockAt(Team team, int x, int y) {
        Building b = Vars.world.build(x, y);
        if(b != null){
            return b.team == team && b.block.group == BlockGroup.transportation ? b.block : null;
        }
        BlockPlan p = plannedAt(team, x, y);
        return p != null && p.block != null && p.block.group == BlockGroup.transportation ? p.block : null;
    }

    /** 用指定运输建筑（传送带/导管）连接两个建筑。 */
    private static boolean connectBoxes(Team team, @Nullable Item item, @Nullable Box source,
                                        @Nullable Box target, Block transport, String label) {
        if(source == null || target == null){
            return false;
        }

        if(item != null && transport == Blocks.conveyor){
            long backoffKey = RetryBackoff.pairKey(source.x0, source.y0, target.x0, target.y0);
            long nowTick = gameTick();
            if(!linkBackoff.allowed(backoffKey, nowTick)){
                return false;
            }
            LayoutPlanner.Result plan = planConveyor(team, item, target, source);
            if(plan != null && !plan.ok){
                // 工单 04：布线失败事件（同坐标同原因风暴判定用；未开 serverTest 时为空操作）。
                // 复盘 09（规则 12）：事件照实喂给死锁判定，不能穿过限频闸门——否则
                // ROUTE_STORM 永远看不到风暴（限频器上限 4 次，规则要 >4 才触发）。
                // 滑动窗口限频（任意 30 游戏秒内同坐标同原因 ≤4 次）只挡日志告警。
                mindustryai.server.DeadlockDetector.noteRouteFail(team, label,
                        target.x0(), target.y0(), plan.note);
                if(routeWarnThrottle.allow(target.x0(), target.y0(), plan.note, gameTick())){
                    Log.warn("[mindustry-ai] @ @ 布线失败：@", team.name, label, plan.note);
                }
            }
            if(plan != null && plan.ok && applyConveyorPlan(team, item, plan, label)){
                linkBackoff.recordSuccess(backoffKey);
                Log.info("[mindustry-ai] @ @：@ 格（@ 单物品线）", team.name, label, plan.length,
                        item.name);
                JsonlLog.event("factory-link", "team", team.name, "source", label,
                        "blocks", plan.length, "item", item.name);
                return true;
            }

            // 普通传送带绕不过去时，再用一对传送带桥跨水/跨障碍。
            if(tryBridgeConnection(team, item, source, target, label)){
                linkBackoff.recordSuccess(backoffKey);
                return true;
            }
            // 本轮布线额度用完（plan == null）不算几何失败，不记退避；下一轮额度恢复再试。
            if(plan != null){
                linkBackoff.recordFailure(backoffKey, nowTick);
            }
            return false;
        }

        int[] path = findPath(team, target, source, transport);
        if(path == null){
            return false;
        }

        int[] rotations = rotationsForPath(target, path);
        if(rotations == null){
            return false;
        }

        for(int i = 0; i < path.length; i++){
            int x = GridPathfinder.x(path[i]), y = GridPathfinder.y(path[i]);
            if(!canQueue(team, transport, x, y, rotations[i])){
                return false;
            }
        }

        int before = team.data().plans.size;
        for(int i = 0; i < path.length; i++){
            int x = GridPathfinder.x(path[i]), y = GridPathfinder.y(path[i]);
            if(!Actuator.queue(team, transport, x, y, rotations[i])){
                while(team.data().plans.size > before){
                    team.data().plans.removeLast();
                }
                return false;
            }
        }

        Log.info("[mindustry-ai] @ @：@ 格", team.name, label, path.length);
        JsonlLog.event("factory-link", "team", team.name, "source", label,
                "blocks", path.length);
        return true;
    }

    // ---------------- 传送带桥：跨水 / 跨障碍 ----------------

    /**
     * 普通传送带规划失败后的兜底：在源建筑和目标建筑外侧找一对直线距离 1~4 格的
     * 传送带桥（`Blocks.itemBridge`），两端各接一条普通传送带。
     *
     * 桥带用 BlockPlan 的 config 记录相对位置，施工完成后由 ConstructBlock 调
     * playerPlaced 自动建立链接；这里只规划，不直接改地图。
     */
    private static boolean tryBridgeConnection(Team team, Item item, Box source, Box target,
                                                String label) {
        if(team.data().plans.size >= PLAN_LIMIT - 8){
            return false;
        }

        Seq<int[]> fromCells = perimeterCells(source);
        Seq<int[]> toCells = perimeterCells(target);
        float sourceX = centerX(source), sourceY = centerY(source);
        float targetX = centerX(target), targetY = centerY(target);

        // 桥只跨近处的障碍/水面。源和目标隔得远时，说明普通传送带是绕不过去
        // 或者根本没规划出来，这时候接桥只会沿着基地铺出一条“桥链”，纯浪费。
        if(Math.abs(sourceX - targetX) + Math.abs(sourceY - targetY) > BRIDGE_MAX_SPAN){
            return false;
        }
        int attempts = 0;

        for(int[] from : fromCells){
            if(!bridgePlaceable(team, from[0], from[1])){
                continue;
            }
            for(int[] to : toCells){
                if(from[0] != to[0] && from[1] != to[1]){
                    continue;
                }
                int distance = Math.abs(from[0] - to[0]) + Math.abs(from[1] - to[1]);
                if(distance < 2 || distance > ((ItemBridge)Blocks.itemBridge).range){
                    continue;
                }
                if(!bridgePlaceable(team, to[0], to[1])){
                    continue;
                }
                // 桥端紧挨着另一座桥时会自动接力，几次之后就成了一条横穿基地的桥链，
                // 所以两端附近已经有桥就不再用桥。
                if(bridgeAdjacent(team, from[0], from[1]) || bridgeAdjacent(team, to[0], to[1])){
                    continue;
                }

                // 桥不能架在源/目标建筑背面，否则物品从错误一侧进了桥，桥会拒收。
                float dx = to[0] - from[0], dy = to[1] - from[1];
                if((from[0] - sourceX) * dx + (from[1] - sourceY) * dy < 0){
                    continue;
                }
                if((to[0] - targetX) * -dx + (to[1] - targetY) * -dy < 0){
                    continue;
                }

                // 中间全是可铺传送带的平地时不值得用桥，直接用普通线就好。
                if(!hasBlockedBetween(team, from, to)){
                    continue;
                }
                if(++attempts > 24){
                    return false;
                }

                int before = team.data().plans.size;
                if(!Actuator.queue(team, Blocks.itemBridge, from[0], from[1], 0,
                        new Point2(to[0] - from[0], to[1] - from[1]))){
                    continue;
                }
                if(!Actuator.queue(team, Blocks.itemBridge, to[0], to[1], 0)){
                    rollbackPlans(team, before);
                    continue;
                }

                Box fromBox = box(from[0], from[1], Blocks.itemBridge);
                Box toBox = box(to[0], to[1], Blocks.itemBridge);
                // 桥直接贴着建筑时不需要再接一条传送带，建筑会直接进出货。
                boolean preTouches = touches(source, fromBox);
                boolean postTouches = touches(target, toBox);

                // 需要接带却规划不出来（包括布线额度用尽）时，这一对桥整个放弃：
                // 以前把 null 当成“不需要接带”，会留下一座没接上料的孤桥。
                if(!preTouches){
                    LayoutPlanner.Result pre = planConveyor(team, item, fromBox, source);
                    if(pre == null || !pre.ok || !onlyNewCells(team, pre)
                            || !applyConveyorPlan(team, item, pre, label + " 桥前")){
                        rollbackPlans(team, before);
                        continue;
                    }
                }
                if(!postTouches){
                    LayoutPlanner.Result post = planConveyor(team, item, target, toBox);
                    if(post == null || !post.ok || !onlyNewCells(team, post)
                            || !applyConveyorPlan(team, item, post, label + " 桥后")){
                        rollbackPlans(team, before);
                        continue;
                    }
                }

                Log.info("[mindustry-ai] @ @：桥带 (@, @) -> (@, @)，@ 格",
                        team.name, label, from[0], from[1], to[0], to[1], distance);
                JsonlLog.event("bridge-link", "team", team.name, "source", label,
                        "fromX", from[0], "fromY", from[1], "toX", to[0], "toY", to[1],
                        "length", distance, "item", item.name);
                return true;
            }
        }

        return false;
    }

    private static boolean bridgePlaceable(Team team, int x, int y) {
        // 桥不能盖在已有建筑上：Build.validPlaceIgnoreUnits 允许同组替换，
        // 把传送带格换成桥会截断那条线。Maze 实测压机出料桥 (106,82)->(110,82)
        // 覆盖了铜线进核心的最后一格：四台铜钻全 10/10、带上积压 76 铜、核心铜 0，
        // AI 没钱再铺任何线，整局卡死。
        if(Vars.world.build(x, y) != null){
            return false;
        }
        return Build.validPlaceIgnoreUnits(Blocks.itemBridge, team, x, y, 0, true, true)
                && !Actuator.overlapsPlanned(team, Blocks.itemBridge, x, y);
    }

    /** 这一格四边有没有本队已经建好或在计划里的传送带桥。 */
    private static boolean bridgeAdjacent(Team team, int x, int y) {
        for(int dir = 0; dir < 4; dir++){
            int nx = x + Geometry.d4x(dir), ny = y + Geometry.d4y(dir);
            if(Vars.world.build(nx, ny) instanceof ItemBridge.ItemBridgeBuild bridge
                    && bridge.team == team){
                return true;
            }
        }
        for(BlockPlan plan : team.data().plans){
            if(plan.block == Blocks.itemBridge
                    && Math.abs(plan.x - x) + Math.abs(plan.y - y) <= 1){
                return true;
            }
        }
        return false;
    }

    private static Seq<int[]> perimeterCells(Box box) {
        Seq<int[]> cells = new Seq<>(8);
        for(int x = box.x0 - 1; x <= box.x1 + 1; x++){
            cells.add(new int[]{x, box.y0 - 1});
            cells.add(new int[]{x, box.y1 + 1});
        }
        for(int y = box.y0; y <= box.y1; y++){
            cells.add(new int[]{box.x0 - 1, y});
            cells.add(new int[]{box.x1 + 1, y});
        }
        return cells;
    }

    /** 两个桥位之间至少有一格铺不了普通传送带，桥才有意义。 */
    private static boolean hasBlockedBetween(Team team, int[] from, int[] to) {
        int dx = Integer.signum(to[0] - from[0]);
        int dy = Integer.signum(to[1] - from[1]);
        int x = from[0] + dx, y = from[1] + dy;

        while(x != to[0] || y != to[1]){
            if(!Build.validPlaceIgnoreUnits(Blocks.conveyor, team, x, y, 0, true, true)
                    || Actuator.overlapsPlanned(team, Blocks.conveyor, x, y)){
                return true;
            }
            x += dx;
            y += dy;
        }
        return false;
    }

    /** 桥前/桥后两条线都只允许铺新格子，避免和已有交叉器/传送带互相覆盖。 */
    private static boolean onlyNewCells(Team team, LayoutPlanner.Result plan) {
        for(LayoutPlanner.Step step : plan.steps){
            if(plannedAt(team, step.x, step.y) != null){
                return false;
            }
        }
        return true;
    }

    private static void rollbackPlans(Team team, int count) {
        while(team.data().plans.size > count){
            BlockPlan plan = team.data().plans.removeLast();
            BeltLedger.clearCell(team, plan.x, plan.y);
        }
    }

    // ---------------- 单物品产线布局 ----------------

    /**
     * 规划一条单物品传送带线路。
     *
     * 棋盘上的障碍包括：真实建筑/地形、计划中的非传送带建筑，
     * 以及别的物品的产出面（建筑会向四周输出，贴边走会把物品混进来）。
     * 不同物品的已有传送带可以直行穿过，规划结果会把那一格改成交叉器。
     */
    private static @Nullable LayoutPlanner.Result planConveyor(Team team, Item item,
                                                               Box target, Box source) {
        // 一次更新只有固定几次布线额度：额度用完后这一轮直接放弃，
        // 下一轮再试，避免目标接不上时每 20 tick 跑几百次 A*。
        if(routeBudget <= 0){
            return null;
        }
        routeBudget--;

        int minX = Math.max(0, Math.min(target.x0, source.x0) - 24);
        int maxX = Math.min(Vars.world.width() - 1, Math.max(target.x1, source.x1) + 24);
        int minY = Math.max(0, Math.min(target.y0, source.y0) - 24);
        int maxY = Math.min(Vars.world.height() - 1, Math.max(target.y1, source.y1) + 24);

        LayoutPlanner.Board board = new LayoutPlanner.Board(minX, minY,
                maxX - minX + 1, maxY - minY + 1);

        for(int y = minY; y <= maxY; y++){
            for(int x = minX; x <= maxX; x++){
                if(!Build.validPlaceIgnoreUnits(Blocks.conveyor, team, x, y, 0, true, true)){
                    board.block(x, y);
                    continue;
                }

                // 只让线路经过工程单位能走到的区域；深水/悬崖对面画得过去也建不了。
                if(!contains(source, x, y) && !contains(target, x, y) && !isReachable(x, y)){
                    board.block(x, y);
                    continue;
                }

                // 有价矿保护：线路尽量不压住别的矿，留给以后开采。
                // 沙是低优先级资源，不计入代价，否则沙线附近无处可铺。
                Tile tile = Vars.world.tile(x, y);
                if(tile == null){
                    continue;
                }
                Item drop = tile.drop();
                if(drop != null && drop != item && !drop.lowPriority){
                    board.penalty(x, y, OTHER_ORE_ROUTE_COST);
                }
            }
        }

        // 已建成的传送带也要进棋盘：新线穿过它时，规划器才能在交点生成“换成交叉器”的步骤。
        // 原来只登记了排队中的计划，已建成的带子被 Build.validPlace 判成墙，
        // 线路只能绕远或者干脆接不上（“经过传送带时不放交叉器”就是这个原因）。
        for(Building building : team.data().buildings){
            if(building.team != team){
                continue;
            }
            if(building.block == Blocks.conveyor){
                Item carried = BeltLedger.itemAt(team, building.tile.x, building.tile.y);
                if(carried != null){
                    board.belt(building.tile.x, building.tile.y, carried.name, building.rotation);
                    board.crossable(building.tile.x, building.tile.y,
                            straightCrossable(team, building.tile.x, building.tile.y,
                                    building.rotation));
                }
            }else if(building.block == Blocks.junction){
                board.junction(building.tile.x, building.tile.y);
            }
        }

        for(BlockPlan plan : team.data().plans){
            if(plan.block == Blocks.conveyor){
                Item planned = BeltLedger.itemAt(team, plan.x, plan.y);
                if(planned == null){
                    board.block(plan.x, plan.y);
                }else{
                    board.belt(plan.x, plan.y, planned.name, plan.rotation);
                    board.crossable(plan.x, plan.y,
                            straightCrossable(team, plan.x, plan.y, plan.rotation));
                }
            }else if(plan.block == Blocks.junction){
                board.junction(plan.x, plan.y);
            }else if(plan.block != null){
                blockPlanCells(board, plan.block, plan.x, plan.y);
            }
        }

        markProducerHazards(board, team, item, source, target);

        LayoutPlanner.Lane lane = new LayoutPlanner.Lane(item.name,
                source.x0, source.y0, source.x1, source.y1,
                target.x0, target.y0, target.x1, target.y1);

        // 传送带经过传送带时，在交点放一个交叉器（用户约定）。
        // 布局网络的结果仍然记录到 HUD，但不再禁止交叉——绕一大圈通常比一个交叉器更贵。
        LayoutTactics.Result decision = LayoutTactics.decide(layoutSituation(board, lane));
        LayoutPlanner.Result result = LayoutPlanner.route(board, lane, MAX_PATH, true);

        recordLayout(team, decision);
        return result;
    }

    /** 把当前棋盘折算成布局网络的输入特征。 */
    private static LayoutTactics.Situation layoutSituation(LayoutPlanner.Board board,
                                                           LayoutPlanner.Lane lane) {
        float sx = (lane.srcX0 + lane.srcX1) / 2f + 0.5f;
        float sy = (lane.srcY0 + lane.srcY1) / 2f + 0.5f;
        float tx = (lane.dstX0 + lane.dstX1) / 2f + 0.5f;
        float ty = (lane.dstY0 + lane.dstY1) / 2f + 0.5f;

        int steps = Math.max(1, Math.round(Math.max(Math.abs(tx - sx), Math.abs(ty - sy))));
        int lanes = 0;
        boolean directClear = true;
        boolean previousForeign = false;

        for(int i = 0; i <= steps; i++){
            int x = Math.round(sx + (tx - sx) * i / steps);
            int y = Math.round(sy + (ty - sy) * i / steps);

            if(inside(lane, false, x, y) || inside(lane, true, x, y)){
                // 起点/终点本身就是建筑，不能算成挡路。
                previousForeign = false;
                continue;
            }

            LayoutPlanner.Cell cell = board.at(x, y);
            if(cell == null){
                directClear = false;
                previousForeign = false;
                continue;
            }
            if(cell.kind == LayoutPlanner.BLOCKED){
                directClear = false;
            }

            boolean foreign = cell.kind == LayoutPlanner.JUNCTION
                    || (cell.kind == LayoutPlanner.BELT && !lane.item.equals(cell.item));
            if(foreign && !previousForeign){
                lanes++;
            }
            previousForeign = foreign;
        }

        int x0 = Math.max(board.minX, Math.min(lane.srcX0, lane.dstX0) - 2);
        int x1 = Math.min(board.minX + board.width - 1, Math.max(lane.srcX1, lane.dstX1) + 2);
        int y0 = Math.max(board.minY, Math.min(lane.srcY0, lane.dstY0) - 2);
        int y1 = Math.min(board.minY + board.height - 1, Math.max(lane.srcY1, lane.dstY1) + 2);

        int cells = 0;
        int blocked = 0;
        for(int y = y0; y <= y1; y++){
            for(int x = x0; x <= x1; x++){
                LayoutPlanner.Cell cell = board.at(x, y);
                if(cell == null){
                    continue;
                }
                cells++;
                if(cell.kind == LayoutPlanner.BLOCKED){
                    blocked++;
                }
            }
        }

        float ratio = cells == 0 ? 0f : blocked / (float)cells;
        float distance = Math.abs(tx - sx) + Math.abs(ty - sy);
        return new LayoutTactics.Situation(distance, lanes, 1, ratio, false, directClear);
    }

    private static boolean inside(LayoutPlanner.Lane lane, boolean target, int x, int y) {
        int x0 = target ? lane.dstX0 : lane.srcX0;
        int x1 = target ? lane.dstX1 : lane.srcX1;
        int y0 = target ? lane.dstY0 : lane.srcY0;
        int y1 = target ? lane.dstY1 : lane.srcY1;
        return x >= x0 && x <= x1 && y >= y0 && y <= y1;
    }

    /** 布局策略变化时记录一次，避免每次布线都刷日志。 */
    private static void recordLayout(Team team, LayoutTactics.Result decision) {
        if(team == layoutTeam && decision.strategy() == layoutStrategy
                && decision.network() == layoutNetwork){
            return;
        }

        layoutTeam = team;
        layoutStrategy = decision.strategy();
        layoutConfidence = decision.confidence();
        layoutNetwork = decision.network();

        // 不同矿线的策略本来就会来回变，限频 5 秒，避免刷屏。
        long now = System.currentTimeMillis();
        if(layoutLoggedAt != 0 && now - layoutLoggedAt < 5000L){
            return;
        }
        layoutLoggedAt = now;

        Log.info("[mindustry-ai] @ 布局策略：@（@）", team.name,
                decision.strategy().title,
                decision.network()
                        ? "神经网络，置信度 " + Math.round(decision.confidence() * 100f) + "%"
                        : "规则");
        JsonlLog.event("layout-decision", "team", team.name,
                "strategy", decision.strategy().name(),
                "brain", decision.network() ? "nn" : "rule",
                "confidence", Math.round(decision.confidence() * 100f));
    }

    /** 已规划但还没建好的建筑同样不能走线。 */
    private static void blockPlanCells(LayoutPlanner.Board board, Block block, int x, int y) {
        int x0 = x + block.sizeOffset, y0 = y + block.sizeOffset;
        for(int tx = x0; tx < x0 + block.size; tx++){
            for(int ty = y0; ty < y0 + block.size; ty++){
                board.block(tx, ty);
            }
        }
    }

    /** 别的生产建筑会向四周吐物品，贴边铺带子会把不同物品混进来。 */
    private static void markProducerHazards(LayoutPlanner.Board board, Team team, Item item,
                                            Box source, Box target) {
        for(Building building : team.data().buildings){
            if(overlaps(source, building.tile.x, building.tile.y, building.block)
                    || overlaps(target, building.tile.x, building.tile.y, building.block)){
                continue;
            }
            Item output = producerItem(building.block, building.tile.x, building.tile.y);
            if(output == null || output == item){
                continue;
            }
            markOutputFaces(board, building.block, building.tile.x, building.tile.y);
        }

        for(BlockPlan plan : team.data().plans){
            if(plan.block == null || plan.block == Blocks.conveyor || plan.block == Blocks.junction){
                continue;
            }
            if(overlaps(source, plan.x, plan.y, plan.block)
                    || overlaps(target, plan.x, plan.y, plan.block)){
                continue;
            }
            Item output = producerItem(plan.block, plan.x, plan.y);
            if(output == null || output == item){
                continue;
            }
            markOutputFaces(board, plan.block, plan.x, plan.y);
        }
    }

    private static void markOutputFaces(LayoutPlanner.Board board, Block block, int x, int y) {
        int x0 = x + block.sizeOffset, y0 = y + block.sizeOffset;
        int x1 = x0 + block.size - 1, y1 = y0 + block.size - 1;

        for(int tx = x0; tx <= x1; tx++){
            board.block(tx, y0 - 1);
            board.block(tx, y1 + 1);
        }
        for(int ty = y0; ty <= y1; ty++){
            board.block(x0 - 1, ty);
            board.block(x1 + 1, ty);
        }
    }

    private static boolean overlaps(Box box, int x, int y, Block block) {
        int x0 = x + block.sizeOffset, y0 = y + block.sizeOffset;
        int x1 = x0 + block.size - 1, y1 = y0 + block.size - 1;
        return box.x0 <= x1 && box.x1 >= x0 && box.y0 <= y1 && box.y1 >= y0;
    }

    /** 已知生产建筑的产出物品；钻机按脚下覆盖最多的矿物判断（和游戏的 dominantItem 一致）。 */
    private static @Nullable Item producerItem(Block block, int x, int y) {
        Item known = outputItem(block);
        if(known != null){
            return known;
        }
        if(block.group == BlockGroup.drills){
            Box area = box(x, y, block);
            int[] counts = new int[Vars.content.items().size];
            int best = -1;
            for(int tx = area.x0; tx <= area.x1; tx++){
                for(int ty = area.y0; ty <= area.y1; ty++){
                    Tile tile = Vars.world.tile(tx, ty);
                    if(tile == null || tile.drop() == null){
                        continue;
                    }
                    int id = tile.drop().id;
                    counts[id]++;
                    if(best < 0 || counts[id] > counts[best]){
                        best = id;
                    }
                }
            }
            return best < 0 ? null : Vars.content.item(best);
        }
        return null;
    }

    /** 生产建筑 -> 它产出的物品，用于给连接线标注物品。 */
    static @Nullable Item outputItem(Block block) {
        if(block == Blocks.graphitePress) return Items.graphite;
        if(block == Blocks.siliconSmelter) return Items.silicon;
        if(block == Blocks.kiln) return Items.metaglass;
        if(block == Blocks.pulverizer) return Items.sand;
        if(block == Blocks.coalCentrifuge) return Items.coal;
        return null;
    }

    /** 电网扩展：新节点贴着已有节点放，保证自动连上同一张电网。 */
    private static boolean ensurePowerNodes(Team team, CoreBuild core) {
        Box reference = fallback(structureBox(team, Blocks.powerNode), core);
        return ensureStructureCount(team, Blocks.powerNode, POWER_NODE_TARGET,
                reference, false, 2, 5);
    }

    /** 第二核心：优先在核心区上扩张；普通地图没有核心区时直接跳过。 */
    private static boolean ensureSpareCore(Team team, CoreBuild core) {
        if(spareCoreBox(team, core) != null){
            return true;
        }
        if(placeCoreOnSpareZone(team, core)){
            return true;
        }
        if(!hasSpareCoreZone(core)){
            Log.info("[mindustry-ai] @ 没有可用的核心区，跳过扩建核心", team.name);
            JsonlLog.event("spare-core-none", "team", team.name);
            return true;
        }
        // 有核心区但这次没放成功，可能是材料/计划队列/临时阻挡，下一轮继续尝试。
        return false;
    }

    private static boolean hasSpareCoreZone(CoreBuild core) {
        return coreZones(core).length > 0;
    }

    /**
     * 扫描并缓存可以放核心的格子。原来的实现每次检查都从半径 8 扫到 100（约 4 万格），
     * 缓存后一局只扫一次；核心换位置（重建）后自动重扫。
     */
    private static int[] coreZones(CoreBuild core) {
        int cx = core.tile.x, cy = core.tile.y;
        if(coreZones != null && cx == coreZoneX && cy == coreZoneY){
            return coreZones;
        }

        IntSeq found = new IntSeq();

        for(int radius = 8; radius <= 100; radius++){
            for(int dx = -radius; dx <= radius; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius){
                        continue;
                    }

                    Tile tile = Vars.world.tile(cx + dx, cy + dy);
                    if(tile != null && tile.floor().allowCorePlacement){
                        found.add(GridPathfinder.pack(tile.x, tile.y));
                    }
                }
            }
        }

        coreZones = found.toArray();
        coreZoneX = cx;
        coreZoneY = cy;
        return coreZones;
    }

    private static boolean mineSpareCore(Team team, CoreBuild core) {
        Box spare = spareCoreBox(team, core);
        if(spare == null){
            return true;
        }
        return mineToBox(team, Items.copper, spare);
    }

    /** 维护模式：补建被拆的关键设施、重建核心、保持维修和电网覆盖。 */
    private static void maintain(Team team, CoreBuild core) {
        if(!timer.get(1, 600f)){
            return;
        }

        if(team.cores().size < peakCores && spareCoreBox(team, core) == null
                && placeCoreOnSpareZone(team, core)){
            Log.info("[mindustry-ai] @ 核心被拆，正在原地重建", team.name);
            JsonlLog.event("core-rebuild", "team", team.name, "cores", team.cores().size);
            return;
        }

        // 0.6.4 纯挖矿：维护期继续把钻机补到目标数量，挖矿不会停在阶段表结束的那一刻。
        // 工单 06：这属于基础采矿组件，按该组件开关决定（不再绑在军工/工厂开关上）。
        if(ModSettings.buildComponentEnabled(
                mindustryai.schedule.BuildPreset.ComponentId.BASIC_MINING)){
            Box miningBox = box(core.tile.x, core.tile.y, core.block);
            ensureDrillCount(team, Items.copper, minerTarget(MINING_COPPER_TARGET), miningBox);
            ensureDrillCount(team, Items.lead, minerTarget(MINING_LEAD_TARGET), miningBox);
            ensureDrillCount(team, Items.coal, minerTarget(MINING_COAL_TARGET), miningBox);
            ensureDrillCount(team, Items.sand, minerTarget(MINING_SAND_TARGET), miningBox);
        }

        // 工厂被拆后重建时，原来的铅线/硅线也会一起没掉，需要按物品重新接。
        if(ModSettings.factoryEnabled() && structureBox(team, Blocks.groundFactory) != null){
            int before = team.data().plans.size;
            feedFactories(team, Blocks.groundFactory, Items.silicon, Items.lead);
            if(team.data().plans.size > before){
                return;
            }
        }

        // 空军工厂、T2 重构器、电弧炮被拆后补建；重构器需要硅 + 石墨两条输入线。
        Box airFactory = structureBox(team, Blocks.airFactory);
        if(ModSettings.factoryEnabled() && airFactory == null
                && placeStructure(team, powerReference(team, core), Blocks.airFactory, false, 2, 6)){
            return;
        }
        if(ModSettings.factoryEnabled() && airFactory != null){
            int before = team.data().plans.size;
            feedFactories(team, Blocks.airFactory, Items.silicon);
            if(team.data().plans.size > before){
                return;
            }
        }

        Box reconstructor = structureBox(team, Blocks.additiveReconstructor);
        if(ModSettings.factoryEnabled() && reconstructor == null
                && placeStructure(team, powerReference(team, core), Blocks.additiveReconstructor, false, 2, 6)){
            return;
        }
        if(ModSettings.factoryEnabled() && reconstructor != null){
            int before = team.data().plans.size;
            feedReconstructors(team);
            if(team.data().plans.size > before){
                return;
            }
        }

        if(ModSettings.defenseEnabled() && countStructures(team, Blocks.arc) < ARC_TARGET
                && placeStructures(team, frontReference(team, core), Blocks.arc, true, 1, 3,
                Math.min(ARC_TARGET - countStructures(team, Blocks.arc), BATCH)) > 0){
            return;
        }

        Box coreBox = box(core.tile.x, core.tile.y, core.block);

        if(countStructures(team, Blocks.combustionGenerator) < POWER_EXPANSION_TARGET){
            int before = team.data().plans.size;
            ensureGenerators(team, core, POWER_EXPANSION_TARGET);
            if(team.data().plans.size > before){
                return;
            }
        }
        if(ModSettings.factoryEnabled() && structureBox(team, Blocks.groundFactory) == null
                && placeStructure(team, coreBox, Blocks.groundFactory, true, 1, 5)){
            return;
        }
        if(countStructures(team, Blocks.powerNode) < POWER_NODE_TARGET
                && ensurePowerNodes(team, core)){
            return;
        }
        // 前线电网节点被拆后沿着原方向补回去，别让前线电弧炮失去供电。
        if(ModSettings.defenseEnabled()){
            int beforeFrontPower = team.data().plans.size;
            ensureFrontPower(team, core);
            if(team.data().plans.size > beforeFrontPower){
                return;
            }
        }

        Box nodeBox = structureBox(team, Blocks.powerNode);
        Box powerRef = nodeBox != null ? nodeBox : coreBox;
        if(ModSettings.defenseEnabled() && countStructures(team, Blocks.mender) < MENDER_TARGET
                && placeStructure(team, powerRef, Blocks.mender, true, 2, 5)){
            return;
        }
        if(ModSettings.defenseEnabled() && structureBox(team, Blocks.scatter) == null
                && placeStructure(team, coreBox, Blocks.scatter, false, 4, 8)){
            return;
        }
        if(structureBox(team, Blocks.graphitePress) == null
                && placeStructure(team, coreBox, Blocks.graphitePress, true, 1, 6)){
            return;
        }
        if(structureBox(team, Blocks.siliconSmelter) == null
                && placeStructure(team, coreBox, Blocks.siliconSmelter, true, 1, 6)){
            return;
        }

        // M3 补丁2：电池、水线和第二套冶炼线被拆后补建。
        if(countStructures(team, Blocks.battery) < BATTERY_TARGET
                && ensureStructuresNearNodes(team, Blocks.battery, BATTERY_TARGET)){
            return;
        }
        if(structureBox(team, Blocks.graphitePress) != null
                && countStructures(team, Blocks.graphitePress) < 2
                && placeStructure(team, coreBox, Blocks.graphitePress, true, 1, 6)){
            return;
        }
        if(structureBox(team, Blocks.siliconSmelter) != null
                && countStructures(team, Blocks.siliconSmelter) < 2
                && placeStructure(team, coreBox, Blocks.siliconSmelter, true, 1, 6)){
            return;
        }
        // 压机/熔炉的煤、沙、铅线被拆后也按物品补回来；每轮只下一单，避免维护时一次花光材料。
        for(Box press : structureBoxes(team, Blocks.graphitePress)){
            if(!hasInput(team, press, Items.coal) && mineToBox(team, Items.coal, press)){
                return;
            }
        }
        for(Box smelter : structureBoxes(team, Blocks.siliconSmelter)){
            if(!hasInput(team, smelter, Items.sand)
                    && mineToBox(team, Items.sand, smelter)){
                return;
            }
            if(!hasInput(team, smelter, Items.coal)
                    && mineToBox(team, Items.coal, smelter)){
                return;
            }
        }

        // 窑炉只吃沙 + 铅，不吃水；水源只影响后面的抽水泵和蒸汽发电机。
        Box kiln = structureBox(team, Blocks.kiln);
        if(kiln == null){
            if(placeStructureNearAnyNode(team, Blocks.kiln, true, 1, 4)){
                return;
            }
        }else{
            if(!hasInput(team, kiln, Items.sand) && mineToBox(team, Items.sand, kiln)){
                return;
            }
            if(!hasInput(team, kiln, Items.lead) && mineToBox(team, Items.lead, kiln)){
                return;
            }
        }

        if(waterAvailable(core)){
            Box pump = structureBox(team, Blocks.mechanicalPump);
            if(pump == null && ensurePump(team, core)){
                return;
            }
            Box steam = structureBox(team, Blocks.steamGenerator);
            if(steam == null && ensureSteamGenerator(team, core)){
                return;
            }
            if(steam != null && !hasInput(team, steam, Items.coal)
                    && mineToBox(team, Items.coal, steam)){
                return;
            }
            if(pump != null && steam != null && ensureWaterPipe(team, core)){
                return;
            }
        }

        // 发电机被拆了一条煤线就补一条；缺电插队时也会走这里。
        int beforeGeneratorFeed = team.data().plans.size;
        feedGenerators(team);
        if(team.data().plans.size > beforeGeneratorFeed){
            return;
        }
        // 散射炮的铅弹线被拆后补回来。
        if(ModSettings.defenseEnabled()){
            Box scatter = structureMissingInput(team, Blocks.scatter, Items.lead);
            if(scatter != null && feedFromDrill(team, Items.lead, scatter)){
                return;
            }
        }

        // 0.4.6：双管炮、第二工厂、第二重构器被拆后补建，并保证双管一直有铜弹药。
        if(ModSettings.defenseEnabled() && countStructures(team, Blocks.duo) < DUO_TARGET
                && placeStructures(team, coreBox, Blocks.duo, false, 2, 6, BATCH) > 0){
            return;
        }
        if(ModSettings.defenseEnabled()){
            int beforeDuoFeed = team.data().plans.size;
            feedTurrets(team, Blocks.duo, Items.copper);
            if(team.data().plans.size > beforeDuoFeed){
                return;
            }
        }
        if(ModSettings.factoryEnabled() && countStructures(team, Blocks.groundFactory) < FACTORY_TARGET
                && placeStructure(team, powerReference(team, core), Blocks.groundFactory,
                false, 2, 6)){
            return;
        }
        if(ModSettings.factoryEnabled() && countStructures(team, Blocks.airFactory) < FACTORY_TARGET
                && placeStructure(team, powerReference(team, core), Blocks.airFactory,
                false, 2, 6)){
            return;
        }
        if(ModSettings.factoryEnabled() && countStructures(team, Blocks.additiveReconstructor) < RECONSTRUCTOR_TARGET
                && placeStructure(team, powerReference(team, core), Blocks.additiveReconstructor,
                false, 2, 6)){
            return;
        }

        // 0.4.18：太阳能、Lancer 和前线墙被拆后补建。
        if(countStructures(team, Blocks.solarPanel) < SOLAR_TARGET
                && ensureStructuresNearNodes(team, Blocks.solarPanel, SOLAR_TARGET)){
            return;
        }
        if(ModSettings.defenseEnabled() && countStructures(team, Blocks.lancer) < LANCER_TARGET
                && ensureStructuresNearNodes(team, Blocks.lancer, LANCER_TARGET)){
            return;
        }
        if(ModSettings.defenseEnabled() && wallCount(team) < WALL_TARGET && ensureFrontWalls(team, core)){
            return;
        }
    }

    private static boolean placeCoreOnSpareZone(Team team, CoreBuild core) {
        for(int packed : coreZones(core)){
            int x = GridPathfinder.x(packed), y = GridPathfinder.y(packed);

            if(!Build.validPlaceIgnoreUnits(Blocks.coreShard, team, x, y, 0, true, true)){
                continue;
            }
            if(Actuator.overlapsPlanned(team, Blocks.coreShard, x, y)){
                continue;
            }
            if(Actuator.queue(team, Blocks.coreShard, x, y, 0)){
                Log.info("[mindustry-ai] @ 规划第二核心 (@, @)", team.name, x, y);
                JsonlLog.event("spare-core", "team", team.name, "x", x, "y", y);
                return true;
            }
        }

        return false;
    }

    private static @Nullable Box spareCoreBox(Team team, CoreBuild main) {
        for(Building building : team.data().buildings){
            if(building.block instanceof CoreBlock && building != main
                    && building.dst(main) > 12f * Vars.tilesize){
                return box(building.tile.x, building.tile.y, building.block);
            }
        }

        for(BlockPlan plan : team.data().plans){
            if(plan.block instanceof CoreBlock
                    && (Math.abs(plan.x - main.tile.x) > 12 || Math.abs(plan.y - main.tile.y) > 12)){
                return box(plan.x, plan.y, plan.block);
            }
        }

        return null;
    }

    /** 目标建筑是否有一条运指定物品的输入线（路由器转接也算）。 */
    static boolean hasInput(Team team, Box box, Item item) {
        return conveyorInputCount(team, box, item) > 0;
    }

    /**
     * 统计目标建筑四周朝内的输入线。
     *
     * item 不为空时只数台账里运这种物品的传送带，避免“两条沙线”被误判成
     * “沙 + 煤都接好了”。旧存档没有台账时退化为不区分物品，宁可少补一次。
     */
    private static int conveyorInputCount(Team team, Box box, @Nullable Item item) {
        int count = directConveyorInputCount(team, box, item);
        if(count > 0){
            return count;
        }

        // 贴着路由器也算有输入，前提是路由器自己已经接上这种料线。
        for(Box hub : hubBoxes(team)){
            if(touches(box, hub) && hubFed(team, hub, item)){
                return 1;
            }
        }
        return 0;
    }

    /**
     * 路由器有没有接上料。
     *
     * 路由器四面都能收料，所以不看朝向：相邻传送带或交叉器（交叉器再往前一格）
     * 只要台账里是这种物品就算接上了。之前只认“朝内的传送带”，
     * 被交叉器喂的路由器认不出来，于是一轮又一轮往后面继续分支，
     * 把煤线连续换成一串路由器（实测 140,46 / 141,46 / 142,46 三个路由器）。
     */
    private static boolean hubFed(Team team, Box hub, @Nullable Item item) {
        if(item == null){
            return false;
        }
        return hubFed(team, hub, item, new HashSet<>());
    }

    private static boolean hubFed(Team team, Box hub, Item item, HashSet<Long> seen) {
        long key = (((long)hub.x0) << 32) ^ (hub.y0 & 0xffffffffL);
        if(!seen.add(key)){
            return false;
        }
        if(directConveyorInputCount(team, hub, item) > 0){
            return true;
        }

        for(int x = hub.x0 - 1; x <= hub.x1 + 1; x++){
            for(int y = hub.y0 - 1; y <= hub.y1 + 1; y++){
                if(x >= hub.x0 && x <= hub.x1 && y >= hub.y0 && y <= hub.y1){
                    continue;
                }
                if(!adjacentTo(x, y, hub)){
                    continue;
                }
                // 路由器四面都能收料，但只有朝着路由器的传送带才算接上；
                // 平行或朝外的带子即使台账里是同种物品也送不进来。
                if(conveyorCarriesInto(team, x, y, item, directionToBox(hub, x, y))){
                    return true;
                }
                Building built = Vars.world.build(x, y);
                // 相邻路由器可以接力送料：递归看那台路由器自己有没有接上料线。
                // 不认路由器链的话，链尾那台永远被判成缺料，branchFromBelt 每轮
                // 都会把旁边的带子/router 互相换位，白吃铜还刷屏（Fork 实测）。
                boolean router = (built != null && built.team == team && built.block == Blocks.router)
                        || (plannedAt(team, x, y) != null && plannedAt(team, x, y).block == Blocks.router);
                if(router && hubFed(team, box(x, y, Blocks.router), item, seen)){
                    return true;
                }
                // 交叉器不记物品：看它对面再来一格，且那条带子朝着交叉器。
                boolean junction = (built != null && built.team == team && built.block == Blocks.junction)
                        || (plannedAt(team, x, y) != null && plannedAt(team, x, y).block == Blocks.junction);
                if(junction){
                    int ox = x + (x - centerX(hub)), oy = y + (y - centerY(hub));
                    int into = directionToBox(box(x, y, Blocks.junction), ox, oy);
                    if(conveyorCarriesInto(team, ox, oy, item, into)){
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 这一格是不是紧贴盒子边框。 */
    private static boolean adjacentTo(int x, int y, Box box) {
        int dx = Math.max(0, Math.max(box.x0 - x, x - box.x1));
        int dy = Math.max(0, Math.max(box.y0 - y, y - box.y1));
        return Math.max(dx, dy) == 1 && (dx == 0 || dy == 0);
    }

    /** 这一格（已建成或计划中的传送带）台账里是不是运这种物品，且朝向 direction。 */
    private static boolean conveyorCarriesInto(Team team, int x, int y,
                                               @Nullable Item item, int direction) {
        if(item == null || direction < 0){
            return false;
        }
        Building built = Vars.world.build(x, y);
        if(built != null && built.team == team && built.block == Blocks.conveyor){
            return built.rotation == direction && beltCarries(team, x, y, item);
        }
        BlockPlan plan = plannedAt(team, x, y);
        return plan != null && plan.block == Blocks.conveyor
                && plan.rotation == direction && beltCarries(team, x, y, item);
    }

    /** 只统计直接朝目标输入的传送带，不递归路由器。 */
    private static int directConveyorInputCount(Team team, Box box, @Nullable Item item) {
        int count = 0;

        for(int x = box.x0 - 1; x <= box.x1 + 1; x++){
            for(int y = box.y0 - 1; y <= box.y1 + 1; y++){
                if(x >= box.x0 && x <= box.x1 && y >= box.y0 && y <= box.y1){
                    continue;
                }

                int direction = directionToBox(box, x, y);
                if(direction < 0){
                    continue;
                }

                Tile tile = Vars.world.tile(x, y);
                if(tile != null && tile.block() == Blocks.conveyor
                        && tile.build != null && tile.build.rotation == direction){
                    if(beltCarries(team, x, y, item)){
                        count++;
                    }
                    continue;
                }
                for(BlockPlan plan : team.data().plans){
                    if(plan.block == Blocks.conveyor && plan.x == x && plan.y == y
                            && plan.rotation == direction){
                        if(beltCarries(team, x, y, item)){
                            count++;
                        }
                        break;
                    }
                }
            }
        }
        return count;
    }

    /**
     * 这条传送带是否在运指定物品。
     *
     * 台账里没有记录的旧传送带（读档后、玩家手铺）按“可能运这种物品”处理，
     * 宁可少补一条线，也不要每次维护都重复铺一条并行传送带。
     */
    private static boolean beltCarries(Team team, int x, int y, @Nullable Item item) {
        if(item == null){
            return true;
        }
        Item carried = BeltLedger.itemAt(team, x, y);
        return carried == null || carried == item;
    }

    /** 建筑四周是否已经贴着某种建筑（比如水管）。 */
    private static boolean hasAdjacentBlock(Team team, Box box, Block block) {
        for(int x = box.x0 - 1; x <= box.x1 + 1; x++){
            for(int y = box.y0 - 1; y <= box.y1 + 1; y++){
                if(x >= box.x0 && x <= box.x1 && y >= box.y0 && y <= box.y1){
                    continue;
                }
                Tile tile = Vars.world.tile(x, y);
                if(tile != null && tile.block() == block){
                    return true;
                }
                for(BlockPlan plan : team.data().plans){
                    if(plan.block == block && plan.x == x && plan.y == y){
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 已建成或已计划的路由器；旧存档里的 2x2 分配器也一起认。 */
    private static Seq<Box> hubBoxes(Team team) {
        Seq<Box> out = new Seq<>(4);

        for(Building building : team.data().buildings){
            if(building.block == Blocks.distributor || building.block == Blocks.router){
                out.add(box(building.tile.x, building.tile.y, building.block));
            }
        }
        for(BlockPlan plan : team.data().plans){
            if(plan.block == Blocks.distributor || plan.block == Blocks.router){
                out.add(box(plan.x, plan.y, plan.block));
            }
        }
        return out;
    }

    static Seq<Box> structureBoxes(Team team, Block block) {
        Seq<Box> out = new Seq<>(4);

        for(Building building : team.data().buildings){
            if(building.block == block){
                out.add(box(building.tile.x, building.tile.y, block));
            }
        }
        for(BlockPlan plan : team.data().plans){
            if(plan.block == block){
                out.add(box(plan.x, plan.y, block));
            }
        }

        return out;
    }

    static int countStructures(Team team, Block block) {
        int count = 0;

        for(Building building : team.data().buildings){
            if(building.block == block){
                count++;
            }
        }
        for(BlockPlan plan : team.data().plans){
            if(plan.block == block){
                count++;
            }
        }

        return count;
    }

    /** 找到第一个缺少指定物品输入线的同类建筑。 */
    static @Nullable Box structureMissingInput(Team team, Block block, Item... items) {
        for(Box box : structureBoxes(team, block)){
            for(Item item : items){
                if(!hasInput(team, box, item)){
                    return box;
                }
            }
        }
        return null;
    }

    /** 给“还缺某种料”的同类建筑接矿线，全部接满时返回 true。 */
    static boolean mineInputLine(Team team, Block block, Item item) {
        boolean missing = false;
        int drills = item == Items.coal ? COAL_LINE_DRILLS
                : item == Items.sand ? SAND_LINE_DRILLS : 1;

        // 一次只接一条，但要从所有缺料建筑里找能接上的那台；
        // 只有全部接满才让阶段通过，避免第二台熔炉/压机建好后永远缺料。
        for(Box target : structureBoxes(team, block)){
            if(hasInput(team, target, item)){
                continue;
            }
            missing = true;
            if(mineLine(team, item, target, drills) > 0){
                return !hasMissingInput(team, block, item);
            }
        }
        return !missing;
    }

    private static boolean hasMissingInput(Team team, Block block, Item item) {
        for(Box box : structureBoxes(team, block)){
            if(!hasInput(team, box, item)){
                return true;
            }
        }
        return false;
    }

    // ---------------- 经济组件共用的建造原语 ----------------

    /** 核心里的铜，经济组件拿它当总预算。 */
    static int coreCopper(Team team) {
        CoreBuild core = team.core();
        return core == null ? 0 : core.items.get(Items.copper);
    }

    /** 核心里某种物品的库存。 */
    static int coreStock(Team team, Item item) {
        CoreBuild core = team.core();
        return core == null ? 0 : core.items.get(item);
    }

    /**
     * 核心以外建筑里积压的铜（heldCu 近似口径，spec:109 的「工程单位已领未用」在
     * Java 侧只能量到这个量）。
     *
     * 与无头报告 `ServerMiningTest` 同口径；比「不扣」更保守（不会把已占用的铜
     * 重复算成可用预算）。LegacyStageAdapter 与 ProcessingComponent 共用这一份，
     * 避免两处循环各写一遍走样。
     */
    static int heldCopper(Team team) {
        int held = 0;
        for(Building building : team.data().buildings){
            if(building.items != null && !(building instanceof CoreBuild)){
                held += building.items.get(Items.copper);
            }
        }
        return held;
    }

    /** 铜库存采样：每 30 秒记一次，用来判断“铜在涨还是在跌”。 */
    private static final HashMap<Team, CopperSample> copperSamples = new HashMap<>();

    private record CopperSample(int value, float time, boolean growing) {
    }

    /** 最近一次采样里铜在涨（挖矿在扩张，值得等）。 */
    static boolean copperGrowing(Team team) {
        int current = coreCopper(team);
        float now = Time.time / 60f;
        CopperSample sample = copperSamples.get(team);

        if(sample == null || now - sample.time() >= 30f){
            boolean growing = sample != null && current > sample.value();
            copperSamples.put(team, new CopperSample(current, now, growing));
            return growing;
        }
        return current > sample.value();
    }

    /**
     * 这个工程现在开不开得起。
     *
     * 库存够预算当然开工；库存只有预算的四分之三、但铜正在涨时也开工——
     * 否则铜长期在 100 左右徘徊的地图上，加工永远等不到“攒够”的那一刻。
     */
    static boolean canAfford(Team team, int budget) {
        int have = coreCopper(team);
        if(have >= budget){
            return true;
        }
        return have >= budget * 3 / 4 && copperGrowing(team);
    }

    /**
     * 离核心最近的、运这种矿的已建成传送带格子（距离在 minDistance~maxDistance 之间）。
     *
     * 加工建筑按“材料就近”摆放：贴着矿线放，输入线只要 1~2 格，
     * 不用跨半个基地拉一条长带子。
     */
    static @Nullable Box laneNearCore(Team team, Item item, Box coreBox,
                                      int minDistance, int maxDistance) {
        Seq<Box> lanes = lanesNearCore(team, item, coreBox, minDistance, maxDistance, 1);
        return lanes.isEmpty() ? null : lanes.first();
    }

    /**
     * 按离核心的距离排好序的矿线格子（最多 maxCount 个）。
     *
     * 只返回最近的 1 格时，如果那一格旁边刚好被别的带子占满，工厂就永远放不下去；
     * 组件可以顺着列表往后试。
     */
    static Seq<Box> lanesNearCore(Team team, Item item, Box coreBox,
                                  int minDistance, int maxDistance, int maxCount) {
        Seq<Box> lanes = new Seq<>(maxCount);
        Seq<Integer> distances = new Seq<>(maxCount);

        for(Building building : team.data().buildings){
            if(building.team != team || building.block != Blocks.conveyor){
                continue;
            }
            if(BeltLedger.itemAt(team, building.tile.x, building.tile.y) != item){
                continue;
            }

            int distance = distanceTo(building.tile.x, building.tile.y, coreBox);
            if(distance < minDistance || distance > maxDistance){
                continue;
            }

            // 按距离插入，保持列表有序。
            int at = 0;
            while(at < distances.size && distances.get(at) <= distance){
                at++;
            }
            if(at >= maxCount){
                continue;
            }
            distances.insert(at, distance);
            lanes.insert(at, box(building.tile.x, building.tile.y, Blocks.conveyor));
            if(lanes.size > maxCount){
                lanes.remove(lanes.size - 1);
                distances.remove(distances.size - 1);
            }
        }

        return lanes;
    }

    /**
     * 找一对互相靠近的两种矿线（比如沙线和煤线），返回第一种矿线的格子。
     *
     * 熔炉要沙 + 煤两路料：只贴着沙线放，煤线可能在核心另一侧、支线接不过去；
     * 放在两条线交汇的地方，两路都能短距离分线。
     */
    static @Nullable Box pairedLane(Team team, Item first, Item second, Box coreBox,
                                    int minDistance, int maxDistance, int maxGap) {
        for(Box lane : lanesNearCore(team, first, coreBox, minDistance, maxDistance, 8)){
            if(laneNear(team, second, lane, maxGap) != null){
                return lane;
            }
        }
        return null;
    }

    /** 离参考建筑最近的、运这种矿的已建成传送带格子（不超过 maxDistance 格）。 */
    static @Nullable Box laneNear(Team team, Item item, Box reference, int maxDistance) {
        Box best = null;
        int bestDistance = Integer.MAX_VALUE;

        for(Building building : team.data().buildings){
            if(building.team != team || building.block != Blocks.conveyor){
                continue;
            }
            if(BeltLedger.itemAt(team, building.tile.x, building.tile.y) != item){
                continue;
            }

            int distance = distanceTo(building.tile.x, building.tile.y, reference);
            if(distance > maxDistance || distance >= bestDistance){
                continue;
            }
            bestDistance = distance;
            best = box(building.tile.x, building.tile.y, Blocks.conveyor);
        }

        return best;
    }

    /** 格子到矩形的最小格数（贴边为 0）。 */
    private static int distanceTo(int x, int y, Box box) {
        int dx = Math.max(0, Math.max(box.x0 - x, x - box.x1));
        int dy = Math.max(0, Math.max(box.y0 - y, y - box.y1));
        return Math.max(dx, dy);
    }

    /** 在参考建筑周围放建筑，但和参考矩形至少隔 minGap 格（核心周围留出通道）。 */
    static boolean placeStructureAway(Team team, Box reference, Block block, int minGap,
                                      int minRadius, int maxRadius) {
        return placeStructuresAway(team, reference, block, minGap, minRadius, maxRadius, 1) > 0;
    }

    /**
     * 同 {@link #placeStructures}，但要求新建筑与参考矩形之间至少留 {@code minGap} 格空地。
     *
     * 核心周围 3 格不建工厂：出料口和工程单位进出的通道要留空，
     * 贴着核心盖压机/熔炉会把核心围死。
     */
    static int placeStructuresAway(Team team, Box reference, Block block, int minGap,
                                   int minRadius, int maxRadius, int maxCount) {
        int rx = centerX(reference);
        int ry = centerY(reference);
        int placed = 0;

        for(int radius = minRadius; radius <= maxRadius && placed < maxCount; radius++){
            for(int dx = -radius; dx <= radius && placed < maxCount; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius){
                        continue;
                    }

                    int x = rx + dx, y = ry + dy;
                    if(!Build.validPlaceIgnoreUnits(block, team, x, y, 0, true, true)){
                        continue;
                    }
                    if(Actuator.overlapsPlanned(team, block, x, y)){
                        continue;
                    }

                    Box candidate = box(x, y, block);
                    // within(..., minGap-1) 为真说明两矩形间空地不足 minGap 格。
                    if(within(candidate, reference, Math.max(0, minGap - 1))){
                        continue;
                    }
                    if(!reachableNear(candidate)){
                        continue;
                    }
                    if(Actuator.queue(team, block, x, y, 0)){
                        Log.info("[mindustry-ai] @ 规划 @ (@, @)", team.name, block.name, x, y);
                        placed++;
                        if(placed >= maxCount){
                            break;
                        }
                    }
                }
            }
        }

        return placed;
    }

    /**
     * 试算一条从附近同物品矿线分到候选工厂的支线能不能走通（只规划，不下单）。
     *
     * 原版只要求“厂旁边有矿线”就放厂，结果 Passage 种子 42 的石墨压机
     * 放到 (138,60) 后被熔炉、钻机、路由器和交叉器围成一个死口袋：
     * 附近 24 格里有 9 格煤带，但每条路都被非交叉带/建筑挡死，
     * 300 秒里每轮都报“没有可行路线”，压机永远缺煤、石墨一直是 0。
     * 放厂前先在当前布局上试算分支路线，走不通就换下一个候选位置。
     */
    static boolean canBranchFromBelt(Team team, Item item, Box target) {
        int cx = centerX(target);
        int cy = centerY(target);

        // 与 branchFromBelt 用同一套候选条件，保证试算通过后真正分线时基本能成。
        List<int[]> lanes = new ArrayList<>();
        for(int radius = 1; radius <= BELT_BRANCH_RADIUS; radius++){
            for(int dx = -radius; dx <= radius; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius){
                        continue;
                    }

                    int bx = cx + dx, by = cy + dy;
                    if(BeltLedger.itemAt(team, bx, by) != item){
                        continue;
                    }
                    Building built = Vars.world.build(bx, by);
                    if(built == null || built.team != team || built.block != Blocks.conveyor){
                        continue;
                    }
                    lanes.add(new int[]{bx, by});
                }
            }
        }
        lanes.sort((a, b) -> {
            boolean splitA = laneSplitUpstream(team, a[0], a[1]);
            boolean splitB = laneSplitUpstream(team, b[0], b[1]);
            if(splitA != splitB){
                return splitA ? 1 : -1;
            }
            int da = Math.abs(a[0] - cx) + Math.abs(a[1] - cy);
            int db = Math.abs(b[0] - cx) + Math.abs(b[1] - cy);
            return Integer.compare(da, db);
        });

        // 试算不能吃掉正式布线的额度，也不能把候选压机当成已排计划。
        int savedBudget = routeBudget;
        int trials = 0;
        try{
            for(int[] lane : lanes){
                if(trials >= 8){
                    break;
                }
                int bx = lane[0], by = lane[1];
                if(nearRouter(team, bx, by)){
                    continue;
                }
                if(!beltTerminusFeedingFactory(team, bx, by)
                        || !branchHubFeedsOnlyTarget(team, item, bx, by, target)){
                    continue;
                }
                Integer front = builtBeltRotation(team, bx, by);
                if(front == null){
                    continue;
                }
                int fx = bx + d4x(front), fy = by + d4y(front);
                Building down = Vars.world.build(fx, fy);
                if(down != null && down.team == team
                        && (down.block == Blocks.router || down.block == Blocks.junction)){
                    continue;
                }

                Box hub = box(bx, by, Blocks.router);
                // 直接贴着：路由器直供，不需要支线。会给路由器旁添乱的情形除外——
                // 任何会输出物品的工厂紧贴这格路由器都不行（见 routerSafeNextTo）。
                if(touches(target, hub) && (routerIsExclusiveTo(team, item, bx, by, target)
                        || isGeneratorBox(team, target)) && routerSafeNextTo(team, bx, by)){
                    return true;
                }

                trials++;
                routeBudget = savedBudget;
                LayoutPlanner.Result plan = planConveyor(team, item, target, hub);
                if(plan == null){
                    continue;
                }
                if(plan.ok && plan.length <= BELT_BRANCH_MAX
                        && canApplyConveyorPlan(team, item, plan)){
                    return true;
                }
            }
        }finally{
            routeBudget = savedBudget;
        }
        return false;
    }

    /**
     * 把耗电建筑放到一台发电机旁边（必须边相邻，靠建筑直接连通电网）。
     *
     * 优先选已经在发电的发电机：发电机的 building.efficiency &gt; 0 说明有燃料。
     * 还要同时贴着一格能分线的矿线：只贴着发电机但离矿线太远，建好了也没料
     * （Fork 实测熔炉建在发电机旁、沙线 15 格开外，硅一直是 0）。
     */
    static boolean placeStructureNextToGenerator(Team team, Block block, Box avoid, int avoidGap,
                                                  Item... neededItems) {
        for(int pass = 0; pass < 2; pass++){
            for(Building building : team.data().buildings){
                if(building.block != Blocks.combustionGenerator) continue;
                if(pass == 0 && building.efficiency <= 0) continue;
                if(tryPlaceTouching(team, block, box(building.tile.x, building.tile.y, building.block),
                        avoid, avoidGap, neededItems)){
                    return true;
                }
            }
            if(pass == 0){
                for(BlockPlan plan : team.data().plans){
                    if(plan.block != Blocks.combustionGenerator) continue;
                    if(tryPlaceTouching(team, block, box(plan.x, plan.y, plan.block), avoid, avoidGap,
                            neededItems)){
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 在煤矿线旁边放一台发电机，要求直接贴着矿线格子。
     *
     * 贴着矿线的发电机可以直接把那一格矿线换成路由器供煤（不用再拉支线），
     * 不会被后来铺的带子/建筑围死（Fork 实测发电机夹在沙线和带子中间收不到煤）。
     */
    static boolean placeGeneratorTouchingLane(Team team, Box lane, Box avoid, int avoidGap) {
        int rx = centerX(lane), ry = centerY(lane);
        for(int dx = -1; dx <= 1; dx++){
            for(int dy = -1; dy <= 1; dy++){
                if(Math.max(Math.abs(dx), Math.abs(dy)) != 1) continue;
                int x = rx + dx, y = ry + dy;
                if(planAt(team, Blocks.combustionGenerator, x, y, 0) != null) return true;
                if(!canPlace(team, Blocks.combustionGenerator, x, y, 0)) continue;
                Box candidate = box(x, y, Blocks.combustionGenerator);
                if(!touches(lane, candidate)) continue;
                if(within(candidate, avoid, Math.max(0, avoidGap - 1))) continue;
                if(laneNearRouterOrJunction(team, lane)) continue;
                if(!reachableNear(candidate)) continue;
                if(Actuator.queue(team, Blocks.combustionGenerator, x, y, 0)){
                    Log.info("[mindustry-ai] @ 规划 @ (@, @)", team.name,
                            Blocks.combustionGenerator.name, x, y);
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 放耗电工厂：优先贴着正在发电的发电机放；发电机旁边被带子/别的建筑占满或离料线太远时，
     * 退而求其次贴着矿线放，再补一个电力节点把电接过来。
     */
    static boolean placePoweredStructure(Team team, Block block, Box coreBox, int avoidGap,
                                         Item... neededItems) {
        // 发电机还没接上煤/还没发电时先别放耗电工厂：先让发电组件把煤接上，
        // 也避免工厂抢先把矿线旁边的空格/分线位置占掉。
        if(!hasFueledGenerator(team)){
            return false;
        }
        // 两路料的工厂优先放在沙/煤（或沙/铅）矿线交汇处，用电力节点接电：
        // 只按直线距离贴着发电机找位置时，沙线可能隔着煤线/铜线/核心绕一大圈，
        // 分线超过上限就永远接不上（Fork 实测熔炉有煤无沙、硅一直是 0）。
        if(placeFactoryNearLanesWithPower(team, block, coreBox, avoidGap, neededItems)){
            return true;
        }
        return placeStructureNextToGenerator(team, block, coreBox, avoidGap, neededItems);
    }

    private static boolean hasFueledGenerator(Team team) {
        for(Building building : team.data().buildings){
            if(building.block != Blocks.combustionGenerator){
                continue;
            }
            if(building.efficiency > 0){
                return true;
            }
            Box gen = box(building.tile.x, building.tile.y, building.block);
            if(hasInput(team, gen, Items.coal)){
                return true;
            }
        }
        return false;
    }

    /** 矿线格四周有没有路由器/交叉器（贴着它们换路由器会连成串，煤炭会在路由器之间来回弹）。 */
    private static boolean laneNearRouterOrJunction(Team team, Box lane) {
        for(int d = 0; d < 4; d++){
            int nx = lane.x0 + d4x(d), ny = lane.y0 + d4y(d);
            Building built = Vars.world.build(nx, ny);
            if(built != null && built.team == team
                    && (built.block == Blocks.router || built.block == Blocks.junction)){
                return true;
            }
            BlockPlan plan = plannedAt(team, nx, ny);
            if(plan != null && (plan.block == Blocks.router || plan.block == Blocks.junction)){
                return true;
            }
        }
        return false;
    }

    private static boolean placeFactoryNearLanesWithPower(Team team, Block block, Box coreBox,
                                                          int avoidGap, Item... neededItems) {
        if(neededItems == null || neededItems.length == 0){
            return false;
        }
        Seq<Box> lanes = lanesNearCore(team, neededItems[0], coreBox, 0, 30, 12);
        if(neededItems.length >= 2){
            Seq<Box> paired = new Seq<>(12);
            for(Box lane : lanes){
                if(laneNear(team, neededItems[1], lane, 12) != null){
                    paired.add(lane);
                }
            }
            if(!paired.isEmpty()){
                lanes = paired;
            }
        }

        for(Box lane : lanes){
            int rx = centerX(lane), ry = centerY(lane);
            for(int radius = 1; radius <= 5; radius++){
                for(int dx = -radius; dx <= radius; dx++){
                    for(int dy = -radius; dy <= radius; dy++){
                        if(Math.max(Math.abs(dx), Math.abs(dy)) != radius) continue;

                        int x = rx + dx, y = ry + dy;
                        if(planAt(team, block, x, y, 0) != null){
                            return true;
                        }
                        if(!canPlace(team, block, x, y, 0)) continue;
                        Box candidate = box(x, y, block);
                        if(within(candidate, coreBox, Math.max(0, avoidGap - 1))) continue;
                        if(!reachableNear(candidate)) continue;
                        if(touchesTransport(team, candidate)) continue;
                        if(freeNeighborCount(team, candidate) < factoryFreeNeighbors(block)) continue;
                        if(!hasNeededLanes(team, candidate, neededItems)) continue;

                        Seq<int[]> nodes = findPowerNodePath(team, candidate);
                        if(nodes == null || nodes.isEmpty()) continue;
                        boolean queued = true;
                        int queuedCount = 0;
                        for(int[] node : nodes){
                            if(!Actuator.queue(team, Blocks.powerNode, node[0], node[1], 0)){
                                queued = false;
                                break;
                            }
                            queuedCount++;
                        }
                        if(!queued || !Actuator.queue(team, block, x, y, 0)){
                            for(int i = 0; i < queuedCount; i++){
                                removePlannedAt(team, nodes.get(i)[0], nodes.get(i)[1]);
                            }
                            continue;
                        }
                        Log.info("[mindustry-ai] @ 规划 @ (@, @) + 电力节点 @ 个", team.name,
                                block.name, x, y, nodes.size);
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 找一组能把目标工厂和任意一台发电机连起来的电力节点（最多 3 个，1~3 个节点接力）。
     * 发电机的矿线入口和沙/铅矿线常在基地两侧，单个节点够不着时用两三个节点中继。
     * 电力节点连线半径 6 格，这里留一点余量按 5.5 格算（圆到矩形的最短距离）。
     */
    private static @Nullable Seq<int[]> findPowerNodePath(Team team, Box factory) {
        Seq<Box> gens = new Seq<>(4);
        for(Building building : team.data().buildings){
            if(building.block == Blocks.combustionGenerator){
                gens.add(box(building.tile.x, building.tile.y, building.block));
            }
        }
        for(BlockPlan plan : team.data().plans){
            if(plan.block == Blocks.combustionGenerator){
                gens.add(box(plan.x, plan.y, plan.block));
            }
        }
        if(gens.isEmpty()){
            return null;
        }

        int span = 17;
        int minX = factory.x0 - span, maxX = factory.x1 + span;
        int minY = factory.y0 - span, maxY = factory.y1 + span;
        int w = maxX - minX + 1, h = maxY - minY + 1;
        int total = w * h;
        // prev: -2=未访问，-1=起点（贴工厂），其它=上一个格子的下标
        int[] prev = new int[total];
        java.util.Arrays.fill(prev, -2);
        int[] queue = new int[total];
        int[] depth = new int[total];
        int head = 0, tail = 0;

        // 起点：贴工厂的电力节点候选格。
        for(int dx = -6; dx <= 6; dx++){
            for(int dy = -6; dy <= 6; dy++){
                int nx = centerX(factory) + dx, ny = centerY(factory) + dy;
                if(nx < minX || nx > maxX || ny < minY || ny > maxY) continue;
                double px = nx + 0.5, py = ny + 0.5;
                if(distToBox(px, py, factory) > 5.5) continue;
                int index = (ny - minY) * w + (nx - minX);
                if(prev[index] != -2) continue;
                if(!powerNodePlaceable(team, nx, ny, factory)) continue;
                prev[index] = -1;
                depth[index] = 1;
                queue[tail++] = index;
                if(reachesAnyGen(px, py, gens)){
                    return Seq.with(new int[]{nx, ny});
                }
            }
        }

        // 节点接力：相邻两个节点中心距离不超过 5.5 格，最多 3 个节点。
        Seq<int[]> steps = new Seq<>();
        for(int dx = -5; dx <= 5; dx++){
            for(int dy = -5; dy <= 5; dy++){
                if(dx == 0 && dy == 0) continue;
                if(dx * dx + dy * dy <= 30){
                    steps.add(new int[]{dx, dy});
                }
            }
        }

        while(head < tail){
            int state = queue[head++];
            int curDepth = depth[state];
            if(curDepth >= 3) continue;
            int cx = minX + state % w;
            int cy = minY + state / w;

            for(int[] step : steps){
                int nx = cx + step[0], ny = cy + step[1];
                if(nx < minX || nx > maxX || ny < minY || ny > maxY) continue;
                int index = (ny - minY) * w + (nx - minX);
                if(prev[index] != -2) continue;
                if(!powerNodePlaceable(team, nx, ny, factory)) continue;
                prev[index] = state;
                depth[index] = curDepth + 1;
                queue[tail++] = index;
                if(reachesAnyGen(nx + 0.5, ny + 0.5, gens)){
                    Seq<int[]> path = new Seq<>();
                    int cursor = index;
                    while(cursor >= 0){
                        path.add(new int[]{minX + cursor % w, minY + cursor / w});
                        cursor = prev[cursor];
                    }
                    path.reverse();
                    return path;
                }
            }
        }
        return null;
    }

    private static boolean powerNodePlaceable(Team team, int x, int y, Box factory) {
        Box nodeBox = box(x, y, Blocks.powerNode);
        if(within(nodeBox, factory, 0)){
            return false;
        }
        if(!canPlace(team, Blocks.powerNode, x, y, 0)){
            return false;
        }
        return reachableNear(nodeBox);
    }

    private static boolean reachesAnyGen(double px, double py, Seq<Box> gens) {
        for(Box gen : gens){
            if(distToBox(px, py, gen) <= 5.5){
                return true;
            }
        }
        return false;
    }

    private static double distToBox(double px, double py, Box box) {
        double dx = Math.max(0, Math.max(box.x0 - px, px - (box.x1 + 1)));
        double dy = Math.max(0, Math.max(box.y0 - py, py - (box.y1 + 1)));
        return Math.sqrt(dx * dx + dy * dy);
    }

    private static boolean tryPlaceTouching(Team team, Block block, Box reference, Box avoid, int avoidGap,
                                            Item... neededItems) {
        int rx = centerX(reference);
        int ry = centerY(reference);
        int maxRadius = block.size + 1;

        for(int radius = 1; radius <= maxRadius; radius++){
            for(int dx = -radius; dx <= radius; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius) continue;

                    int x = rx + dx, y = ry + dy;
                    Box candidate = box(x, y, block);
                    if(!touches(candidate, reference)){
                        continue;
                    }
                    if(planAt(team, block, x, y, 0) != null){
                        return true;
                    }
                    if(!canPlace(team, block, x, y, 0)){
                        continue;
                    }
                    if(within(candidate, avoid, Math.max(0, avoidGap - 1))){
                        continue;
                    }
                    if(!reachableNear(candidate)){
                        continue;
                    }
                    if(touchesTransport(team, candidate)
                            || freeNeighborCount(team, candidate) < factoryFreeNeighbors(block)){
                        continue;
                    }
                    if(!hasNeededLanes(team, candidate, neededItems)){
                        continue;
                    }
                    if(Actuator.queue(team, block, x, y, 0)){
                        Log.info("[mindustry-ai] @ 规划 @ (@, @)", team.name, block.name, x, y);
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 队列里是不是已经有这台建筑的计划。 */
    private static @Nullable BlockPlan planAt(Team team, Block block, int x, int y, int rotation) {
        for(BlockPlan plan : team.data().plans){
            if(plan.block == block && plan.x == x && plan.y == y && plan.rotation == rotation){
                return plan;
            }
        }
        return null;
    }

    /** 建筑旁边（最多 12 格）有没有能分线的对应矿线；没传需要的物品时不限制。 */
    private static boolean hasNeededLanes(Team team, Box candidate, Item... neededItems) {
        if(neededItems == null || neededItems.length == 0){
            return true;
        }
        for(Item item : neededItems){
            if(item == null){
                continue;
            }
            if(laneNear(team, item, candidate, 12) == null){
                return false;
            }
        }
        return true;
    }

    /**
     * 在参考建筑周围放一台建筑，同时要求离 avoid 至少 {@code avoidGap} 格。
     *
     * 窑炉用：贴着发电机放（电直接连通），但不能挤进核心周围 3 格。
     */
    static boolean placeStructureNear(Team team, Box reference, Box avoid, Block block,
                                      int avoidGap, int minRadius, int maxRadius) {
        return placeStructureNear(team, reference, avoid, block, avoidGap, minRadius, maxRadius, false);
    }

    /**
     * 同 {@link #placeStructureNear}；{@code avoidTransport} 为 true 时还要求工厂
     * 四周不贴着任何已建成/计划中的传送带、路由器（工厂会把产物往四周随便 dump，
     * 贴着别的带子会把产物灌进煤矿线/路由器，沿分支一路堵死发电机）。
     */
    static boolean placeStructureNear(Team team, Box reference, Box avoid, Block block,
                                      int avoidGap, int minRadius, int maxRadius,
                                      boolean avoidTransport) {
        return placeStructureNear(team, reference, avoid, block, avoidGap, minRadius, maxRadius,
                avoidTransport, null);
    }

    /**
     * 同 {@link #placeStructureNear}；{@code feedItem} 不为空时，候选位置还必须能从附近
     * 已有的该物品矿线分出一条真正走得通的支线（放置前试算布线）。
     *
     * 只看“附近有没有这种矿线”不够：Passage 种子 42 的压机被放进由熔炉、钻机、路由器和
     * 交叉器围成的死口袋，24 格内有 9 格煤带却没有一条路能走通，压机空转 600 秒、石墨一直是 0。
     */
    static boolean placeStructureNear(Team team, Box reference, Box avoid, Block block,
                                      int avoidGap, int minRadius, int maxRadius,
                                      boolean avoidTransport, @Nullable Item feedItem) {
        return placeStructureNear(team, reference, avoid, block, avoidGap, minRadius, maxRadius,
                avoidTransport, feedItem, null);
    }

    /**
     * 同 {@link #placeStructureNear}；{@code farFrom} 不为空时，候选位置还必须离该参考
     * 建筑（或它的同类建筑集合）足够远——工单 10 的「第 2 台压机离旧压机 ≥6 格」按
     * **新压机自己的格子**判，不是按候选煤线参考格判断。
     */
    static boolean placeStructureNear(Team team, Box reference, Box avoid, Block block,
                                      int avoidGap, int minRadius, int maxRadius,
                                      boolean avoidTransport, @Nullable Item feedItem,
                                      @Nullable Block minGapTo) {
        int rx = centerX(reference);
        int ry = centerY(reference);

        for(int radius = minRadius; radius <= maxRadius; radius++){
            for(int dx = -radius; dx <= radius; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius){
                        continue;
                    }

                    int x = rx + dx, y = ry + dy;
                    if(planAt(team, block, x, y, 0) != null){
                        return true;
                    }
                    if(!canPlace(team, block, x, y, 0)){
                        continue;
                    }

                    Box candidate = box(x, y, block);
                    if(minGapTo != null && !farFromExisting(team, candidate, minGapTo)){
                        continue;
                    }
                    if(within(candidate, avoid, Math.max(0, avoidGap - 1))){
                        continue;
                    }
                    if(!reachableNear(candidate)){
                        continue;
                    }
                    // 预留进料/出料口：四周至少要有几格空地能铺支线，
                    // 否则工厂贴了矿线也接不上料（实测压机建好石墨一直是 0）。
                    if(avoidTransport && (touchesTransport(team, candidate)
                            || freeNeighborCount(team, candidate) < factoryFreeNeighbors(block))){
                        continue;
                    }
                    if(!hasFreeNeighbor(team, candidate)){
                        continue;
                    }
                    // 只在真的能从附近矿线分线时才放，避免进死口袋后永远缺料。
                    if(feedItem != null && !canBranchFromBelt(team, feedItem, candidate)){
                        continue;
                    }
                    if(Actuator.queue(team, block, x, y, 0)){
                        Log.info("[mindustry-ai] @ 规划 @ (@, @)", team.name, block.name, x, y);
                        return true;
                    }
                }
            }
        }

        return false;
    }

    /** 候选建筑离所有同类的已有（含在建）建筑都至少隔 6 格（工单 10 的压机门槛）。 */
    private static boolean farFromExisting(Team team, Box candidate, Block sameBlock) {
        for(Box existing : structureBoxes(team, sameBlock)){
            int dx = Math.max(existing.x0() - candidate.x1(), candidate.x0() - existing.x1());
            int dy = Math.max(existing.y0() - candidate.y1(), candidate.y0() - existing.y1());
            if(!mindustryai.schedule.ProcessingTargets.farEnoughFromOldPress(Math.max(dx, dy))){
                return false;
            }
        }
        return true;
    }

    /** 建筑四周至少有一格能铺传送带的空地（进料口）。 */
    private static boolean hasFreeNeighbor(Team team, Box box) {
        return freeNeighborCount(team, box) > 0;
    }

    /** 建筑四周能铺传送带的空格数量。 */
    private static int freeNeighborCount(Team team, Box box) {
        int count = 0;
        for(int x = box.x0; x <= box.x1; x++){
            if(isFreeCell(team, x, box.y0 - 1)) count++;
            if(isFreeCell(team, x, box.y1 + 1)) count++;
        }
        for(int y = box.y0; y <= box.y1; y++){
            if(isFreeCell(team, box.x0 - 1, y)) count++;
            if(isFreeCell(team, box.x1 + 1, y)) count++;
        }
        return count;
    }

    /** 工厂留几个进料/出料口：压机一进一出，熔炉/窑炉两进一出。 */
    private static int factoryFreeNeighbors(Block block) {
        return block == Blocks.graphitePress ? 2 : 3;
    }

    /**
     * 候选建筑四周有没有已建成或计划中的传送带/路由器/交叉器。
     *
     * 工厂的产物用原版 dump 往四周随便送，贴着无关带子（尤其煤矿主干/路由器）
     * 会把石墨/硅灌进矿线，一路送到发电机口（发电机不收石墨，支线直接堵死）。
     */
    private static boolean touchesTransport(Team team, Box box) {
        for(int x = box.x0; x <= box.x1; x++){
            if(isTransportAt(team, x, box.y0 - 1) || isTransportAt(team, x, box.y1 + 1)){
                return true;
            }
        }
        for(int y = box.y0; y <= box.y1; y++){
            if(isTransportAt(team, box.x0 - 1, y) || isTransportAt(team, box.x1 + 1, y)){
                return true;
            }
        }
        return false;
    }

    private static boolean isTransportAt(Team team, int x, int y) {
        if(x < 0 || y < 0 || x >= Vars.world.width() || y >= Vars.world.height()){
            return false;
        }
        Building built = Vars.world.build(x, y);
        if(built != null){
            return built.team == team && built.block.group == BlockGroup.transportation;
        }
        BlockPlan plan = plannedAt(team, x, y);
        return plan != null && plan.block != null && plan.block.group == BlockGroup.transportation;
    }

    /**
     * 这格传送带是不是“正给某台工厂直线喂料、不能被换成分线路由器”的带子。
     *
     * 路由器是一对多分配：把一条已经沿支线朝工厂送料的传送带换成路由器，它会把
     * 到手的料分给四周所有能收的东西（最常见就是贴脸路过的发电机，或干线另一头），
     * 原本接好的工厂瞬间断粮（Passage 种子 42：熔炉煤支线末端 (148,69) 被第二台
     * 发电机的 tryDirectBranch 换成路由器，一半煤去了发电机，熔炉 600 秒只出 4 硅；
     * 给发电机供煤时同理，别来分工厂料线）。
     *
     * 只拦“正前方一格就是吃这种物品的机器（即它是某条支线的最后一格）”：中间段带子
     * 仍然允许分线，主干上贴工厂时由 branchHubFeedsOnlyTarget 判断旁边的机器会不会抢料。
     */
    private static boolean beltTerminusFeedingFactory(Team team, int x, int y) {
        Building built = Vars.world.build(x, y);
        if(built == null || built.team != team || built.block != Blocks.conveyor){
            return true;
        }
        Integer rot = builtBeltRotation(team, x, y);
        if(rot == null){
            return true;
        }
        int nx = x + d4x(rot), ny = y + d4y(rot);
        Building next = Vars.world.build(nx, ny);
        if(next != null && next.team == team && next.block.group != BlockGroup.transportation
                && next.block.acceptsItems){
            return false;
        }
        if(next == null){
            for(BlockPlan plan : team.data().plans){
                if(plan.block != null && plan.block.acceptsItems
                        && plan.block.group != BlockGroup.transportation
                        && containsPoint(box(plan.x, plan.y, plan.block), nx, ny)){
                    return false;
                }
            }
        }
        return true;
    }

    /** 目标 box 对应的建筑类型（用于判断旁边的机器是不是同类、不算抢料第三方）。 */
    private static @Nullable Block targetBlockOf(Team team, Box target) {
        for(Building b : team.data().buildings){
            if(b.team == team && b.block != null && containsPoint(target, b.tile.x, b.tile.y)){
                return b.block;
            }
        }
        for(BlockPlan plan : team.data().plans){
            if(plan.block != null && containsPoint(target, plan.x, plan.y)){
                return plan.block;
            }
        }
        return null;
    }

    /** 这格非运输建筑是不是会吃掉 (bx,by) 路由器分出的 item、却不是本次分线目标。 */
    private static boolean stealsBranchItem(Team team, Item item, Box target, @Nullable Block targetBlock,
                                            Block otherBlock) {
        if(otherBlock == null || otherBlock.group == BlockGroup.transportation
                || !otherBlock.acceptsItems
                || item.id >= otherBlock.itemFilter.length || !otherBlock.itemFilter[item.id]){
            return false;
        }
        // 同种建筑（例如给第 2 台发电机分煤、第 1 台在旁边）共享不算抢。
        return otherBlock != targetBlock;
    }

    /**
     * 在 (bx,by) 建分线路由器会不会顺手把料喂给无关的建筑（比如路过的发电机）。
     * 路由器四面出料，若它四邻贴着“消耗这种物品却不是本次目标”的机器，
     * 分过来的料会被那台机器吃掉一部分，目标工厂依然吃不饱。
     */
    private static boolean branchHubFeedsOnlyTarget(Team team, Item item, int bx, int by, Box target) {
        Block targetBlock = targetBlockOf(team, target);
        for(int d = 0; d < 4; d++){
            int nx = bx + d4x(d), ny = by + d4y(d);
            if(containsPoint(target, nx, ny)){
                continue;
            }
            // 路由器还能把货塞进“正交四邻、朝外开的传送带”——如果那条带子
            // 沿途（或直接拐弯后）通往另一台吃 item 的机器（如隔壁的发电机），
            // 它就会分走一半料（Passage 600s：给压机 (138,62) 在 (139,60) 建路由器，
            // 它把煤塞进北邻 (139,59)r3 和 (138,60)r3，煤直送两台发电机，压机只分到零头）。
            if(routerExitLeadsToThief(team, item, bx, by, target, nx, ny)){
                return false;
            }
            Building built = Vars.world.build(nx, ny);
            if(built != null && built.team == team
                    && stealsBranchItem(team, item, target, targetBlock, built.block)){
                // 2x2 建筑的部分格子落在 target 内（属于目标自身占地）时不算第三方。
                Box otherBox = box(built.tile.x, built.tile.y, built.block);
                boolean overlap = false;
                for(int cx = otherBox.x0; cx <= otherBox.x1 && !overlap; cx++){
                    for(int cy = otherBox.y0; cy <= otherBox.y1; cy++){
                        if(containsPoint(target, cx, cy)){
                            overlap = true;
                            break;
                        }
                    }
                }
                if(!overlap){
                    return false;
                }
            }
            BlockPlan plan = plannedAt(team, nx, ny);
            if(plan != null && !containsPoint(target, plan.x, plan.y)
                    && stealsBranchItem(team, item, target, targetBlock, plan.block)){
                return false;
            }
        }
        return true;
    }

    /**
     * 路由器四邻 (nx,ny) 的传送带/交叉器出口，往下游走几格内会不会撞到“非目标的吃料机器”。
     *
     * 传送带 acceptItem 允许侧面进料（direction 奇偶为 1 且 minitem>0.7），所以路由器
     * 放在带子侧面也能把料塞进去；顺着带子走 ≤ 6 格，撞到 targets 之外会吃 item 的机器
     * 就算抢料。带子若反过来指向路由器本体（来路，方向相对路由器的 exit 朝回走），跳过。
     */
    private static boolean routerExitLeadsToThief(Team team, Item item, int bx, int by,
                                                 Box target, int nx, int ny) {
        Building b = Vars.world.build(nx, ny);
        BlockPlan plan = plannedAt(team, nx, ny);
        Integer rot = null;
        if(b != null && b.team == team && b.block == Blocks.conveyor){
            rot = b.rotation;
        }else if(plan != null && plan.block == Blocks.conveyor){
            rot = (int) plan.rotation;
        }else if(b != null && b.team == team && b.block == Blocks.junction){
            rot = -2; // 交叉器四向都能穿，直接看它的四邻
        }else if(plan != null && plan.block == Blocks.junction){
            rot = -2;
        }
        if(rot == null){
            return false;
        }
        if(rot >= 0){
            // 带子朝回指向路由器本体：它是进料方向，不是路由器出口。
            if(nx + d4x(rot) == bx && ny + d4y(rot) == by){
                return false;
            }
            // 传送带只能收“顺向/侧面”的料；若 (bx,by)->(nx,ny) 的方向在带子看来是背面则进不去。
            int exitDir = (nx - bx == 1) ? 0 : (ny - by == 1) ? 1 : (nx - bx == -1) ? 2 : 3;
            if(exitDir >= 0 && (exitDir + 2) % 4 == rot){
                return false;
            }
            int cx = nx, cy = ny;
            for(int step = 0; step < 6; step++){
                int tx = cx + d4x(rot), ty = cy + d4y(rot);
                if(containsPoint(target, tx, ty)){
                    return false; // 通到目标自己，是好事
                }
                Building next = Vars.world.build(tx, ty);
                if(next != null && next.team == team){
                    if(next.block == Blocks.conveyor){
                        rot = next.rotation;
                        cx = tx;
                        cy = ty;
                        continue;
                    }
                    if(next.block.group != BlockGroup.transportation
                            && next.block.acceptsItems
                            && item.id < next.block.itemFilter.length
                            && next.block.itemFilter[item.id]){
                        return true;
                    }
                    return false;
                }
                for(BlockPlan p : team.data().plans){
                    if(p.block != null && containsPoint(box(p.x, p.y, p.block), tx, ty)){
                        if(p.block.group != BlockGroup.transportation && p.block.acceptsItems
                                && item.id < p.block.itemFilter.length && p.block.itemFilter[item.id]){
                            return true;
                        }
                        return false;
                    }
                }
                // 侧面紧贴吃料机器也会侧漏：只查带子正前方的下一格以及左右一格内直接吃的。
                // 交叉器直行出口：如果正前方紧挨非目标吃料机器也算。
                if(tx != cx && ty != cy){
                    return false;
                }
                Building frontB = Vars.world.build(tx, ty);
                if(frontB != null && frontB.team == team && frontB.block.group != BlockGroup.transportation
                        && frontB.block.acceptsItems && item.id < frontB.block.itemFilter.length
                        && frontB.block.itemFilter[item.id] && !containsPoint(target, frontB.tile.x, frontB.tile.y)){
                    return true;
                }
                return false;
            }
            return false;
        }
        return false;
    }

    /** 这一格能不能放传送带（空地和矿上都行，有建筑/悬崖/深水不行）。 */
    private static boolean isFreeCell(Team team, int x, int y) {
        Tile tile = Vars.world.tile(x, y);
        if(tile == null || tile.build != null || plannedAt(team, x, y) != null){
            return false;
        }
        return Build.validPlaceIgnoreUnits(Blocks.conveyor, team, x, y, 0, true, true);
    }

    /**
     * 从已有矿线上分一路料给建筑：直接在传送带上建路由器。
     *
     * 游戏允许在传送带格上直接放路由器（同属 transportation 组、同尺寸、可替换），
     * 路由器把进来的矿轮流分给各个出口——一路继续沿主干走，一路进支线。
     * 这是路由器正确的用法（一对多分配）；合并仍然靠传送带直接对接。
     *
     * @return 是否排上了“路由器 + 支线”
     */
    static boolean branchFromBelt(Team team, Item item, Box target) {
        if(target == null){
            return false;
        }
        if(team.data().plans.size >= PLAN_LIMIT - 8){
            return false;
        }

        // 先看直接贴着目标的同物品矿线格：能在正交相邻格直接放路由器时不用拉支线，
        // 不会把旁边的空格占掉（例如给 2x2 熔炉/窑炉留位置）。扫描顺序里对角格更早，
        // 没这一步会优先在斜角放路由器再拖一格支线。
        if(tryDirectBranch(team, item, target)){
            return true;
        }

        int cx = centerX(target);
        int cy = centerY(target);
        // 分不出来时给出原因（每 30 秒最多记一次），否则只能看到“石墨一直是 0”。
        int lanesSeen = 0;
        String failNote = null;
        boolean tooLong = false;
        boolean rejected = false;
        boolean budgetOut = false;

        // 先收集半径内所有已建成的同物品带子。满流量的格子排在前面：
        // 已经被上游路由器分过的带子只剩几分之一的料，压机接上去 300 秒只拿到 1 个煤
        // （Fork 实测石墨一直是 0）。宁可多铺几格支线，也要从主干满流量处分。
        List<int[]> lanes = new ArrayList<>();
        for(int radius = 1; radius <= BELT_BRANCH_RADIUS; radius++){
            for(int dx = -radius; dx <= radius; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius){
                        continue;
                    }

                    int bx = cx + dx, by = cy + dy;
                    if(BeltLedger.itemAt(team, bx, by) != item){
                        continue;
                    }
                    // 只换已经建成的传送带：计划里的带子还没落地，换掉会让那条规划失效。
                    Building built = Vars.world.build(bx, by);
                    if(built == null || built.team != team || built.block != Blocks.conveyor){
                        continue;
                    }
                    lanes.add(new int[]{bx, by});
                }
            }
        }
        lanes.sort((a, b) -> {
            boolean splitA = laneSplitUpstream(team, a[0], a[1]);
            boolean splitB = laneSplitUpstream(team, b[0], b[1]);
            if(splitA != splitB){
                return splitA ? 1 : -1;
            }
            int da = Math.abs(a[0] - cx) + Math.abs(a[1] - cy);
            int db = Math.abs(b[0] - cx) + Math.abs(b[1] - cy);
            return Integer.compare(da, db);
        });

        for(int[] lane : lanes){
            int bx = lane[0], by = lane[1];
            lanesSeen++;
            // 不把路由器挨着路由器放：连续路由器会互相来回弹物品（Fork 实测
            // 三个路由器连成竖线，第二台发电机一直收不到煤）。留一格传送带隔开。
            if(nearRouter(team, bx, by)){
                continue;
            }
            if(!beltTerminusFeedingFactory(team, bx, by)
                    || !branchHubFeedsOnlyTarget(team, item, bx, by, target)){
                continue;
            }

            // 这格带子正下游已经紧贴一台同类建筑、并准备直接从里取料时，
            // 再在它前面放路由器会把上一条分线顶掉，跳过：
            // 只查“下一格是不是路由器/交叉器”，以及“上一格（上游）已经用掉出口”。
            Integer front = builtBeltRotation(team, bx, by);
            if(front == null){
                continue;
            }
            int fx = bx + d4x(front), fy = by + d4y(front);
            Building down = Vars.world.build(fx, fy);
            if(down != null && down.team == team
                    && (down.block == Blocks.router || down.block == Blocks.junction)){
                continue;
            }
            if(existingFeedHits(team, item, target)){
                continue;
            }

            Box hub = box(bx, by, Blocks.router);

            // 建筑就贴着这格带子：换成路由器，靠它直接把料喂进旁边的机器。
            // 但路由器是“一对多分配”：它会把一半料继续送给同一条主干的下游。
            // 如果下游只有核心（或别的还会收料的建筑），对着同一物品再放一台机器时
            // 路由器会把料分给两侧，最后整条核心库存见底（Fork 实测：煤 127→0）。
            // 这种情况要走专用支线，让这台带子只朝目标分流，不再碰主干下游。
            if(touches(target, hub) && (routerIsExclusiveTo(team, item, bx, by, target)
                    || isGeneratorBox(team, target)) && routerSafeNextTo(team, bx, by)){
                if(!Actuator.queue(team, Blocks.router, bx, by, 0)){
                    continue;
                }
                BeltLedger.clearCell(team, bx, by);
                Log.info("[mindustry-ai] @ @ 从主干分线：路由器 (@, @) 直接贴工厂",
                        team.name, item.name, bx, by);
                JsonlLog.event("belt-branch", "team", team.name, "item", item.name,
                        "x", bx, "y", by, "conveyors", 0);
                return true;
            }

            LayoutPlanner.Result plan = planConveyor(team, item, target, hub);
            if(plan == null){
                // 本轮布线额度用完：不能直接放弃后面所有候选，
                // 否则沙线先失败几次把额度吃光，紧接着的煤线永远分不出来（Fork 实测熔炉一直缺煤）。
                budgetOut = true;
                break;
            }
            if(!plan.ok){
                failNote = plan.note;
                continue;
            }
            if(plan.length > BELT_BRANCH_MAX){
                tooLong = true;
                continue;
            }
            if(!canApplyConveyorPlan(team, item, plan)){
                rejected = true;
                continue;
            }

            if(!Actuator.queue(team, Blocks.router, bx, by, 0)){
                continue;
            }
            if(!applyConveyorPlan(team, item, plan, "分线")){
                removePlannedAt(team, bx, by);
                continue;
            }

            // 这一格从“运这种矿的带子”变成长着路由器的节点。
            BeltLedger.clearCell(team, bx, by);
            Log.info("[mindustry-ai] @ @ 从主干分线：路由器 (@, @) -> 支线 @ 格",
                    team.name, item.name, bx, by, plan.length);
            JsonlLog.event("belt-branch", "team", team.name, "item", item.name,
                    "x", bx, "y", by, "conveyors", plan.length);
            return true;
        }

        String reason = lanesSeen == 0 ? "半径 " + BELT_BRANCH_RADIUS + " 内没有已建成的" + item.name + "带子"
                : budgetOut ? "本轮布线额度用完"
                : failNote != null ? "布线失败：" + failNote
                : tooLong ? "支线超过 " + BELT_BRANCH_MAX + " 格"
                : rejected ? "计划校验不通过"
                : "路由器/支线下单失败";
        // 工单 04：分线失败事件（坐标用参考目标左上角；未开 serverTest 时为空操作）。
        // 复盘 09（规则 12）：事件照实喂给死锁判定；限频只挡日志，且键用真实原因
        // （与 DeadlockRules 的 (坐标, 原因) 口径一致）。
        mindustryai.server.DeadlockDetector.noteRouteFail(team, "分线-" + item.name,
                target.x0(), target.y0(), reason);
        if(routeWarnThrottle.allow(target.x0(), target.y0(), reason, gameTick())){
            Log.warn("[mindustry-ai] @ @ 从主干分线失败：@（扫描到 @ 格带子）",
                    team.name, item.name, reason, lanesSeen);
        }
        return false;
    }

    /**
     * 这格附近是不是已经有路由器（切比雪夫距离 ≤ 2，即正交贴脸或隔 1 格也算）。
     *
     * 隔 1 格的两台路由器只要中间那条传送带朝其中一台开口（例如 (139,59)r3 朝上对着
     * 发电机、同时又接 (140,59) 来的料），就会把两台路由器串成“弹料环/互抢出口”；
     * 拉大到 ≤2 格后，两台分线路由器之间至少隔 2 格普通带子，不会互相抢料。
     */
    private static boolean nearRouter(Team team, int x, int y) {
        for(int d = 0; d < 4; d++){
            int nx = x + d4x(d), ny = y + d4y(d);
            Building built = Vars.world.build(nx, ny);
            if(built != null && built.team == team && built.block == Blocks.router){
                return true;
            }
            BlockPlan plan = plannedAt(team, nx, ny);
            if(plan != null && plan.block == Blocks.router){
                return true;
            }
        }
        return false;
    }

    /**
     * 这格带子里的料是不是已经被上游路由器分过（不是满流量）。
     *
     * 路由器一对多分配，下游每多一级就再砍一半；从这种带子上再分线，
     * 压机/熔炉只能拿到零头（Fork 实测压机 300 秒只拿到 1 个煤）。
     * 沿上游走到钻机/空地/汇流算满流量，走到路由器算被分过。
     */
    private static boolean laneSplitUpstream(Team team, int x, int y) {
        HashSet<Long> seen = new HashSet<>();
        int cx = x, cy = y;
        for(int steps = 0; steps < 24; steps++){
            long key = ((long)cx << 32) ^ (cy & 0xffffffffL);
            if(!seen.add(key)){
                return false;
            }

            int upX = -1, upY = -1, ups = 0;
            for(int d = 0; d < 4; d++){
                int nx = cx + d4x(d), ny = cy + d4y(d);
                Building built = Vars.world.build(nx, ny);
                if(built != null && built.team == team){
                    if(built.block == Blocks.router){
                        return true;
                    }
                    if(built.block.group == BlockGroup.drills){
                        return false;
                    }
                }
                BlockPlan planned = plannedAt(team, nx, ny);
                if(planned != null && planned.block == Blocks.router){
                    return true;
                }
                Integer rotation = builtBeltRotation(team, nx, ny);
                if(rotation != null && nx + d4x(rotation) == cx && ny + d4y(rotation) == cy){
                    ups++;
                    upX = nx;
                    upY = ny;
                }
            }

            // 0：上游是钻机/路由器/空地（已在上面判过）；2+：汇流，流量够。
            if(ups != 1){
                return false;
            }
            cx = upX;
            cy = upY;
        }
        return false;
    }

    /** 目标正旁边（正交相邻）有同物品矿线格时，直接把那一格换成路由器。 */
    private static boolean tryDirectBranch(Team team, Item item, Box target) {
        for(int x = target.x0 - 1; x <= target.x1 + 1; x++){
            for(int y = target.y0 - 1; y <= target.y1 + 1; y++){
                if(x >= target.x0 && x <= target.x1 && y >= target.y0 && y <= target.y1){
                    continue;
                }
                if(!adjacentTo(x, y, target)){
                    continue;
                }
                if(BeltLedger.itemAt(team, x, y) != item){
                    continue;
                }
                Building built = Vars.world.build(x, y);
                if(built == null || built.team != team || built.block != Blocks.conveyor){
                    continue;
                }
                boolean generator = isGeneratorBox(team, target);
                int fx = x + d4x(built.rotation), fy = y + d4y(built.rotation);
                Building down = Vars.world.build(fx, fy);
                if(!generator && down != null && down.team == team
                        && (down.block == Blocks.router || down.block == Blocks.junction)){
                    continue;
                }
                if(nearRouter(team, x, y)){
                    continue;
                }
                // 发电机直贴分线也不能换掉别的工厂支线末格，或贴着别的吃这种料的工厂抢料。
                if(!beltTerminusFeedingFactory(team, x, y)
                        || !branchHubFeedsOnlyTarget(team, item, x, y, target)){
                    continue;
                }
                Box hub = box(x, y, Blocks.router);
                if(!touches(target, hub)){
                    continue;
                }
                if(!routerIsExclusiveTo(team, item, x, y, target) && !generator){
                    continue;
                }
                if(!routerSafeNextTo(team, x, y)){
                    continue;
                }
                if(!Actuator.queue(team, Blocks.router, x, y, 0)){
                    continue;
                }
                BeltLedger.clearCell(team, x, y);
                Log.info("[mindustry-ai] @ @ 从主干分线：路由器 (@, @) 直接贴工厂",
                        team.name, item.name, x, y);
                JsonlLog.event("belt-branch", "team", team.name, "item", item.name,
                        "x", x, "y", y, "conveyors", 0);
                return true;
            }
        }
        return false;
    }

    /**
     * 路由器放在 (bx,by) 安不安全：它四周不能贴着任何会输出物品的工厂。
     *
     * 会输出物品的工厂（压机/熔炉/窑炉…）dump 产物时会把产物塞进四周任意
     * 能收料的邻居，路由器容量只有 1 且不认物品，一旦被产物占住就再也收不到原料。
     * Passage 种子 42 600 秒实测：给发电机 (137,63) 供煤的路由器 (138,63) 紧贴压机 (138,64)，
     * 被压机 dump 的 graphite=1 占死，煤进不来、压机效率 0，核心石墨一直是 1
     * （压机上游煤带上还积着 3 个煤）。只查目标建筑本身不够：路由器是给发电机供煤的，
     * 祸首却是旁边另一台压机。
     */
    private static boolean routerSafeNextTo(Team team, int bx, int by) {
        for(int d = 0; d < 4; d++){
            int nx = bx + d4x(d), ny = by + d4y(d);
            Building built = Vars.world.build(nx, ny);
            if(built != null && built.team == team && built.block.outputsItems()){
                return false;
            }
        }
        for(BlockPlan plan : team.data().plans){
            if(plan.block == null || !plan.block.outputsItems()){
                continue;
            }
            Box box = box(plan.x, plan.y, plan.block);
            if(touches(box(bx, by, Blocks.router), box)){
                return false;
            }
        }
        return true;
    }

    /** 目标盒子是不是一台燃烧发电机（不会 dump 产物，可以直接贴着主干放路由器供煤）。 */
    private static boolean isGeneratorBox(Team team, Box target) {
        for(Building building : team.data().buildings){
            if(building.block == Blocks.combustionGenerator
                    && building.tile.x == target.x0 && building.tile.y == target.y0){
                return true;
            }
        }
        for(BlockPlan plan : team.data().plans){
            if(plan.block == Blocks.combustionGenerator
                    && plan.x == target.x0 && plan.y == target.y0){
                return true;
            }
        }
        return false;
    }

    /**
     * 目标建筑是不是已经接上了这种物品的输入线。
     *
     * 必须按物品判断：熔炉/窑炉要两种料，已经接了沙线不代表煤也接好了；
     * 原来传 null 检查“有没有任意输入”，结果煤分支永远被跳过（熔炉抱着 10 沙空转）。
     */
    private static boolean existingFeedHits(Team team, Item item, Box target) {
        return hasInput(team, target, item);
    }

    /**
     * 在 bx,by 建路由器后，它是否只给目标机器分流（不会把主干下游也当成出口）。
     *
     * 走主干下游最多 32 格：下游如果直接进核心、任何会收这种物品的建筑、或再连到
     * 别的传送带，路由器就会把一半物品送给它。只有下游“断头”的路由器才适合
     * 直接贴工厂；否则要另走支线并在交点换交叉器（交叉器会把支线只送往目标）。
     */
    private static boolean routerIsExclusiveTo(Team team, Item item, int bx, int by, Box target) {
        int x = bx, y = by;
        for(int steps = 0; steps < 32; steps++){
            Integer rotation = builtBeltRotation(team, x, y);
            if(rotation == null){
                return true;
            }
            int nx = x + d4x(rotation), ny = y + d4y(rotation);
            // 到目标建筑本体为止：这块就是终点了。
            if(containsPoint(target, nx, ny)){
                return true;
            }
            Building next = Vars.world.build(nx, ny);
            if(next != null && next.team == team){
                if(next.block == Blocks.conveyor){
                    // 下游继续走传送带：这条带子至少还有一个出口。
                    return false;
                }
                // 路由器/交叉器/桥接/核心/工厂都不是终点。
                return false;
            }
            // 空地：下游断了（可能还在建），不会分流。
            return true;
        }
        return false;
    }

    private static boolean containsPoint(Box box, int x, int y) {
        return x >= box.x0 && x <= box.x1 && y >= box.y0 && y <= box.y1;
    }

    /**
     * 给加工建筑接一种料：优先从已有矿线分线（传送带上建路由器），
     * 分不出来再开一条新矿线。
     *
     * @return 已排计划或已经接好时返回 true
     */
    static boolean feedStructure(Team team, Block block, Item item) {
        Box target = structureMissingInput(team, block, item);
        if(target == null){
            return true;
        }
        if(branchFromBelt(team, item, target)){
            return true;
        }
        if(!team.data().plans.isEmpty()){
            return true;
        }
        mineInputLine(team, block, item);
        return !hasMissingInput(team, block, item);
    }

    /**
     * 只在建筑附近找同物品矿线分线，分不到就返回 false。
     *
     * 共用料（煤）用这个：主干已经有一条煤线时，再为每台机器单开一条煤线
     * 会重复吃铜，不如等附近能分线。
     */
    static boolean feedStructureNearby(Team team, Block block, Item item) {
        Box target = structureMissingInput(team, block, item);
        if(target == null){
            return true;
        }
        return branchFromBelt(team, item, target);
    }

    /**
     * 物流兜底：只补建造，不直接给工厂喂料。
     *
     * 依次检查硅熔炉的沙/煤、压机的煤、地面工厂的硅，缺哪条就重铺哪条矿线；
     * 线已经接好时 {@code mineInputLine} 不会排队，所以不会重复加钻机。
     */
    private static void unstickLogistics(Team team) {
        mineInputLine(team, Blocks.siliconSmelter, Items.sand);
        if(team.data().plans.isEmpty()){
            mineInputLine(team, Blocks.siliconSmelter, Items.coal);
        }
        if(team.data().plans.isEmpty()){
            mineInputLine(team, Blocks.graphitePress, Items.coal);
        }
        if(team.data().plans.isEmpty()){
            mineInputLine(team, Blocks.groundFactory, Items.silicon);
        }

        if(!team.data().plans.isEmpty()){
            Log.info("[mindustry-ai] @ 物流兜底：重新补建造矿线 @ 条", team.name, team.data().plans.size);
            JsonlLog.event("logistics-fallback", "team", team.name, "plans", team.data().plans.size);
        }
    }

    // ---------------- 水线：玻璃窑炉 -> 抽水泵 -> 蒸汽发电机 ----------------

    /** 地图上有没有可抽的水面；结果按核心位置缓存。 */
    private static boolean waterAvailable(CoreBuild core) {
        return waterTile(core) != -1;
    }

    private static int waterTile(CoreBuild core) {
        int cx = core.tile.x, cy = core.tile.y;
        if(waterScanned && waterCoreX == cx && waterCoreY == cy){
            return waterPacked;
        }

        waterScanned = true;
        waterCoreX = cx;
        waterCoreY = cy;
        waterPacked = -1;

        outer:
        for(int radius = 6; radius <= 56; radius++){
            for(int dx = -radius; dx <= radius; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius){
                        continue;
                    }
                    Tile tile = Vars.world.tile(cx + dx, cy + dy);
                    if(tile != null && tile.floor().liquidDrop == Liquids.water){
                        waterPacked = GridPathfinder.pack(tile.x, tile.y);
                        break outer;
                    }
                }
            }
        }

        return waterPacked;
    }

    /** 玻璃窑炉：导管需要玻璃，所以在建水泵前先用沙 + 铅烧玻璃。 */
    /** 贴着任意一个已有电力节点放建筑；节点的四边可能被别的建筑占满。 */
    private static boolean placeStructureNearAnyNode(Team team, Block block,
                                                     boolean touch, int minRadius, int maxRadius) {
        if(structureBox(team, block) != null){
            return true;
        }
        for(Box node : structureBoxes(team, Blocks.powerNode)){
            if(placeStructure(team, node, block, touch, minRadius, maxRadius)){
                return true;
            }
        }
        return false;
    }

    /**
     * 玻璃窑炉：2x2、0.6 电力、沙 + 铅 -> 玻璃，不吃水。
     * 源码里只有抽水泵和蒸汽发电机需要水，窑炉本身不需要。
     */
    private static boolean ensureKiln(Team team) {
        // 窑炉需要接电，必须贴着电力节点建。
        return placeStructureNearAnyNode(team, Blocks.kiln, true, 1, 4);
    }

    private static boolean kilnInput(Team team, CoreBuild core, Item item) {
        Box kiln = structureBox(team, Blocks.kiln);
        if(kiln == null){
            return true;
        }
        if(hasInput(team, kiln, item)){
            return true;
        }
        return mineToBox(team, item, kiln);
    }

    private static boolean kilnOutput(Team team, CoreBuild core) {
        if(structureBox(team, Blocks.kiln) == null){
            return true;
        }
        return connectStructures(team, Blocks.kiln, box(core.tile.x, core.tile.y, core.block));
    }

    /** 抽水泵必须放在真实水面格上。 */
    private static boolean ensurePump(Team team, CoreBuild core) {
        int packed = waterTile(core);
        if(packed == -1){
            return true;
        }
        if(structureBox(team, Blocks.mechanicalPump) != null){
            return true;
        }
        // 没有窑炉就说明玻璃线已经跳过，别让水泵空等玻璃。
        if(structureBox(team, Blocks.kiln) == null){
            return true;
        }
        // 机械泵需要 10 玻璃，先等窑炉把玻璃送进核心，避免计划卡在缺料。
        if(core.items.get(Items.metaglass) < 12){
            return false;
        }

        int x = GridPathfinder.x(packed), y = GridPathfinder.y(packed);
        if(!Build.validPlaceIgnoreUnits(Blocks.mechanicalPump, team, x, y, 0, true, true)){
            return false;
        }
        if(Actuator.overlapsPlanned(team, Blocks.mechanicalPump, x, y)){
            return false;
        }
        if(!Actuator.queue(team, Blocks.mechanicalPump, x, y, 0)){
            return false;
        }

        Log.info("[mindustry-ai] @ 规划抽水泵 (@, @)", team.name, x, y);
        JsonlLog.event("water-pump", "team", team.name, "x", x, "y", y);
        return true;
    }

    private static boolean ensureSteamGenerator(Team team, CoreBuild core) {
        if(structureBox(team, Blocks.steamGenerator) != null){
            return true;
        }
        // 蒸汽发电机要水；没有水面时直接跳过，别建一台永远不工作的发电机。
        if(!waterAvailable(core)){
            Log.info("[mindustry-ai] @ 没有水面，跳过蒸汽发电机", team.name);
            JsonlLog.event("water-none", "team", team.name);
            return true;
        }
        // 蒸汽发电机是电源，必须贴着电力节点才能把电送进电网。
        return placeStructureNearAnyNode(team, Blocks.steamGenerator, true, 1, 3);
    }

    private static boolean ensureWaterPipe(Team team, CoreBuild core) {
        Box pump = structureBox(team, Blocks.mechanicalPump);
        Box generator = structureBox(team, Blocks.steamGenerator);
        if(pump == null || generator == null){
            return true;
        }
        // 两端都已经有水管就别重复铺线，否则维护阶段会一圈一圈加并行管道。
        if(hasAdjacentBlock(team, pump, Blocks.conduit)
                && hasAdjacentBlock(team, generator, Blocks.conduit)){
            return true;
        }
        if(core.items.get(Items.metaglass) < 20){
            return false;
        }
        return connectBoxes(team, null, pump, generator, Blocks.conduit, "水管 抽水泵 -> 蒸汽发电机");
    }

    // ---------------- 前线：电网前推 + 电弧炮群 ----------------

    /** 朝敌方核心方向前推电网，最多推到离核心 12 格。 */
    private static boolean ensureFrontPower(Team team, CoreBuild core) {
        Seq<Box> nodes = structureBoxes(team, Blocks.powerNode);
        if(nodes.isEmpty()){
            return false;
        }

        float[] direction = frontDirection(team, core);
        int placed = 0;

        for(int step = 0; step < 2; step++){
            Box front = farthestNode(nodes, core, direction[0], direction[1]);
            if(front == null){
                return false;
            }
            if(projection(front, core, direction[0], direction[1]) >= FRONT_DISTANCE){
                return true;
            }

            boolean ok = false;
            for(int attempt = 0; attempt < 12 && !ok; attempt++){
                // 先试正前方一格：节点相邻会直接并进同一张电网，不依赖连线数量。
                int advance = 1 + attempt / 4;
                int lateral = attempt == 0 ? 0 : ((attempt - 1) % 3) - 1;
                int x = Math.round(centerX(front) + direction[0] * advance - direction[1] * lateral);
                int y = Math.round(centerY(front) + direction[1] * advance + direction[0] * lateral);

                if(!Build.validPlaceIgnoreUnits(Blocks.powerNode, team, x, y, 0, true, true)){
                    continue;
                }
                if(Actuator.overlapsPlanned(team, Blocks.powerNode, x, y)){
                    continue;
                }
                if(!Actuator.queue(team, Blocks.powerNode, x, y, 0)){
                    continue;
                }

                nodes.add(box(x, y, Blocks.powerNode));
                placed++;
                ok = true;
            }
            if(!ok){
                break;
            }
        }

        if(placed == 0){
            Log.info("[mindustry-ai] @ 前方被地形挡住，电网停在当前位置", team.name);
            return true;
        }

        Box front = farthestNode(nodes, core, direction[0], direction[1]);
        return front != null && projection(front, core, direction[0], direction[1]) >= FRONT_DISTANCE;
    }

    /**
     * 前线防御墙：朝敌方核心方向、离核心 9 格处拉一条 10 格宽的墙线，
     * 中间留 3 格门给己方地面单位出入。钛够 60 时用钛墙，否则用铜墙。
     */
    private static boolean ensureFrontWalls(Team team, CoreBuild core) {
        int count = wallCount(team);
        if(count >= WALL_TARGET){
            return true;
        }

        float[] direction = frontDirection(team, core);
        float perpX = -direction[1], perpY = direction[0];
        Block wall = core.items.get(Items.titanium) >= 60
                ? Blocks.titaniumWall : Blocks.copperWall;
        int cx = core.tile.x, cy = core.tile.y;
        int distance = 9;
        int placed = 0;

        for(int offset = -8; offset <= 8; offset++){
            if(Math.abs(offset) <= 1){
                continue;
            }

            int x = Math.round(cx + direction[0] * distance + perpX * offset);
            int y = Math.round(cy + direction[1] * distance + perpY * offset);
            if(!Build.validPlaceIgnoreUnits(wall, team, x, y, 0, true, true)){
                continue;
            }
            if(Actuator.overlapsPlanned(team, wall, x, y)){
                continue;
            }
            if(Actuator.queue(team, wall, x, y, 0)){
                placed++;
                if(count + placed >= WALL_TARGET){
                    break;
                }
            }
        }

        if(placed > 0){
            Log.info("[mindustry-ai] @ 规划前线防御墙 @ 段", team.name, placed);
            JsonlLog.event("front-wall", "team", team.name, "blocks", placed,
                    "material", wall.name);
        }
        return placed > 0 && wallCount(team) >= WALL_TARGET;
    }

    private static int wallCount(Team team) {
        return countStructures(team, Blocks.copperWall)
                + countStructures(team, Blocks.titaniumWall);
    }

    /** 在前推电网的节点旁边建电弧炮群。 */
    private static boolean ensureFrontArcs(Team team, CoreBuild core) {
        int missing = ARC_TARGET - countStructures(team, Blocks.arc);
        if(missing <= 0){
            return true;
        }
        return placeStructures(team, frontReference(team, core), Blocks.arc, true, 1, 3,
                Math.min(missing, BATCH)) > 0
                && countStructures(team, Blocks.arc) >= ARC_TARGET;
    }

    /** 前线参考点：朝敌方核心方向最远的电力节点。 */
    private static Box frontReference(Team team, CoreBuild core) {
        float[] direction = frontDirection(team, core);
        Box front = farthestNode(structureBoxes(team, Blocks.powerNode), core,
                direction[0], direction[1]);
        return fallback(front, core);
    }

    private static Box farthestNode(Seq<Box> nodes, CoreBuild core, float dirX, float dirY) {
        Box best = null;
        float bestProjection = -Float.MAX_VALUE;

        for(Box node : nodes){
            float value = projection(node, core, dirX, dirY);
            if(value > bestProjection){
                bestProjection = value;
                best = node;
            }
        }
        return best;
    }

    private static float projection(Box box, CoreBuild core, float dirX, float dirY) {
        return (centerX(box) - core.tile.x) * dirX + (centerY(box) - core.tile.y) * dirY;
    }

    /** 朝敌方核心的单位方向；没有敌方核心时朝地图中心。 */
    private static float[] frontDirection(Team team, CoreBuild core) {
        Building enemy = nearestEnemyCore(team, core);
        float dx, dy;

        if(enemy != null){
            dx = enemy.x - core.x;
            dy = enemy.y - core.y;
        }else{
            dx = Vars.world.width() * Vars.tilesize / 2f - core.x;
            dy = Vars.world.height() * Vars.tilesize / 2f - core.y;
        }

        float length = (float)Math.sqrt(dx * dx + dy * dy);
        if(length < 1f){
            return new float[]{1f, 0f};
        }
        return new float[]{dx / length, dy / length};
    }

    private static @Nullable Building nearestEnemyCore(Team team, CoreBuild core) {
        Building best = null;
        float bestDistance = Float.MAX_VALUE;

        for(Building building : Vars.indexer.getEnemy(team, BlockFlag.core)){
            float distance = building.dst2(core);
            if(distance < bestDistance){
                bestDistance = distance;
                best = building;
            }
        }
        return best;
    }

    // ---------------- 钛矿线 ----------------

    private static boolean ensureTitaniumLine(Team team, CoreBuild core) {
        if(!hasTitaniumNear(core)){
            Log.info("[mindustry-ai] @ 附近没有钛矿，跳过钛矿线", team.name);
            JsonlLog.event("titanium-none", "team", team.name);
            return true;
        }
        return mineToBox(team, Items.titanium, box(core.tile.x, core.tile.y, core.block),
                Blocks.pneumaticDrill);
    }

    private static boolean hasTitaniumNear(CoreBuild core) {
        int cx = core.tile.x, cy = core.tile.y;
        if(titaniumCoreX == cx && titaniumCoreY == cy){
            return titaniumFound;
        }

        titaniumCoreX = cx;
        titaniumCoreY = cy;
        titaniumFound = false;

        outer:
        for(int radius = 2; radius <= 55; radius++){
            for(int dx = -radius; dx <= radius; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius){
                        continue;
                    }
                    Tile tile = Vars.world.tile(cx + dx, cy + dy);
                    if(tile != null && tile.drop() == Items.titanium){
                        titaniumFound = true;
                        break outer;
                    }
                }
            }
        }
        return titaniumFound;
    }

    // ---------------- 局势反应 ----------------

    /** 每 120 tick 采样一次局势，按优先级插队补建，一次只做一个动作。 */
    private static void ensureReactive(Team team, CoreBuild core) {
        if(!ModSettings.militaryEnabled()){
            return;
        }
        if(stage < REACTIVE_STAGE || !reactionTimer.get(0, 120f)){
            return;
        }
        if(team.data().plans.size >= PLAN_LIMIT){
            return;
        }

        int enemyAir = countEnemies(team, core, Observer.THREAT_RADIUS, true);
        int enemyGround = countEnemies(team, core, Observer.THREAT_RADIUS, false);

        situation = BuildSituation.decide(new BuildSituation.Inputs(
                enemyAir, enemyGround, powerSatisfaction(team), hasPoweredConsumer(team),
                core.wasRecentlyDamaged(),
                countStructures(team, Blocks.duo), countStructures(team, Blocks.scatter),
                core.items.get(Items.silicon), core.items.get(Items.graphite)));

        Box coreBox = box(core.tile.x, core.tile.y, core.block);

        switch(situation){
            case ANTI_AIR -> {
                if(ModSettings.defenseEnabled()){
                    placeStructures(team, coreBox, Blocks.scatter, false, 3, 7, 2);
                }
            }
            case GROUND_DEFENSE -> {
                if(ModSettings.defenseEnabled()){
                    placeStructures(team, coreBox, Blocks.duo, false, 2, 6,
                            Math.min(2, Math.max(1, DUO_TARGET - countStructures(team, Blocks.duo))));
                }
            }
            case POWER -> {
                ensureGenerators(team, core,
                        Math.min(countStructures(team, Blocks.combustionGenerator) + 2, POWER_CAP));
                // 太阳能不烧煤，缺电时顺手补几块，减轻电池消耗。
                ensureStructuresNearNodes(team, Blocks.solarPanel, SOLAR_TARGET);
            }
            case ECONOMY -> {
                if(countAllDrills(team) < DRILL_CAP){
                    ensureEconomy(team, core, coreBox);
                }
            }
            default -> {
            }
        }
    }

    /** 统计核心附近的敌方单位；air 为 true 时只数空中单位，否则只数地面单位。 */
    private static int countEnemies(Team team, CoreBuild core, float radius, boolean air) {
        int[] count = {0};
        Units.nearbyEnemies(team, core.x, core.y, radius, unit -> {
            if(unit.isValid() && unit.isFlying() == air){
                count[0]++;
            }
        });
        return count[0];
    }

    /** 吃电建筑的平均供电满足率；没有吃电建筑时视为电力充足。 */
    private static float powerSatisfaction(Team team) {
        float sum = 0f;
        int count = 0;

        for(Building building : team.data().buildings){
            if(building.power != null && building.block.consPower != null
                    && building.block.consPower.usage > 0f){
                sum += building.power.status;
                count++;
            }
        }
        return count == 0 ? 1f : sum / count;
    }

    private static boolean hasPoweredConsumer(Team team) {
        for(Building building : team.data().buildings){
            if(building.power != null && building.block.consPower != null
                    && building.block.consPower.usage > 0f){
                return true;
            }
        }
        return false;
    }

    /** 缺料：先补齐熔炉/压机缺的输入线，输入都齐了再加一台同类建筑。 */
    private static void ensureEconomy(Team team, CoreBuild core, Box coreBox) {
        int silicon = core.items.get(Items.silicon);
        int graphite = core.items.get(Items.graphite);

        if(silicon <= graphite){
            Box smelter = structureMissingInput(team, Blocks.siliconSmelter, Items.sand, Items.coal);
            if(smelter != null){
                // 熔炉缺料：先补缺的那一种，再退回固定顺序。
                if(!hasInput(team, smelter, Items.sand)
                        && mineToBox(team, Items.sand, smelter)){
                    return;
                }
                if(!hasInput(team, smelter, Items.coal)){
                    mineToBox(team, Items.coal, smelter);
                }
                return;
            }
            if(countStructures(team, Blocks.siliconSmelter) < ECONOMY_SMELTER_CAP){
                placeStructures(team, coreBox, Blocks.siliconSmelter, true, 1, 6, 1);
            }
            return;
        }

        Box press = structureMissingInput(team, Blocks.graphitePress, Items.coal);
        if(press != null && mineToBox(team, Items.coal, press)){
            return;
        }
        if(countStructures(team, Blocks.graphitePress) < ECONOMY_PRESS_CAP){
            placeStructures(team, coreBox, Blocks.graphitePress, true, 1, 6, 1);
        }
    }

    // ---------------- 双管炮、工厂与多钻头 ----------------

    /** 给还缺弹药的炮塔接一条供弹线；全部接满时返回 true。 */
    private static boolean feedTurrets(Team team, Block turret, Item item) {
        Seq<Box> need = new Seq<>();
        for(Box box : structureBoxes(team, turret)){
            if(!hasInput(team, box, item)){
                need.add(box);
            }
        }
        if(need.isEmpty()){
            return true;
        }

        // 多台炮塔围着一个路由器，只开一口矿、接一条弹药线。
        if(feedCluster(team, need, item)){
            return true;
        }

        Box target = structureMissingInput(team, turret, item);
        if(target == null){
            return true;
        }
        if(!feedFromDrill(team, item, target)){
            return false;
        }
        // 排队后计划也算输入，重新检查一遍确认所有炮塔都接上了。
        return structureMissingInput(team, turret, item) == null;
    }

    /**
     * 从已有的钻机拉一条传送带供料；没有对应矿种的钻机时，就地开一口新矿。
     * 钻机可以同时向多个方向输出，接供弹线比重新开矿便宜得多。
     */
    private static boolean feedFromDrill(Team team, Item item, Box target) {
        Box drill = nearestDrill(team, item, target);
        if(drill != null && connectBoxes(team, item, drill, target, Blocks.conveyor,
                "供料 " + item.name)){
            return true;
        }
        return mineToBox(team, item, target);
    }

    private static @Nullable Box nearestDrill(Team team, Item item, Box target) {
        Box best = null;
        float bestDistance = Float.MAX_VALUE;
        int tx = centerX(target), ty = centerY(target);

        for(Building building : team.data().buildings){
            if(building.block.group != BlockGroup.drills
                    || !drillDrops(building.block, building.tile.x, building.tile.y, item)){
                continue;
            }
            float dx = building.tile.x - tx, dy = building.tile.y - ty;
            float distance = dx * dx + dy * dy;
            if(distance < bestDistance){
                bestDistance = distance;
                best = box(building.tile.x, building.tile.y, building.block);
            }
        }
        return best;
    }

    /**
     * 统计某种矿的钻头数量（不管塞没塞满）；回本门槛这类判断要用它。
     *
     * {@link #countDrills} 会跳过“塞满且没有出料口”的钻机，那种钻机相当于不存在；
     * 但“塞满且已经连着带子”的钻机是真的存在——只是线堵了，不能当成 0 台
     * 再给它拉一条新线。
     */
    private static int countDrillsRaw(Team team, Item item, @Nullable Block only) {
        int count = 0;
        for(Building building : team.data().buildings){
            if(building.block.group != BlockGroup.drills) continue;
            if(only != null && building.block != only) continue;
            if(drillOutput(building.block, building.tile.x, building.tile.y) == item){
                count++;
            }
        }
        for(BlockPlan plan : team.data().plans){
            if(plan.block == null || plan.block.group != BlockGroup.drills) continue;
            if(only != null && plan.block != only) continue;
            if(drillOutput(plan.block, plan.x, plan.y) == item){
                count++;
            }
        }
        return count;
    }

    /** 统计某种矿的钻头数量；only 不为空时只统计指定钻机。 */
    static int countDrills(Team team, Item item, @Nullable Block only) {
        int count = 0;

        for(Building building : team.data().buildings){
            if(building.block.group != BlockGroup.drills){
                continue;
            }
            if(only != null && building.block != only){
                continue;
            }
            if(drillDrops(building.block, building.tile.x, building.tile.y, item)){
                count++;
            }
        }
        for(BlockPlan plan : team.data().plans){
            if(plan.block == null || plan.block.group != BlockGroup.drills){
                continue;
            }
            if(only != null && plan.block != only){
                continue;
            }
            if(drillDrops(plan.block, plan.x, plan.y, item)){
                count++;
            }
        }
        return count;
    }

    /** 钻机实际产出哪种矿：和游戏一致，按覆盖格数取最多的那种（平手取先遇到的）。 */
    private static @Nullable Item drillOutput(Block block, int x, int y) {
        // 已经建成的钻机直接读游戏算好的主矿，避免“压着 3 格废料、1 格沙”被当成沙钻。
        Building built = Vars.world.build(x, y);
        if(built instanceof DrillBuild drill && drill.dominantItem != null){
            return drill.dominantItem;
        }

        Box area = box(x, y, block);
        Item best = null;
        int bestCount = 0;
        for(int tx = area.x0; tx <= area.x1; tx++){
            for(int ty = area.y0; ty <= area.y1; ty++){
                Tile tile = Vars.world.tile(tx, ty);
                if(tile == null || tile.drop() == null){
                    continue;
                }
                Item drop = tile.drop();
                int count = 0;
                for(int ux = area.x0; ux <= area.x1; ux++){
                    for(int uy = area.y0; uy <= area.y1; uy++){
                        Tile other = Vars.world.tile(ux, uy);
                        if(other != null && other.drop() == drop){
                            count++;
                        }
                    }
                }
                if(count > bestCount){
                    bestCount = count;
                    best = drop;
                }
            }
        }
        return best;
    }

    /**
     * 钻机产的是不是这种矿。
     *
     * 塞满且没有出料口的钻机不算：矿机存满说明出料口根本没接出去，
     * 这时应该让 AI 换一个位置补一台。
     * 但“塞满却连着传送带”的钻机仍然算：那只是线堵了，如果把它当成 0 台，
     * AI 会以为没有钻机，反复并线甚至再拉一条新长线（Fork 实测 4 台沙钻全 10/10，
     * 被当成 0 台后又规划了一条 98 格沙线）。
     */
    private static boolean drillDrops(Block block, int x, int y, Item item) {
        Building built = Vars.world.build(x, y);
        if(built instanceof DrillBuild drill && drill.items != null
                && drill.items.total() >= drill.block.itemCapacity
                && !hasTransportNeighbor(built.team, box(x, y, block))){
            return false;
        }
        return drillOutput(block, x, y) == item;
    }

    /** 矩形四周（正交相邻）有没有本队的运输建筑（传送带/交叉器/路由器等，含计划）。 */
    private static boolean hasTransportNeighbor(Team team, Box area) {
        for(int x = area.x0; x <= area.x1; x++){
            if(isTransportCell(team, x, area.y0 - 1) || isTransportCell(team, x, area.y1 + 1)){
                return true;
            }
        }
        for(int y = area.y0; y <= area.y1; y++){
            if(isTransportCell(team, area.x0 - 1, y) || isTransportCell(team, area.x1 + 1, y)){
                return true;
            }
        }
        return false;
    }

    private static boolean isTransportCell(Team team, int x, int y) {
        Building building = Vars.world.build(x, y);
        if(building != null && building.team == team
                && building.block.group == BlockGroup.transportation){
            return true;
        }
        for(BlockPlan plan : team.data().plans){
            if(plan.x == x && plan.y == y && plan.block != null
                    && plan.block.group == BlockGroup.transportation){
                return true;
            }
        }
        return false;
    }

    /** `/ai miners N` 设定每张地图每种矿的目标钻机数；0 表示用阶段表默认值。 */
    private static int minerTarget(int fallback) {
        int target = ModSettings.targetMiners();
        return target > 0 ? target : fallback;
    }

    /** 钻头数量不足时一次补齐差额（最多 4 台），避免每 20 tick 才开一口矿。 */
    private static boolean ensureDrillCount(Team team, Item item, int target, Box reference) {
        int count = countDrills(team, item, null);
        if(count >= target){
            return true;
        }

        // 按矿田方式一次只接一台钻机：一条 40 格的矿线就会吃掉半个核心，
        // 同时排 4 台会让工程单位和材料全部卡死。建完一台再排下一台。
        int need = 1;
        mineField(team, item, reference, Blocks.mechanicalDrill, need);
        return countDrills(team, item, null) >= target;
    }

    private static int countAllDrills(Team team) {
        int count = 0;

        for(Building building : team.data().buildings){
            if(building.block.group == BlockGroup.drills){
                count++;
            }
        }
        for(BlockPlan plan : team.data().plans){
            if(plan.block != null && plan.block.group == BlockGroup.drills){
                count++;
            }
        }
        return count;
    }

    /** 在已有矿点上补一台气动钻机（2x2、速度快、不用电）。 */
    private static boolean ensurePneumaticDrill(Team team, Item item, Box reference) {
        if(countDrills(team, item, Blocks.pneumaticDrill) >= 1){
            return true;
        }
        return mineToBox(team, item, reference, Blocks.pneumaticDrill);
    }

    /** 给还缺原料的工厂按物品接线：硅走熔炉，铅/铜等走钻机。 */
    private static boolean feedFactories(Team team, Block factory, Item... items) {
        Box target = structureMissingInput(team, factory, items);
        if(target == null){
            return true;
        }

        boolean queued = false;
        for(Item item : items){
            if(hasInput(team, target, item)){
                continue;
            }
            if(item == Items.silicon){
                queued |= connectAny(team, Blocks.siliconSmelter, target);
            }else if(item == Items.graphite){
                queued |= connectAny(team, Blocks.graphitePress, target);
            }else{
                queued |= feedFromDrill(team, item, target);
            }
        }
        return queued && structureMissingInput(team, factory, items) == null;
    }

    /** 给所有缺原料的 T2 重构器接硅和石墨两条线。 */
    private static boolean feedReconstructors(Team team) {
        Box target = structureMissingInput(team, Blocks.additiveReconstructor,
                Items.silicon, Items.graphite);
        if(target == null){
            return true;
        }

        boolean queued = false;
        if(!hasInput(team, target, Items.silicon)){
            queued |= connectAny(team, Blocks.siliconSmelter, target);
        }
        if(!hasInput(team, target, Items.graphite)){
            queued |= connectAny(team, Blocks.graphitePress, target);
        }
        return queued && structureMissingInput(team, Blocks.additiveReconstructor,
                Items.silicon, Items.graphite) == null;
    }

    /** 用任意一个同类产线连接目标，避免只认第一台而反复失败。 */
    private static boolean connectAny(Team team, Block sourceBlock, Box target) {
        for(Box source : structureBoxes(team, sourceBlock)){
            if(connectBoxes(team, outputItem(sourceBlock), source, target, Blocks.conveyor,
                    "补料 " + sourceBlock.name)){
                return true;
            }
        }
        return false;
    }

    // ---------------- 通用寻路与下单 ----------------

    /**
     * 从目标建筑边缘 BFS 到来源建筑边缘，返回从来源侧到目标侧的传送带路径。
     * 搜索范围在两端外扩 24 格，路径上限 160 格，给绕障留出足够空间。
     */
    private static @Nullable int[] findPath(Team team, Box target, Box source, Block transport) {
        int minX = Math.max(0, Math.min(target.x0, source.x0) - 24);
        int maxX = Math.min(Vars.world.width() - 1, Math.max(target.x1, source.x1) + 24);
        int minY = Math.max(0, Math.min(target.y0, source.y0) - 24);
        int maxY = Math.min(Vars.world.height() - 1, Math.max(target.y1, source.y1) + 24);

        return GridPathfinder.find(minX, minY, maxX, maxY,
                target.x0, target.y0, target.x1, target.y1,
                source.x0, source.y0, source.x1, source.y1,
                (x, y) -> transportPlaceable(team, transport, x, y), MAX_PATH);
    }

    private static boolean transportPlaceable(Team team, Block transport, int x, int y) {
        if(Vars.world.tile(x, y) == null){
            return false;
        }
        // 避开已计划的同类建筑，给第二条线留出独立路线。
        if(Actuator.overlapsPlanned(team, transport, x, y)){
            return false;
        }
        return Build.validPlaceIgnoreUnits(transport, team, x, y, 0, true, true);
    }

    /**
     * 钻机能不能用一台路由器并进附近已有的同物品主干；能则返回路由器位置，否则返回 null。
     *
     * 只做检查、不下单：选点时也用它给“能并入主干”的位置加分，
     * 否则新钻机总是自己铺一条几十格的平行带。
     */
    private static @Nullable int[] mergeSpot(Team team, Item item, int drillX, int drillY, Block drill) {
        int size = drill.size;

        for(int radius = 1; radius <= 6; radius++){
            for(int dx = -radius; dx <= radius; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius){
                        continue;
                    }

                    int bx = drillX + dx, by = drillY + dy;
                    if(BeltLedger.itemAt(team, bx, by) != item){
                        continue;
                    }

                    // 排队中的传送带和已经建好的传送带都可以并进去：
                    // 0.6.6 之前只认队列里的带子，第一条线建好后就再也并不进去，
                    // 每台钻机都自己铺一条几十格的线，铜被大量浪费在重复线路上。
                    int beltRotation;
                    BlockPlan planned = plannedAt(team, bx, by);
                    if(planned != null && planned.block == Blocks.conveyor){
                        beltRotation = planned.rotation;
                    }else{
                        Building built = Vars.world.build(bx, by);
                        if(built == null || built.team != team || built.block != Blocks.conveyor){
                            continue;
                        }
                        beltRotation = built.rotation;
                    }

                    // 路由器可以放在带子的背面或侧面：传送带只拒收从正面进来的物品，
                    // 背面那格通常被第一台钻机占着，真正用得上的是侧面。
                    int fx = Geometry.d4x(beltRotation), fy = Geometry.d4y(beltRotation);
                    for(int side = 0; side < 3; side++){
                        int rx = side == 0 ? bx - fx : side == 1 ? bx - fy : bx + fy;
                        int ry = side == 0 ? by - fy : side == 1 ? by + fx : by - fx;
                        if(!touches(drillX, drillY, size, rx, ry) || plannedAt(team, rx, ry) != null){
                            continue;
                        }
                        if(!canQueue(team, Blocks.router, rx, ry, 0)
                                || !canQueue(team, drill, drillX, drillY, 0)){
                            continue;
                        }
                        // 路由器的另外几边如果贴着别的物品的带，会把矿倒进去混带。
                        if(pollutingNeighbor(team, rx, ry, Blocks.router, item)){
                            continue;
                        }
                        // 一条普通传送带每秒只能运两格左右的矿，附近已经并了两台就不再并。
                        if(drillsNear(team, item, bx, by, 8) >= 2){
                            continue;
                        }

                        return new int[]{rx, ry};
                    }
                }
            }
        }
        return null;
    }

    /** 某个位置周围 radius 格内有多少台采这种矿的钻机（建成的和排队的都算）。 */
    private static int drillsNear(Team team, Item item, int x, int y, int radius) {
        int count = 0;
        for(Building building : team.data().buildings){
            if(building.block.group != BlockGroup.drills){
                continue;
            }
            if(Math.max(Math.abs(building.tile.x - x), Math.abs(building.tile.y - y)) > radius){
                continue;
            }
            if(drillDrops(building.block, building.tile.x, building.tile.y, item)){
                count++;
            }
        }
        for(BlockPlan plan : team.data().plans){
            if(plan.block == null || plan.block.group != BlockGroup.drills){
                continue;
            }
            if(Math.max(Math.abs(plan.x - x), Math.abs(plan.y - y)) > radius){
                continue;
            }
            if(drillDrops(plan.block, plan.x, plan.y, item)){
                count++;
            }
        }
        return count;
    }

    /** 路由器是否与钻机占地正交相邻（钻机只往四个方向倒矿）。 */
    private static boolean touches(int x, int y, int size, int rx, int ry) {
        for(int dx = 0; dx < size; dx++){
            for(int dy = 0; dy < size; dy++){
                if(Math.abs(rx - (x + dx)) + Math.abs(ry - (y + dy)) == 1){
                    return true;
                }
            }
        }
        return false;
    }

    // ---------------- 失败位置备忘 ----------------

    private static long chainKey(Item item, int x, int y) {
        return ((long) item.id << 48) | ((long) (x & 0xFFFFFF) << 24) | (y & 0xFFFFFF);
    }

    /** 这个位置刚失败过，先不要重试，避免每轮都撞同一堵墙。 */
    private static boolean chainFailedRecently(Item item, int x, int y) {
        Integer until = chainFailures.get(chainKey(item, x, y));
        return until != null && attemptRound < until;
    }

    private static void markChainFailed(Item item, int x, int y) {
        if(chainFailures.size() > 512){
            chainFailures.clear();
        }
        chainFailures.put(chainKey(item, x, y), attemptRound + CHAIN_RETRY_ROUNDS);
    }

    /** 布线失败的钻机位置记一笔，下一轮先跳过，别在原地反复下单。 */
    private static boolean queueChain(Team team, Item item, int drillX, int drillY,
                                      LayoutPlanner.Result plan, Block drill) {
        boolean ok = queueChainInner(team, item, drillX, drillY, plan, drill);
        if(!ok){
            markChainFailed(item, drillX, drillY);
        }
        return ok;
    }

    /**
     * 把新钻机直接并到附近已有的同物品带子上（多台钻机共用一条主干）。
     *
     * Mindustry 的传送带本身就能直接对接：新带子的末格指向旧带子的任意一格，
     * 旧带子会从侧面把物品收进去（`Conveyor.acceptItem` 里侧面进料要求带子接近空，
     * 而一台钻机只有 0.4 物品/秒、带子能跑 5 物品/秒，完全够用）。
     * 所以这里**不用路由器**——路由器是“一对多分发”用的，拿它合并会引入
     * “容量只有 1、一满就堵”的问题（0.6.10 实测堵死过整条煤线）。
     *
     * 两种接法：
     * 1. 钻机就贴着旧带子：直接下钻机，钻机会把矿倒进旁边那条带子；
     * 2. 离得有点远：铺一条不超过 {@link #BELT_JOIN_MAX} 格的小带，末格指向旧带子。
     *
     * @return 是否成功接上（成功时钻机计划已写入队列）
     */
    private static boolean joinBelt(Team team, Item item, int drillX, int drillY, Block drill) {
        if(!canQueue(team, drill, drillX, drillY, 0)
                || !affordableLine(team, drill, 0)){
            return false;
        }
        Box source = box(drillX, drillY, drill);
        int maxDrills = Math.min(BELT_JOIN_DRILLS, BeltFlow.drillsPerLane(drillRate(drill)));

        for(int radius = 1; radius <= BELT_JOIN_RADIUS; radius++){
            for(int dx = -radius; dx <= radius; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius){
                        continue;
                    }

                    int bx = drillX + drill.size / 2 + dx;
                    int by = drillY + drill.size / 2 + dy;
                    if(BeltLedger.itemAt(team, bx, by) != item || !beltAlive(team, bx, by)){
                        continue;
                    }
                    // 一条带子按吞吐只带得动这么多台，再多会在带上排队。
                    if(drillsNear(team, item, bx, by, 6) >= maxDrills){
                        continue;
                    }
                    // 并入点限 4 台还不够：远距离主干可能被多个并入点加起来塞满，
                    // 整段主干也按吞吐卡住（机械钻 8 台、气动 5 台、激光 1 台）。
                    if(drillsAlongLane(team, bx, by, 32)
                            >= BeltFlow.drillsPerLane(drillRate(drill))){
                        continue;
                    }

                    // 贴着旧带子：钻机自己就会往里倒料，一格带子都不用铺。
                    if(touches(drillX, drillY, drill.size, bx, by)){
                        if(Actuator.queue(team, drill, drillX, drillY, 0)){
                            JsonlLog.event("belt-join", "team", team.name, "item", item.name,
                                    "x", drillX, "y", drillY, "joinX", bx, "joinY", by,
                                    "conveyors", 0);
                            return true;
                        }
                        continue;
                    }

                    // 铺一条短带，末格指向旧带子的这一格。
                    LayoutPlanner.Result plan = planConveyor(team, item,
                            box(bx, by, Blocks.conveyor), source);
                    if(plan == null){
                        return false;
                    }
                    if(!plan.ok || plan.length > BELT_JOIN_MAX
                            || !affordableLine(team, drill, plan.length)
                            || !canApplyConveyorPlan(team, item, plan)){
                        continue;
                    }
                    if(!Actuator.queue(team, drill, drillX, drillY, 0)){
                        continue;
                    }
                    if(!applyConveyorPlan(team, item, plan, "并入主干")){
                        removePlannedAt(team, drillX, drillY);
                        continue;
                    }
                    Log.info("[mindustry-ai] @ @ 钻机并入主干：(@, @) -> 带子 (@, @)，传送带 @ 格",
                            team.name, item.name, drillX, drillY, bx, by, plan.length);
                    JsonlLog.event("belt-join", "team", team.name, "item", item.name,
                            "x", drillX, "y", drillY, "joinX", bx, "joinY", by,
                            "conveyors", plan.length);
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 沿这条带子往下游走，数这一段主干上紧贴了多少台钻机。
     *
     * 并入点本身限 4 台还不够：远距离主干会被多个并入点加起来塞满，
     * 所以整段主干也要按吞吐卡住（{@link BeltFlow#drillsPerLane}）。
     */
    private static int drillsAlongLane(Team team, int bx, int by, int maxSteps) {
        HashSet<Integer> drills = new HashSet<>();
        HashSet<Integer> cells = new HashSet<>();
        int x = bx, y = by;

        for(int i = 0; i < maxSteps; i++){
            if(!cells.add(GridPathfinder.pack(x, y))){
                break;
            }

            for(int d = 0; d < 4; d++){
                Building building = Vars.world.build(x + d4x(d), y + d4y(d));
                if(building != null && building.team == team
                        && building.block.group == BlockGroup.drills){
                    drills.add(GridPathfinder.pack(building.tile.x, building.tile.y));
                }
            }

            Integer dir = builtBeltRotation(team, x, y);
            if(dir == null){
                break;
            }
            x += d4x(dir);
            y += d4y(dir);
        }

        return drills.size();
    }

    /** 这一格上的带子还在（排队中或已建成）。 */
    private static boolean beltAlive(Team team, int x, int y) {
        BlockPlan planned = plannedAt(team, x, y);
        if(planned != null && planned.block == Blocks.conveyor){
            return true;
        }
        Building built = Vars.world.build(x, y);
        return built != null && built.team == team && built.block == Blocks.conveyor;
    }

    /** 这台钻机的产出速率（物品/秒），用来算一条带子能并几台。 */
    private static float drillRate(Block drill) {
        if(drill == Blocks.pneumaticDrill){
            return BeltFlow.PNEUMATIC_RATE;
        }
        if(drill == Blocks.laserDrill){
            return BeltFlow.LASER_RATE;
        }
        return BeltFlow.MECH_RATE;
    }

    /**
     * 这条矿线现在铺不铺得起。
     *
     * 核心铜要同时付钻机和整条传送带；不够就别开工——铺到一半没铜，
     * 线接不通、钻机也停摆，铜再也回不到核心（Fork 上 99 格铜线就是这样卡的）。
     * 一次的排队里只有这一条线，所以核心库存就是全部预算。
     */
    private static boolean affordableLine(Team team, Block drill, int lineLength) {
        CoreBuild core = team.core();
        if(core == null){
            return false;
        }
        float drillCost = drill == Blocks.pneumaticDrill
                ? BeltFlow.PNEUMATIC_COST : BeltFlow.MECH_COST;
        float cost = drillCost + BeltFlow.BELT_COST * Math.max(0, lineLength);
        // 基础采矿是收入来源：spec:109 的 30 铜底线只约束"非基础采矿组件"，
        // 这里只要求整条线一次买得起（不能铺一半没钱，线接不通、钻机也停摆）。
        return core.items.get(Items.copper) >= cost;
    }

    private static boolean queueChainInner(Team team, Item item, int drillX, int drillY,
                                           LayoutPlanner.Result plan, Block drill) {
        if(!canQueue(team, drill, drillX, drillY, 0)){
            return false;
        }
        if(plan == null || !plan.ok){
            return false;
        }
        // 先把整条线校验一遍：铺不下去就直接放弃，不再“先下钻机再撤回”。
        if(!canApplyConveyorPlan(team, item, plan)){
            return false;
        }
        if(!Actuator.queue(team, drill, drillX, drillY, 0)){
            return false;
        }
        if(!applyConveyorPlan(team, item, plan, "矿线")){
            // 传送带失败时把钻机计划也撤掉，避免留下孤零零的建筑。
            removePlannedAt(team, drillX, drillY);
            return false;
        }

        Log.info("[mindustry-ai] @ 规划 @ 矿线：钻机 (@, @)，传送带 @ 格（单物品）",
                team.name, item.name, drillX, drillY, plan.length);
        JsonlLog.event("economy-plan", "team", team.name, "item", item.name,
                "x", drillX, "y", drillY, "conveyors", plan.length);
        return true;
    }

    /**
     * 只做校验、不改任何计划。
     *
     * 0.4.25 起在“下钻机”之前先跑一遍：以前是先下钻机再铺带，铺带失败就撤回，
     * 目标接不上时一次更新能重复几百遍，日志里全是同一格的钻机计划。
     */
    private static boolean canApplyConveyorPlan(Team team, Item item, LayoutPlanner.Result plan) {
        int rebuiltJunctions = 0;
        for(LayoutPlanner.Step step : plan.steps){
            BlockPlan existing = plannedAt(team, step.x, step.y);
            if(existing != null){
                if(existing.block == Blocks.junction){
                    continue;
                }
                // 传送带改交叉器：同物品是汇流，异物品是直行穿越；两种情况都由布局规划器
                // 保证“穿过时直行”，落地这里只负责把计划换成交叉器。
                // 只允许在直行带子上换：拐角/侧面进料的带子换成交叉器会把物流送错方向。
                if(step.junction && existing.block == Blocks.conveyor){
                    if(!straightCrossable(team, step.x, step.y, existing.rotation)){
                        return false;
                    }
                    rebuiltJunctions++;
                    continue;
                }
                if(existing.block == Blocks.conveyor
                        && BeltLedger.itemAt(team, step.x, step.y) == item){
                    // 复用已有带子时必须同向：反向复用会把矿推回上游，
                    // 实测 Fork 上铜堆在带子上 100 多个、核心一直是 0。
                    if(existing.rotation != step.rotation){
                        return false;
                    }
                    continue;
                }
                return false;
            }
            // 已建成的传送带：只有“在交点改交叉器”才能动它，其它情况不能改方向。
            Building built = Vars.world.build(step.x, step.y);
            if(built != null && built.team == team && built.block == Blocks.conveyor){
                if(!step.junction || !canQueue(team, Blocks.junction, step.x, step.y, 0)
                        || !straightCrossable(team, step.x, step.y, built.rotation)){
                    return false;
                }
                rebuiltJunctions++;
                continue;
            }
            if(!canQueue(team, Blocks.conveyor, step.x, step.y, step.rotation)){
                return false;
            }
        }
        // 用交叉器替换已建成的传送带会把原带子拆掉变工地：材料不够就永远建不完，
        // 主干被挖断（Passage 种子 42：核心铜 0 时把铜主线 146,63 换成交叉器，卡在
        // build1，铜 0 → 硅 0 → 石墨 0，600 秒整局停摆）。建一个交叉器要 3 铜，
        // 替换处数多到付不起时就放弃这条支线，等铜回核心后再来。
        if(rebuiltJunctions > 0 && !Vars.state.rules.infiniteResources
                && !team.rules().infiniteResources){
            CoreBuild core = team.core();
            int have = core == null ? 0 : core.items.get(Items.copper);
            int unit = Math.max(1, Math.round(Vars.state.rules.buildCostMultiplier * 3f));
            if(have < unit * rebuiltJunctions){
                return false;
            }
        }
        // 接进已有网络后不能绕回自己：物品在环里会一直转圈，
        // 钻机塞满 10/10、核心却拿不到铜（Maze 实测 8 格环里积了 89 个铜）。
        return !beltLoops(team, plan);
    }

    /**
     * 这条线接进已有网络后会不会成环。
     *
     * 从每个新格子沿下游走最多 64 步（新线用计划方向、已有带子用实际方向），
     * 走回新线自己的格子就说明成环。走到建筑、路由器、空地就停——
     * 路由器是多出口节点，这里不追（保守处理，宁可少布一条线也不成环）。
     */
    private static boolean beltLoops(Team team, LayoutPlanner.Result plan) {
        if(plan == null || !plan.ok || plan.steps.isEmpty()){
            return false;
        }

        HashMap<Integer, Integer> planned = new HashMap<>();
        for(int i = 0; i < plan.steps.size(); i++){
            LayoutPlanner.Step step = plan.steps.get(i);
            int dir = step.rotation;
            // 交叉器格在规划器里 rotation 固定为 0（交叉器没有固定朝向），
            // 沿下游走时必须用路径实际行进方向（上一格指向这一格；终点交叉器就是进目标的方向）。
            // 原来直接拿 0（向东）走：穿过东西向旧带子时会先向东、再沿旧带子向西走回交叉器，
            // 被误判成成环，Maze 上所有要穿过铜线的沙线都被拦下，沙一直 0。
            if(step.junction){
                int travel = -1;
                if(i > 0){
                    LayoutPlanner.Step prev = plan.steps.get(i - 1);
                    travel = pathDirection(prev.x, prev.y, step.x, step.y);
                }
                if(travel < 0 && i + 1 < plan.steps.size()){
                    LayoutPlanner.Step next = plan.steps.get(i + 1);
                    travel = pathDirection(step.x, step.y, next.x, next.y);
                }
                if(travel >= 0){
                    dir = travel;
                }
            }
            planned.put(GridPathfinder.pack(step.x, step.y), dir);
        }

        for(LayoutPlanner.Step start : plan.steps){
            HashSet<Integer> visited = new HashSet<>();
            int x = start.x, y = start.y;

            for(int i = 0; i < 64; i++){
                int key = GridPathfinder.pack(x, y);
                if(!visited.add(key)){
                    // 绕回自己：只有环里包含新线的格子时才拦。
                    return planned.containsKey(key);
                }

                Integer dir = planned.get(key);
                if(dir == null){
                    dir = builtBeltRotation(team, x, y);
                }
                if(dir == null){
                    break;
                }
                x += d4x(dir);
                y += d4y(dir);
            }
        }

        return false;
    }

    /**
     * 这一格传送带是不是“直行”——能在交点安全换成交叉器。
     *
     * 交叉器只把物品从来源方向的对面送出；如果这一格是拐弯的，或者左右/正面还有别的
     * 带子、钻机往里倒料，换成交叉器就会把原有物流送错方向、整条线堵死
     * （实测 Fork 上把沙线拐角换成交叉器后，核心铜 0、四个铜钻全 10/10 塞满）。
     *
     * 所以只有“后面是同向传送带、其余三面没有别的来源”的格子才算直行。
     */
    private static boolean straightCrossable(Team team, int x, int y, int rotation) {
        int back = (rotation + 2) % 4;
        int bx = x + d4x(back), by = y + d4y(back);
        Integer up = builtBeltRotation(team, bx, by);
        if(up == null || up != rotation){
            return false;
        }

        for(int d = 0; d < 4; d++){
            if(d == back){
                continue;
            }
            int nx = x + d4x(d), ny = y + d4y(d);

            Integer neighbor = builtBeltRotation(team, nx, ny);
            if(neighbor != null){
                // 邻格带子朝这格倒料：换成交叉器会被送错方向。
                if(nx + d4x(neighbor) == x && ny + d4y(neighbor) == y){
                    return false;
                }
                continue;
            }

            Building building = Vars.world.build(nx, ny);
            if(building != null && building.team == team
                    && building.block.group == BlockGroup.drills){
                // 钻机会往任意相邻格倒料，换成交叉器后方向不受控。
                return false;
            }
        }
        return true;
    }

    /** 已建成的本队传送带朝向；没有就返回 null。 */
    private static @Nullable Integer builtBeltRotation(Team team, int x, int y) {
        Building building = Vars.world.build(x, y);
        if(building != null && building.team == team && building.block == Blocks.conveyor){
            return building.rotation;
        }
        BlockPlan plan = plannedAt(team, x, y);
        if(plan != null && plan.block == Blocks.conveyor){
            return (int)plan.rotation;
        }
        return null;
    }

    /** 从 (x1,y1) 到相邻格 (x2,y2) 的方向；不相邻返回 -1。 */
    private static int pathDirection(int x1, int y1, int x2, int y2) {
        for(int d = 0; d < 4; d++){
            if(d4x(d) == x2 - x1 && d4y(d) == y2 - y1){
                return d;
            }
        }
        return -1;
    }

    private static int d4x(int dir) {
        return switch(dir){
            case 0 -> 1;
            case 2 -> -1;
            default -> 0;
        };
    }

    private static int d4y(int dir) {
        return switch(dir){
            case 1 -> 1;
            case 3 -> -1;
            default -> 0;
        };
    }

    /**
     * 把布局结果写入计划：普通格铺传送带，交叉格把原传送带换成交叉器。
     * 先整体校验，再统一下单；任何一步失败都会回滚。
     */
    private static boolean applyConveyorPlan(Team team, Item item, LayoutPlanner.Result plan,
                                             String label) {
        if(!canApplyConveyorPlan(team, item, plan)){
            return false;
        }

        List<long[]> added = new ArrayList<>();
        List<RestoredPlan> restored = new ArrayList<>();
        List<RestoredBelt> replacedBuilt = new ArrayList<>();

        for(LayoutPlanner.Step step : plan.steps){
            BlockPlan existing = plannedAt(team, step.x, step.y);

            if(existing != null){
                if(existing.block == Blocks.junction){
                    BeltLedger.setJunction(team, step.x, step.y);
                    continue;
                }
                if(step.junction && existing.block == Blocks.conveyor){
                    Item previous = BeltLedger.itemAt(team, step.x, step.y);
                    restored.add(new RestoredPlan(existing, previous));
                    team.data().plans.remove(existing);
                    if(!Actuator.queue(team, Blocks.junction, step.x, step.y, 0)){
                        rollbackPlan(team, added, restored, replacedBuilt);
                        return false;
                    }
                    added.add(new long[]{step.x, step.y});
                    BeltLedger.setJunction(team, step.x, step.y);
                    JsonlLog.event("belt-junction", "team", team.name, "item", item.name,
                            "x", step.x, "y", step.y);
                }else{
                    BeltLedger.setItem(team, step.x, step.y, item);
                }
                continue;
            }

            // 已建成的传送带：在交点直接换成交叉器（同组同尺寸，游戏允许覆盖）。
            Building built = Vars.world.build(step.x, step.y);
            if(built != null && built.team == team && built.block == Blocks.conveyor){
                Item previous = BeltLedger.itemAt(team, step.x, step.y);
                if(!Actuator.queue(team, Blocks.junction, step.x, step.y, 0)){
                    rollbackPlan(team, added, restored, replacedBuilt);
                    return false;
                }
                added.add(new long[]{step.x, step.y});
                replacedBuilt.add(new RestoredBelt(step.x, step.y, previous));
                BeltLedger.setJunction(team, step.x, step.y);
                JsonlLog.event("belt-junction", "team", team.name, "item", item.name,
                        "x", step.x, "y", step.y);
                continue;
            }

            if(!Actuator.queue(team, Blocks.conveyor, step.x, step.y, step.rotation)){
                rollbackPlan(team, added, restored, replacedBuilt);
                return false;
            }
            added.add(new long[]{step.x, step.y});
            BeltLedger.setItem(team, step.x, step.y, item);
        }

        return true;
    }

    /**
     * 清掉已经建不成的计划。
     *
     * 原版 BuilderAI 遇到放不下去的计划只会把它挪到队尾再试，永远不会删除；
     * 地图变化、被别的东西占了位置、被敌人推平之后，这些计划就变成永久幽灵工地，
     * 既占队列名额，又让后续布线绕着它们走。这里每轮清一次。
     */
    private static void reconcilePlans(Team team) {
        var plans = team.data().plans;
        for(int i = plans.size - 1; i >= 0; i--){
            BlockPlan plan = plans.get(i);
            if(plan.block == null){
                continue;
            }
            Building existing = Vars.world.build(plan.x, plan.y);
            if(existing instanceof ConstructBuild cons && cons.current == plan.block){
                continue;
            }
            // 只看地形和已有建筑：工程单位站在工地上不算“建不成”，
            // 否则一条正在施工的矿线会被路过的小兵反复删掉。
            if(Build.validPlaceIgnoreUnits(plan.block, team, plan.x, plan.y, plan.rotation, true, true)){
                continue;
            }

            plans.removeIndex(i);
            BeltLedger.clearCell(team, plan.x, plan.y);
        }
    }

    private static @Nullable BlockPlan plannedAt(Team team, int x, int y) {
        for(BlockPlan plan : team.data().plans){
            if(plan.x == x && plan.y == y){
                return plan;
            }
        }
        return null;
    }

    private static void removePlannedAt(Team team, int x, int y) {
        BlockPlan plan = plannedAt(team, x, y);
        while(plan != null){
            team.data().plans.remove(plan);
            plan = plannedAt(team, x, y);
        }
    }

    private static void rollbackPlan(Team team, List<long[]> added, List<RestoredPlan> restored,
                                     List<RestoredBelt> replacedBuilt) {
        for(long[] cell : added){
            removePlannedAt(team, (int)cell[0], (int)cell[1]);
            BeltLedger.clearCell(team, (int)cell[0], (int)cell[1]);
        }
        for(RestoredPlan entry : restored){
            team.data().plans.add(entry.plan());
            if(entry.item() != null){
                BeltLedger.setItem(team, entry.plan().x, entry.plan().y, entry.item());
            }
        }
        // 已建成带子被换成交叉器的那一格：把台账物品还回去。
        for(RestoredBelt entry : replacedBuilt){
            if(entry.item() != null){
                BeltLedger.setItem(team, entry.x(), entry.y(), entry.item());
            }
        }
    }

    private record RestoredPlan(BlockPlan plan, Item item) {
    }

    private record RestoredBelt(int x, int y, @Nullable Item item) {
    }

    /** 按路径顺序算传送带朝向；最后一格必须能指向目标建筑。 */
    private static @Nullable int[] rotationsForPath(Box target, int[] path) {
        int[] rotations = new int[path.length];

        for(int i = 0; i < path.length; i++){
            int x = GridPathfinder.x(path[i]), y = GridPathfinder.y(path[i]);
            if(i + 1 < path.length){
                rotations[i] = direction(GridPathfinder.x(path[i + 1]) - x, GridPathfinder.y(path[i + 1]) - y);
            }else{
                int rotation = directionToBox(target, x, y);
                if(rotation < 0){
                    return null;
                }
                rotations[i] = rotation;
            }
        }

        return rotations;
    }

    private static boolean canQueue(Team team, Block block, int x, int y, int rotation) {
        // 与 Actuator.queue 保持一致：忽略站在这一格上的单位，避免矿线随机下不出去。
        return Build.validPlaceIgnoreUnits(block, team, x, y, rotation, true, true)
                && !Actuator.overlapsPlanned(team, block, x, y);
    }

    /**
     * 这一格能不能放下建筑。
     *
     * 同一格已经有完全相同的计划时不算冲突（计划也算地），
     * 免得每轮都把已经排上的压机/熔炉重新当成可放位置又下一遍。
     */
    private static boolean canPlace(Team team, Block block, int x, int y, int rotation) {
        if(!Build.validPlaceIgnoreUnits(block, team, x, y, rotation, true, true)){
            return false;
        }
        int x0 = x + block.sizeOffset, x1 = x0 + block.size - 1;
        int y0 = y + block.sizeOffset, y1 = y0 + block.size - 1;
        for(BlockPlan plan : team.data().plans){
            if(plan.block == null){
                continue;
            }
            int px0 = plan.x + plan.block.sizeOffset, px1 = px0 + plan.block.size - 1;
            int py0 = plan.y + plan.block.sizeOffset, py1 = py0 + plan.block.size - 1;
            if(x0 <= px1 && x1 >= px0 && y0 <= py1 && y1 >= py0){
                if(plan.block == block && plan.x == x && plan.y == y && plan.rotation == rotation){
                    continue;
                }
                return false;
            }
        }
        return true;
    }

    /** 每轮重算一次地面可达区域（工程单位能走到的格子）。 */
    private static void updateReachability(Team team, CoreBuild core) {
        if(reachable != null && reachableRound == attemptRound && reachableTeam == team){
            return;
        }
        reachableRound = attemptRound;
        reachableTeam = team;

        int width = Vars.world.width();
        int height = Vars.world.height();
        // 从核心整个占地外围一圈开始，而不是只从 core.tile 的 8 邻格：
        // 核心可能是 3x3/4x4，中心点的邻格仍被核心自己占着，会导致整张图都“不可达”。
        Box coreBox = box(core.tile.x, core.tile.y, core.block);
        int[] starts = new int[(core.block.size + 2) * (core.block.size + 2)];
        int count = 0;
        for(int x = coreBox.x0 - 1; x <= coreBox.x1 + 1; x++){
            for(int y = coreBox.y0 - 1; y <= coreBox.y1 + 1; y++){
                if(contains(coreBox, x, y)){
                    continue;
                }
                Tile tile = Vars.world.tile(x, y);
                if(tile != null && count < starts.length){
                    starts[count++] = tile.y * width + tile.x;
                }
            }
        }

        reachable = Reachability.compute(width, height, starts, index -> {
            Tile tile = Vars.world.tile(index % width, index / width);
            return tile != null && !tile.solid() && !tile.floor().isDeep();
        });
    }

    /** 这个格子工程单位能不能走到；还没算可达区域时不做限制。 */
    private static boolean isReachable(int x, int y) {
        if(reachable == null){
            return true;
        }
        int width = Vars.world.width();
        if(x < 0 || y < 0 || x >= width || y >= Vars.world.height()){
            return false;
        }
        return reachable[y * width + x];
    }

    /** 建筑四周有没有工程单位能站住并施工的格子。 */
    private static boolean reachableNear(Box box) {
        if(reachable == null){
            return true;
        }
        for(int x = box.x0 - 1; x <= box.x1 + 1; x++){
            for(int y = box.y0 - 1; y <= box.y1 + 1; y++){
                if(x >= box.x0 && x <= box.x1 && y >= box.y0 && y <= box.y1){
                    continue;
                }
                if(isReachable(x, y)){
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean contains(Box box, int x, int y) {
        return x >= box.x0 && x <= box.x1 && y >= box.y0 && y <= box.y1;
    }

    /** 钻机占用的格子里是不是已经有建筑（已有钻机、带子等，不能拿来“新放”钻机）。 */
    private static boolean areaOccupied(int x, int y, Block block) {
        int x0 = x + block.sizeOffset, y0 = y + block.sizeOffset;
        for(int tx = x0; tx < x0 + block.size; tx++){
            for(int ty = y0; ty < y0 + block.size; ty++){
                if(Vars.world.build(tx, ty) != null){
                    return true;
                }
            }
        }
        return false;
    }

    private static int countOre(int x, int y, Block block, Item item) {
        int count = 0;
        for(int tx = x + block.sizeOffset; tx < x + block.sizeOffset + block.size; tx++){
            for(int ty = y + block.sizeOffset; ty < y + block.sizeOffset + block.size; ty++){
                Tile tile = Vars.world.tile(tx, ty);
                if(tile != null && tile.drop() == item){
                    count++;
                }
            }
        }
        return count;
    }

    static @Nullable Box structureBox(Team team, Block block) {
        for(var building : team.data().buildings){
            if(building.block == block){
                return box(building.tile.x, building.tile.y, block);
            }
        }

        for(BlockPlan plan : team.data().plans){
            if(plan.block == block){
                return box(plan.x, plan.y, block);
            }
        }

        return null;
    }

    private static boolean hasBuilding(Team team, Block block) {
        for(var building : team.data().buildings){
            if(building.block == block){
                return true;
            }
        }
        return false;
    }

    private static int directionToBox(Box box, int x, int y) {
        int[] ndx = {1, 0, -1, 0};
        int[] ndy = {0, 1, 0, -1};

        for(int d = 0; d < 4; d++){
            int nx = x + ndx[d], ny = y + ndy[d];
            if(nx >= box.x0 && nx <= box.x1 && ny >= box.y0 && ny <= box.y1){
                return d;
            }
        }
        return -1;
    }

    private static boolean touches(Box a, Box b) {
        boolean overlapX = a.x0 <= b.x1 && a.x1 >= b.x0;
        boolean overlapY = a.y0 <= b.y1 && a.y1 >= b.y0;

        // 必须是边相邻；只碰到一个角不算，否则供电和物品输出都不会连通。
        return (overlapX && (a.y1 + 1 == b.y0 || b.y1 + 1 == a.y0))
                || (overlapY && (a.x1 + 1 == b.x0 || b.x1 + 1 == a.x0));
    }

    /** 这种建筑会不会接入电网（有 power 模块，能当电力节点用）。 */
    static boolean connectedPower(Team team, Block block) {
        if(block == Blocks.combustionGenerator || block == Blocks.siliconSmelter
                || block == Blocks.kiln || block == Blocks.powerNode
                || block == Blocks.battery || block == Blocks.solarPanel
                || block == Blocks.steamGenerator || block == Blocks.thermalGenerator){
            return true;
        }
        if(block == Blocks.graphitePress){
            return false;
        }
        for(Building building : team.data().buildings){
            if(building.block == block){
                return building.power != null;
            }
        }
        return block.hasPower || block.outputsPower || block.consumesPower;
    }

    static Box box(int x, int y, Block block) {
        int x0 = x + block.sizeOffset;
        int y0 = y + block.sizeOffset;
        return new Box(x0, y0, x0 + block.size - 1, y0 + block.size - 1);
    }

    private static int centerX(Box box) {
        return (box.x0 + box.x1) / 2;
    }

    private static int centerY(Box box) {
        return (box.y0 + box.y1) / 2;
    }

    private static int direction(int dx, int dy) {
        if(dx == 1){
            return 0;
        }
        if(dy == 1){
            return 1;
        }
        if(dx == -1){
            return 2;
        }
        return 3;
    }

    /** 矩形范围（含端点），各经济组件共用。 */
    record Box(int x0, int y0, int x1, int y1) {
    }
}
