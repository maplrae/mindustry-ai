package mindustryai.ai;

import arc.struct.IntSeq;
import arc.struct.Seq;
import arc.util.Interval;
import arc.util.Log;
import arc.util.Nullable;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.content.Liquids;
import mindustry.entities.Units;
import mindustry.game.Team;
import mindustry.game.Teams.BlockPlan;
import mindustry.gen.Building;
import mindustry.type.Item;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.storage.CoreBlock;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustry.world.blocks.production.Drill.DrillBuild;
import mindustry.world.blocks.units.UnitFactory;
import mindustry.world.blocks.units.UnitFactory.UnitFactoryBuild;
import mindustry.world.meta.BlockFlag;
import mindustry.world.meta.BlockGroup;
import mindustryai.act.Actuator;
import mindustryai.act.BeltLedger;
import mindustryai.brain.BuildSituation;
import mindustryai.brain.GridPathfinder;
import mindustryai.brain.LayoutPlanner;
import mindustryai.brain.LayoutTactics;
import mindustryai.log.JsonlLog;
import mindustryai.observe.Observer;
import mindustryai.observe.TeamSnapshot;

import java.util.ArrayList;
import java.util.HashMap;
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

    private static final int SEARCH_RADIUS = 30;
    private static final int MAX_PATH = 160;
    private static final int MAX_CHAIN_ATTEMPTS = 256;
    /** 远距离分矿每次只尝试这么多候选钻机位置，避免每秒重复跑完所有 BFS。 */
    private static final int MAX_DISTANT_ATTEMPTS = 24;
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
    /** 分配器枢纽建成后，再补几台钻头一起喂它。 */
    private static final int HUB_EXTRA_DRILLS = 2;
    /** 核心石墨存到这个数才把机械钻机升级成气动钻机，避免抢占前期建设材料。 */
    private static final int UPGRADE_GRAPHITE_RESERVE = 100;
    /** 每轮最多升级几台，避免一次把石墨花光。 */
    private static final int UPGRADE_BATCH = 2;

    private static final String[] STAGE_NAMES = {
            "铜矿线", "铅矿线", "石墨压机", "压机煤线",
            "硅熔炉", "熔炉沙线", "熔炉煤线", "燃烧发电机",
            "发电机煤线", "电网节点", "地面工厂", "工厂铅线", "工厂硅线",
            "散射炮+双管", "炮塔弹药线",
            "第二发电机", "电网扩展", "维修器", "分矿", "扩建核心", "分矿矿线",
            "电力扩容", "空军工厂", "空军硅线",
            "T2 重构器", "重构器硅线", "重构器石墨线", "电弧炮",
            "第二铜线", "第二铅线", "第二石墨压机", "压机煤线2",
            "第二硅熔炉", "熔炉沙线2", "熔炉煤线2",
            "玻璃窑炉", "窑炉沙线", "窑炉铅线", "窑炉出料",
            "水泵", "蒸汽发电机", "蒸汽发电机煤线", "水管",
            "电池组", "前推电网", "前线电弧炮群", "钛矿线",
            "双管炮", "双管弹药线", "第二地面工厂", "地面工厂补给",
            "第二空军工厂", "空军工厂补给", "多钻头（铜铅）", "多钻头（煤沙）",
            "气动钻机", "第二 T2 重构器", "第二重构器补给"
    };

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
    /** 最近一次布局网络决策，给 HUD 显示。 */
    private static @Nullable Team layoutTeam;
    private static @Nullable LayoutTactics.Strategy layoutStrategy;
    private static float layoutConfidence;
    private static boolean layoutNetwork;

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
        int stage;
        int stageAttempts;
        int peakCores;
        int[] coreZones;
        int coreZoneX = Integer.MIN_VALUE, coreZoneY = Integer.MIN_VALUE;
        int waterPacked = -1;
        int waterCoreX = Integer.MIN_VALUE, waterCoreY = Integer.MIN_VALUE;
        boolean waterScanned;
        boolean titaniumFound;
        int titaniumCoreX = Integer.MIN_VALUE, titaniumCoreY = Integer.MIN_VALUE;
        BuildSituation.Need situation = BuildSituation.Need.NONE;

        void load() {
            SimpleBrain.timer = timer;
            SimpleBrain.heavyTimer = heavyTimer;
            SimpleBrain.reactionTimer = reactionTimer;
            SimpleBrain.upgradeTimer = upgradeTimer;
            SimpleBrain.stage = stage;
            SimpleBrain.stageAttempts = stageAttempts;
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
        }

        void save() {
            this.stage = SimpleBrain.stage;
            this.stageAttempts = SimpleBrain.stageAttempts;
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
        BeltLedger.resetAll();
        new TeamState().load();
    }

    /** 只清掉一支队伍的状态，其它队伍继续推进。 */
    public static void reset(Team team) {
        states.remove(team);
        BeltLedger.reset(team);
    }

    public static String stageName(Team team) {
        TeamState state = states.get(team);
        int index = state == null ? 0 : state.stage;
        return index >= STAGE_NAMES.length ? "维护" : STAGE_NAMES[index];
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
        return state != null && state.stage >= STAGE_NAMES.length;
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

        if(!timer.get(0, 20f)){
            return;
        }

        TeamSnapshot snapshot = Observer.snapshot(team);
        if(snapshot.core == null){
            return;
        }

        peakCores = Math.max(peakCores, team.cores().size);

        // 同时派 3 台工程单位施工，材料消耗和施工时间仍然是真实的。
        Actuator.ensureBuilders(team, snapshot.core, BUILDER_TARGET);
        if(Actuator.countBuilders(team) == 0){
            return;
        }

        ensureFactoryProduction(team);
        // 局势反应：被打、被空袭、缺电、缺料时插队补建，不打断主线阶段。
        ensureReactive(team, snapshot.core);
        // 石墨有余量时，把早期铺的机械钻机原地升级成气动钻机（钻速约 1.5 倍）。
        if(upgradeTimer.get(0, 60f)){
            maybeUpgradeDrills(team, snapshot.core);
        }

        if(stage >= STAGE_NAMES.length){
            maintain(team, snapshot.core);
            return;
        }

        if(team.data().plans.size >= PLAN_LIMIT){
            return;
        }

        // 远距离分矿和钛矿扫描较重，维持 60 tick 一次。
        if(isHeavyStage(stage) && !heavyTimer.get(0, 60f)){
            return;
        }

        boolean done;
        try{
            done = runStage(team, snapshot.core);
        }catch(Throwable error){
            Log.err("[mindustry-ai] 建造阶段 @ 出错", stage, error);
            done = false;
        }

        if(done){
            Log.info("[mindustry-ai] @ 完成建造阶段：@", team.name, STAGE_NAMES[stage]);
            JsonlLog.event("stage-done", "team", team.name, "stage", stage,
                    "name", STAGE_NAMES[stage]);
            stage++;
            stageAttempts = 0;
        }else if(++stageAttempts > MAX_STAGE_ATTEMPTS){
            Log.warn("[mindustry-ai] @ 阶段 @（@）连续失败，跳过", team.name, stage, STAGE_NAMES[stage]);
            JsonlLog.event("stage-skip", "team", team.name, "stage", stage,
                    "name", STAGE_NAMES[stage]);
            stage++;
            stageAttempts = 0;
        }
    }

    private static boolean isHeavyStage(int value) {
        return value == 18 || value == 20 || value == 46;
    }

    private static boolean runStage(Team team, CoreBuild core) {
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
            case 14 -> mineInputLine(team, Blocks.scatter, 1, Items.lead)
                    && feedTurrets(team, Blocks.duo, Items.copper, 1);
            // M3：电力扩容 -> 电网扩展 -> 维修覆盖 -> 远距离分矿 -> 第二核心 -> 分矿矿线
            case 15 -> ensureGenerators(team, core, GENERATOR_TARGET);
            case 16 -> ensurePowerNodes(team, core);
            case 17 -> ensureStructureCount(team, Blocks.mender, MENDER_TARGET,
                    fallback(structureBox(team, Blocks.powerNode), core), true, 2, 5);
            case 18 -> mineDistant(team, Items.copper, core);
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
            case 31 -> mineInputLine(team, Blocks.graphitePress, 1, Items.coal);
            case 32 -> ensureStructureCount(team, Blocks.siliconSmelter, 2, coreBox, false, 2, 6);
            case 33 -> mineInputLine(team, Blocks.siliconSmelter, 2, Items.sand);
            case 34 -> mineInputLine(team, Blocks.siliconSmelter, 2, Items.coal);
            case 35 -> ensureKiln(team, core);
            case 36 -> kilnInput(team, core, Items.sand);
            case 37 -> kilnInput(team, core, Items.lead);
            case 38 -> kilnOutput(team, core);
            case 39 -> ensurePump(team, core);
            case 40 -> ensureSteamGenerator(team);
            // 蒸汽发电机烧煤 + 水，两条输入都要接。
            case 41 -> mineInputLine(team, Blocks.steamGenerator, 1, Items.coal);
            case 42 -> ensureWaterPipe(team, core);
            case 43 -> ensureStructuresNearNodes(team, Blocks.battery, BATTERY_TARGET);
            case 44 -> ensureFrontPower(team, core);
            case 45 -> ensureFrontArcs(team, core);
            case 46 -> ensureTitaniumLine(team, core);
            // 0.4.6：先造双管炮并接铜弹药，再扩工厂、钻头与 T2。
            case 47 -> ensureStructureCount(team, Blocks.duo, DUO_TARGET, coreBox, false, 2, 6);
            case 48 -> feedTurrets(team, Blocks.duo, Items.copper, 1);
            case 49 -> ensureStructureCount(team, Blocks.groundFactory, FACTORY_TARGET,
                    powerReference(team, core), false, 2, 6);
            case 50 -> feedFactories(team, Blocks.groundFactory, 2);
            case 51 -> ensureStructureCount(team, Blocks.airFactory, FACTORY_TARGET,
                    powerReference(team, core), false, 2, 6);
            case 52 -> feedFactories(team, Blocks.airFactory, 1);
            case 53 -> ensureDrillCount(team, Items.copper, 3, coreBox)
                    && ensureDrillCount(team, Items.lead, 3, coreBox);
            case 54 -> ensureDrillCount(team, Items.coal, 2, coreBox)
                    && ensureDrillCount(team, Items.sand, 2, coreBox);
            case 55 -> ensurePneumaticDrill(team, Items.copper, coreBox)
                    && ensurePneumaticDrill(team, Items.lead, coreBox);
            case 56 -> ensureStructureCount(team, Blocks.additiveReconstructor,
                    RECONSTRUCTOR_TARGET, powerReference(team, core), false, 2, 6);
            case 57 -> feedReconstructors(team);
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

    private static boolean placeStructure(Team team, Box reference, Block block,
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

        return countStructures(team, block) >= target;
    }

    /** 在参考建筑周围批量下单同一建筑，返回实际加入队列的数量。 */
    private static int placeStructures(Team team, Box reference, Block block,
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
                    if(!Build.validPlace(block, team, x, y, 0)){
                        continue;
                    }
                    if(Actuator.overlapsPlanned(team, block, x, y)){
                        continue;
                    }

                    Box candidate = box(x, y, block);
                    if(touch && !touches(candidate, reference)){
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
        int placed = 0;
        for(int i = 0; i < count; i++){
            if(team.data().plans.size >= PLAN_LIMIT || !mineToBox(team, item, target, drill)){
                break;
            }
            placed++;
        }
        return placed;
    }

    /**
     * 煤/沙线优先上气动钻机（2x2、4 格矿，钻速约为机械的 1.5 倍）；
     * 石墨不够、位置不合适时退回机械钻机，之后再由 {@link #maybeUpgradeDrills} 升级。
     */
    private static int mineLine(Team team, Item item, @Nullable Box target, int count) {
        if(target == null){
            return 0;
        }

        int placed = mineToBoxMultiple(team, item, target, count, Blocks.pneumaticDrill);
        if(placed < count){
            // 石墨还不够时，至少先把机械钻机铺起来。
            placed += mineToBoxMultiple(team, item, target, count - placed, Blocks.mechanicalDrill);
        }
        return placed;
    }

    /**
     * 把煤/沙矿线上已建成的机械钻机原地升级成气动钻机。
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
                    || building.block != Blocks.mechanicalDrill
                    || (drill.dominantItem != Items.coal && drill.dominantItem != Items.sand)){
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

    private static boolean mineToBox(Team team, Item item, @Nullable Box target, Block drill) {
        if(target == null){
            return false;
        }

        // 人类的钻机尽量盖满矿：先找 4 格全覆盖，找不到再退而求其次用 2 格。
        int full = drill.size * drill.size;
        if(tryMineToBox(team, item, target, drill, full)){
            return true;
        }
        return full > 2 && tryMineToBox(team, item, target, drill, 2);
    }

    private static boolean tryMineToBox(Team team, Item item, @Nullable Box target,
                                        Block drill, int minOre) {
        int cx = centerX(target);
        int cy = centerY(target);
        int attempts = 0;

        for(int radius = 2; radius <= SEARCH_RADIUS; radius++){
            for(int dx = -radius; dx <= radius; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius){
                        continue;
                    }

                    Tile tile = Vars.world.tile(cx + dx, cy + dy);
                    if(tile == null || tile.drop() != item){
                        continue;
                    }

                    for(int ox = 0; ox < 2; ox++){
                        for(int oy = 0; oy < 2; oy++){
                            if(attempts++ >= MAX_CHAIN_ATTEMPTS){
                                return false;
                            }

                            int px = tile.x - ox, py = tile.y - oy;
                            if(!Build.validPlace(drill, team, px, py, 0)){
                                continue;
                            }
                            if(Actuator.overlapsPlanned(team, drill, px, py)){
                                continue;
                            }
                            if(countOre(px, py, drill, item) < minOre){
                                continue;
                            }

                            Box source = box(px, py, drill);
                            LayoutPlanner.Result plan = planConveyor(team, item, target, source);
                            if(plan == null || !plan.ok){
                                continue;
                            }
                            if(queueChain(team, item, px, py, plan, drill)){
                                return true;
                            }
                        }
                    }
                }
            }
        }

        return false;
    }

    /**
     * M3 分矿：在离核心较远的矿区铺一条完整的钻机 + 传送带回路。
     * 近处矿区已经被前几个阶段吃掉，这里从 22 格开始向外找，避免重复下单。
     */
    private static boolean mineDistant(Team team, Item item, CoreBuild core) {
        Box target = box(core.tile.x, core.tile.y, core.block);
        int cx = centerX(target);
        int cy = centerY(target);
        int attempts = 0;

        for(int radius = 22; radius <= 55; radius++){
            for(int dx = -radius; dx <= radius; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius){
                        continue;
                    }

                    Tile tile = Vars.world.tile(cx + dx, cy + dy);
                    if(tile == null || tile.drop() != item){
                        continue;
                    }

                    for(int ox = 0; ox < 2; ox++){
                        for(int oy = 0; oy < 2; oy++){
                            // 远距离 BFS 更贵，单轮只试有限个钻机位置，失败留给下一轮继续。
                            if(attempts++ >= MAX_DISTANT_ATTEMPTS){
                                return false;
                            }

                            int px = tile.x - ox, py = tile.y - oy;
                            if(!Build.validPlace(Blocks.mechanicalDrill, team, px, py, 0)){
                                continue;
                            }
                            if(Actuator.overlapsPlanned(team, Blocks.mechanicalDrill, px, py)){
                                continue;
                            }
                            if(countOre(px, py, Blocks.mechanicalDrill, item) < 2){
                                continue;
                            }

                            Box source = box(px, py, Blocks.mechanicalDrill);
                            LayoutPlanner.Result plan = planConveyor(team, item, target, source);
                            if(plan == null || !plan.ok){
                                continue;
                            }
                            if(queueChain(team, item, px, py, plan, Blocks.mechanicalDrill)){
                                JsonlLog.event("expansion", "team", team.name, "item", item.name,
                                        "x", px, "y", py);
                                return true;
                            }
                        }
                    }
                }
            }
        }

        return false;
    }

    /** 电力扩容：保证地图上有足够多的发电机，并给最新的一台接上煤线。 */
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

        Seq<Box> need = new Seq<>();
        for(Box generator : generators){
            if(!hasConveyorInput(team, generator)){
                need.add(generator);
            }
        }
        if(need.isEmpty()){
            return true;
        }

        // 人类摆法：多台发电机围着一个分配器，只给分配器接一条煤线。
        if(feedCluster(team, need, Items.coal)){
            return true;
        }
        return mineLine(team, Items.coal, need.first(), COAL_LINE_DRILLS) > 0;
    }

    /**
     * 用一台分配器/路由器给多台相邻建筑供料，省掉“每台机器各开一口矿”。
     * 优先 2x2 分配器（最多服务 4 台），放不下时退回 1x1 路由器。
     */
    private static boolean feedCluster(Team team, Seq<Box> need, Item item) {
        if(need.size < 2){
            return false;
        }
        if(tryHub(team, need, item, Blocks.distributor)){
            return true;
        }
        return tryHub(team, need, item, Blocks.router);
    }

    private static boolean tryHub(Team team, Seq<Box> need, Item item, Block hub) {
        HubSpot spot = findHubSpot(team, need, hub);
        if(spot == null){
            return false;
        }
        if(!Actuator.queue(team, hub, spot.x, spot.y, 0)){
            return false;
        }

        if(!feedFromDrill(team, item, spot.box)){
            // 接不上料就撤掉分配器，避免占着位置却不出货。
            removePlannedAt(team, spot.x, spot.y);
            return false;
        }

        // 煤/沙消耗大：一个分配器只接一条线喂不饱几台机器，再补几条矿线。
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

    private static @Nullable HubSpot findHubSpot(Team team, Seq<Box> need, Block hub) {
        for(Box box : need){
            for(int x = box.x0 - hub.size; x <= box.x1; x++){
                for(int y = box.y0 - hub.size; y <= box.y1; y++){
                    if(!canPlaceHub(team, hub, x, y)){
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

    private static boolean canPlaceHub(Team team, Block hub, int x, int y) {
        return Build.validPlace(hub, team, x, y, 0)
                && !Actuator.overlapsPlanned(team, hub, x, y);
    }

    private record HubSpot(int x, int y, Box box, int served) {
    }

    /**
     * 地面工厂造好后会自动选择第一个可生产单位，但这里再兜底一次：
     * 某些建造路径不会触发 created()，currentPlan 为 -1 时工厂不会接收材料。
     */
    private static void ensureFactoryProduction(Team team) {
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
    private static boolean connectStructures(Team team, Block sourceBlock, @Nullable Box target) {
        if(target == null){
            return false;
        }

        Box source = structureBox(team, sourceBlock);
        if(source == null){
            return false;
        }

        return connectBoxes(team, outputItem(sourceBlock), source, target, Blocks.conveyor,
                "连接 " + sourceBlock.name + " -> " + target.x0 + "," + target.y0);
    }

    /** 用指定运输建筑（传送带/导管）连接两个建筑。 */
    private static boolean connectBoxes(Team team, @Nullable Item item, @Nullable Box source,
                                        @Nullable Box target, Block transport, String label) {
        if(source == null || target == null){
            return false;
        }

        if(item != null && transport == Blocks.conveyor){
            LayoutPlanner.Result plan = planConveyor(team, item, target, source);
            if(plan == null || !plan.ok){
                return false;
            }
            if(!applyConveyorPlan(team, item, plan, label)){
                return false;
            }
            Log.info("[mindustry-ai] @ @：@ 格（@ 单物品线）", team.name, label, plan.length,
                    item.name);
            JsonlLog.event("factory-link", "team", team.name, "source", label,
                    "blocks", plan.length, "item", item.name);
            return true;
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
        int minX = Math.max(0, Math.min(target.x0, source.x0) - 24);
        int maxX = Math.min(Vars.world.width() - 1, Math.max(target.x1, source.x1) + 24);
        int minY = Math.max(0, Math.min(target.y0, source.y0) - 24);
        int maxY = Math.min(Vars.world.height() - 1, Math.max(target.y1, source.y1) + 24);

        LayoutPlanner.Board board = new LayoutPlanner.Board(minX, minY,
                maxX - minX + 1, maxY - minY + 1);

        for(int y = minY; y <= maxY; y++){
            for(int x = minX; x <= maxX; x++){
                if(!Build.validPlace(Blocks.conveyor, team, x, y, 0)){
                    board.block(x, y);
                }
            }
        }

        for(BlockPlan plan : team.data().plans){
            if(plan.block == Blocks.conveyor){
                Item planned = BeltLedger.itemAt(team, plan.x, plan.y);
                if(planned == null){
                    board.block(plan.x, plan.y);
                }else{
                    board.belt(plan.x, plan.y, planned.name, plan.rotation);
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

        // 布局网络决定“允许交叉器还是尽量绕开”，具体路线仍由规划器算。
        LayoutTactics.Result decision = LayoutTactics.decide(layoutSituation(board, lane));
        boolean allowJunction = decision.strategy() != LayoutTactics.Strategy.DETOUR;

        LayoutPlanner.Result result = LayoutPlanner.route(board, lane, MAX_PATH, allowJunction);
        if(!result.ok && !allowJunction){
            // 网络选绕行但绕不过去时，退回允许交叉器，避免整条线规划失败。
            result = LayoutPlanner.route(board, lane, MAX_PATH, true);
        }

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

    /** 已知生产建筑的产出物品；钻机按脚下矿物判断。 */
    private static @Nullable Item producerItem(Block block, int x, int y) {
        Item known = outputItem(block);
        if(known != null){
            return known;
        }
        if(block.group == BlockGroup.drills){
            Box area = box(x, y, block);
            for(int tx = area.x0; tx <= area.x1; tx++){
                for(int ty = area.y0; ty <= area.y1; ty++){
                    Tile tile = Vars.world.tile(tx, ty);
                    if(tile != null && tile.drop() != null){
                        return tile.drop();
                    }
                }
            }
        }
        return null;
    }

    /** 生产建筑 -> 它产出的物品，用于给连接线标注物品。 */
    private static @Nullable Item outputItem(Block block) {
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

        // 工厂被拆后重建时，原来的铅线/硅线也会一起没掉，需要重新接。
        Box factory = structureBox(team, Blocks.groundFactory);
        if(factory != null && conveyorInputCount(team, factory) < 2){
            boolean queued = mineToBox(team, Items.lead, factory);
            queued |= connectStructures(team, Blocks.siliconSmelter, factory);
            if(queued){
                return;
            }
        }

        // 空军工厂、T2 重构器、电弧炮被拆后补建；重构器需要硅 + 石墨两条输入线。
        Box airFactory = structureBox(team, Blocks.airFactory);
        if(airFactory == null
                && placeStructure(team, powerReference(team, core), Blocks.airFactory, false, 2, 6)){
            return;
        }
        if(airFactory != null && conveyorInputCount(team, airFactory) < 1
                && connectStructures(team, Blocks.siliconSmelter, airFactory)){
            return;
        }

        Box reconstructor = structureBox(team, Blocks.additiveReconstructor);
        if(reconstructor == null
                && placeStructure(team, powerReference(team, core), Blocks.additiveReconstructor, false, 2, 6)){
            return;
        }
        if(reconstructor != null && conveyorInputCount(team, reconstructor) < 2){
            boolean queued = connectStructures(team, Blocks.siliconSmelter, reconstructor);
            queued |= connectStructures(team, Blocks.graphitePress, reconstructor);
            if(queued){
                return;
            }
        }

        if(countStructures(team, Blocks.arc) < ARC_TARGET
                && placeStructures(team, frontReference(team, core), Blocks.arc, true, 1, 3,
                Math.min(ARC_TARGET - countStructures(team, Blocks.arc), BATCH)) > 0){
            return;
        }

        Box coreBox = box(core.tile.x, core.tile.y, core.block);

        if(countStructures(team, Blocks.combustionGenerator) < GENERATOR_TARGET
                && placeStructure(team, coreBox, Blocks.combustionGenerator, true, 1, 4)){
            return;
        }
        if(structureBox(team, Blocks.groundFactory) == null
                && placeStructure(team, coreBox, Blocks.groundFactory, true, 1, 5)){
            return;
        }
        if(countStructures(team, Blocks.powerNode) < POWER_NODE_TARGET
                && ensurePowerNodes(team, core)){
            return;
        }

        Box nodeBox = structureBox(team, Blocks.powerNode);
        Box powerRef = nodeBox != null ? nodeBox : coreBox;
        if(countStructures(team, Blocks.mender) < MENDER_TARGET
                && placeStructure(team, powerRef, Blocks.mender, true, 2, 5)){
            return;
        }
        if(structureBox(team, Blocks.scatter) == null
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
        if(waterAvailable(core)){
            if(structureBox(team, Blocks.kiln) == null
                    && placeStructureNearAnyNode(team, Blocks.kiln, true, 1, 4)){
                return;
            }
            Box pump = structureBox(team, Blocks.mechanicalPump);
            if(pump == null && ensurePump(team, core)){
                return;
            }
            Box steam = structureBox(team, Blocks.steamGenerator);
            if(steam == null && ensureSteamGenerator(team)){
                return;
            }
            if(steam != null && conveyorInputCount(team, steam) < 1
                    && mineToBox(team, Items.coal, steam)){
                return;
            }
        }

        // 0.4.6：双管炮、第二工厂、第二重构器被拆后补建，并保证双管一直有铜弹药。
        if(countStructures(team, Blocks.duo) < DUO_TARGET
                && placeStructures(team, coreBox, Blocks.duo, false, 2, 6, BATCH) > 0){
            return;
        }
        Box duo = structureWithInputs(team, Blocks.duo, 1);
        if(duo != null && feedFromDrill(team, Items.copper, duo)){
            return;
        }
        if(countStructures(team, Blocks.groundFactory) < FACTORY_TARGET
                && placeStructure(team, powerReference(team, core), Blocks.groundFactory,
                false, 2, 6)){
            return;
        }
        if(countStructures(team, Blocks.airFactory) < FACTORY_TARGET
                && placeStructure(team, powerReference(team, core), Blocks.airFactory,
                false, 2, 6)){
            return;
        }
        if(countStructures(team, Blocks.additiveReconstructor) < RECONSTRUCTOR_TARGET
                && placeStructure(team, powerReference(team, core), Blocks.additiveReconstructor,
                false, 2, 6)){
            return;
        }
    }

    private static boolean placeCoreOnSpareZone(Team team, CoreBuild core) {
        for(int packed : coreZones(core)){
            int x = GridPathfinder.x(packed), y = GridPathfinder.y(packed);

            if(!Build.validPlace(Blocks.coreShard, team, x, y, 0)){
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

    /** 目标建筑边上是否已经有朝着它输入的传送带（建筑或计划）。 */
    private static boolean hasConveyorInput(Team team, Box box) {
        return conveyorInputCount(team, box) > 0;
    }

    /** 统计目标建筑四周有多少条朝内的传送带，用来判断工厂的两条输入线是否还在。 */
    private static int conveyorInputCount(Team team, Box box) {
        int count = directConveyorInputCount(team, box);
        if(count > 0){
            return count;
        }

        // 贴着分配器/路由器也算有输入，前提是分配器自己已经接上料线。
        for(Box hub : hubBoxes(team)){
            if(touches(box, hub) && directConveyorInputCount(team, hub) > 0){
                return 1;
            }
        }
        return 0;
    }

    /** 只统计直接朝目标输入的传送带，不递归分配器。 */
    private static int directConveyorInputCount(Team team, Box box) {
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
                    count++;
                    continue;
                }
                for(BlockPlan plan : team.data().plans){
                    if(plan.block == Blocks.conveyor && plan.x == x && plan.y == y
                            && plan.rotation == direction){
                        count++;
                        break;
                    }
                }
            }
        }
        return count;
    }

    /** 已建成或已计划的分配器/路由器。 */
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

    private static Seq<Box> structureBoxes(Team team, Block block) {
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

    private static int countStructures(Team team, Block block) {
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

    /** 找到第一个还缺输入传送带的同类建筑。 */
    private static @Nullable Box structureWithInputs(Team team, Block block, int required) {
        for(Box box : structureBoxes(team, block)){
            if(conveyorInputCount(team, box) < required){
                return box;
            }
        }
        return null;
    }

    /** 给“还缺输入线”的同类建筑接一条矿线，全部接满时返回 true。 */
    private static boolean mineInputLine(Team team, Block block, int required, Item item) {
        Box target = structureWithInputs(team, block, required);
        if(target == null){
            return true;
        }

        int drills = item == Items.coal ? COAL_LINE_DRILLS
                : item == Items.sand ? SAND_LINE_DRILLS : 1;
        return mineLine(team, item, target, drills) > 0;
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

    private static boolean ensureKiln(Team team, CoreBuild core) {
        if(!waterAvailable(core)){
            Log.info("[mindustry-ai] @ 没有水面，跳过蒸汽发电与水线", team.name);
            JsonlLog.event("water-none", "team", team.name);
            return true;
        }
        // 窑炉需要接电，必须贴着电力节点建。
        return placeStructureNearAnyNode(team, Blocks.kiln, true, 1, 4);
    }

    private static boolean kilnInput(Team team, CoreBuild core, Item item) {
        if(!waterAvailable(core)){
            return true;
        }
        Box kiln = structureBox(team, Blocks.kiln);
        return kiln == null || mineToBox(team, item, kiln);
    }

    private static boolean kilnOutput(Team team, CoreBuild core) {
        if(!waterAvailable(core)){
            return true;
        }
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
        if(!Build.validPlace(Blocks.mechanicalPump, team, x, y, 0)){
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

    private static boolean ensureSteamGenerator(Team team) {
        if(structureBox(team, Blocks.steamGenerator) != null){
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
        if(core.items.get(Items.metaglass) < 20){
            return false;
        }
        return connectBoxes(team, null, pump, generator, Blocks.conduit, "水管 抽水泵 -> 蒸汽发电机");
    }

    // ---------------- 前线：电网前推 + 电弧炮群 ----------------

    /** 朝敌方核心方向前推电网，最多推到离核心 18 格。 */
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

                if(!Build.validPlace(Blocks.powerNode, team, x, y, 0)){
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
        if(stage < REACTIVE_STAGE || !reactionTimer.get(0, 120f)){
            return;
        }
        if(team.data().plans.size >= PLAN_LIMIT){
            return;
        }

        int enemyAir = countEnemies(team, core, 420f, true);
        int enemyGround = countEnemies(team, core, 420f, false);

        situation = BuildSituation.decide(new BuildSituation.Inputs(
                enemyAir, enemyGround, powerSatisfaction(team), hasPoweredConsumer(team),
                core.wasRecentlyDamaged(),
                countStructures(team, Blocks.duo), countStructures(team, Blocks.scatter),
                core.items.get(Items.silicon), core.items.get(Items.graphite)));

        Box coreBox = box(core.tile.x, core.tile.y, core.block);

        switch(situation){
            case ANTI_AIR -> placeStructures(team, coreBox, Blocks.scatter, false, 3, 7, 2);
            case GROUND_DEFENSE -> placeStructures(team, coreBox, Blocks.duo, false, 2, 6,
                    Math.min(2, Math.max(1, DUO_TARGET - countStructures(team, Blocks.duo))));
            case POWER -> ensureGenerators(team, core,
                    Math.min(countStructures(team, Blocks.combustionGenerator) + 2, POWER_CAP));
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
            Box smelter = structureWithInputs(team, Blocks.siliconSmelter, 2);
            if(smelter != null){
                // 熔炉缺料：先补沙，再补煤。
                if(mineToBox(team, Items.sand, smelter)){
                    return;
                }
                mineToBox(team, Items.coal, smelter);
                return;
            }
            if(countStructures(team, Blocks.siliconSmelter) < ECONOMY_SMELTER_CAP){
                placeStructures(team, coreBox, Blocks.siliconSmelter, true, 1, 6, 1);
            }
            return;
        }

        Box press = structureWithInputs(team, Blocks.graphitePress, 1);
        if(press != null && mineToBox(team, Items.coal, press)){
            return;
        }
        if(countStructures(team, Blocks.graphitePress) < ECONOMY_PRESS_CAP){
            placeStructures(team, coreBox, Blocks.graphitePress, true, 1, 6, 1);
        }
    }

    // ---------------- 双管炮、工厂与多钻头 ----------------

    /** 给还缺弹药的炮塔接一条供弹线；全部接满时返回 true。 */
    private static boolean feedTurrets(Team team, Block turret, Item item, int required) {
        Seq<Box> need = new Seq<>();
        for(Box box : structureBoxes(team, turret)){
            if(!hasConveyorInput(team, box)){
                need.add(box);
            }
        }
        if(need.isEmpty()){
            return true;
        }

        // 多台炮塔围着一个分配器，只开一口矿、接一条弹药线。
        if(feedCluster(team, need, item)){
            return true;
        }

        Box target = structureWithInputs(team, turret, required);
        if(target == null){
            return true;
        }
        if(!feedFromDrill(team, item, target)){
            return false;
        }
        // 排队后计划也算输入，重新检查一遍确认所有炮塔都接上了。
        return structureWithInputs(team, turret, required) == null;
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

    /** 统计某种矿的钻头数量；only 不为空时只统计指定钻机。 */
    private static int countDrills(Team team, Item item, @Nullable Block only) {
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

    /** 钻机覆盖的格子里有没有这种矿。 */
    private static boolean drillDrops(Block block, int x, int y, Item item) {
        Box area = box(x, y, block);
        for(int tx = area.x0; tx <= area.x1; tx++){
            for(int ty = area.y0; ty <= area.y1; ty++){
                Tile tile = Vars.world.tile(tx, ty);
                if(tile != null && tile.drop() == item){
                    return true;
                }
            }
        }
        return false;
    }

    /** 钻头数量不足时一次补齐差额（最多 4 台），避免每 20 tick 才开一口矿。 */
    private static boolean ensureDrillCount(Team team, Item item, int target, Box reference) {
        int count = countDrills(team, item, null);
        if(count >= target){
            return true;
        }

        int queued = 0;
        while(count < target && queued < BATCH && team.data().plans.size < PLAN_LIMIT){
            if(!mineToBox(team, item, reference)){
                break;
            }

            int next = countDrills(team, item, null);
            if(next <= count){
                // 没有新增就停，避免在同一处反复失败。
                break;
            }
            count = next;
            queued++;
        }
        return count >= target;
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

    /** 给还缺原料的工厂接线：先试已有的硅/石墨产线，再就地开矿。 */
    private static boolean feedFactories(Team team, Block factory, int required) {
        Box target = structureWithInputs(team, factory, required);
        if(target == null){
            return true;
        }
        if(!connectAny(team, Blocks.siliconSmelter, target)
                && !connectAny(team, Blocks.graphitePress, target)
                && !mineToBox(team, Items.lead, target)
                && !mineToBox(team, Items.copper, target)){
            return false;
        }
        return structureWithInputs(team, factory, required) == null;
    }

    /** 给所有缺原料的 T2 重构器接硅和石墨两条线。 */
    private static boolean feedReconstructors(Team team) {
        Box target = structureWithInputs(team, Blocks.additiveReconstructor, 2);
        if(target == null){
            return true;
        }
        if(!connectAny(team, Blocks.siliconSmelter, target)
                && !connectAny(team, Blocks.graphitePress, target)){
            return false;
        }
        return structureWithInputs(team, Blocks.additiveReconstructor, 2) == null;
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
        return Build.validPlace(transport, team, x, y, 0);
    }

    private static boolean queueChain(Team team, Item item, int drillX, int drillY,
                                      LayoutPlanner.Result plan, Block drill) {
        if(plan == null || !plan.ok || !canQueue(team, drill, drillX, drillY, 0)){
            return false;
        }
        if(!Actuator.queue(team, drill, drillX, drillY, 0)){
            return false;
        }
        if(!applyConveyorPlan(team, item, plan, "矿线")){
            // 传送带失败时把钻机计划也撤掉，避免留下孤零零的钻机。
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
     * 把布局结果写入计划：普通格铺传送带，交叉格把原传送带换成交叉器。
     * 先整体校验，再统一下单；任何一步失败都会回滚。
     */
    private static boolean applyConveyorPlan(Team team, Item item, LayoutPlanner.Result plan,
                                             String label) {
        for(LayoutPlanner.Step step : plan.steps){
            BlockPlan existing = plannedAt(team, step.x, step.y);
            if(existing != null){
                if(existing.block == Blocks.junction){
                    continue;
                }
                if(step.junction && existing.block == Blocks.conveyor){
                    continue;
                }
                if(existing.block == Blocks.conveyor
                        && BeltLedger.itemAt(team, step.x, step.y) == item){
                    continue;
                }
                return false;
            }
            if(!canQueue(team, Blocks.conveyor, step.x, step.y, step.rotation)){
                return false;
            }
        }

        List<long[]> added = new ArrayList<>();
        List<RestoredPlan> restored = new ArrayList<>();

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
                        rollbackPlan(team, added, restored);
                        return false;
                    }
                    added.add(new long[]{step.x, step.y});
                    BeltLedger.setJunction(team, step.x, step.y);
                }else{
                    BeltLedger.setItem(team, step.x, step.y, item);
                }
                continue;
            }

            if(!Actuator.queue(team, Blocks.conveyor, step.x, step.y, step.rotation)){
                rollbackPlan(team, added, restored);
                return false;
            }
            added.add(new long[]{step.x, step.y});
            BeltLedger.setItem(team, step.x, step.y, item);
        }

        return true;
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

    private static void rollbackPlan(Team team, List<long[]> added, List<RestoredPlan> restored) {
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
    }

    private record RestoredPlan(BlockPlan plan, Item item) {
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
        return Build.validPlace(block, team, x, y, rotation)
                && !Actuator.overlapsPlanned(team, block, x, y);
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

    private static @Nullable Box structureBox(Team team, Block block) {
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

    private static Box box(int x, int y, Block block) {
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

    private record Box(int x0, int y0, int x1, int y1) {
    }
}
