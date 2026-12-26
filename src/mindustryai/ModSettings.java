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
     * 0.6.4 临时开关（票 06 运行时化后废弃）：只读兼容字段，已不再被热路径读取。
     * 建造行为改由 {@link #buildPreset()} / {@link #buildComponentEnabled} 决定。
     */
    @Deprecated
    public static final boolean MILITARY_ENABLED = false;

    /**
     * 0.6.11 临时开关（票 06 运行时化后废弃）：只读兼容字段，已不再被热路径读取。
     * 纯经济行为改由 {@code economy-only} 预设或单组件开关决定。
     */
    @Deprecated
    public static final boolean MINING_ONLY = true;

    /** 加工组件旧常量（票 06 后改由 {@link #buildComponentEnabled} 决定）。 */
    @Deprecated
    public static final boolean PROCESSING_ENABLED = true;

    /** 发电组件旧常量（票 06 后改由 {@link #buildComponentEnabled} 决定）。 */
    @Deprecated
    public static final boolean POWER_ENABLED = true;

    /** 窑炉组件旧常量（票 06 后改由 {@link #buildComponentEnabled} 决定）。 */
    @Deprecated
    public static final boolean KILN_ENABLED = true;

    private static final String BUILD_PRESET = "mindustryai.build.preset";
    private static final String BUILD_COMPONENT_PREFIX = "mindustryai.component.";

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

    // ---------------- 工单 06：组件级运行时开关与预设（Core.settings 持久化） ----------------

    /**
     * 当前建造预设（持久化；缺失或非法时回落到 1.0 默认 full-military）。
     * 组件开关的权威读写走 {@link #buildSwitchesState()}（同一份 {@code BuildPreset.State} 模型，
     * 离线测试覆盖的就是这套语义）。
     */
    public static mindustryai.schedule.BuildPreset.Preset buildPreset() {
        return buildSwitchesState().preset();
    }

    /** 切换建造预设：把全部组件开关重写为该预设默认值（清除单组件覆盖），并持久化。 */
    public static void setBuildPreset(mindustryai.schedule.BuildPreset.Preset preset) {
        if (preset == null) {
            return;
        }
        Core.settings.put(BUILD_PRESET, preset.id);
        var state = new mindustryai.schedule.BuildPreset.State();
        state.applyPreset(preset);
        for (mindustryai.schedule.BuildPreset.ComponentId id
                : mindustryai.schedule.BuildPreset.ComponentId.values()) {
            Core.settings.put(componentKey(id), state.enabled(id));
        }
        invalidateSwitches();
    }

    /** 某建造组件当前是否启用（热路径入口；未显式保存时用当前预设默认值）。 */
    public static boolean buildComponentEnabled(mindustryai.schedule.BuildPreset.ComponentId id) {
        return buildSwitchesState().enabled(id);
    }

    /** 单独开关某建造组件（不影响其他组件与预设 id）；持久化。 */
    public static void setBuildComponentEnabled(
            mindustryai.schedule.BuildPreset.ComponentId id, boolean value) {
        if (id == null) {
            return;
        }
        Core.settings.put(componentKey(id), value);
        invalidateSwitches();
    }

    /**
     * 从 Core.settings 读出当前预设与全部组件开关（每次重建 State：设置可通过 /ai、
     * HUD 或外部修改改动，不能缓存）。
     */
    private static mindustryai.schedule.BuildPreset.State buildSwitchesState() {
        var cached = cachedSwitches;
        if (cached != null) {
            return cached;
        }
        java.util.Map<mindustryai.schedule.BuildPreset.ComponentId, Boolean> saved =
                new java.util.EnumMap<>(mindustryai.schedule.BuildPreset.ComponentId.class);
        var preset = mindustryai.schedule.BuildPreset.parse(
                Core.settings.getString(BUILD_PRESET, ""));
        if (preset == null) {
            preset = mindustryai.schedule.BuildPreset.DEFAULT_PRESET;
        }
        for (mindustryai.schedule.BuildPreset.ComponentId id
                : mindustryai.schedule.BuildPreset.ComponentId.values()) {
            String key = componentKey(id);
            if (Core.settings.has(key)) {
                saved.put(id, Core.settings.getBool(key, false));
            }
        }
        var state = new mindustryai.schedule.BuildPreset.State();
        state.load(preset, saved);
        cachedSwitches = state;
        return state;
    }

    /** 热路径用的状态缓存；任何写入都经 ModSettings 的 setter，所以写后置空即可。 */
    private static volatile mindustryai.schedule.BuildPreset.State cachedSwitches;

    private static void invalidateSwitches() {
        cachedSwitches = null;
    }

    /** 当前预设是否有单组件覆盖（HUD/日志展示为自定义）。 */
    public static boolean buildPresetCustomized() {
        return buildSwitchesState().customized();
    }

    /**
     * 经济组件管线（替代旧 {@code MINING_ONLY} 热路径）：
     * economy-only 只跑 EconomyModules 经济组件；
     * industrial / full-military / legacy-0.6 走旧阶段表（组件开关按 StageGates 裁剪；
     * legacy-0.6 是迁移期旧路径对照档，见 {@link #legacyPipeline()}）。
     */
    public static boolean economyOnly() {
        return buildPreset() == mindustryai.schedule.BuildPreset.Preset.ECONOMY_ONLY;
    }

    /** 迁移期对照档：旧阶段表路径（legacy-0.6；Contract 阶段删除）。 */
    public static boolean legacyPipeline() {
        return buildSwitchesState().legacyPipeline();
    }

    /** 任一军事建造组件（单位工厂或防御维修）启用。 */
    public static boolean militaryEnabled() {
        return buildComponentEnabled(mindustryai.schedule.BuildPreset.ComponentId.UNIT_FACTORY)
                || buildComponentEnabled(mindustryai.schedule.BuildPreset.ComponentId.DEFENSE);
    }

    /** 单位工厂组件（军工进攻/工厂/重构器）启用。 */
    public static boolean factoryEnabled() {
        return buildComponentEnabled(mindustryai.schedule.BuildPreset.ComponentId.UNIT_FACTORY);
    }

    /** 防御维修组件（炮塔/维修器/墙）启用。 */
    public static boolean defenseEnabled() {
        return buildComponentEnabled(mindustryai.schedule.BuildPreset.ComponentId.DEFENSE);
    }

    private static String componentKey(mindustryai.schedule.BuildPreset.ComponentId id) {
        return BUILD_COMPONENT_PREFIX + id.name().toLowerCase(java.util.Locale.ROOT);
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
