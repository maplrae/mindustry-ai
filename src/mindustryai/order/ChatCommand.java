package mindustryai.order;

/**
 * 聊天指令解析：`/ai attack`、`/ai 防守`、`/ai stance 保守` 等。
 *
 * 纯 Java，不依赖游戏类型，离线测试可以直接覆盖所有别名和非法输入。
 */
public final class ChatCommand {

    public enum Action {
        ATTACK, DEFEND, FOLLOW, MINE, REPAIR, RALLY, RETREAT,
        CANCEL, STATUS, STANCE, MOVE, FORMATION, NONE
    }

    public record Result(Action action, Order.Stance stance, Formation formation, boolean handled) {
        static Result none() {
            return new Result(Action.NONE, Order.Stance.BALANCED, Formation.NONE, false);
        }
    }

    private ChatCommand() {
    }

    /** 解析一条聊天消息；不是 `/ai` 指令时 handled=false。 */
    public static Result parse(String message) {
        if (message == null) {
            return Result.none();
        }

        String text = message.trim();
        if (!text.startsWith("/ai")) {
            return Result.none();
        }

        String body = text.substring(3).trim();
        if (body.isEmpty()) {
            return Result.none();
        }

        String[] parts = body.split("\\s+");
        String head = parts[0].toLowerCase();
        String arg = parts.length > 1 ? parts[1].toLowerCase() : "";

        switch (head) {
            case "attack", "进攻", "攻击", "打" -> {
                return result(Action.ATTACK);
            }
            case "defend", "防守", "守家", "守住" -> {
                return result(Action.DEFEND);
            }
            case "follow", "跟随", "跟着我", "跟" -> {
                return result(Action.FOLLOW);
            }
            case "mine", "采矿", "挖矿" -> {
                return result(Action.MINE);
            }
            case "repair", "维修", "修理" -> {
                return result(Action.REPAIR);
            }
            case "rally", "集结", "集合" -> {
                return result(Action.RALLY);
            }
            case "retreat", "撤退", "撤" -> {
                return result(Action.RETREAT);
            }
            case "cancel", "取消", "停" -> {
                return result(Action.CANCEL);
            }
            case "status", "状态" -> {
                return result(Action.STATUS);
            }
            case "move", "过来", "移动" -> {
                return result(Action.MOVE);
            }
            case "stance", "姿态" -> {
                Order.Stance stance = parseStance(arg);
                return stance == null ? Result.none()
                        : new Result(Action.STANCE, stance, Formation.NONE, true);
            }
            case "formation", "队形" -> {
                Formation formation = parseFormation(arg);
                return formation == null ? Result.none()
                        : new Result(Action.FORMATION, Order.Stance.BALANCED, formation, true);
            }
            default -> {
                return Result.none();
            }
        }
    }

    private static Result result(Action action) {
        return new Result(action, Order.Stance.BALANCED, Formation.NONE, true);
    }

    public static Order.Stance parseStance(String text) {
        return switch (text) {
            case "aggressive", "激进", "进攻" -> Order.Stance.AGGRESSIVE;
            case "balanced", "均衡", "平衡" -> Order.Stance.BALANCED;
            case "defensive", "保守", "防守" -> Order.Stance.DEFENSIVE;
            case "economy", "经济", "纯经济" -> Order.Stance.ECONOMY;
            default -> null;
        };
    }

    public static Formation parseFormation(String text) {
        return switch (text) {
            case "none", "无", "取消" -> Formation.NONE;
            case "line", "横线", "一字" -> Formation.LINE;
            case "wedge", "楔形", "箭头" -> Formation.WEDGE;
            case "column", "纵队", "一列" -> Formation.COLUMN;
            default -> null;
        };
    }
}
