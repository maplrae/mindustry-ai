package mindustryai.ai;

import arc.math.geom.Vec2;
import arc.util.Interval;
import arc.util.Nullable;
import mindustry.ai.types.CommandAI;
import mindustry.Vars;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Unit;
import mindustry.world.Tile;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.act.Actuator;
import mindustryai.log.JsonlLog;
import mindustryai.order.Formation;
import mindustryai.order.Order;
import mindustryai.order.OrderBus;
import mindustryai.order.Squad;
import mindustryai.order.SquadManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * 指令执行器：把 OrderBus 里的编队指令落到真实单位上。
 *
 * 移动、寻路、开火全部交给原生 CommandAI，这里只下发位置/目标；
 * 采矿、维修、建造这类指令交给建造体系（Actuator / AllyOrders），不直接改地图。
 * 没有编队归属的单位交给 {@link ArmyCommander} 自动决策，两边不会互相覆盖。
 */
public final class OrderExecutor {

    /** 15 tick 检查一次，保证人类指令 1 秒内生效。 */
    private static final Interval timer = new Interval(2);
    /** 指令位置量化精度，位置没变不重复下发。 */
    private static final float COMMAND_GRID = 16f;

    /**
     * 已下发的指令缓存：单位 id →（位置 key + 当时那条指令对象）。
     *
     * 必须把指令对象一起记下来：只记位置 key 时，取消后再对同一位置下达一条新指令
     * 会因为 key 相同被挡住（位置按 16px 量化，很容易撞上），单位收不到新指令。
     * 指令对象不同就重新下发；同一对象持续有效时不重复下发。
     */
    private static final HashMap<Integer, SentCommand> sent = new HashMap<>();
    private static final Vec2 temporary = new Vec2();

    private record SentCommand(long key, Order order) {
    }

    private OrderExecutor() {
    }

    public static void reset() {
        timer.clear();
        sent.clear();
    }

    /** 每帧调用（RoleManager 调度）。 */
    public static void update(Team team) {
        if (!timer.get(0, 15f)) {
            return;
        }

        float now = arc.util.Time.time;
        OrderBus.tick(now);

        ensureSquads(team);

        Building enemyCore = nearestEnemyCore(team);

        for (int i = 1; i <= SquadManager.SQUADS; i++) {
            Squad squad = SquadManager.peek(team.id, i);
            if (squad == null || squad.isEmpty()) {
                continue;
            }
            Order order = OrderBus.current(team.id, i, now);
            if (order == null || order.type == Order.Type.STANCE) {
                if (order == null) {
                    // 指令已取消或过期：清掉这队的下发缓存，之后同位置的新指令才能生效。
                    for (Integer id : squad.units()) {
                        sent.remove(id);
                    }
                }
                continue;
            }
            applySquad(team, squad, order, enemyCore);
        }

        // 建造类指令是团队级的，按编队重复执行没有意义，单独处理一次。
        Order buildOrder = OrderBus.current(team.id, Order.ALL_SQUADS, now);
        if (buildOrder != null && buildOrder.source != Order.Source.AI) {
            applyBuildOrder(team, buildOrder);
        }
    }

    /** 把还没归属编队的可指挥单位分到 1~4，保证 HUD 的编队按钮立刻可用。 */
    private static void ensureSquads(Team team) {
        for (Unit unit : team.data().units) {
            if (!commandable(unit) || SquadManager.squadOf(unit.id) != null) {
                continue;
            }
            SquadManager.assign(team.id, unit.id % SquadManager.SQUADS + 1, unit.id);
        }
    }

    private static boolean commandable(Unit unit) {
        return unit != null && unit.isValid() && unit.isCommandable()
                && unit.type.buildSpeed <= 0f
                && (unit.type.targetGround || unit.type.targetAir)
                // 玩家单位由代打/玩家自己管，队友由 CompanionAI 自己读指令，避免双重控制。
                && !unit.isPlayer()
                && !(unit.controller() instanceof CompanionAI);
    }

    private static void applySquad(Team team, Squad squad, Order order,
                                   @Nullable Building enemyCore) {
        List<Integer> dead = new ArrayList<>();
        int count = squad.size();
        int index = 0;

        for (Integer id : squad.units()) {
            Unit unit = findUnit(team, id);
            if (unit == null) {
                dead.add(id);
                continue;
            }
            applyOrder(team, unit, order, enemyCore, squad, index++, count);
        }

        for (Integer id : dead) {
            SquadManager.release(id);
            sent.remove(id);
        }
    }

