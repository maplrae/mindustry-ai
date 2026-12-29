package mindustryai.schedule;

/**
 * 工单 10：基础加工的目标台数与第 2 台门槛（纯 Java，可离线测试）。
 *
 * spec:96 原文：
 * - 石墨压机（目标 1→2 台，第 2 台门槛沿用：首台就位、熔炉已建、核心石墨 ≥20、
 *   离旧压机 ≥6 格）；
 * - 硅熔炉（目标 1→2 台，收编旧阶段 32）。
 *
 * 本类只做「现在该不该建第 2 台」的判定，不碰游戏世界；
 * 具体放置与预算由 ai/ProcessingComponent 负责。
 */
public final class ProcessingTargets {

    /** 压机/熔炉的最终目标台数（spec:96 的 1→2 台）。 */
    public static final int TARGET = 2;
    /** 第 2 台压机的核心石墨门槛（spec:96）。 */
    public static final int SECOND_PRESS_GRAPHITE = 20;
    /** 第 2 台压机离已有压机的最小格距（spec:96）。 */
    public static final int SECOND_PRESS_MIN_GAP = 6;

    private ProcessingTargets() {
    }

    /**
     * 第 2 台石墨压机的「数值门槛」是否满足（spec:96 四条里的三条；第四条「离旧压机 ≥6 格」
     * 是候选位置属性，用 {@link #farEnoughFromOldPress} 判）。
     *
     * @param pressCount    已有（含在建）压机台数，首台就位 = ≥1
     * @param smelterBuilt  硅熔炉是否已建好
     * @param coreGraphite  核心石墨库存
     */
    public static boolean secondPressReady(int pressCount, boolean smelterBuilt, int coreGraphite) {
        return pressCount >= 1 && pressCount < TARGET
                && smelterBuilt
                && coreGraphite >= SECOND_PRESS_GRAPHITE;
    }

    /** 第 2 台压机候选位置是否离旧压机足够远（spec:96「离旧压机 ≥6 格」）。 */
    public static boolean farEnoughFromOldPress(int gap) {
        return gap >= SECOND_PRESS_MIN_GAP;
    }

    /**
     * 第 2 台硅熔炉是否该开工：首台就位即可（spec:96 只给压机设了数值门槛；
     * 熔炉是「目标 1→2 台」，旧阶段 32 当年也是首台之后马上补第 2 台）。
     */
    public static boolean secondSmelterReady(int smelterCount) {
        return smelterCount >= 1 && smelterCount < TARGET;
    }

    /**
     * 目标台数放不下时的节流：连续 {@code stallRounds} 轮放置失败后冷却 {@code retryRounds} 轮。
     *
     * 计数从 0 开始累加直到 {@code stallRounds + retryRounds} 归零：
     * [0, stallRounds) 允许尝试、[stallRounds, stallRounds + retryRounds) 冷却。
     * 不永久放弃——空地、核心铜库存、矿线位置都会变（工单 10 验收：放不下时
     * 不会无限重试，也不能从此再也不试）。
     */
    public static boolean coolingDown(int stall, int stallRounds, int retryRounds) {
        return stall >= stallRounds && stall < stallRounds + retryRounds;
    }

    /** 一次放置失败后推进节流计数（口径见 {@link #coolingDown}）。 */
    public static int advanceStall(int stall, int stallRounds, int retryRounds) {
        int next = stall + 1;
        return next >= stallRounds + retryRounds ? 0 : next;
    }
}
