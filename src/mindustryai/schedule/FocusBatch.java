package mindustryai.schedule;

/**
 * 工单 05：焦点批次状态机（纯 Java，无游戏依赖）。
 *
 * 替代"`team.data().plans` 非空即整轮 return"的全局硬闸：
 * 每队一个焦点批次（归属组件 + 提交时规模）；剩余计划数降到
 * {@link #FOCUS_MAX_PLANS}（≤6）或完成度 ≥{@link #FOCUS_DONE_RATIO}（70%）前，
 * 其他组件不另开新批次；焦点组件自身可随时补齐自己批次内的断点；
 * 队列仅剩零散收尾（≤放行阈值）时，高优先级紧急组件允许插队开新批次。
 */
public final class FocusBatch {

    /** 焦点批次放行阈值：剩余计划数 ≤6。 */
    public static final int FOCUS_MAX_PLANS = 6;
    /** 焦点批次放行阈值：完成度 ≥70%。 */
    public static final double FOCUS_DONE_RATIO = 0.70;

    /** 当前焦点归属组件（null = 无焦点批次）。 */
    private ComponentPriority.Kind owner;
    /** 提交批次时的计划总数。 */
    private int submittedTotal;
    /** 当前剩余计划数。 */
    private int remaining;

    public FocusBatch() {
        reset();
    }

    public void reset() {
        owner = null;
        submittedTotal = 0;
        remaining = 0;
    }

    /** 是否有焦点批次在施工。 */
    public boolean active() {
        return owner != null;
    }

    public ComponentPriority.Kind owner() {
        return owner;
    }

    public int remaining() {
        return remaining;
    }

    public int submittedTotal() {
        return submittedTotal;
    }

    /** 完成度 = 1 - 剩余/提交总量（提交总量为 0 时视为已完成）。 */
    public double doneRatio() {
        if (submittedTotal <= 0) {
            return 1.0;
        }
        return 1.0 - (double) remaining / submittedTotal;
    }

    /**
     * 组件尝试开新批次时的放行裁决。
     *
     * @param kind     想开批次的组件
     * @param isUrgent 是否高优先级紧急组件（抢修电力、核心防御）
     * @return true = 允许开新批次；false = 焦点批次未到放行阈值，本组件应返回 BUSY/IDLE
     */
    public boolean canOpenNewBatch(ComponentPriority.Kind kind, boolean isUrgent) {
        if (!active()) {
            return true;
        }
        boolean released = remaining <= FOCUS_MAX_PLANS || doneRatio() >= FOCUS_DONE_RATIO;
        if (released) {
            return true;
        }
        // 未放行时：只有紧急组件允许插队开新批次（对 spec "插队" 的操作化解释——
        // 抢修电力/核心防御不能等焦点批次消化完）。
        return isUrgent;
    }

    /**
     * 焦点组件自身是否可以继续喂自己的计划（不受放行阈值限制，也不开"新"批次）。
     */
    public boolean ownerMayContinue(ComponentPriority.Kind kind) {
        return active() && owner == kind;
    }

    /**
     * 组件排上新批次：登记焦点（若当前无焦点）、焦点组件追加并入、放行后的非焦点组件转移焦点。
     * 调用方必须先通过 {@link #canOpenNewBatch}（或自己是焦点组件）再调这里；状态机不重复校验。
     */
    public void onBatchQueued(ComponentPriority.Kind kind, int batchPlans) {
        if (batchPlans <= 0) {
            return;
        }
        if (active() && owner == kind) {
            // 焦点组件追加自己的批次：规模并入（不得覆盖，否则护栏被静默解除）。
            submittedTotal += batchPlans;
            remaining += batchPlans;
            return;
        }
        // 无焦点登记，或放行后的非焦点组件开新批次：焦点转移。
        owner = kind;
        submittedTotal = batchPlans;
        remaining = batchPlans;
    }

    /**
     * 每次采样同步剩余计划数（真实值来自 TeamData.plans 过滤后归属组件的条目）。
     *
     * 不变量（调用方契约，状态机内做防御）：
     * - remaining 只允许单调下降（计划只会建成/被清理，不会凭空增加）；
     * - newRemaining 超过 submittedTotal 视为调用方 bug，clamp 到 submittedTotal；
     * - 归零即批次完成，焦点复位。
     */
    public void onProgress(ComponentPriority.Kind kind, int newRemaining) {
        if (!active() || owner != kind) {
            return;
        }
        int clamped = Math.max(0, Math.min(newRemaining, submittedTotal));
        if (clamped > remaining) {
            // remaining 只会下降（计划建成/清理）；上涨只发生在 onBatchQueued 追加时
            // （那里已直接抬到新基准）。onProgress 的凭空上涨视为调用方口径抖动，保持原值。
            return;
        }
        remaining = clamped;
        if (remaining == 0) {
            reset();
        }
    }

    /** 焦点批次被清空/计划被外部清掉（Actuator.clear 等）。 */
    public void onCleared() {
        reset();
    }
}
