package mindustryai.ai;

import mindustry.Vars;
import mindustry.gen.Player;
import mindustryai.ModSettings;
import mindustryai.order.ChatCommand;

/**
 * 聊天指令入口：`/ai attack`、`/ai 防守`、`/ai stance 保守`、`/ai status` …
 *
 * 只在客户端自己的聊天消息上触发（PlayerChatEvent 本身就是客户端事件），
 * 解析交给纯 Java 的 {@link ChatCommand}，执行统一走 {@link CommandInput}。
 */
public final class ChatDispatch {

    private ChatDispatch() {
    }

    public static void handle(Player player, String message) {
        if (player == null || Vars.player == null || player != Vars.player) {
            return;
        }
        if (!Vars.state.isGame()) {
            return;
        }

        // LLM 桥接：/llm 帮我守住核心（前缀必须独立，/llmfoo 不算）
        String trimmed = message == null ? "" : message.trim();
        boolean llmCommand = trimmed.equalsIgnoreCase("/llm")
                || (trimmed.length() > 4
                && trimmed.regionMatches(true, 0, "/llm", 0, 4)
                && Character.isWhitespace(trimmed.charAt(4)));
        if (llmCommand) {
            String text = trimmed.substring(4).trim();
            if (text.equalsIgnoreCase("reset") || text.equals("重置")) {
                LlmBridge.resetHistory();
                toast("LLM 上下文已清空");
                return;
            }
            if (text.equalsIgnoreCase("history") || text.equals("历史")) {
                toast(LlmBridge.historyText());
                return;
            }
            if (text.equalsIgnoreCase("reject") || text.equals("拒绝")) {
                LlmBridge.rejectSuggestion();
                return;
            }
            LlmBridge.ask(CommandInput.team(), text);
            return;
        }

        // 配置类命令：/ai miners 4、/ai build off、/ai attack on …
        ChatCommand.Setting setting = ChatCommand.parseSetting(message);
        if (setting != null) {
            applySetting(setting);
            return;
        }

        ChatCommand.Result result = ChatCommand.parse(message);
        if (!result.handled()) {
            return;
        }

        switch (result.action()) {
            case ATTACK -> CommandInput.attack();
            case DEFEND -> CommandInput.defend();
            case FOLLOW -> CommandInput.follow();
            case MINE -> CommandInput.mine();
            case REPAIR -> CommandInput.repair();
            case RALLY -> CommandInput.rally();
            case RETREAT -> CommandInput.retreat();
            case CANCEL -> CommandInput.cancel();
            case MOVE -> CommandInput.moveToPlayer();
            case STANCE -> CommandInput.stance(result.stance());
            case FORMATION -> CommandInput.formation(result.formation());
            case STATUS -> {
                toast(CommandInput.statusText());
                return;
            }
            default -> {
                return;
            }
        }

        toast("AI 指令：" + describe(result));
    }

    private static void applySetting(ChatCommand.Setting setting) {
        if (setting.key().startsWith("component:")) {
            applyComponentSetting(setting);
            return;
        }
        switch (setting.key()) {
            case "miners" -> ModSettings.setTargetMiners(Integer.parseInt(setting.value()));
            case "army" -> ModSettings.setTargetArmy(Integer.parseInt(setting.value()));
            case "builders" -> ModSettings.setTargetBuilders(Integer.parseInt(setting.value()));
            case "build" -> ModSettings.setBuildEnabled(on(setting.value()));
            case "attack" -> ModSettings.setAttackEnabled(on(setting.value()));
            case "expand" -> ModSettings.setExpandEnabled(on(setting.value()));
            case "mode" -> ModSettings.setDrillMode(efficiency(setting.value()) ? 1 : 0);
            case "preset" -> {
                var preset = mindustryai.schedule.BuildPreset.parse(setting.value());
                if (preset != null) {
                    ModSettings.setBuildPreset(preset);
                    toast("建造预设：" + mindustryai.schedule.BuildPreset.title(preset));
                    return;
                }
            }
            case "nn" -> {
                boolean enabled = on(setting.value());
                ModSettings.setNnEnabled(enabled);
                if (enabled) {
                    mindustryai.nn.NnPolicy.loadOrPretrainAsync(ModSettings.nnModelPath(), 1200, 120);
                }
            }
            default -> {
                return;
            }
        }
        toast("AI 设置：" + setting.key() + " = " + setting.value());
    }

    /** /ai component <id> on|off：切换单个建造组件开关（持久化）。 */
    private static void applyComponentSetting(ChatCommand.Setting setting) {
        String idText = setting.key().substring("component:".length());
        var id = mindustryai.schedule.BuildPreset.parseComponent(idText);
        if (id == null) {
            return;
        }
        boolean enabled = on(setting.value());
        ModSettings.setBuildComponentEnabled(id, enabled);
        toast("建造组件：" + id.title + " = " + (enabled ? "开" : "关"));
    }

    private static boolean on(String value) {
        return value.equals("on") || value.equals("开");
    }

    private static boolean efficiency(String value) {
        return value.equals("efficiency") || value.equals("效率") || value.equals("材料效率");
    }

    private static String describe(ChatCommand.Result result) {
        return switch (result.action()) {
            case STANCE -> "姿态 " + result.stance().title;
            case FORMATION -> "队形 " + result.formation().title;
            case ATTACK -> "进攻";
            case DEFEND -> "防守";
            case FOLLOW -> "跟随";
            case MINE -> "采矿";
            case REPAIR -> "维修";
            case RALLY -> "集结";
            case RETREAT -> "撤退";
            case CANCEL -> "取消";
            case MOVE -> "移动";
            default -> result.action().name();
        };
    }

    private static void toast(String text) {
        if (!Vars.headless && Vars.ui != null) {
            Vars.ui.showInfoToast(text, 3f);
        }
    }
}
