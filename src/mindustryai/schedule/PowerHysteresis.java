package mindustryai.schedule;

/**
 * 工单 05：电网负载滞回状态机（纯 Java，无游戏依赖）。
 *
 * 规则（spec §电网负载滞回保护）：
 * - 电网平均供电率连续 <85% → 触发低电保护（暂停单位工厂/高级加工/非紧急耗电建筑新建，
 *   电力组件在同级组升首位优先扩发电）；
 * - 平均供电率恢复并稳定 ≥95% 保持 30 游戏秒（1800 tick）后解除；
 * - 中途回落（<95% 但 ≥85%）重新计保持时长；跌破 85% 重新进入低电状态。
 */
public final class PowerHysteresis {

    /** 低电触发阈值：平均供电率连续 <85%。 */
    public static final double LOW_THRESHOLD = 0.85;
    /** 解除阈值：平均供电率 ≥95%。 */
    public static final double HIGH_THRESHOLD = 0.95;
    /** 解除保持时长：30 游戏秒（tick）。 */
    public static final double HOLD_TICKS = 30 * 60.0;

    private boolean lowPower;
    /** ≥95% 已连续保持的 tick 数（低电状态下累计；非低电状态无意义）。 */
    private double holdTicks;
    /** 本次触发前最后一次喂入的供电率（日志/测试观察用）。 */
    private double lastRatio = Double.NaN;

    public PowerHysteresis() {
    }

    public void reset() {
        lowPower = false;
        holdTicks = 0;
        lastRatio = Double.NaN;
    }

    /** 当前是否处于低电保护。 */
    public boolean lowPower() {
        return lowPower;
    }

    /** ≥95% 已保持的 tick 数（解除进度）。 */
    public double holdTicks() {
        return holdTicks;
    }

    public double lastRatio() {
        return lastRatio;
    }

    /**
     * 每次采样喂入电网平均供电率。
     *
     * @param ratio 平均供电率 [0,1]（产出/需求）
     * @param dt    距上次喂入的 tick 数（>0）
     */
    public void feed(double ratio, double dt) {
        lastRatio = ratio;
        if (!lowPower) {
            if (ratio < LOW_THRESHOLD) {
                lowPower = true;
                holdTicks = 0;
            }
            return;
        }
        // 低电状态中
        if (ratio < LOW_THRESHOLD) {
            holdTicks = 0;
            return;
        }
        if (ratio >= HIGH_THRESHOLD) {
            holdTicks += dt;
            if (holdTicks >= HOLD_TICKS) {
                lowPower = false;
                holdTicks = 0;
            }
            return;
        }
        // 回到 85%~95% 之间：未达解除条件，重新计保持时长。
        holdTicks = 0;
    }
}
