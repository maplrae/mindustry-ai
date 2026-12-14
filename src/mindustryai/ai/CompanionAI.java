package mindustryai.ai;

import arc.math.Mathf;
import arc.math.geom.Vec2;
import arc.util.Nullable;
import arc.util.Time;
import mindustry.Vars;
import mindustry.entities.units.AIController;
import mindustry.game.Team;
import mindustry.gen.Groups;
import mindustry.gen.Unit;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.order.Order;
import mindustryai.order.OrderBus;
import mindustryai.order.SquadManager;

/**
 * 友军单位控制器：默认跟随指定单位，自动攻击射程内敌人。
 *
 * 0.4.30 起接入指令系统：FOLLOW（跟随）、HOLD（停留）、ATTACK_TARGET（攻击）、
 * RETREAT（撤退）、MOVE/RALLY/ATTACK_MOVE（移动到点）。没有指令时保持原来的跟随行为。
 */
public class CompanionAI extends AIController {

    private @Nullable Unit follow;
    public float followDistance = 40f;
    private final Vec2 movement = new Vec2();

    public CompanionAI(@Nullable Unit follow) {
        this.follow = follow;
    }

    @Override
    public void updateMovement() {
        if (applyOrder()) {
            return;
        }

        Unit targetUnit = validFollow();
        if (targetUnit == null) {
            unit.movePref(Vec2.ZERO);
            return;
        }
        approach(targetUnit.x, targetUnit.y, followDistance, targetUnit.speed());
    }

    /** @return true 表示本帧已被编队指令接管。 */
    private boolean applyOrder() {
        if (unit == null || unit.team == null) {
            return false;
        }

        Order order = OrderBus.current(unit.team.id, SquadManager.squadIndex(unit.id), Time.time);
        if (order == null || order.type == Order.Type.STANCE) {
            return false;
        }

        switch (order.type) {
            case FOLLOW -> {
                Unit target = targetUnit(order);
                if (target == null) {
                    return false;
                }
                follow = target;
                approach(target.x, target.y, followDistance, target.speed());
                return true;
            }
            case HOLD -> {
                unit.movePref(Vec2.ZERO);
                return true;
            }
            case RETREAT -> {
                Team team = unit.team;
                CoreBuild core = team.core();
                if (core == null) {
                    return false;
                }
                if (unit.within(core, followDistance)) {
                    unit.movePref(Vec2.ZERO);
                } else {
                    approach(core.x, core.y, followDistance, 96f);
                }
                return true;
            }
            case MOVE, RALLY, ATTACK_MOVE, ATTACK_TARGET -> {
                Unit target = targetUnit(order);
                float x = target != null ? target.x : order.x;
                float y = target != null ? target.y : order.y;
                if (Float.isNaN(x)) {
                    return false;
                }
                approach(x, y, followDistance, 96f);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private @Nullable Unit targetUnit(Order order) {
        if (!order.hasTargetUnit()) {
            return null;
        }
        for (Unit other : Groups.unit) {
            if (other.id == order.targetUnitId && other.isValid()) {
                return other;
            }
        }
        return null;
    }

    private void approach(float x, float y, float stop, float maxSpeed) {
        float dst = Mathf.dst(unit.x, unit.y, x, y);
        if (dst > stop) {
            // 落后越多追得越快，但不超过被跟随单位/上限速度。
            float catchup = Mathf.clamp(dst / 96f, 1f, 6f);
            float speed = Math.min(unit.speed() * catchup, Math.max(unit.speed(), maxSpeed));
            movement.set(x - unit.x, y - unit.y).nor().scl(speed);
            unit.movePref(movement);
        } else {
            unit.movePref(Vec2.ZERO);
            faceTarget();
        }
    }

    private @Nullable Unit validFollow() {
        if (follow != null && follow.isValid()) {
            return follow;
        }
        if (Vars.player != null && !Vars.player.dead()) {
            Unit playerUnit = Vars.player.unit();
            if (playerUnit != null && playerUnit.isValid()) {
                follow = playerUnit;
                return playerUnit;
            }
        }
        return null;
    }
}
