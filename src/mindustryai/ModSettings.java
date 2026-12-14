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

    public static final String DEFAULT_LLM_ENDPOINT = "https://api.openai.com/v1/chat/completions";
    public static final String DEFAULT_LLM_MODEL = "gpt-4o-mini";
    /** 优先从环境变量读 key，避免把密钥写进 settings.json。 */
    public static final String LLM_KEY_ENV = "MINDUSTRY_AI_LLM_KEY";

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
        Core.settings.put(LLM_KEY, value);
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
}
