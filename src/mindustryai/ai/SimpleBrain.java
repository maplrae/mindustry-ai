package mindustryai.ai;

import arc.math.geom.Point2;
import arc.struct.Seq;
import arc.util.Interval;
import arc.util.Log;
import arc.util.Nullable;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.game.Teams.BlockPlan;
import mindustry.gen.Building;
import mindustry.type.Item;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.storage.CoreBlock;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustry.world.blocks.units.UnitFactory;
import mindustry.world.blocks.units.UnitFactory.UnitFactoryBuild;
import mindustryai.act.Actuator;
import mindustryai.log.JsonlLog;
import mindustryai.observe.Observer;
import mindustryai.observe.TeamSnapshot;

import java.util.ArrayDeque;
import java.util.Arrays;

/**
 * 内置规则 AI 的建造顺序。
 *
 * M2：铜矿线 -> 铅矿线 -> 石墨压机 -> 硅熔炉 -> 燃烧发电 -> 电网 -> 地面工厂 -> 散射炮。
 * M3：第二发电机 -> 维修器 -> 电网扩展 -> 分矿 -> 扩建核心 -> 分矿矿线。
 *
 * 所有动作都经过 Actuator，真实扣材料、真实建造。每个阶段只尝试一次规划，
 * 成功入队后进入下一阶段；连续失败则跳过，避免卡死在缺矿的地图上。
 * 全部阶段完成后进入维护模式：补建被拆的关键设施、重建核心、保持维修覆盖。
 */
public final class SimpleBrain {

    private static final Interval timer = new Interval(2);

    private static final int SEARCH_RADIUS = 30;
    private static final int MAX_PATH = 96;
    private static final int MAX_CHAIN_ATTEMPTS = 256;
    private static final int PLAN_LIMIT = 28;
    private static final int MAX_STAGE_ATTEMPTS = 120;

    private static final int GENERATOR_TARGET = 2;
    private static final int MENDER_TARGET = 2;
    private static final int POWER_NODE_TARGET = 3;

    private static final String[] STAGE_NAMES = {
            "铜矿线", "铅矿线", "石墨压机", "压机煤线",
            "硅熔炉", "熔炉沙线", "熔炉煤线", "燃烧发电机",
            "发电机煤线", "电网节点", "地面工厂", "工厂铅线", "工厂硅线",
            "散射炮", "炮塔铅线",
            "第二发电机", "电网扩展", "维修器", "分矿", "扩建核心", "分矿矿线"
    };

    private static int stage;
    private static int stageAttempts;
    /** 队伍历史上同时拥有的核心峰值，用于判断核心是否被拆掉。 */
    private static int peakCores;

    private SimpleBrain() {
    }

    public static void reset() {
        timer.clear();
        stage = 0;
        stageAttempts = 0;
        peakCores = 0;
    }

    public static String stageName() {
        return stage >= STAGE_NAMES.length ? "维护" : STAGE_NAMES[stage];
    }

    public static boolean completed() {
        return stage >= STAGE_NAMES.length;
    }

