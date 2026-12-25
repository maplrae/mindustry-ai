package mindustryai.role;

/**
 * 本 mod 接管队伍时的原版 AI 规则不变量（纯 Java，可离线测试）。
 *
 * 凡由本 mod 接管的队伍（AI 敌人、双方托管、无头验收）一律关闭
 * rtsAi / buildAi / aiCoreSpawn：不再由原版核心刷兵或原版 RTS/建造 AI 代劳，
 * 建造与军队只走本 mod 的组件管线、工程单位、工厂和 ArmyCommander。
 */
public final class VanillaAiRules {

    private VanillaAiRules() {
    }

    /** 关闭三项后的规则快照；启用角色前要先 save 原来的状态，关闭时按快照恢复。 */
    public static final class Snapshot {
        public final boolean rtsAi;
        public final boolean buildAi;
        public final boolean aiCoreSpawn;

        public Snapshot(boolean rtsAi, boolean buildAi, boolean aiCoreSpawn) {
            this.rtsAi = rtsAi;
            this.buildAi = buildAi;
            this.aiCoreSpawn = aiCoreSpawn;
        }
    }

    /**
     * 判断一组规则是否满足接管不变量（三项全 false）。
     * 不管规则原本是不是本 mod 接管前保存的，只要接管期间都应满足。
     */
    public static boolean isDisabled(boolean rtsAi, boolean buildAi, boolean aiCoreSpawn) {
        return !rtsAi && !buildAi && !aiCoreSpawn;
    }

    /** 返回接管后应有的值：三项一律 false。 */
    public static boolean disabledRtsAi() {
        return false;
    }

    public static boolean disabledBuildAi() {
        return false;
    }

    public static boolean disabledAiCoreSpawn() {
        return false;
    }

    /**
     * 关闭/移除角色时应恢复的值。
     *
     * 若此前快照过（本 mod 接管前玩家/原版设置），按快照恢复；没有快照时保持关闭，
     * 不残留原版刷兵。
     */
    public static boolean restoreRtsAi(Snapshot snapshot) {
        return snapshot != null && snapshot.rtsAi;
    }

    public static boolean restoreBuildAi(Snapshot snapshot) {
        return snapshot != null && snapshot.buildAi;
    }

    public static boolean restoreAiCoreSpawn(Snapshot snapshot) {
        return snapshot != null && snapshot.aiCoreSpawn;
    }
}
