package mindustryai.ai;

import arc.util.Log;
import mindustry.Vars;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Unit;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.log.JsonlLog;
import mindustryai.order.Order;
import mindustryai.order.OrderBus;
import mindustryai.role.RoleManager;

/**
 * 玩家指令入口：HUD 指挥页、快捷键 1~4、以后的聊天指令都走这里。
 *
 * 只负责把“玩家想做什么”翻译成 {@link Order} 交给 {@link OrderBus}，
 * 不直接碰单位；执行由 {@link OrderExecutor} 完成。
 */
public final class CommandInput {

    /** 当前选中的编队（1~4）。 */
    private static int squad = 1;
    /** 指挥对象队伍 id；-1 表示跟随面板当前 AI 队伍。 */
    private static int targetTeamId = -1;

    private CommandInput() {
    }

    public static int squad() {
        return squad;
    }

    public static void selectSquad(int index) {
        squad = Math.max(1, Math.min(4, index));
    }

    public static void selectNextSquad() {
        squad = squad >= 4 ? 1 : squad + 1;
    }

    public static Team team() {
        if (targetTeamId >= 0 && targetTeamId < Team.all.length) {
            Team fixed = Team.all[targetTeamId];
            if (fixed != null) {
                return fixed;
            }
        }
        return RoleManager.enemyTeam();
    }

    /** 在“AI 队伍”和“玩家队伍”之间切换指挥对象（双方托管时用）。 */
    public static void toggleTargetTeam() {
        Team current = team();
        Team player = RoleManager.playerTeam();
        if (player != null && player != current) {
            targetTeamId = player.id;
        } else {
            targetTeamId = -1;
        }
    }

    public static void stance(Order.Stance stance) {
        submit(new Order(Order.Type.STANCE, Order.ALL_SQUADS,
                Order.NO_POSITION, Order.NO_POSITION, Order.NO_UNIT,
                stance, Order.Source.PLAYER, 0f, now()));
    }

    /** 集结：有玩家单位时集到玩家身边，否则集到核心前方。 */
    public static void rally() {
        Team team = team();
        CoreBuild core = team.core();
        Unit player = Vars.player == null ? null : Vars.player.unit();

        float x, y;
        if (player != null && player.isValid()) {
            x = player.x;
            y = player.y;
        } else if (core != null) {
            x = core.x;
            y = core.y;
        } else {
            return;
        }

        submit(new Order(Order.Type.RALLY, squad, x, y, Order.NO_UNIT,
                Order.Stance.BALANCED, Order.Source.PLAYER, 0f, now()));
    }

    /** 进攻：优先打最近的敌方核心；没有核心就退回“攻击移动”到集结方向。 */
    public static void attack() {
        Team team = team();
        Building target = OrderExecutor.nearestEnemyCore(team);
        CoreBuild core = team.core();

        float x = target != null ? target.x : (core != null ? core.x + 160f : Float.NaN);
        float y = target != null ? target.y : (core != null ? core.y : Float.NaN);
        if (Float.isNaN(x)) {
            return;
        }

        submit(new Order(Order.Type.ATTACK_MOVE, squad, x, y, Order.NO_UNIT,
                Order.Stance.BALANCED, Order.Source.PLAYER, 0f, now()));
    }

    /** 防守：守住核心。 */
    public static void defend() {
        CoreBuild core = team().core();
        if (core == null) {
            return;
        }
        submit(new Order(Order.Type.HOLD, squad, core.x, core.y, Order.NO_UNIT,
                Order.Stance.BALANCED, Order.Source.PLAYER, 0f, now()));
    }

    /** 跟随玩家单位。 */
    public static void follow() {
        Unit player = Vars.player == null ? null : Vars.player.unit();
        if (player == null || !player.isValid()) {
            return;
        }
        submit(new Order(Order.Type.FOLLOW, squad,
                Order.NO_POSITION, Order.NO_POSITION, player.id,
                Order.Stance.BALANCED, Order.Source.PLAYER, 0f, now()));
    }

    /** 移动到玩家当前位置。 */
    public static void moveToPlayer() {
        Unit player = Vars.player == null ? null : Vars.player.unit();
        if (player == null || !player.isValid()) {
            return;
        }
        submit(new Order(Order.Type.MOVE, squad, player.x, player.y, Order.NO_UNIT,
                Order.Stance.BALANCED, Order.Source.PLAYER, 0f, now()));
    }

    /** 采矿：交给建造体系补钻机/矿线。 */
    public static void mine() {
        submit(new Order(Order.Type.MINE, Order.ALL_SQUADS,
                Order.NO_POSITION, Order.NO_POSITION, Order.NO_UNIT,
                Order.Stance.BALANCED, Order.Source.PLAYER, 0f, now()));
    }

    /** 维修：交给建造体系补维修器。 */
    public static void repair() {
        submit(new Order(Order.Type.REPAIR, Order.ALL_SQUADS,
                Order.NO_POSITION, Order.NO_POSITION, Order.NO_UNIT,
                Order.Stance.BALANCED, Order.Source.PLAYER, 0f, now()));
    }

    /** 取消当前编队指令，单位交回自动决策。 */
    public static void cancel() {
        submit(new Order(Order.Type.CANCEL, squad,
                Order.NO_POSITION, Order.NO_POSITION, Order.NO_UNIT,
                Order.Stance.BALANCED, Order.Source.PLAYER, 0f, now()));
    }

    /** 取消所有指令（含其它编队）。 */
    public static void cancelAll() {
        submit(new Order(Order.Type.CANCEL, Order.ALL_SQUADS,
                Order.NO_POSITION, Order.NO_POSITION, Order.NO_UNIT,
                Order.Stance.BALANCED, Order.Source.PLAYER, 0f, now()));
    }

    private static void submit(Order order) {
        Team team = team();
        if (team == null) {
            return;
        }
        if (!OrderBus.submit(team.id, order)) {
            Log.info("[mindustry-ai] 指令被更高优先级挡下：@", order.describe());
            return;
        }
        JsonlLog.event("order", "team", team.name, "type", order.type.name(),
                "squad", order.squad, "source", order.source.name());
    }

    private static float now() {
        return arc.util.Time.time;
    }
}
