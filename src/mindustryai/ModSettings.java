package mindustryai;

import arc.Core;

/**
 * mod 运行设置。写到 Mindustry 的 settings.json，重启后仍然有效。
 */
public final class ModSettings {

    private static final String ALLOW_REMOTE_CLIENTS = "mindustryai.allowRemoteClients";
    private static final String DIFFICULTY = "mindustryai.difficulty";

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
}
