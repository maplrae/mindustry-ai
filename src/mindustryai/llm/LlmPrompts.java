package mindustryai.llm;

/**
 * LLM prompt 模板（中/英），纯 Java，可离线测试。
 *
 * 关键约束写进 system：只输出一个 JSON 对象、只允许列出的动作、
 * 不输出建造/拆建筑指令、坐标可省略。
 */
public final class LlmPrompts {

    public static final String CHINESE = "zh";
    public static final String ENGLISH = "en";

    private static final String ACTIONS_ZH = "attack、attack_target、hold、follow、retreat、mine、"
            + "repair、rally、move、stance、formation、cancel、status、noop";

    private static final String SYSTEM_ZH = "你是 Mindustry 战局的指挥官助手。"
            + "只输出一个 JSON 对象，不要解释、不要 Markdown。"
            + "可用 action：" + ACTIONS_ZH + "。"
            + "可选字段：squad（0-4，0 表示全队）、x/y（世界像素，可省略）、"
            + "stance（aggressive|balanced|defensive|economy）、"
            + "formation（none|line|wedge|column）、reason。"
            + "不要输出建造/拆建筑指令，建造和采矿由内置规则处理。";

    private static final String SYSTEM_EN = "You are the commander assistant for a Mindustry match. "
            + "Output exactly one JSON object, no prose and no Markdown. "
            + "Allowed actions: attack, attack_target, hold, follow, retreat, mine, repair, rally, "
            + "move, stance, formation, cancel, status, noop. "
            + "Optional fields: squad (0-4, 0 = whole army), x/y (world pixels, optional), "
            + "stance (aggressive|balanced|defensive|economy), "
            + "formation (none|line|wedge|column), reason. "
            + "Never output build or deconstruct commands; construction is handled by built-in rules.";

    private LlmPrompts() {
    }

    public static boolean isEnglish(String language) {
        return ENGLISH.equalsIgnoreCase(language);
    }

    public static String system(String language) {
        return isEnglish(language) ? SYSTEM_EN : SYSTEM_ZH;
    }

    public static String user(String language, String situation, String instruction) {
        if (isEnglish(language)) {
            return "Situation: " + situation + "\nPlayer instruction: " + instruction;
        }
        return "局势：" + situation + "\n玩家指令：" + instruction;
    }

    public static String suggestionUser(String language, String situation) {
        if (isEnglish(language)) {
            return "Situation: " + situation
                    + "\nGive the single most important next order.";
        }
        return "局势：" + situation + "\n请给出下一步最关键的指令。";
    }

    public static String suggestionSuffix(String language) {
        if (isEnglish(language)) {
            return "This is an automatic suggestion request: return one order and one short reason.";
        }
        return "这是自动建议请求：只给出一条最关键的下一步指令，reason 用一句话说明。";
    }

    /** 玩家自定义策略文件内容（可空），追加在 system prompt 末尾。 */
    public static String strategySuffix(String language, String strategy) {
        if (strategy == null || strategy.isBlank()) {
            return "";
        }
        return isEnglish(language)
                ? "\nPlayer strategy notes (follow when possible): " + strategy
                : "\n玩家策略（尽量遵守）：" + strategy;
    }
}