    /** 每约 1 秒推进一个建造阶段，避免给建造队列塞太多计划。 */
    public static void update(Team team) {
        if(!timer.get(0, 60f)){
            return;
        }

        TeamSnapshot snapshot = Observer.snapshot(team);
        if(snapshot.core == null){
            return;
        }

        peakCores = Math.max(peakCores, team.cores().size);

        if(Actuator.countBuilders(team) == 0 && !Actuator.ensureBuilder(team, snapshot.core)){
            return;
        }

        ensureFactoryProduction(team);

        if(stage >= STAGE_NAMES.length){
            maintain(team, snapshot.core);
            return;
        }

        if(team.data().plans.size >= PLAN_LIMIT){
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

    private static boolean runStage(Team team, CoreBuild core) {
        return switch(stage){
            case 0 -> mineToBox(team, Items.copper, box(core.tile.x, core.tile.y, core.block));
            case 1 -> mineToBox(team, Items.lead, box(core.tile.x, core.tile.y, core.block));
            case 2 -> ensureStructure(team, box(core.tile.x, core.tile.y, core.block),
                    Blocks.graphitePress, true, 1, 3);
            case 3 -> mineToBox(team, Items.coal, structureBox(team, Blocks.graphitePress));
            case 4 -> ensureStructure(team, box(core.tile.x, core.tile.y, core.block),
                    Blocks.siliconSmelter, true, 1, 4);
            case 5 -> mineToBox(team, Items.sand, structureBox(team, Blocks.siliconSmelter));
            case 6 -> mineToBox(team, Items.coal, structureBox(team, Blocks.siliconSmelter));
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
            case 13 -> ensureStructure(team, box(core.tile.x, core.tile.y, core.block),
                    Blocks.scatter, false, 4, 8);
            case 14 -> mineToBox(team, Items.lead, structureBox(team, Blocks.scatter));
            // M3：电力扩容 -> 电网扩展 -> 维修覆盖 -> 远距离分矿 -> 第二核心 -> 分矿矿线
            case 15 -> ensureGenerators(team, core);
            case 16 -> ensurePowerNodes(team, core);
            case 17 -> ensureStructureCount(team, Blocks.mender, MENDER_TARGET,
                    fallback(structureBox(team, Blocks.powerNode), core), true, 2, 5);
            case 18 -> mineDistant(team, Items.copper, core);
            case 19 -> ensureSpareCore(team, core);
            case 20 -> mineSpareCore(team, core);
            default -> true;
        };
    }

    private static Box fallback(@Nullable Box box, CoreBuild core) {
        return box != null ? box : box(core.tile.x, core.tile.y, core.block);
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
        if(countStructures(team, block) >= target){
            return true;
        }
        placeStructure(team, reference, block, touch, minRadius, maxRadius);
        return countStructures(team, block) >= target;
    }

    private static boolean placeStructure(Team team, Box reference, Block block,
                                          boolean touch, int minRadius, int maxRadius) {
        int rx = (reference.x0 + reference.x1) / 2;
        int ry = (reference.y0 + reference.y1) / 2;

        for(int radius = minRadius; radius <= maxRadius; radius++){
            for(int dx = -radius; dx <= radius; dx++){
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
                        return true;
                    }
                }
            }
        }

        return false;
    }

