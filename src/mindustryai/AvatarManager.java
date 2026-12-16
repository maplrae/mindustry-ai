package mindustryai;

import arc.Core;
import arc.math.geom.Vec2;
import arc.util.Interval;
import arc.util.Log;
import arc.util.Time;
import mindustry.Vars;
import mindustry.game.Team;
import mindustry.gen.Groups;
import mindustry.gen.Unit;
import mindustry.input.Binding;
import mindustry.world.Build;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.act.Actuator;
import mindustryai.ai.AvatarAI;
import mindustryai.order.Order;
import mindustryai.order.OrderBus;
import mindustryai.order.SquadManager;

/**
 * 代打总控。
 *
 * 保留玩家单位的 Player controller，不替换 controller，只在每帧输入处理之后
 * 手动调用 AI 的 updateUnit()。这样 unit.isPlayer() 仍然为 true，玩家单位、
 * 相机、UI 都按原生逻辑工作。玩家按移动键或开火时立即交还控制。
 *
 * 辅助建造：把玩家排队的建造计划同步到队伍计划队列，并补少量工程单位，
 * 让 AI 工程兵和玩家一起施工；仍然真实扣材料、真实施工。
 */
public final class AvatarManager {

    private static final int TAKEOVER_GRACE_TICKS = 15;
    /** 辅助建造最多补到几个工程单位（含玩家自己已有的）。 */
    private static final int ASSIST_BUILDERS = 2;
    /** 每次同步到队伍队列的计划上限，避免一次塞爆。 */
    private static final int ASSIST_PLAN_BATCH = 4;

    private static final Interval assistTimer = new Interval(2);
    private static final Interval orderTimer = new Interval(2);

    private static AvatarAI ai;
    private static Unit controlled;
    private static boolean enabled;
    private static int graceTicks;

    private AvatarManager() {
    }

    public static boolean enabled() {
        return enabled;
    }

    public static void toggle() {
        if (enabled) {
            disable();
        } else {
            enable();
        }
    }

    public static void enable() {
        Unit unit = currentUnit();
        if (unit == null) {
            toast("没有可控制的单位");
            return;
        }
        if (Vars.net.client()) {
            toast("多人客户端不能注入 AI，请在单机或本地主机使用");
            return;
        }

        controlled = unit;
        ai = new AvatarAI();
        ai.unit(unit);

        enabled = true;
        graceTicks = TAKEOVER_GRACE_TICKS;
        toast("代打已开启：自主作战 + 辅助建造，WASD / 开火交还控制");
        Log.info("[mindustry-ai] avatar enabled on unit @", unit.type.name);
    }

    public static void disable() {
        if (controlled != null && controlled.isValid()) {
            controlled.movePref(Vec2.ZERO);
            controlled.controlWeapons(true, false);
        }
        if (enabled) {
            toast("代打已关闭");
            Log.info("[mindustry-ai] avatar disabled");
        }
        enabled = false;
        ai = null;
        controlled = null;
        graceTicks = 0;
        assistTimer.clear();
        orderTimer.clear();
    }

    /** 每帧调用（Trigger.update）。 */
    public static void update() {
        // 0.6.4 临时：纯挖矿阶段关闭代打，避免玩家单位参与战斗。
        if (!ModSettings.MILITARY_ENABLED) {
            return;
        }
        if (!enabled) {
            return;
        }
        if (Vars.state.isPaused()) {
            return;
        }

        Unit unit = currentUnit();
        if (unit == null) {
            disable();
            return;
        }

        if (unit != controlled) {
            controlled = unit;
            ai.unit(unit);
            graceTicks = TAKEOVER_GRACE_TICKS;
        }

        if (graceTicks > 0) {
            graceTicks--;
        } else if (takeoverRequested()) {
            disable();
            return;
        }

        // 玩家退出建造模式后原版会把 updateBuilding 设为 false，代打要继续帮忙施工就得保持开启。
        if (unit.canBuild() && (unit.isBuilding() || !unit.plans.isEmpty())) {
            unit.updateBuilding = true;
        }

        assistConstruction(unit);
        syncOrder(unit);
        ai.updateUnit();
    }

    /**
     * 把玩家队的编队指令转给代打 AI：跟随/攻击/防守/撤退优先于自主作战。
     * 没有指令或指令已过期时清空，回落到原来的自主逻辑。
     */
    private static void syncOrder(Unit unit) {
        if (ai == null || !orderTimer.get(0, 15f)) {
            return;
        }

        Team team = unit.team();
        Order order = OrderBus.current(team.id, SquadManager.squadIndex(unit.id), Time.time);
        if (order == null || order.type == Order.Type.STANCE) {
            ai.clearOrder();
            return;
        }

        Unit target = null;
        if (order.hasTargetUnit()) {
            for (Unit other : Groups.unit) {
                if (other.id == order.targetUnitId && other.isValid()) {
                    target = other;
                    break;
                }
            }
        }

        ai.applyOrder(order.type,
                order.hasPosition() ? order.x : Float.NaN,
                order.hasPosition() ? order.y : Float.NaN,
                target);
    }

    /**
     * 辅助建造：玩家有建造队列时，把计划同步给队伍，并补工程单位一起施工。
     * 只同步普通建造计划，不碰拆除计划；已经建好的位置会跳过。
     */
    private static void assistConstruction(Unit unit) {
        if (!unit.canBuild() || unit.plans.isEmpty()) {
            return;
        }
        if (!assistTimer.get(0, 60f)) {
            return;
        }

        Team team = unit.team();
        CoreBuild core = team.core();
        if (core == null) {
            return;
        }

        int mirrored = 0;
        for (int i = 0; i < unit.plans.size && mirrored < ASSIST_PLAN_BATCH; i++) {
            var plan = unit.plans.get(i);
            if (plan.breaking || plan.block == null) {
                continue;
            }
            if (Actuator.plannedAt(team, plan.x, plan.y)) {
                continue;
            }
            if (!Build.validPlaceIgnoreUnits(plan.block, team, plan.x, plan.y, plan.rotation, true, true)) {
                continue;
            }
            if (Actuator.queue(team, plan.block, plan.x, plan.y, plan.rotation)) {
                mirrored++;
            }
        }

        if (mirrored > 0 || !team.data().plans.isEmpty()) {
            Actuator.ensureBuilders(team, core, ASSIST_BUILDERS);
        }
    }

    private static Unit currentUnit() {
        if (Vars.player == null || Vars.player.dead()) {
            return null;
        }
        Unit unit = Vars.player.unit();
        return unit != null && unit.isValid() ? unit : null;
    }

    private static boolean takeoverRequested() {
        if (Vars.player == null) {
            return false;
        }
        // 移动键或开火键：玩家想自己玩，立刻交还。
        return Core.input.axis(Binding.moveX) != 0f
                || Core.input.axis(Binding.moveY) != 0f
                || Vars.player.shooting;
    }

    private static void toast(String text) {
        if (!Vars.headless && Vars.ui != null) {
            Vars.ui.showInfoToast(text, 3f);
        }
    }
}
