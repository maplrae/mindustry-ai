package mindustryai.ai;

import arc.math.geom.Vec2;
import arc.struct.Seq;
import arc.util.Interval;
import arc.util.Log;
import arc.util.Nullable;
import mindustry.Vars;
import mindustry.ai.types.CommandAI;
import mindustry.entities.Units;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Unit;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustry.world.meta.BlockFlag;
import mindustryai.log.JsonlLog;

/**
 * M3 军队指挥：把工厂真实生产的战斗单位编成一支队伍，在集结点待命，
 * 按威胁和兵力决定防守、进攻或撤退。
 *
 * 单位本身仍然是官方 CommandAI，移动、寻路和开火都走游戏原生逻辑；
 * 这里只下发位置和目标，不直接修改单位状态，也不给免费单位。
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

    /** 发起进攻所需的最少战斗单位数。 */
    private static final int ATTACK_MIN = 6;
    /** 核心附近多大范围内统计威胁。 */
    private static final float THREAT_RADIUS = 420f;
    /** 生命值低于这个比例的单位回核心方向撤退。 */
    private static final float RETREAT_HEALTH = 0.35f;
    /** 集结点离核心的距离（像素）。 */
    private static final float RALLY_OFFSET = 72f;

    private static final Vec2 rally = new Vec2();
    private static final Vec2 temporary = new Vec2();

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
            return;
        }

        Seq<Unit> units = new Seq<>(false);
        for(Unit unit : team.data().units){
            if(unit.isValid() && unit.isCommandable() && unit.type.buildSpeed <= 0f
                    && (unit.type.targetGround || unit.type.targetAir)){
                units.add(unit);
            }
        }
        army = units.size;

        int[] enemies = {0};
        Units.nearbyEnemies(team, core.x, core.y, THREAT_RADIUS, unit -> enemies[0]++);
        threat = enemies[0];

        Building enemyCore = nearestEnemyCore(team, core);
        rally.set(core.x + RALLY_OFFSET, core.y);

        State next;
        if(threat > 0 && (threat >= army || core.damaged())){
            next = State.DEFEND;
        }else if(army >= ATTACK_MIN && enemyCore != null){
            next = State.ATTACK;
        }else{
            next = State.GATHER;
        }

        if(next != state){
            if(next == State.ATTACK){
                waves++;
                JsonlLog.event("army-wave", "team", team.name, "wave", waves, "units", army);
            }
            JsonlLog.event("army-state", "team", team.name, "state", next.name(),
                    "units", army, "threat", threat);
            Log.info("[mindustry-ai] @ 军队状态：@（单位 @，威胁 @）",
                    team.name, next.title, army, threat);
            state = next;
        }

        Unit attacker = Units.closestEnemy(team, core.x, core.y, THREAT_RADIUS, unit -> unit.isValid());

        for(Unit unit : units){
            CommandAI command = unit.command();

            if(unit.health < unit.maxHealth * RETREAT_HEALTH){
                command.commandPosition(temporary.set(core.x, core.y));
                continue;
            }

            switch(state){
                case DEFEND -> {
                    if(attacker != null && attacker.isValid()){
                        command.commandPosition(temporary.set(attacker.x, attacker.y));
                    }else{
                        command.commandPosition(temporary.set(core.x, core.y));
                    }
                }
                case ATTACK -> {
                    if(enemyCore != null){
                        command.commandPosition(temporary.set(enemyCore.x, enemyCore.y));
                        command.commandTarget(enemyCore, false);
                    }
                }
                default -> command.commandPosition(rally);
            }
        }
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
