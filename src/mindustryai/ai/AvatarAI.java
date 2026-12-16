package mindustryai.ai;

import arc.math.geom.Vec2;
import arc.util.Nullable;
import arc.util.Time;
import mindustry.Vars;
import mindustry.ai.types.CommandAI;
import mindustry.entities.Units;
import mindustry.entities.units.AIController;
import mindustry.entities.units.BuildPlan;
import mindustry.game.Team;
import mindustry.game.Teams.BlockPlan;
import mindustry.gen.Building;
import mindustry.gen.Unit;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustry.world.meta.BlockFlag;
import mindustryai.brain.AvatarTactics;
import mindustryai.brain.UnitPathfinder;
import mindustryai.order.Order;
import mindustryai.order.OrderBus;
import mindustryai.order.SquadManager;

/**
 * 代打控制器：自主作战 + 辅助建造，不再跟随鼠标。
 *
 * 行为优先级：
 * 1. 刚被攻击 -> 立刻还击最近的敌人（建造中也会先还手）；
 * 2. 玩家排队的建造/拆除计划 -> 用 A* 寻路走过去施工；
 * 3. 队伍建造队列里的计划 -> 主动认领，帮 AI 工程单位一起建；
 * 4. 附近敌人 -> 靠近到射程内停下自动开火；
 * 5. 没有敌人 -> 调度友军：兵力足够就带兵进攻敌方核心，否则回核心集结。
 *
 * 它不替换 Player controller；由 AvatarManager 在每帧手动调用 updateUnit()。
 */
public class AvatarAI extends AIController {

    /** 主动索敌半径（像素）。 */
    private static final float ENGAGE_RADIUS = 520f;
    /** 被攻击后的还击半径，比主动索敌小，避免被远处流弹拉走。 */
    private static final float RETALIATE_RADIUS = 320f;
    /** 被打后多长时间内保持还击状态（tick）。 */
    private static final int RETALIATE_TICKS = 150;
    /** 集结半径：离核心这么远就回撤。 */
    private static final float RALLY_RADIUS = 120f;
    /** 调度友军的半径。 */
    private static final float SQUAD_RADIUS = 480f;
    /** 给友军下发集结/进攻指令的间隔（tick）。 */
    private static final int SQUAD_ORDER_TICKS = 60;
    /** 认领队伍建造计划的最大距离（像素）。 */
    private static final float ASSIST_PLAN_RADIUS = 320f;
    /** 离建造点多近就停下，留一点余量避免贴脸。 */
    private static final float BUILD_MARGIN = 8f;
    /** 重新寻路的间隔（tick）。 */
    private static final int REPATH_TICKS = 20;
    /** A* 单次搜索最多展开的节点数，防止卡帧。 */
    private static final int MAX_PATH_NODES = 2400;

    private final Vec2 movement = new Vec2();
    private @Nullable int[] path;
    private int pathIndex;
    private int repathTimer;
    private float lastTargetX = Float.NaN, lastTargetY = Float.NaN;

    /** 自动认领的队伍计划；卡住时只丢它，不动玩家自己排的队列。 */
    private @Nullable BuildPlan claimedPlan;
    /** 认领计划的检查间隔，避免每帧遍历整个队伍队列。 */
    private int claimCooldown;
    /** 连续多少 tick 没有实际位移；用来发现被墙挡死的目标。 */
    private int stuckTicks;
    private float lastPosX = Float.NaN, lastPosY = Float.NaN;

    /** 最近一次被打后的还击截止时间（Time.time）。 */
    private float retaliateUntil = -1f;
    private float lastHealth = -1f;
    private int trackedUnitId = -1;
    /** 给友军下发集结/进攻指令的节流。 */
    private int squadOrderTimer;
    private final Vec2 squadTarget = new Vec2();

    /** 玩家指令：非空时优先于自主逻辑（跟随/攻击/防守/撤退）。 */
    private @Nullable Order.Type orderType;
    private float orderX = Float.NaN, orderY = Float.NaN;
    private @Nullable Unit orderTarget;

    /** 由 AvatarManager 每拍写入；指令目标失效时自动回落到自主逻辑。 */
    public void applyOrder(@Nullable Order.Type type, float x, float y, @Nullable Unit target) {
        orderType = type;
        orderX = x;
        orderY = y;
        orderTarget = target;
    }

    public void clearOrder() {
        orderType = null;
        orderTarget = null;
        orderX = Float.NaN;
        orderY = Float.NaN;
    }

