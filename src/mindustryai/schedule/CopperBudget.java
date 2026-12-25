package mindustryai.schedule;

/**
 * 工单 05：核心铜预留底线预算校验器（纯 Java，无游戏依赖）。
 *
 * 规则（spec §预算与铜预留底线）：
 * - 非基础采矿组件排新批次前：预估本批总铜耗（建筑 + 供线传送带），扣除本批铜耗及
 *   工程单位已领未用的 heldCu 后，核心预期剩余铜必须 ≥30；
 * - "铜在涨放宽到 3/4 预算"仅限基础采矿、基础加工首台核心链、电力组件（白名单）；
 *   其余组件须全额满足预算；
 * - 单位工厂、高级加工、高级挖矿还要求"核心铜 ≥ 预算 + 30"额外安全垫。
 */
public final class CopperBudget {

    /** 核心铜预留底线：扣完本批铜耗与 heldCu 后，核心预期剩余铜必须 ≥30。 */
    public static final int CORE_RESERVE = 30;
    /** 额外安全垫（单位工厂 / 高级加工 / 高级挖矿）：核心铜 ≥ 预算 + 30。 */
    public static final int SAFETY_MARGIN = 30;
    /** "铜在涨"判定阈值：每采样周期铜增量 > 0 即视为在涨。 */
    public static final int COPPER_RISING_MIN = 1;

    /** 组件预算档位。 */
    public enum Tier {
        /** 基础采矿：不受底线约束（矿线是收入来源）。 */
        MINING,
        /** 基础加工/电力：铜在涨时可放宽到 3/4 预算。 */
        CORE_CHAIN,
        /** 防御维修：全额预算；紧急（威胁/保底）时等同 CORE_CHAIN。 */
        DEFENSE,
        /** 单位工厂：全额 + 安全垫。 */
        FACTORY,
        /** 高级加工：全额 + 安全垫。 */
        ADVANCED,
        /** 高级挖矿：全额 + 安全垫。 */
        ADVANCED_MINING
    }

    private CopperBudget() {
    }

    /**
     * 预算裁决。
     *
     * @param tier          组件预算档位
     * @param batchCopper   本批总铜耗（建筑 + 供线）
     * @param coreCopper    核心当前铜
     * @param heldCopper    工程单位已领未用的铜
     * @param copperRising  铜是否在涨（每采样周期增量 ≥ COPPER_RISING_MIN）
     * @param urgent        紧急防御（威胁/保底防线触发）：DEFENSE 档放宽为 CORE_CHAIN
     * @return null = 放行；非 null = 拒绝原因（日志/报告用）
     */
    public static String check(Tier tier, int batchCopper, int coreCopper, int heldCopper,
                               boolean copperRising, boolean urgent) {
        // 工程单位已领未用的铜也占库存口径：扣除。
        int available = coreCopper - Math.max(0, heldCopper);

        switch (tier) {
            case MINING:
                // 基础采矿是收入来源，不受 30 底线约束；但至少要买得起本批。
                return affordable(available, batchCopper, "基础采矿");
            case CORE_CHAIN:
                // 铜在涨放宽到 3/4 预算。
                int relaxed = relaxedBudget(batchCopper, copperRising);
                return withReserve(available, relaxed, CORE_RESERVE, "基础加工/电力", copperRising);
            case DEFENSE:
                if (urgent) {
                    // 紧急防御等同 CORE_CHAIN（铜在涨放宽 + 30 底线）。
                    return withReserve(available, relaxedBudget(batchCopper, copperRising),
                            CORE_RESERVE, "紧急防御", copperRising);
                }
                return withReserve(available, batchCopper, CORE_RESERVE, "防御维修", false);
            case FACTORY:
            case ADVANCED:
            case ADVANCED_MINING:
                // 全额预算 + 额外 30 铜安全垫（spec："核心铜 ≥ 预算 + 30"，
                // 按核心铜字面口径（不扣 heldCu）检查；剩余底线另行由 withReserve 保证）。
                if (coreCopper - batchCopper < SAFETY_MARGIN) {
                    return tierName(tier) + " 安全垫不足：核心铜 " + coreCopper
                            + " 须 ≥ 预算 " + batchCopper + " + 30";
                }
                return withReserve(available, batchCopper, CORE_RESERVE, tierName(tier), false);
            default:
                return withReserve(available, batchCopper, CORE_RESERVE, tierName(tier), false);
        }
    }

    /** 铜在涨时放宽到 3/4 预算（向上取整）。 */
    public static int relaxedBudget(int batchCopper, boolean copperRising) {
        if (!copperRising) {
            return batchCopper;
        }
        return (int) Math.ceil(batchCopper * 3.0 / 4.0);
    }

    private static String affordable(int available, int cost, String who) {
        if (available < cost) {
            return who + " 铜不足：需 " + cost + "，可用 " + available;
        }
        return null;
    }

    private static String withReserve(int available, int cost, int reserve, String who,
                                      boolean relaxed) {
        if (available - cost < reserve) {
            return who + " 铜预留不足：需 " + cost + (relaxed ? "（3/4 放宽）" : "")
                    + " + 底线 " + reserve + "，可用 " + available;
        }
        return null;
    }

    private static String tierName(Tier tier) {
        return switch (tier) {
            case MINING -> "基础采矿";
            case CORE_CHAIN -> "基础加工/电力";
            case DEFENSE -> "防御维修";
            case FACTORY -> "单位工厂";
            case ADVANCED -> "高级加工";
            case ADVANCED_MINING -> "高级挖矿";
        };
    }
}
