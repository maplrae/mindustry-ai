package mindustryai;

import arc.Core;
import arc.math.geom.Vec2;
import arc.util.Log;
import mindustry.Vars;
import mindustry.gen.Unit;
import mindustry.input.Binding;
import mindustryai.ai.AvatarAI;

/**
 * 代打总控。
 *
 * 保留玩家单位的 Player controller，不替换 controller，只在每帧输入处理之后
 * 手动调用 AI 的 updateUnit()。这样 unit.isPlayer() 仍然为 true，玩家单位、
 * 相机、UI 都按原生逻辑工作。玩家按移动键或开火时立即交还控制。
 */
public final class AvatarManager {

    private static final int TAKEOVER_GRACE_TICKS = 15;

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
        toast("代打已开启：跟随鼠标，WASD / 开火交还控制");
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
    }

    /** 每帧调用（Trigger.update）。 */
    public static void update() {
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
        if (unit.canBuild() && unit.isBuilding()) {
            unit.updateBuilding = true;
        }

        ai.updateUnit();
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
