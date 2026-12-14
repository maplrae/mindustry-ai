package mindustryai.llm;

import mindustryai.order.ChatCommand;
import mindustryai.order.Formation;
import mindustryai.order.Order;

import java.util.Map;

/**
 * LLM 高层意图：把模型返回的 JSON 解析成可校验的动作。
 *
 * 纯 Java，不依赖游戏类型；解析失败、动作未知、坐标非法都返回 ok=false，
 * 由调用方回退到内置规则，绝不把未校验的内容直接塞进单位。
 *
 * 约定格式（只要求一个扁平 JSON 对象）：
 * <pre>
 * {"action":"attack","squad":2,"x":1024,"y":640,"stance":"defensive","reason":"敌方核心空虚"}
 * </pre>
 */
public final class LlmIntent {

    public enum Action {
        ATTACK_MOVE,
        ATTACK_TARGET,
        HOLD,
        FOLLOW,
        RETREAT,
        MINE,
        REPAIR,
        RALLY,
        MOVE,
        STANCE,
        FORMATION,
        CANCEL,
        STATUS,
        NOOP
    }

    public record Result(boolean ok, Action action, int squad, float x, float y,
                         Order.Stance stance, Formation formation,
                         String reason, String error) {

        public boolean hasPosition() {
            return !Float.isNaN(x) && !Float.isNaN(y);
        }

        static Result error(String message) {
            return new Result(false, Action.NOOP, 0, Float.NaN, Float.NaN,
                    Order.Stance.BALANCED, Formation.NONE, "", message);
        }
    }

    /** 坐标上限，防止模型输出离谱数值把单位指到地图外。 */
    private static final float COORD_LIMIT = 100_000f;

    private LlmIntent() {
    }

    public static Result parse(String reply) {
        try {
            Map<String, Object> root = Json.object(Json.parseLenient(reply));

            String actionText = Json.string(root, "action", "").trim().toLowerCase();
            Action action = actionOf(actionText);
            if (action == null) {
                return Result.error("未知动作：" + actionText);
            }

            int squad = Math.max(0, Math.min(4, Json.integer(root, "squad", 0)));

            double rawX = Json.number(root, "x", Double.NaN);
            double rawY = Json.number(root, "y", Double.NaN);
            float x = Float.NaN, y = Float.NaN;
            if (Double.isFinite(rawX) && Double.isFinite(rawY)) {
                x = (float) Math.max(-COORD_LIMIT, Math.min(COORD_LIMIT, rawX));
                y = (float) Math.max(-COORD_LIMIT, Math.min(COORD_LIMIT, rawY));
            }

            Order.Stance stance = ChatCommand.parseStance(
                    Json.string(root, "stance", "").trim().toLowerCase());
            Formation formation = ChatCommand.parseFormation(
                    Json.string(root, "formation", "").trim().toLowerCase());

            String reason = Json.string(root, "reason", "");

            return new Result(true, action, squad, x, y,
                    stance == null ? Order.Stance.BALANCED : stance,
                    formation == null ? Formation.NONE : formation,
                    reason, "");
        } catch (Throwable error) {
            return Result.error("解析失败：" + error.getMessage());
        }
    }

    /** 动作别名（英文为主，兼容中文和常见变体）。 */
    public static Action actionOf(String text) {
        return switch (text) {
            case "attack", "attack_move", "进攻", "攻击" -> Action.ATTACK_MOVE;
            case "attack_target", "focus", "集火", "攻击目标" -> Action.ATTACK_TARGET;
            case "hold", "defend", "defend_point", "防守", "守住", "坚守" -> Action.HOLD;
            case "follow", "跟随", "跟着我" -> Action.FOLLOW;
            case "retreat", "撤退", "撤" -> Action.RETREAT;
            case "mine", "采矿", "挖矿" -> Action.MINE;
            case "repair", "维修", "修理" -> Action.REPAIR;
            case "rally", "集结", "集合" -> Action.RALLY;
            case "move", "移动", "过来" -> Action.MOVE;
            case "stance", "姿态" -> Action.STANCE;
            case "formation", "队形" -> Action.FORMATION;
            case "cancel", "取消", "停" -> Action.CANCEL;
            case "status", "状态" -> Action.STATUS;
            case "noop", "none", "无", "等待" -> Action.NOOP;
            default -> null;
        };
    }
}
