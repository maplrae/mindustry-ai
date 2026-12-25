package mindustryai.schedule;

import java.util.List;

/**
 * 工单 05：静态基准优先级 + 动态提升规则（纯 Java，无游戏依赖）。
 *
 * 静态基准顺序（从高到低）：基础采矿 → 基础加工与电力同级组 → 防御维修 →
 * 单位工厂 → 高级加工 → 高级挖矿。
 * 动态提升只决定"新批次派发权"，焦点批次先消化至放行阈值（见 {@link FocusBatch}）：
 * - 威胁（半径内 ≥2 敌战斗单位或最近 5 秒受击）或保底防线未齐 → 防御维修升全管线最高；
 * - 低电保护触发 → 电力在同级组升首位。
 */
public final class ComponentPriority {

    /** 组件类别（管线静态排序的单位）。 */
    public enum Kind {
        MINING("基础采矿"),
        PROCESSING("基础加工"),
        POWER("电力"),
        DEFENSE("防御维修"),
        FACTORY("单位工厂"),
        ADVANCED("高级加工"),
        ADVANCED_MINING("高级挖矿");

        public final String title;

        Kind(String title) {
            this.title = title;
        }
    }

    /** 静态基准序（升序 = 优先级从高到低）；PROCESSING 与 POWER 同级组。 */
    private static final Kind[] BASE_ORDER = {
            Kind.MINING, Kind.PROCESSING, Kind.POWER,
            Kind.DEFENSE, Kind.FACTORY, Kind.ADVANCED, Kind.ADVANCED_MINING
    };

    private ComponentPriority() {
    }

    /** 静态基准序副本（高优先在前）。 */
    public static List<Kind> baseOrder() {
        return List.of(BASE_ORDER);
    }

    /** 静态 rank（越小越优先）。 */
    public static int baseRank(Kind kind) {
        for (int i = 0; i < BASE_ORDER.length; i++) {
            if (BASE_ORDER[i] == kind) {
                return i;
            }
        }
        return BASE_ORDER.length;
    }

    /** 动态提升的触发输入。 */
    public static final class Dynamics {
        /** 半径内 ≥2 敌战斗单位，或最近 5 秒己方受击。 */
        public final boolean threat;
        /** 保底防线触发（首工厂投产 + 四矿达标，但 duo/scatter/供弹线未齐）。 */
        public final boolean defenseBaseline;
        /** 低电保护触发（电网平均供电率连续 <85%）。 */
        public final boolean powerLow;

        public Dynamics(boolean threat, boolean defenseBaseline, boolean powerLow) {
            this.threat = threat;
            this.defenseBaseline = defenseBaseline;
            this.powerLow = powerLow;
        }

        public static Dynamics none() {
            return new Dynamics(false, false, false);
        }
    }

    /** 有效 rank：动态提升只影响 DEFENSE 与 POWER。 */
    static double effectiveRank(Kind kind, Dynamics d) {
        double rank = baseRank(kind);
        if (kind == Kind.DEFENSE && d != null && (d.threat || d.defenseBaseline)) {
            return -1; // 全管线最高
        }
        if (kind == Kind.POWER && d != null && d.powerLow) {
            // 低电：电力升到同级组首位（先于基础加工，与基础采矿并列，由调用方轮转）。
            return baseRank(Kind.PROCESSING) - 0.5;
        }
        return rank;
    }

    /**
     * 比较两个组件谁先拿到"新批次派发权"。
     *
     * @return 负数 = a 先；正数 = b 先；0 = 同级（同级组内轮转由调用方决定）
     */
    public static int compare(Kind a, Kind b, Dynamics dynamics) {
        double rankA = effectiveRank(a, dynamics);
        double rankB = effectiveRank(b, dynamics);
        return Double.compare(rankA, rankB);
    }
}
