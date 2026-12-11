package mindustryai.ai;

import arc.Core;
import arc.math.Mathf;
import arc.math.geom.Vec2;
import mindustry.entities.units.AIController;
import mindustry.entities.units.BuildPlan;
import mindustry.gen.Unit;

/**
 * 代打控制器：朝鼠标移动，自动攻击射程内敌人。
 *
 * 玩家排了建造/拆除计划时，优先走过去施工，完工后再回到鼠标跟随。
 * 它不替换 Player controller；由 AvatarManager 在每帧手动调用 updateUnit()。
 */
public class AvatarAI extends AIController {

    /** 离鼠标多近就停下，避免贴脸抖动。 */
    public float stopDistance = 28f;
    private final Vec2 movement = new Vec2();

    @Override
    public void updateMovement() {
        // 只有能建造的单位（如核心机 Alpha）才会接管施工；Dagger 之类跳过。
        if (unit.canBuild() && unit.isBuilding()) {
            BuildPlan plan = unit.buildPlan();
            if (plan != null) {
                float px = plan.drawx(), py = plan.drawy();
                float range = Math.max(unit.type.buildRange - 8f, 12f);

                if (!unit.within(px, py, range)) {
                    movement.set(px - unit.x, py - unit.y).nor().scl(unit.speed());
                    unit.movePref(movement);
                } else {
                    unit.movePref(Vec2.ZERO);
                }
                unit.lookAt(px, py);
                return;
            }
        }

        float mouseX = Core.input.mouseWorldX();
        float mouseY = Core.input.mouseWorldY();

        float dst = Mathf.dst(unit.x, unit.y, mouseX, mouseY);
        if (dst > stopDistance) {
            movement.set(mouseX - unit.x, mouseY - unit.y).nor().scl(unit.speed());
            unit.movePref(movement);
        } else {
            unit.movePref(Vec2.ZERO);
        }

        // 没有敌人时朝向鼠标，有敌人时 updateWeapons 会覆盖瞄准点。
        if (!unit.hasWeapons()) {
            unit.lookAt(mouseX, mouseY);
        }
    }

    @Override
    public void updateTargeting() {
        super.updateTargeting();

        // 没有有效目标时，武器跟随鼠标但不开火。
        if (invalid(target)) {
            unit.aim(Core.input.mouseWorldX(), Core.input.mouseWorldY());
            unit.controlWeapons(true, false);
        }
    }
}