    /**
     * 在目标附近找矿，规划一条“钻机 + 传送带 -> 目标建筑”的完整链。
     * 失败时不留下任何计划，下一轮可以安全重试。
     */
    private static boolean mineToBox(Team team, Item item, @Nullable Box target) {
        if(target == null){
            return false;
        }

        int cx = (target.x0 + target.x1) / 2;
        int cy = (target.y0 + target.y1) / 2;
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
                            int[] path = findPath(team, target, source);
                            if(path == null){
                                continue;
                            }
                            if(queueChain(team, item, px, py, target, path)){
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
        int cx = (target.x0 + target.x1) / 2;
        int cy = (target.y0 + target.y1) / 2;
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
                            if(attempts++ >= MAX_CHAIN_ATTEMPTS){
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
                            int[] path = findPath(team, target, source);
                            if(path == null){
                                continue;
                            }
                            if(queueChain(team, item, px, py, target, path)){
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
    private static boolean ensureGenerators(Team team, CoreBuild core) {
        Seq<Box> generators = structureBoxes(team, Blocks.combustionGenerator);

        if(generators.size < GENERATOR_TARGET){
            Box reference = generators.isEmpty()
                    ? box(core.tile.x, core.tile.y, core.block)
                    : generators.peek();
            placeStructure(team, reference, Blocks.combustionGenerator, true, 1, 4);
            return false;
        }

        for(Box generator : generators){
            if(!hasConveyorInput(team, generator)){
                return mineToBox(team, Items.coal, generator);
            }
        }
        return true;
    }

    /**
     * 地面工厂造好后会自动选择第一个可生产单位，但这里再兜底一次：
     * 某些建造路径不会触发 created()，currentPlan 为 -1 时工厂不会接收材料。
     */
    private static void ensureFactoryProduction(Team team) {
        for(Building building : team.data().buildings){
            if(building.block == Blocks.groundFactory
                    && building instanceof UnitFactoryBuild factory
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

        int[] path = findPath(team, target, source);
        if(path == null){
            return false;
        }

        int[] rotations = rotationsForPath(target, path);
        if(rotations == null){
            return false;
        }

        for(int i = 0; i < path.length; i++){
            int x = Point2.x(path[i]), y = Point2.y(path[i]);
            if(!canQueue(team, Blocks.conveyor, x, y, rotations[i])){
                return false;
            }
        }

        int before = team.data().plans.size;
        for(int i = 0; i < path.length; i++){
            int x = Point2.x(path[i]), y = Point2.y(path[i]);
            if(!Actuator.queue(team, Blocks.conveyor, x, y, rotations[i])){
                while(team.data().plans.size > before){
                    team.data().plans.removeLast();
                }
                return false;
            }
        }

        Log.info("[mindustry-ai] @ 连接 @ -> @：传送带 @ 格",
                team.name, sourceBlock.name, target.x0 + "," + target.y0, path.length);
        JsonlLog.event("factory-link", "team", team.name, "source", sourceBlock.name,
                "conveyors", path.length);
        return true;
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
        int cx = core.tile.x, cy = core.tile.y;

        for(int radius = 8; radius <= 100; radius++){
            for(int dx = -radius; dx <= radius; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius){
                        continue;
                    }

                    Tile tile = Vars.world.tile(cx + dx, cy + dy);
                    if(tile != null && tile.floor().allowCorePlacement){
                        return true;
                    }
                }
            }
        }

        return false;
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
        Box powerReference = nodeBox != null ? nodeBox : coreBox;
        if(countStructures(team, Blocks.mender) < MENDER_TARGET
                && placeStructure(team, powerReference, Blocks.mender, true, 2, 5)){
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
    }

    private static boolean placeCoreOnSpareZone(Team team, CoreBuild core) {
        int cx = core.tile.x, cy = core.tile.y;

        for(int radius = 8; radius <= 100; radius++){
            for(int dx = -radius; dx <= radius; dx++){
                for(int dy = -radius; dy <= radius; dy++){
                    if(Math.max(Math.abs(dx), Math.abs(dy)) != radius){
                        continue;
                    }

                    int x = cx + dx, y = cy + dy;
                    Tile tile = Vars.world.tile(x, y);
                    if(tile == null || !tile.floor().allowCorePlacement){
                        continue;
                    }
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

    /**
     * 从目标建筑边缘 BFS 到钻机边缘，返回从钻机侧到目标侧的传送带路径。
     * 每个 int 是 Point2.pack(x, y)。
     */
    private static @Nullable int[] findPath(Team team, Box target, Box source) {
        int minX = Math.max(0, Math.min(target.x0, source.x0) - 16);
        int maxX = Math.min(Vars.world.width() - 1, Math.max(target.x1, source.x1) + 16);
        int minY = Math.max(0, Math.min(target.y0, source.y0) - 16);
        int maxY = Math.min(Vars.world.height() - 1, Math.max(target.y1, source.y1) + 16);

        int gw = maxX - minX + 1, gh = maxY - minY + 1;
        int[] parent = new int[gw * gh];
        Arrays.fill(parent, -2);

        ArrayDeque<Integer> open = new ArrayDeque<>();

        // 从目标建筑四周开始，路径最后会从这些格子流入目标。
        for(int x = target.x0; x <= target.x1; x++){
            addStart(team, parent, open, x, target.y0 - 1, minX, minY, maxX, maxY, gw, target, source);
            addStart(team, parent, open, x, target.y1 + 1, minX, minY, maxX, maxY, gw, target, source);
        }
        for(int y = target.y0; y <= target.y1; y++){
            addStart(team, parent, open, target.x0 - 1, y, minX, minY, maxX, maxY, gw, target, source);
            addStart(team, parent, open, target.x1 + 1, y, minX, minY, maxX, maxY, gw, target, source);
        }

        int[] ndx = {1, 0, -1, 0};
        int[] ndy = {0, 1, 0, -1};
        int end = -1;

        while(!open.isEmpty()){
            int node = open.removeFirst();
            int x = minX + node % gw;
            int y = minY + node / gw;

            if(adjacentTo(x, y, source)){
                end = node;
                break;
            }

            for(int d = 0; d < 4; d++){
                int nx = x + ndx[d], ny = y + ndy[d];
                if(nx < minX || nx > maxX || ny < minY || ny > maxY){
                    continue;
                }

                int next = (ny - minY) * gw + (nx - minX);
                if(parent[next] != -2){
                    continue;
                }
                if(inBox(nx, ny, target) || inBox(nx, ny, source)){
                    continue;
                }
                if(!beltPlaceable(team, nx, ny)){
                    continue;
                }

                parent[next] = node;
                open.addLast(next);
            }
        }

        if(end == -1){
            return null;
        }

        // 反向重建：end(钻机侧) -> root(目标侧)
        int[] reverse = new int[MAX_PATH + 1];
        int length = 0;
        int node = end;
        while(node != -1){
            if(length > MAX_PATH){
                return null;
            }
            reverse[length++] = node;
            node = parent[node];
        }

        int[] path = new int[length];
        for(int i = 0; i < length; i++){
            int index = reverse[i];
            int x = minX + index % gw;
            int y = minY + index / gw;
            path[i] = Point2.pack(x, y);
        }
        return path;
    }

    private static void addStart(Team team, int[] parent, ArrayDeque<Integer> open,
                                 int x, int y, int minX, int minY, int maxX, int maxY, int gw,
                                 Box target, Box source) {
        if(x < minX || x > maxX || y < minY || y > maxY){
            return;
        }
        if(inBox(x, y, target) || inBox(x, y, source)){
            return;
        }
        if(!beltPlaceable(team, x, y)){
            return;
        }

        int index = (y - minY) * gw + (x - minX);
        if(parent[index] != -2){
            return;
        }
        parent[index] = -1;
        open.addLast(index);
    }

    private static boolean beltPlaceable(Team team, int x, int y) {
        if(Vars.world.tile(x, y) == null){
            return false;
        }
        // 避开已计划的钻机和传送带，给第二条矿线留出独立的路线。
        if(Actuator.overlapsPlanned(team, Blocks.conveyor, x, y)){
            return false;
        }
        return Build.validPlace(Blocks.conveyor, team, x, y, 0);
    }

    private static boolean queueChain(Team team, Item item, int drillX, int drillY,
                                      Box target, int[] path) {
        int[] rotations = rotationsForPath(target, path);
        if(rotations == null){
            return false;
        }

        if(!canQueue(team, Blocks.mechanicalDrill, drillX, drillY, 0)){
            return false;
        }
        for(int i = 0; i < path.length; i++){
            int x = Point2.x(path[i]), y = Point2.y(path[i]);
            if(!canQueue(team, Blocks.conveyor, x, y, rotations[i])){
                return false;
            }
        }

        int before = team.data().plans.size;
        if(!Actuator.queue(team, Blocks.mechanicalDrill, drillX, drillY, 0)){
            return false;
        }

        for(int i = 0; i < path.length; i++){
            int x = Point2.x(path[i]), y = Point2.y(path[i]);
            if(!Actuator.queue(team, Blocks.conveyor, x, y, rotations[i])){
                // 回滚这次规划，避免留下半条传送带。
                while(team.data().plans.size > before){
                    team.data().plans.removeLast();
                }
                return false;
            }
        }

        Log.info("[mindustry-ai] @ 规划 @ 矿线：钻机 (@, @)，传送带 @ 格",
                team.name, item.name, drillX, drillY, path.length);
        JsonlLog.event("economy-plan", "team", team.name, "item", item.name,
                "x", drillX, "y", drillY, "conveyors", path.length);
        return true;
    }

    /** 按路径顺序算传送带朝向；最后一格必须能指向目标建筑。 */
    private static @Nullable int[] rotationsForPath(Box target, int[] path) {
        int[] rotations = new int[path.length];

        for(int i = 0; i < path.length; i++){
            int x = Point2.x(path[i]), y = Point2.y(path[i]);
            if(i + 1 < path.length){
                rotations[i] = direction(Point2.x(path[i + 1]) - x, Point2.y(path[i + 1]) - y);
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

    private static boolean inBox(int x, int y, Box box) {
        return x >= box.x0 && x <= box.x1 && y >= box.y0 && y <= box.y1;
    }

    private static boolean adjacentTo(int x, int y, Box box) {
        int[] ndx = {1, 0, -1, 0};
        int[] ndy = {0, 1, 0, -1};

        for(int d = 0; d < 4; d++){
            if(inBox(x + ndx[d], y + ndy[d], box)){
                return true;
            }
        }
        return false;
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
