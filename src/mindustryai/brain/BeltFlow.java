package mindustryai.brain;

/**
 * 传送带吞吐与钻机产出的账（纯 Java，可离线测试）。
 *
 * 数值来自 v160.8 官方源码：
 * - 普通传送带 `speed = 0.035`、`displayedSpeed = 5`，物品间距约 0.4 格，
 *   实际吞吐 ≈ 0.035 × 60 / 0.4 ≈ 5.25 物品/秒，取 5；
 * - 机械钻机 `drillTime = 600`，2×2 满覆盖 4 格 → 60 / 600 × 4 = 0.4 物品/秒；
 * - 气动钻机 `drillTime = 400` → 0.6 物品/秒；
 * - 激光钻机 `drillTime = 280`、3×3 → 60 / 280 × 9 ≈ 1.93 物品/秒。
 *
 * 用途：
 * - 一条主干最多能并几台钻机（吞吐上限）；
 * - 一条矿线值不值得铺（回本时间 = 钻机 + 每格 1 铜的传送带）。
 */
public final class BeltFlow {

    /** 普通传送带的理论吞吐（物品/秒）。 */
    public static final float LANE_RATE = 5f;
    /** 主干只用到吞吐的三分之二，留出波动余量。 */
    public static final float LANE_SAFETY = 2f / 3f;

    /** 机械钻机满覆盖时的产出（物品/秒）。 */
    public static final float MECH_RATE = 0.4f;
    /** 气动钻机满覆盖时的产出（物品/秒）。 */
    public static final float PNEUMATIC_RATE = 0.6f;
    /** 激光钻机满覆盖时的产出（物品/秒）。 */
    public static final float LASER_RATE = 1.93f;

    /** 机械钻机造价（铜）。 */
    public static final float MECH_COST = 12f;
    /** 气动钻机造价（铜，石墨按等值铜计）。 */
    public static final float PNEUMATIC_COST = 18f;
    /** 传送带每格造价（铜）。 */
    public static final float BELT_COST = 1f;
    /** 路由器造价（铜）。 */
    public static final float ROUTER_COST = 3f;

    private BeltFlow() {
    }

    /** 一条主干最多并几台钻机（按吞吐，至少 1 台）。 */
    public static int drillsPerLane(float drillRate) {
        if (drillRate <= 0f) {
            return 1;
        }
        return Math.max(1, (int) Math.floor(LANE_RATE * LANE_SAFETY / drillRate));
    }

    /** 一台钻机每秒能吃回来多少铜（用来算回本时间）。 */
    public static float incomePerSecond(float drillRate) {
        return Math.max(0f, drillRate);
    }

    /**
     * 这台钻机 + 这条线要多长时间回本（秒）。
     *
     * @param drillRate    每台钻机产出（物品/秒）
     * @param drillCount   这条线要建几台钻机
     * @param lineLength   主干长度（格）
     */
    public static float paybackSeconds(float drillRate, int drillCount, int lineLength) {
        float income = incomePerSecond(drillRate) * Math.max(1, drillCount);
        if (income <= 0f) {
            return Float.MAX_VALUE;
        }
        float cost = MECH_COST * Math.max(1, drillCount) + BELT_COST * Math.max(0, lineLength)
                + ROUTER_COST;
        return cost / income;
    }

    /**
     * 这条线值不值得铺：回本时间不超过 maxPayback 秒。
     *
     * 远处的矿点会算出很大的线路成本，此时应该多并几台钻机一起分摊，
     * 或者干脆放弃（已经有别的来源时）。
     */
    public static boolean worthBuilding(float drillRate, int drillCount, int lineLength,
                                         float maxPayback) {
        return paybackSeconds(drillRate, drillCount, lineLength) <= maxPayback;
    }
}
