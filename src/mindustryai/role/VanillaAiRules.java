package mindustryai.role;

import java.util.HashMap;
import java.util.Map;

/**
 * 本 mod 接管队伍时的原版 AI 规则不变量（纯 Java，可离线测试）。
 *
 * 凡由本 mod 接管的队伍（AI 敌人、双方托管、无头验收）一律关闭
 * rtsAi / buildAi / aiCoreSpawn：不再由原版核心刷兵或原版 RTS/建造 AI 代劳，
 * 建造与军队只走本 mod 的组件管线、工程单位、工厂和 ArmyCommander。
 *
 * 接管前每支队伍的原始规则由 {@link Book} 按 teamId 保存快照；关闭/移除角色或切队时
 * 恢复快照。没有快照的情况下关闭角色保持 false，不残留刷兵。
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
     * 按 teamId 保存接管前的规则快照，供多支队伍（敌人 / 双方托管两队）独立恢复。
     * 纯 Java 容器，不依赖游戏类型；RoleManager 负责把它与实际 Team 关联。
     */
    public static final class Book {
        private final Map<Integer, Snapshot> snapshots = new HashMap<>();

        /** 首次接管某队时保存快照；已保存过则不覆盖（保留真正的接管前状态）。 */
        public void save(int teamId, boolean rtsAi, boolean buildAi, boolean aiCoreSpawn) {
            snapshots.putIfAbsent(teamId, new Snapshot(rtsAi, buildAi, aiCoreSpawn));
        }

        public boolean has(int teamId) {
            return snapshots.containsKey(teamId);
        }

        public Snapshot peek(int teamId) {
            return snapshots.get(teamId);
        }

        /** 关闭/移除角色或切队时取出快照（同时移除），没有快照返回 null。 */
        public Snapshot take(int teamId) {
            return snapshots.remove(teamId);
        }

        public void clear() {
            snapshots.clear();
        }

        public int size() {
            return snapshots.size();
        }
    }

    /**
     * 判断一组规则是否满足接管不变量（三项全 false）。
     * 不管规则原本是不是本 mod 接管前保存的，只要接管期间都应满足。
     */
    public static boolean isDisabled(boolean rtsAi, boolean buildAi, boolean aiCoreSpawn) {
        return !rtsAi && !buildAi && !aiCoreSpawn;
    }

    /** 关闭/移除角色时应恢复的值：有快照按快照，没有快照保持关闭（不残留刷兵）。 */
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