    private static void applyOrder(Team team, Unit unit, Order order,
                                   @Nullable Building enemyCore,
                                   Squad squad, int index, int count) {
        CommandAI command = unit.command();
        if (command == null) {
            return;
        }

        float x = Float.NaN, y = Float.NaN;
        Unit targetUnit = null;
        Building targetCore = null;
        boolean move = true;

        switch (order.type) {
            case MOVE, RALLY, ATTACK_MOVE -> {
                Vec2 point = formationPoint(squad, unit, order.x, order.y, index, count);
                x = point.x;
                y = point.y;
            }
            case HOLD -> {
                x = unit.x;
                y = unit.y;
            }
            case FOLLOW -> {
                Unit target = order.hasTargetUnit() ? findUnit(team, order.targetUnitId) : null;
                if (target == null || !target.isValid()) {
                    return;
                }
                x = target.x;
                y = target.y;
            }
            case ATTACK_TARGET -> {
                Unit target = order.hasTargetUnit() ? findUnit(team, order.targetUnitId) : null;
                if (target != null && target.isValid()) {
                    targetUnit = target;
                    x = target.x;
                    y = target.y;
                } else if (enemyCore != null) {
                    targetCore = enemyCore;
                    x = enemyCore.x;
                    y = enemyCore.y;
                } else {
                    return;
                }
            }
            case RETREAT -> {
                CoreBuild core = team.core();
                if (core == null) {
                    return;
                }
                x = core.x;
                y = core.y;
            }
            default -> move = false;
        }

        if (!move || Float.isNaN(x)) {
            return;
        }

        long key = commandKey(order.type.ordinal(), x, y);
        SentCommand previous = sent.get(unit.id);
        if (previous != null && previous.key() == key && previous.order() == order) {
            return;
        }

        command.commandPosition(temporary.set(x, y));
        if (targetCore != null) {
            command.commandTarget(targetCore, false);
        } else if (targetUnit != null) {
            command.commandTarget(targetUnit, false);
        }
        sent.put(unit.id, new SentCommand(key, order));
    }

    /**
     * 队形偏移：按编队设置把目标点摊开。
     *
     * 偏移点落在墙/水/界外时回退到目标点本身，让单位自己找路——这就是
     * “窄路自动松散”：宁可挤在一起，也不把单位往墙里指。
     */
    private static Vec2 formationPoint(Squad squad, Unit unit, float x, float y,
                                       int index, int count) {
        if (squad == null || squad.formation() == Formation.NONE
                || count <= 1 || Float.isNaN(x)) {
            return temporary.set(x, y);
        }

        float[] offset = Formation.offset(squad.formation(), index, count,
                x - unit.x, y - unit.y, 24f);
        float px = x + offset[0], py = y + offset[1];

        int tx = (int) (px / Vars.tilesize), ty = (int) (py / Vars.tilesize);
        Tile tile = Vars.world.tile(tx, ty);
        if (tile == null || tile.solid()) {
            return temporary.set(x, y);
        }
        return temporary.set(px, py);
    }

    /** 采矿 / 维修 / 建造：走真实建造体系，不直接给资源。 */
    private static void applyBuildOrder(Team team, Order order) {
        CoreBuild core = team.core();
        if (core == null) {
            return;
        }

        switch (order.type) {
            case MINE, REPAIR -> {
                AllyOrders.update(team, core);
                JsonlLog.event("order-build", "team", team.name,
                        "type", order.type.name(), "source", order.source.name());
            }
            case BUILD -> Actuator.ensureBuilders(team, core, 2);
            default -> {
            }
        }
    }

    private static @Nullable Unit findUnit(Team team, int id) {
        for (Unit unit : team.data().units) {
            if (unit.id == id && unit.isValid()) {
                return unit;
            }
        }
        return null;
    }

    /** 最近的敌方核心；进攻指令和 HUD 都用这个目标。 */
    public static @Nullable Building nearestEnemyCore(Team team) {
        CoreBuild core = team.core();
        if (core == null) {
            return null;
        }
        Building best = null;
        float bestDistance = Float.MAX_VALUE;
        for (Team other : Team.all) {
            if (other == team) {
                continue;
            }
            for (CoreBuild enemy : other.cores()) {
                float distance = enemy.dst2(core);
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = enemy;
                }
            }
        }
        return best;
    }

    private static long commandKey(int kind, float x, float y) {
        int qx = Math.round(x / COMMAND_GRID);
        int qy = Math.round(y / COMMAND_GRID);
        return ((long) (kind & 0xF) << 48)
                | ((long) (qx & 0xFFFFFF) << 24)
                | (qy & 0xFFFFFFL);
    }

    /** 给 HUD/日志用的一行状态。 */
    public static String status(Team team) {
        int total = SquadManager.total(team.id);
        if (total == 0) {
            return "编队 0";
        }
        StringBuilder out = new StringBuilder("编队 ");
        for (int i = 1; i <= SquadManager.SQUADS; i++) {
            Squad squad = SquadManager.peek(team.id, i);
            int size = squad == null ? 0 : squad.size();
            if (i > 1) {
                out.append(" · ");
            }
            out.append(size);
        }
        out.append("（").append(total).append(" 单位）");
        return out.toString();
    }
}
