package mindustryai.ai;

import arc.math.geom.Vec2;
import arc.struct.Seq;
import arc.util.Interval;
import arc.util.Log;
import arc.util.Nullable;
import arc.util.Time;
import mindustry.Vars;
import mindustry.ai.UnitCommand;
import mindustry.ai.types.CommandAI;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.entities.Units;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Unit;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustry.world.blocks.units.Reconstructor.ReconstructorBuild;
import mindustry.world.meta.BlockFlag;
import mindustryai.Difficulty;
import mindustryai.ModSettings;
import mindustryai.brain.ArmyTactics;
import mindustryai.brain.WorldModel;
import mindustryai.brain.WorldView;
import mindustryai.log.JsonlLog;
import mindustryai.nn.ActionSpace;
import mindustryai.nn.NnDecision;
import mindustryai.nn.NnPolicy;
import mindustryai.nn.NnWorldView;
import mindustryai.observe.NnWorldViewBuilder;
import mindustryai.observe.Observer;
import mindustryai.observe.WorldViewBuilder;
import mindustryai.order.Order;
import mindustryai.order.OrderBus;
import mindustryai.order.SquadManager;

import java.util.HashMap;

/**
 * M3 军队指挥：把工厂真实生产的战斗单位编成一支队伍，在集结点待命，
 * 按威胁和兵力决定防守、进攻或撤退。
 *
 * 单位本身仍然是官方 CommandAI，移动、寻路和开火都走游戏原生逻辑；
 * 这里只下发位置和目标，不直接修改单位状态，也不给免费单位。
 *
 * M3 补丁：战术判断改为“简易神经网络 + 内置规则兜底”（见 brain.ArmyTactics），
 * 并记录每个单位上一次收到的指令，位置没变就不再重复下发。
 * M3 补丁2：把空闲 T1 单位送进 T2 重构器升级，升级期间不覆盖它的 enterPayload 指令。
 */
public final class ArmyCommander {

    public enum State {
        GATHER("集结"),
        DEFEND("防守"),
        ATTACK("进攻");

        public final String title;

        State(String title) {
            this.title = title;
        }
    }

    /** 核心附近多大范围内找最近的敌人（防守时贴上去打）。 */
    private static final float ATTACKER_RADIUS = 600f;
    /** 生命值低于这个比例的单位回核心方向撤退。 */
    private static final float RETREAT_HEALTH = 0.35f;
    /** 集结点离核心的距离（像素）。 */
    private static final float RALLY_OFFSET = 72f;
    /** 指令位置量化精度；目标移动不足半格时不重新下发。 */
    private static final float COMMAND_GRID = 16f;
    /** 撤退指令的类别标记，和 State 的序号区分开。 */
    private static final int RETREAT_KIND = 3;
    /** 指令缓存超过这个数量就整体清空，避免阵亡单位残留。 */
    private static final int COMMAND_CACHE_LIMIT = 256;

    /** 单支队伍的军队指令状态；双方托管时两队各有一份。 */
    private static final class Cmd {
        final Interval timer = new Interval(1);
        final Vec2 rally = new Vec2();
        /** 单位 id -> 上一次下发的指令（状态 + 量化坐标）。 */
        final HashMap<Integer, Long> commanded = new HashMap<>();
        State state = State.GATHER;
        int army;
        int threat;
        int waves;
    }

    private static final HashMap<Team, Cmd> states = new HashMap<>();
    /** 指令下发用的临时坐标，顺序执行时共用一份即可。 */
    private static final Vec2 temporary = new Vec2();

    private ArmyCommander() {
    }

    public static void reset() {
        states.clear();
    }

    /** 只清掉一支队伍的军队状态。 */
    public static void reset(Team team) {
        states.remove(team);
    }

    private static Cmd cmd(Team team) {
        return states.computeIfAbsent(team, key -> new Cmd());
    }

    public static String status(Team team) {
        Cmd cmd = states.get(team);
        if(cmd == null){
            return "军队 0 · " + State.GATHER.title;
        }
        return "军队 " + cmd.army + " · " + cmd.state.title + (cmd.threat > 0 ? " · 威胁 " + cmd.threat : "");
    }

