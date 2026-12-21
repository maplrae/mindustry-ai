package mindustryai;

import arc.Core;

/**
 * mod 运行设置。写到 Mindustry 的 settings.json，重启后仍然有效。
 */
public final class ModSettings {

    private static final String ALLOW_REMOTE_CLIENTS = "mindustryai.allowRemoteClients";
    private static final String DIFFICULTY = "mindustryai.difficulty";
    private static final String LLM_ENABLED = "mindustryai.llm.enabled";
    private static final String LLM_ENDPOINT = "mindustryai.llm.endpoint";
    private static final String LLM_MODEL = "mindustryai.llm.model";
    private static final String LLM_KEY = "mindustryai.llm.key";
    private static final String LLM_TIMEOUT = "mindustryai.llm.timeout";
    private static final String LLM_AUTO_SUGGEST = "mindustryai.llm.autoSuggest";
    private static final String LLM_LANGUAGE = "mindustryai.llm.language";
    private static final String BUILD_ENABLED = "mindustryai.behavior.build";
    private static final String ATTACK_ENABLED = "mindustryai.behavior.attack";
    private static final String EXPAND_ENABLED = "mindustryai.behavior.expand";
    private static final String TARGET_MINERS = "mindustryai.target.miners";
    private static final String TARGET_ARMY = "mindustryai.target.army";
    private static final String TARGET_BUILDERS = "mindustryai.target.builders";
    private static final String DRILL_MODE = "mindustryai.drill.mode";
    private static final String NN_ENABLED = "mindustryai.nn.enabled";

    public static final String DEFAULT_LLM_ENDPOINT = "https://api.openai.com/v1/chat/completions";
    public static final String DEFAULT_LLM_MODEL = "gpt-4o-mini";
    /** 优先从环境变量读 key，避免把密钥写进 settings.json。 */
    public static final String LLM_KEY_ENV = "MINDUSTRY_AI_LLM_KEY";

    /**
     * 0.6.4 临时开关：false 时暂停所有“兵/攻击”逻辑（军队、工厂、炮塔、重构器、维修器），
     * 只保留经济、电力、物流与挖矿，方便单独调好采矿。
     * 恢复时把它改回 true 即可，相关类仍然保留。
     */
    public static final boolean MILITARY_ENABLED = false;

    /**
     * 0.6.11 临时开关：只做挖矿。
     *
     * 打开后只跑经济组件（挖矿 + 加工），压机/熔炉/发电/工厂/炮塔/第二核心
     * 这些阶段表整套跳过。挖矿组件总是启用，加工组件再看
     * {@link #PROCESSING_ENABLED}。改回 false 即恢复完整阶段表。
     */
    public static final boolean MINING_ONLY = true;

    /**
     * 加工组件开关：压机（铜/煤 → 石墨）和熔炉（沙/煤 → 硅）。
     *
     * 由 {@code ProcessingComponent} 负责，开工会检查挖矿是否达标、核心铜够不够预算。
     */
    public static final boolean PROCESSING_ENABLED = true;

    /**
     * 发电组件开关：燃烧发电机 + 煤线。
     *
     * 由 {@code PowerComponent} 负责，发电机离核心至少 3 格。
     */
    public static final boolean POWER_ENABLED = true;

    /**
     * 窑炉组件开关：玻璃窑炉（沙 + 铅 → 玻璃）。
     *
     * 由 {@code KilnComponent} 负责；窑炉要 0.6 电力，所以必须有发电机才开工。
     */
    public static final boolean KILN_ENABLED = true;

    private ModSettings() {
    }

    /** AI 难度档位，存的是 {@link Difficulty#ordinal()}。 */
    public static int difficulty() {
        return Core.settings.getInt(DIFFICULTY, 1);
    }

    public static void setDifficulty(int index) {
        Core.settings.put(DIFFICULTY, index);
    }

    /**
     * 默认关闭。远程多人客户端通常没有服务器侧权限，AI 只能在本地主机/单机生效。
     * 打开后允许在连接他人服务器时尝试开启 AI，属于实验性开关。
     */
    public static boolean allowRemoteClients() {
        return Core.settings.getBool(ALLOW_REMOTE_CLIENTS, false);
    }

    public static void setAllowRemoteClients(boolean value) {
        Core.settings.put(ALLOW_REMOTE_CLIENTS, value);
    }

    // ---------------- LLM 桥接（0.5.x，默认关闭） ----------------

    public static boolean llmEnabled() {
        return Core.settings.getBool(LLM_ENABLED, false);
    }

    public static void setLlmEnabled(boolean value) {
        Core.settings.put(LLM_ENABLED, value);
    }

    public static String llmEndpoint() {
        return Core.settings.getString(LLM_ENDPOINT, DEFAULT_LLM_ENDPOINT);
    }

    public static void setLlmEndpoint(String value) {
        Core.settings.put(LLM_ENDPOINT, value);
    }

