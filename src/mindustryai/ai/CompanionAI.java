package mindustryai.ai;

import arc.math.Mathf;
import arc.math.geom.Vec2;
import arc.util.Nullable;
import mindustry.Vars;
import mindustry.entities.units.AIController;
import mindustry.gen.Unit;

/**
 * 友军单位控制器：跟随指定单位，自动攻击射程内敌人。
 *
 * 目标死亡后自动跟随玩家当前单位。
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
        Unit targetUnit = validFollow();
        if (targetUnit == null) {
            unit.movePref(Vec2.ZERO);
            return;
        }

        float dst = Mathf.dst(unit.x, unit.y, targetUnit.x, targetUnit.y);
        if (dst > followDistance) {
            // 落后越多追得越快，但不超过被跟随单位的速度：
            // Dagger 基础速度只有核心机 Alpha 的六分之一，不加速永远追不上。
            float catchup = Mathf.clamp(dst / 96f, 1f, 6f);
            float speed = Math.min(unit.speed() * catchup, Math.max(unit.speed(), targetUnit.speed()));
            movement.set(targetUnit.x - unit.x, targetUnit.y - unit.y).nor().scl(speed);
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