    public static int waves(Team team) {
        Cmd cmd = states.get(team);
        return cmd == null ? 0 : cmd.waves;
    }

    public static void update(Team team) {
        Cmd cmd = cmd(team);

        if(!cmd.timer.get(0, 90f)){
            return;
        }

        CoreBuild core = team.core();
        if(core == null){
            cmd.state = State.GATHER;
            cmd.army = 0;
            cmd.threat = 0;
            cmd.commanded.clear();
            return;
        }

        Seq<Unit> units = new Seq<>(false);
        float healthSum = 0f;

        for(Unit unit : team.data().units){
            if(unit.isValid() && unit.isCommandable() && unit.type.buildSpeed <= 0f
                    && (unit.type.targetGround || unit.type.targetAir)){
                units.add(unit);
                healthSum += unit.health / unit.maxHealth;
            }
        }
        cmd.army = units.size;
        float avgHealth = cmd.army == 0 ? 0f : healthSum / cmd.army;

        int[] enemies = {0};
        // 和 HUD 使用同一个威胁半径：外围工厂、炮塔被打时也算敌人压境。
        Units.nearbyEnemies(team, core.x, core.y, Observer.THREAT_RADIUS, unit -> enemies[0]++);
        // 核心最近 5 秒确实挨打但附近没有可数单位（远程火力）时，至少算 1 个威胁，
        // 避免威胁显示为 0，也让军队别在挨打时还以为局势平静。
        if(enemies[0] == 0 && core.wasRecentlyDamaged()){
            enemies[0] = 1;
        }
        cmd.threat = enemies[0];

        Building enemyCore = nearestEnemyCore(team, core);
        // 集结点朝敌方核心方向前移，单位不会全挤在核心背后。
        if(enemyCore != null){
            float dx = enemyCore.x - core.x, dy = enemyCore.y - core.y;
            float length = (float)Math.sqrt(dx * dx + dy * dy);
            if(length > 1f){
                cmd.rally.set(core.x + dx / length * RALLY_OFFSET, core.y + dy / length * RALLY_OFFSET);
            }else{
                cmd.rally.set(core.x + RALLY_OFFSET, core.y);
            }
        }else{
            cmd.rally.set(core.x + RALLY_OFFSET, core.y);
        }

        ArmyTactics.Result decision = ArmyTactics.decide(new ArmyTactics.Situation(
                cmd.army == 0 ? 0 : Math.max(1, Math.round(cmd.army * Difficulty.current().military)),
                // 只看“最近 5 秒挨过打”：damaged() 掉过一次血就永远为真，
                // 会让网络一直以为核心正在被攻击，军队永远不敢出门。
                cmd.threat, core.wasRecentlyDamaged(), enemyCore != null,
                avgHealth, core.health / core.maxHealth,
                core.items.get(Items.copper), core.items.get(Items.silicon)));

        State next = switch(decision.decision()){
            case ATTACK -> State.ATTACK;
            case DEFEND -> State.DEFEND;
            case GATHER -> State.GATHER;
        };

        // 玩家/LLM 的全队指令优先于战术网络：进攻、坚守、集结直接覆盖决策。
        boolean commanded = false;
        Order cue = OrderBus.current(team.id, Order.ALL_SQUADS, Time.time);
        if(cue != null && cue.source != Order.Source.AI && cue.type != Order.Type.STANCE){
            State forced = switch(cue.type){
                case ATTACK_MOVE, ATTACK_TARGET ->
                        cmd.army > 0 && enemyCore != null ? State.ATTACK : null;
                case HOLD -> State.DEFEND;
                case RALLY -> State.GATHER;
                default -> null;
            };
            if(forced != null){
                next = forced;
                commanded = true;
            }
        }

        // `/ai army N` 提高发起进攻所需的最少兵力（0 表示用默认值）。
        int attackMin = Math.max(ArmyTactics.ATTACK_MIN_ARMY, ModSettings.targetArmy());

        // 0.6.0：世界状态评估网络给姿态，微调自动决策（预训练完成前不干预）。
        if(WorldModel.ready() && cue == null){
            WorldView view = WorldViewBuilder.build(team, Observer.snapshot(team),
                    units.size, enemies[0], next.ordinal() / 2f);
            WorldModel.Result posture = WorldModel.shared().predict(view);

            if(posture.stance() == WorldModel.Stance.DEFEND && next == State.ATTACK){
                next = State.DEFEND;
            }else if(posture.stance() == WorldModel.Stance.ATTACK && next == State.GATHER
                    && cmd.army >= attackMin){
                next = State.ATTACK;
            }
        }

        // 0.6.12：多头网络 v2（默认关闭；置信度不足/非法动作/局势剧变由门控回退规则）。
        boolean brainNetwork = decision.network();
        float brainConfidence = decision.confidence();
        if(ModSettings.nnEnabled() && NnPolicy.ready() && cue == null && !commanded){
            NnWorldView nnView = NnWorldViewBuilder.build(team, Observer.snapshot(team),
                    enemies[0], enemyCore != null);
            int armyRule = switch(decision.decision()){
                case ATTACK -> ActionSpace.ArmyAction.ATTACK.ordinal();
                case DEFEND -> ActionSpace.ArmyAction.DEFEND.ordinal();
                case GATHER -> ActionSpace.ArmyAction.GATHER.ordinal();
            };
            int[] ruleActions = {
                    ActionSpace.BuildAction.HOLD.ordinal(),
                    armyRule,
                    ActionSpace.TargetAction.NONE.ordinal(),
                    ActionSpace.LayoutAction.DIRECT.ordinal()
            };
            ActionSpace.Mask mask = ActionSpace.Mask.all();
            if(enemyCore == null || cmd.army < attackMin){
                mask.allow(ActionSpace.ARMY, ActionSpace.ArmyAction.ATTACK.ordinal(), false);
            }
            NnDecision nnDecision = NnPolicy.decide(nnView, mask, ruleActions);
            brainNetwork = nnDecision.network();
            brainConfidence = nnDecision.confidence();
            if(nnDecision.network()){
                int armyAction = nnDecision.action(ActionSpace.ARMY);
                if(armyAction == ActionSpace.ArmyAction.ATTACK.ordinal()){
                    next = State.ATTACK;
                }else if(armyAction == ActionSpace.ArmyAction.DEFEND.ordinal()
                        || armyAction == ActionSpace.ArmyAction.RETREAT.ordinal()){
                    next = State.DEFEND;
                }else{
                    next = State.GATHER;
                }
            }
        }

        // 行为开关只约束自动决策，玩家/LLM 的明确指令仍然生效。
        if(!commanded){
            if(!ModSettings.attackEnabled() && next == State.ATTACK){
                next = State.DEFEND;
            }
            // 关闭扩张：只在已经出门的进攻波次中继续，不再从集结主动转进攻。
            if(!ModSettings.expandEnabled() && next == State.ATTACK && cmd.state == State.GATHER){
                next = State.GATHER;
            }
            if(next == State.ATTACK && cmd.army < attackMin){
                next = State.GATHER;
            }
        }

        if(next != cmd.state){
            if(next == State.ATTACK){
                cmd.waves++;
                JsonlLog.event("army-wave", "team", team.name, "wave", cmd.waves, "units", cmd.army);
            }
            JsonlLog.event("army-state", "team", team.name, "state", next.name(),
                    "units", cmd.army, "threat", cmd.threat,
                    "brain", brainNetwork ? "nn" : "rule",
                    "confidence", Math.round(brainConfidence * 100f));
            Log.info("[mindustry-ai] @ 军队状态：@（单位 @，威胁 @，@ 置信度 @%）",
                    team.name, next.title, cmd.army, cmd.threat,
                    brainNetwork ? "神经网络" : "规则",
                    Math.round(brainConfidence * 100f));
            cmd.state = next;
        }

        if(cmd.commanded.size() > COMMAND_CACHE_LIMIT){
            cmd.commanded.clear();
        }

        Unit attacker = Units.closestEnemy(team, core.x, core.y, ATTACKER_RADIUS, unit -> unit.isValid());

        // T2：把空闲的 T1 单位送进重构器升级（真实消耗硅和石墨），一次只送一个。
        ReconstructorBuild reconstructor = findReconstructor(team);
        Unit upgradeCandidate = null;

        if(reconstructor != null && reconstructor.payload == null
                && canRunUpgrade(reconstructor, team) && !anyUnitEntering(units)){
            for(Unit unit : units){
                if(unit.health >= unit.maxHealth * 0.6f && reconstructor.hasUpgrade(unit.type)){
                    upgradeCandidate = unit;
                    break;
                }
            }
        }

        for(Unit unit : units){
            // 编队有玩家/LLM 指令时，这个单位交给 OrderExecutor，自动逻辑不再覆盖。
            int squadIndex = SquadManager.squadIndex(unit.id);
            Order squadOrder = OrderBus.current(team.id, squadIndex, Time.time);
            if(squadOrder != null && squadOrder.source != Order.Source.AI
                    && squadOrder.type != Order.Type.STANCE){
                continue;
            }

            // 已经在前往重构器的单位不再接受军队指令，否则会反复打断升级。
            if(unit.command().command == UnitCommand.enterPayloadCommand){
                if(reconstructor == null){
                    // 重构器被拆掉了，把单位放回军队。
                    unit.command().command(UnitCommand.moveCommand);
                    cmd.commanded.remove(unit.id);
                }else{
                    continue;
                }
            }

            if(unit == upgradeCandidate){
                CommandAI upgradeCommand = unit.command();
                upgradeCommand.command(UnitCommand.enterPayloadCommand);
                upgradeCommand.commandPosition(temporary.set(reconstructor.x, reconstructor.y));
                cmd.commanded.remove(unit.id);
                continue;
            }

            boolean retreat = unit.health < unit.maxHealth * RETREAT_HEALTH;
            boolean targetCore = false;
            float commandX, commandY;

            if(retreat){
                commandX = core.x;
                commandY = core.y;
            }else if(cmd.state == State.DEFEND){
                commandX = attacker != null ? attacker.x : core.x;
                commandY = attacker != null ? attacker.y : core.y;
            }else if(cmd.state == State.ATTACK && enemyCore != null){
                commandX = enemyCore.x;
                commandY = enemyCore.y;
                targetCore = true;
            }else{
                commandX = cmd.rally.x;
                commandY = cmd.rally.y;
            }

            long key = commandKey(retreat ? RETREAT_KIND : cmd.state.ordinal(), commandX, commandY);
            Long previous = cmd.commanded.get(unit.id);
            if(previous != null && previous.longValue() == key){
                // 状态和目标都没变，不重复下指令，减少 CommandAI 的无谓重置。
                continue;
            }

            CommandAI command = unit.command();
            command.commandPosition(temporary.set(commandX, commandY));
            if(targetCore){
                command.commandTarget(enemyCore, false);
            }
            cmd.commanded.put(unit.id, key);
        }
    }