    public static String llmModel() {
        return Core.settings.getString(LLM_MODEL, DEFAULT_LLM_MODEL);
    }

    public static void setLlmModel(String value) {
        Core.settings.put(LLM_MODEL, value);
    }

    /** 环境变量优先；为空时读取 settings 里的 key。 */
    public static String llmKey() {
        String env = System.getenv(LLM_KEY_ENV);
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        return Core.settings.getString(LLM_KEY, "").trim();
    }

    public static void setLlmKey(String value) {
        if(value == null || value.isBlank()){
            Core.settings.remove(LLM_KEY);
        }else{
            Core.settings.put(LLM_KEY, value.trim());
        }
    }

    /** 单次请求超时（秒）。LLM 不在实时控制环里，超时就放弃并保持规则 AI。 */
    public static int llmTimeoutSeconds() {
        return Math.max(3, Math.min(60, Core.settings.getInt(LLM_TIMEOUT, 10)));
    }

    public static void setLlmTimeoutSeconds(int value) {
        Core.settings.put(LLM_TIMEOUT, Math.max(3, Math.min(60, value)));
    }

    /** 是否每 60 秒让 LLM 给出一条建议（只显示，不自动执行）。 */
    public static boolean llmAutoSuggest() {
        return Core.settings.getBool(LLM_AUTO_SUGGEST, false);
    }

    public static void setLlmAutoSuggest(boolean value) {
        Core.settings.put(LLM_AUTO_SUGGEST, value);
    }

    /** prompt 语言：zh（默认）或 en。 */
    public static String llmLanguage() {
        return Core.settings.getString(LLM_LANGUAGE, "zh");
    }

    public static void setLlmLanguage(String value) {
        Core.settings.put(LLM_LANGUAGE, value == null || value.isBlank() ? "zh" : value.trim());
    }

    // ---------------- 行为开关与目标数量（/ai build|attack|expand|miners|army|builders） ----------------

    public static boolean buildEnabled() {
        return Core.settings.getBool(BUILD_ENABLED, true);
    }

    public static void setBuildEnabled(boolean value) {
        Core.settings.put(BUILD_ENABLED, value);
    }

    public static boolean attackEnabled() {
        return Core.settings.getBool(ATTACK_ENABLED, true);
    }

    public static void setAttackEnabled(boolean value) {
        Core.settings.put(ATTACK_ENABLED, value);
    }

    public static boolean expandEnabled() {
        return Core.settings.getBool(EXPAND_ENABLED, true);
    }

    public static void setExpandEnabled(boolean value) {
        Core.settings.put(EXPAND_ENABLED, value);
    }

    /** 目标钻机数；0 表示按阶段表的默认值。 */
    public static int targetMiners() {
        return clampTarget(Core.settings.getInt(TARGET_MINERS, 0));
    }

    public static void setTargetMiners(int value) {
        Core.settings.put(TARGET_MINERS, clampTarget(value));
    }

    /** 进攻最少兵力；0 表示用 ArmyTactics 默认值。 */
    public static int targetArmy() {
        return clampTarget(Core.settings.getInt(TARGET_ARMY, 0));
    }

    public static void setTargetArmy(int value) {
        Core.settings.put(TARGET_ARMY, clampTarget(value));
    }

    /** 目标工程单位数；0 表示按难度默认值。 */
    public static int targetBuilders() {
        return clampTarget(Core.settings.getInt(TARGET_BUILDERS, 0));
    }

    public static void setTargetBuilders(int value) {
        Core.settings.put(TARGET_BUILDERS, clampTarget(value));
    }

    private static int clampTarget(int value) {
        return Math.max(0, Math.min(20, value));
    }

    /** 钻机选点模式：0 = 产量优先，1 = 材料效率。 */
    public static int drillMode() {
        return Math.max(0, Math.min(1, Core.settings.getInt(DRILL_MODE, 0)));
    }

    public static void setDrillMode(int value) {
        Core.settings.put(DRILL_MODE, Math.max(0, Math.min(1, value)));
    }

    /** 0.6.12 神经网络 v2（多头网络）：默认关闭，达标后才考虑上线。 */
    public static boolean nnEnabled() {
        return Core.settings.getBool(NN_ENABLED, false);
    }

    public static void setNnEnabled(boolean value) {
        Core.settings.put(NN_ENABLED, value);
    }

    /**
     * 离线自学习保存的 NN v2 权重文件（游戏数据目录下）。
     * 优先加载人类录制微调的 nn-v2-human.bin，没有再用 nn-v2.bin。
     */
    public static java.nio.file.Path nnModelPath() {
        var dir = mindustry.Vars.dataDirectory.child("mindustry-ai");
        var human = dir.child("nn-v2-human.bin");
        if (human.exists()) {
            return human.file().toPath();
        }
        return dir.child("nn-v2.bin").file().toPath();
    }
}