    /** @return true 表示本帧移动已被玩家指令接管。 */
    private boolean followOrder() {
        if (orderType == null) {
            return false;
        }

        switch (orderType) {
            case FOLLOW -> {
                if (orderTarget == null || !orderTarget.isValid()) {
                    return false;
                }
                moveTowards(orderTarget.x, orderTarget.y, 48f);
                unit.lookAt(orderTarget.x, orderTarget.y);
                return true;
            }
            case ATTACK_TARGET -> {
                if (orderTarget != null && orderTarget.isValid()
                        && orderTarget.team != unit.team) {
                    engage(orderTarget);
                    return true;
                }
                if (!Float.isNaN(orderX)) {
                    moveTowards(orderX, orderY, 48f);
                    return true;
                }
                return false;
            }
            case RETREAT -> {
                Team team = unit.team;
                CoreBuild core = team == null ? null : team.core();
                if (core == null) {
                    return false;
                }
                if (unit.within(core, RALLY_RADIUS)) {
                    unit.movePref(Vec2.ZERO);
                } else {
                    moveTowards(core.x, core.y, RALLY_RADIUS);
                }
                return true;
            }
            case HOLD, MOVE, RALLY, ATTACK_MOVE -> {
                if (Float.isNaN(orderX)) {
                    return false;
                }
                moveTowards(orderX, orderY, 32f);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    @Override
    public void updateMovement() {
        if(unit == null){
            return;
        }

        // 0：玩家指令优先，目标失效或取消后自动回落到自主作战。
        if(followOrder()){
            return;
        }

        trackDamage();

        // 1：只有敌人压到核心附近时，才让玩家单位自己还手；其他情况交给兵力。
        if(retaliating() && coreThreatened()){
            Unit enemy = unit.hasWeapons() ? findEnemy(RETALIATE_RADIUS) : null;
            if(AvatarTactics.retaliate(unit.hasWeapons(), true, enemy != null)){
                engage(enemy);
                return;
            }
        }

        // 2/3：有建造任务时先施工，武器仍会由 updateTargeting 自动索敌。
        if(unit.canBuild() && followBuildPlan()){
            return;
        }

        // 4/5：作战、调度友军或集结。
        combatOrGuard();
    }

    /** @return 是否有建造任务（有任务时本帧不再进入作战移动）。 */
    private boolean followBuildPlan() {
        BuildPlan plan = unit.buildPlan();

        // 玩家队列为空时，主动认领队伍计划，和 AI 工程单位一起施工。
        if(plan == null && unit.plans.isEmpty()){
            claimedPlan = null;
            if(claimCooldown > 0){
                claimCooldown--;
            }else{
                claimCooldown = 30;
                plan = claimTeamPlan();
            }
        }
        if(plan == null){
            return false;
        }

        // 认领的计划被玩家自己的计划顶替后，不再跟踪它的卡死状态。
        if(claimedPlan != null && plan != claimedPlan){
            claimedPlan = null;
            stuckTicks = 0;
        }

        // 自动认领的计划长时间到不了（被墙围死/目标被占），丢掉换个任务，避免顶墙。
        if(plan == claimedPlan && stuckTicks > 300){
            unit.plans.removeFirst();
            claimedPlan = null;
            stuckTicks = 0;
            path = null;
            return false;
        }

        float x = plan.drawx(), y = plan.drawy();
        float range = Math.max(unit.type.buildRange - BUILD_MARGIN, 12f);

        if(unit.within(x, y, range)){
            // 已经在施工范围内，站着建造不算卡住。
            unit.movePref(Vec2.ZERO);
            path = null;
            stuckTicks = 0;
            lastPosX = unit.x;
            lastPosY = unit.y;
        }else{
            moveTowards(x, y, range);

            // 记录实际位移：连续 5 秒没挪动就认为被地形卡死。
            if(!Float.isNaN(lastPosX)
                    && Math.abs(unit.x - lastPosX) + Math.abs(unit.y - lastPosY) < 0.75f){
                stuckTicks++;
            }else{
                stuckTicks = 0;
            }
            lastPosX = unit.x;
            lastPosY = unit.y;
        }

        unit.lookAt(x, y);
        return true;
    }

    /** 从队伍的 TeamData.plans 里认领一个还能建的近处计划。 */
    private @Nullable BuildPlan claimTeamPlan() {
        Team team = unit.team;
        if(team == null || team.data().plans.isEmpty()){
            return null;
        }

        BlockPlan best = null;
        float bestDistance = ASSIST_PLAN_RADIUS * ASSIST_PLAN_RADIUS;

        for(BlockPlan planned : team.data().plans){
            if(planned.block == null){
                continue;
            }
            float wx = planned.x * Vars.tilesize, wy = planned.y * Vars.tilesize;
            float distance = unit.dst2(wx, wy);
            if(distance >= bestDistance){
                continue;
            }
            if(!Build.validPlaceIgnoreUnits(planned.block, team, planned.x, planned.y, planned.rotation, true, true)){
                continue;
            }
            best = planned;
            bestDistance = distance;
        }

        if(best == null){
            return null;
        }

        BuildPlan plan = new BuildPlan(best.x, best.y, best.rotation, best.block, best.config);
        unit.addBuild(plan);
        claimedPlan = plan;
        stuckTicks = 0;
        lastPosX = unit.x;
        lastPosY = unit.y;
        return plan;
    }

    /** 记录血量变化：掉血就进入还击状态。换单位时重新开始跟踪。 */
    private void trackDamage() {
        if(unit.id != trackedUnitId){
            trackedUnitId = unit.id;
            lastHealth = unit.health;
            retaliateUntil = -1f;
            return;
        }
        if(lastHealth >= 0f && unit.health < lastHealth - 0.25f){
            retaliateUntil = Time.time + RETALIATE_TICKS;
        }
        lastHealth = unit.health;
    }

    private boolean retaliating() {
        return Time.time < retaliateUntil;
    }

    /** 索敌并靠近到射程内；找到敌人时返回 true。 */
    private boolean engageNearby(float radius) {
        Unit enemy = findEnemy(radius);
        if(enemy == null){
            return false;
        }
        engage(enemy);
        return true;
    }

    private @Nullable Unit findEnemy(float radius) {
        // 优先地面单位，避免一直追空中目标而放跑正在拆家的地面部队。
        Unit enemy = Units.closestEnemy(unit.team, unit.x, unit.y, radius,
                target -> target.isValid() && !target.isFlying());
        if(enemy == null){
            enemy = Units.closestEnemy(unit.team, unit.x, unit.y, radius,
                    target -> target.isValid());
        }
        return enemy;
    }

    private void engage(Unit enemy) {
        float range = Math.max(unit.range() * 0.8f, 48f);
        if(unit.within(enemy, range)){
            unit.movePref(Vec2.ZERO);
            path = null;
        }else{
            moveTowards(enemy.x, enemy.y, range);
        }
        unit.lookAt(enemy.x, enemy.y);
    }

    private void combatOrGuard() {
        if(!unit.hasWeapons()){
            armyOrder();
            return;
        }

        // 只有敌人压到核心附近，玩家单位才亲自开火；其余情况把战斗交给兵力。
        if(coreThreatened() && engageNearby(ENGAGE_RADIUS)){
            return;
        }

        // 自己在远处挨打：把附近的兵调过去，玩家单位回撤，不追出去。
        if(retaliating()){
            Unit attacker = findEnemy(RETALIATE_RADIUS);
            if(attacker != null){
                orderSquad(attacker.x, attacker.y);
                guardCore();
                return;
            }
        }

        armyOrder();
    }

    /** 核心附近是否有敌人；没有核心时退回“自己周围有威胁才算”。 */
    private boolean coreThreatened() {
        Team team = unit.team;
        CoreBuild core = team == null ? null : team.core();
        if(core == null){
            return false;
        }
        return threatNearCore(team, core);
    }

    /**
     * 小队调度：友军够多、核心没被打时带兵推进敌方核心；
     * 否则回核心附近集结，并顺手把附近友军也叫回来。
     */
    private void armyOrder() {
        Team team = unit.team;
        CoreBuild core = team == null ? null : team.core();
        Building enemyCore = core == null ? null : nearestEnemyCore(team, core);
        int squad = countSquad(team);

        boolean hasEnemyCore = enemyCore != null;
        boolean threatNearCore = hasEnemyCore && threatNearCore(team, core);
        boolean coreFar = core != null && !unit.within(core, RALLY_RADIUS);
        AvatarTactics.Idle order = AvatarTactics.idleOrder(squad, hasEnemyCore,
                threatNearCore, coreFar);

        if(order == AvatarTactics.Idle.ATTACK && enemyCore != null){
            orderSquad(enemyCore.x, enemyCore.y);
            float range = Math.max(unit.range() * 0.8f, 72f);
            if(!unit.within(enemyCore, range)){
                moveTowards(enemyCore.x, enemyCore.y, range);
                return;
            }
            unit.movePref(Vec2.ZERO);
            path = null;
            unit.lookAt(enemyCore.x, enemyCore.y);
            return;
        }

        if(core != null){
            orderSquad(core.x, core.y);
            if(order == AvatarTactics.Idle.RALLY){
                moveTowards(core.x, core.y, RALLY_RADIUS * 0.75f);
                return;
            }
        }
        guardCore();
    }

    /** 统计代打周围能一起作战的友军（排除工程单位和没有武器的单位）。 */
    private int countSquad(Team team) {
        if(team == null){
            return 0;
        }

        int count = 0;
        for(Unit other : team.data().units){
            if(other == unit || !other.isValid() || other.type.buildSpeed > 0f){
                continue;
            }
            if(!(other.type.targetGround || other.type.targetAir)){
                continue;
            }
            if(other.within(unit.x, unit.y, SQUAD_RADIUS)){
                count++;
            }
        }
        return count;
    }

    private boolean threatNearCore(Team team, CoreBuild core) {
        return Units.closestEnemy(team, core.x, core.y, RALLY_RADIUS * 3.5f,
                other -> other.isValid()) != null;
    }

    private @Nullable Building nearestEnemyCore(Team team, CoreBuild core) {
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

    /** 把附近的可指挥单位叫到指定位置，60 tick 一次，避免每帧重置指令。 */
    private void orderSquad(float x, float y) {
        if(squadOrderTimer > 0){
            squadOrderTimer--;
            return;
        }
        squadOrderTimer = SQUAD_ORDER_TICKS;

        Team team = unit.team;
        if(team == null){
            return;
        }

        float now = Time.time;
        for(Unit other : team.data().units){
            if(other == unit || !other.isValid() || !other.isCommandable()){
                continue;
            }
            if(!other.within(unit.x, unit.y, SQUAD_RADIUS)){
                continue;
            }
            // 玩家/LLM 的明确指令优先：不要用代打的自动集结/进攻覆盖正在执行指令的友军。
            Order order = OrderBus.current(team.id, SquadManager.squadIndex(other.id), now);
            if(order != null && order.source != Order.Source.AI
                    && order.type != Order.Type.STANCE){
                continue;
            }
            CommandAI command = other.command();
            command.commandPosition(squadTarget.set(x, y));
        }
    }

    private void guardCore() {
        CoreBuild core = unit.team.core();
        if(core != null && !unit.within(core, 72f)){
            moveTowards(core.x, core.y, 56f);
        }else{
            unit.movePref(Vec2.ZERO);
            path = null;
        }
    }

    /**
     * 带寻路的移动：地面单位用 A* 绕过墙和水面，飞行单位保持直线。
     */
    private void moveTowards(float targetX, float targetY, float stopDistance) {
        if(unit.within(targetX, targetY, stopDistance)){
            unit.movePref(Vec2.ZERO);
            path = null;
            return;
        }

        if(unit.isFlying()){
            movement.set(targetX - unit.x, targetY - unit.y).nor().scl(unit.speed());
            unit.movePref(movement);
            return;
        }

        if(repathTimer > 0){
            repathTimer--;
        }

        boolean targetMoved = Float.isNaN(lastTargetX)
                || Math.abs(targetX - lastTargetX) > Vars.tilesize * 2f
                || Math.abs(targetY - lastTargetY) > Vars.tilesize * 2f;

        if(path == null || pathIndex >= path.length || repathTimer <= 0 || targetMoved){
            recomputePath(targetX, targetY);
        }

        if(path != null && pathIndex < path.length){
            int packed = path[pathIndex];
            float wx = UnitPathfinder.x(packed) * Vars.tilesize + Vars.tilesize / 2f;
            float wy = UnitPathfinder.y(packed) * Vars.tilesize + Vars.tilesize / 2f;

            if(unit.within(wx, wy, Vars.tilesize * 0.7f)){
                pathIndex++;
                if(pathIndex >= path.length){
                    path = null;
                }
            }
        }

        float moveX = targetX, moveY = targetY;
        if(path != null && pathIndex < path.length){
            int packed = path[pathIndex];
            moveX = UnitPathfinder.x(packed) * Vars.tilesize + Vars.tilesize / 2f;
            moveY = UnitPathfinder.y(packed) * Vars.tilesize + Vars.tilesize / 2f;
        }

        movement.set(moveX - unit.x, moveY - unit.y).nor().scl(unit.speed());
        unit.movePref(movement);
        unit.lookAt(moveX, moveY);
    }

    private void recomputePath(float targetX, float targetY) {
        repathTimer = REPATH_TICKS;
        lastTargetX = targetX;
        lastTargetY = targetY;

        Tile start = unit.tileOn();
        int goalX = (int)(targetX / Vars.tilesize);
        int goalY = (int)(targetY / Vars.tilesize);
        if(start == null){
            path = null;
            return;
        }

        boolean noPathCost = unit.type.pathCost == null;
        path = UnitPathfinder.find(start.x, start.y, goalX, goalY,
                Vars.world.width(), Vars.world.height(), MAX_PATH_NODES,
                (x, y) -> Vars.world.tile(x, y) != null
                        && (noPathCost || !unit.isPathImpassable(x, y)));
        // 路径第 0 格是当前位置，从第 1 格开始走。
        pathIndex = 1;
        if(path != null && path.length <= 1){
            path = null;
        }
    }
}