    /** 状态 + 量化坐标打包成 long，用于判断指令是否真的变了。 */
    private static long commandKey(int kind, float x, float y) {
        int qx = Math.round(x / COMMAND_GRID);
        int qy = Math.round(y / COMMAND_GRID);

        return ((long)(kind & 0xF) << 48)
                | ((long)(qx & 0xFFFFFF) << 24)
                | (qy & 0xFFFFFFL);
    }

    private static @Nullable ReconstructorBuild findReconstructor(Team team) {
        for(Building building : team.data().buildings){
            if(building.block == Blocks.additiveReconstructor
                    && building instanceof ReconstructorBuild reconstructor){
                return reconstructor;
            }
        }
        return null;
    }

    private static boolean anyUnitEntering(Seq<Unit> units) {
        for(Unit unit : units){
            if(unit.command().command == UnitCommand.enterPayloadCommand){
                return true;
            }
        }
        return false;
    }

    /** 重构器有电、材料够一次升级时才送单位进去。 */
    private static boolean canRunUpgrade(ReconstructorBuild reconstructor, Team team) {
        if(reconstructor.power.status < 0.01f){
            return false;
        }

        // 对应 additive-reconstructor 的 40 硅 + 40 石墨，按规则里的单位成本倍率换算。
        int cost = Math.max(1, Math.round(40f * Vars.state.rules.unitCost(team)));
        return reconstructor.items.has(Items.silicon, cost)
                && reconstructor.items.has(Items.graphite, cost);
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
}
