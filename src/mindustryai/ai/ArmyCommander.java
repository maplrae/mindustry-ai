package mindustryai.ai;

import arc.math.geom.Vec2;
import arc.struct.Seq;
import arc.util.Interval;
import arc.util.Log;
import arc.util.Nullable;
import mindustry.Vars;
import mindustry.ai.types.CommandAI;
import mindustry.content.Items;
import mindustry.entities.Units;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Unit;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustry.world.meta.BlockFlag;
import mindustryai.brain.ArmyTactics;
import mindustryai.log.JsonlLog;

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

    private static final Interval timer = new Interval(1);

    /** 核心附近多大范围内统计威胁。 */
    private static final float THREAT_RADIUS = 420f;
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

    private static final Vec2 rally = new Vec2();
    private static final Vec2 temporary = new Vec2();
    /** 单位 id -> 上一次下发的指令（状态 + 量化坐标）。 */
    private static final HashMap<Integer, Long> commanded = new HashMap<>();

    private static State state = State.GATHER;
    private static int army;
    private static int threat;
    private static int waves;

    private ArmyCommander() {
    }

    public static void reset() {
        timer.clear();
        state = State.GATHER;
        army = 0;
        threat = 0;
        waves = 0;
        commanded.clear();
    }

    public static String status() {
        return "军队 " + army + " · " + state.title + (threat > 0 ? " · 威胁 " + threat : "");
    }

    public static int waves() {
        return waves;
    }

    public static void update(Team team) {
        if(!timer.get(0, 90f)){
            return;
        }

        CoreBuild core = team.core();
        if(core == null){
            state = State.GATHER;
            army = 0;
            threat = 0;
            commanded.clear();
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
        army = units.size;
        float avgHealth = army == 0 ? 0f : healthSum / army;

        int[] enemies = {0};
        Units.nearbyEnemies(team, core.x, core.y, THREAT_RADIUS, unit -> enemies[0]++);
        threat = enemies[0];

        Building enemyCore = nearestEnemyCore(team, core);
        rally.set(core.x + RALLY_OFFSET, core.y);

        ArmyTactics.Result decision = ArmyTactics.decide(new ArmyTactics.Situation(
                army, threat, core.damaged(), enemyCore != null, avgHealth,
                core.health / core.maxHealth,
                core.items.get(Items.copper), core.items.get(Items.silicon)));

        State next = switch(decision.decision()){
            case ATTACK -> State.ATTACK;
            case DEFEND -> State.DEFEND;
            case GATHER -> State.GATHER;
        };

        if(next != state){
            if(next == State.ATTACK){
                waves++;
                JsonlLog.event("army-wave", "team", team.name, "wave", waves, "units", army);
            }
            JsonlLog.event("army-state", "team", team.name, "state", next.name(),
                    "units", army, "threat", threat,
                    "brain", decision.network() ? "nn" : "rule",
                    "confidence", Math.round(decision.confidence() * 100f));
            Log.info("[mindustry-ai] @ 军队状态：@（单位 @，威胁 @，@ 置信度 @%）",
                    team.name, next.title, army, threat,
                    decision.network() ? "神经网络" : "规则",
                    Math.round(decision.confidence() * 100f));
            state = next;
        }

        if(commanded.size() > COMMAND_CACHE_LIMIT){
            commanded.clear();
        }

        Unit attacker = Units.closestEnemy(team, core.x, core.y, THREAT_RADIUS, unit -> unit.isValid());

        for(Unit unit : units){
            boolean retreat = unit.health < unit.maxHealth * RETREAT_HEALTH;
            boolean targetCore = false;
            float commandX, commandY;

            if(retreat){
                commandX = core.x;
                commandY = core.y;
            }else if(state == State.DEFEND){
                commandX = attacker != null ? attacker.x : core.x;
                commandY = attacker != null ? attacker.y : core.y;
            }else if(state == State.ATTACK && enemyCore != null){
                commandX = enemyCore.x;
                commandY = enemyCore.y;
                targetCore = true;
            }else{
                commandX = rally.x;
                commandY = rally.y;
            }

            long key = commandKey(retreat ? RETREAT_KIND : state.ordinal(), commandX, commandY);
            Long previous = commanded.get(unit.id);
            if(previous != null && previous.longValue() == key){
                // 状态和目标都没变，不重复下指令，减少 CommandAI 的无谓重置。
                continue;
            }

            CommandAI command = unit.command();
            command.commandPosition(temporary.set(commandX, commandY));
            if(targetCore){
                command.commandTarget(enemyCore, false);
            }
            commanded.put(unit.id, key);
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
