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

    /**
     * 配置类命令：`/ai miners 4`、`/ai build off`、`/ai attack on`。
     * 与动作指令分开解析，避免 `/ai attack`（动作）和 `/ai attack off`（开关）混淆。
     */
    public record Setting(String key, String value) {
    }

    private ChatCommand() {
    }

    /** 解析一条聊天消息；不是 `/ai` 指令时 handled=false。 */
    public static Result parse(String message) {
        if (message == null) {
            return Result.none();
        }

        String text = message.trim();
        if (!isCommand(text, "/ai")) {
            return Result.none();
        }

        String body = text.substring(3).trim();
        if (body.isEmpty()) {
            return Result.none();
        }

        String[] parts = body.split("\\s+");
        String head = parts[0].toLowerCase();
        String arg = parts.length > 1 ? parts[1].toLowerCase() : "";
        boolean noArgs = parts.length == 1;

        switch (head) {
            case "attack", "进攻", "攻击", "打" -> {
                return noArgs ? result(Action.ATTACK) : Result.none();
            }
            case "defend", "防守", "守家", "守住" -> {
                return noArgs ? result(Action.DEFEND) : Result.none();
            }
            case "follow", "跟随", "跟着我", "跟" -> {
                return noArgs ? result(Action.FOLLOW) : Result.none();
            }
            case "mine", "采矿", "挖矿" -> {
                return noArgs ? result(Action.MINE) : Result.none();
            }
            case "repair", "维修", "修理" -> {
                return noArgs ? result(Action.REPAIR) : Result.none();
            }
            case "rally", "集结", "集合" -> {
                return noArgs ? result(Action.RALLY) : Result.none();
            }
            case "retreat", "撤退", "撤" -> {
                return noArgs ? result(Action.RETREAT) : Result.none();
            }
            case "cancel", "取消", "停" -> {
                return noArgs ? result(Action.CANCEL) : Result.none();
            }
            case "status", "状态" -> {
                return noArgs ? result(Action.STATUS) : Result.none();
            }
            case "move", "过来", "移动" -> {
                return noArgs ? result(Action.MOVE) : Result.none();
            }
            case "stance", "姿态" -> {
                Order.Stance stance = parts.length == 2 ? parseStance(arg) : null;
                return stance == null ? Result.none()
                        : new Result(Action.STANCE, stance, Formation.NONE, true);
            }
            case "formation", "队形" -> {
                Formation formation = parts.length == 2 ? parseFormation(arg) : null;
                return formation == null ? Result.none()
                        : new Result(Action.FORMATION, Order.Stance.BALANCED, formation, true);
            }
            default -> {
                return Result.none();
            }
        }
    }

    /**
     * 解析配置类命令；不是配置命令时返回 null。
     *
     * 支持：miners/钻机 N、army/军队 N、builders/工程 N、build/建造 on|off、
     * attack/进攻 on|off、expand/扩张 on|off、mode/模式 output|efficiency、
     * nn/神经网络 on|off、preset/预设 <name>、component/组件 <id> on|off。
     */
    public static Setting parseSetting(String message) {
        if (message == null) {
            return null;
        }
        String text = message.trim();
        if (!isCommand(text, "/ai")) {
            return null;
        }

        String[] parts = text.substring(3).trim().split("\\s+");
        if (parts.length < 2) {
            return null;
        }

        String key = switch (parts[0].toLowerCase()) {
            case "miners", "钻机" -> "miners";
            case "army", "军队" -> "army";
            case "builders", "工程" -> "builders";
            case "build", "建造" -> "build";
            case "attack", "进攻" -> "attack";
            case "expand", "扩张" -> "expand";
            case "mode", "模式" -> "mode";
            case "nn", "神经网络" -> "nn";
            case "preset", "预设" -> "preset";
            case "component", "组件" -> "component";
            default -> null;
        };
        if (key == null) {
            return null;
        }

        if (key.equals("preset")) {
            // /ai preset full-military 或 /ai 预设 纯经济
            if (parts.length != 2) {
                return null;
            }
            String value = parts[1].toLowerCase(java.util.Locale.ROOT);
            return mindustryai.schedule.BuildPreset.parse(value) == null
                    ? null : new Setting("preset", value);
        }
        if (key.equals("component")) {
            // /ai component power off / /ai 组件 电力 关
            if (parts.length != 3) {
                return null;
            }
            String id = parts[1].toLowerCase(java.util.Locale.ROOT);
            String value = parts[2].toLowerCase(java.util.Locale.ROOT);
            if (mindustryai.schedule.BuildPreset.parseComponent(id) == null) {
                return null;
            }
            if (!value.equals("on") && !value.equals("off")
                    && !value.equals("开") && !value.equals("关")) {
                return null;
            }
            return new Setting("component:" + id, value);
        }

        String value = parts[1].toLowerCase();
        if ((key.equals("build") || key.equals("attack") || key.equals("expand") || key.equals("nn"))
                && !value.equals("on") && !value.equals("off")
                && !value.equals("开") && !value.equals("关")) {
            return null;
        }
        if ((key.equals("miners") || key.equals("army") || key.equals("builders"))
                && !value.matches("\\d{1,2}")) {
            return null;
        }
        if (key.equals("mode") && !value.equals("output") && !value.equals("efficiency")
                && !value.equals("产量") && !value.equals("产量优先")
                && !value.equals("效率") && !value.equals("材料效率")) {
            return null;
        }
        return new Setting(key, value);
    }

    private static Result result(Action action) {
        return new Result(action, Order.Stance.BALANCED, Formation.NONE, true);
    }

    /** 指令前缀必须独立：`/aifoo` 不能被当成 `/ai foo`。 */
    private static boolean isCommand(String text, String prefix) {
        return text.equalsIgnoreCase(prefix)
                || (text.length() > prefix.length()
                && text.regionMatches(true, 0, prefix, 0, prefix.length())
                && Character.isWhitespace(text.charAt(prefix.length())));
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
