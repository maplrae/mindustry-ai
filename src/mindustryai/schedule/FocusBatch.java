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
    /**
     * 工单 08：单批规模上限，单位是**建筑数**（不含传送带计划）。
     * 命名里的 PLANS 指"批次"而非队列计划：一条 40 格矿线 = 1 建筑 + 40 传送带计划，
     * 按队列计划数算会把整条线截断；带长由 affordableLine 与回本判断约束（见上）。
     */
    public static final int FOCUS_MAX_BATCH_PLANS = 6;

    /** 当前焦点归属组件（null = 无焦点批次）。 */
    private ComponentPriority.Kind owner;
    /** 提交批次时的计划总数。 */
    private int submittedTotal;
    /** 当前剩余计划数。 */
    private int remaining;
    /**
     * 本批次登记过的计划坐标（packed x/y）。
     *
     * `BlockPlan` 没有"属于哪个组件"的字段，所以焦点批次自己记下它排过的坐标：
     * 每轮数"还在队列里的坐标"就是本批次的真实剩余量（别的组件排的计划不算进来）。
     */
    private final java.util.HashSet<Long> planKeys = new java.util.HashSet<>();

    public FocusBatch() {
        reset();
    }

    public void reset() {
        owner = null;
        submittedTotal = 0;
        remaining = 0;
        planKeys.clear();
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
        planKeys.clear();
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

    /**
     * 工单 08：管线级派发闸门——`team.data().plans` 非空不再整轮挡住所有组件。
     *
     * 规则（spec:106）：
     * - 没有在途计划（pendingPlans ≤ 0）：任何组件都可以开新批次；
     * - 焦点组件自己：可以继续补齐自己批次内的断点（不受放行阈值限制）；
     * - 焦点批次已放行（剩余 ≤6 或完成度 ≥70%）或紧急组件：可以开新批次；
     * - 其余情况：让位（等焦点批次消化到放行阈值）。
     * - 有在途计划却没有登记焦点（旧阶段表/适配器排的计划）：只按零散阈值放行。
     *
     * @param kind         申请组件的类别
     * @param pendingPlans 当前队列里的计划数（TeamData.plans.size）
     * @param urgent       是否高优先级紧急组件
     */
    public boolean mayQueue(ComponentPriority.Kind kind, int pendingPlans, boolean urgent) {
        if (pendingPlans <= 0) {
            return true;
        }
        if (ownerMayContinue(kind)) {
            // 焦点组件自己继续补齐批次内的断点（spec:106「焦点组件自身可继续补齐」）。
            return true;
        }
        if (!active()) {
            return pendingPlans <= FOCUS_MAX_PLANS;
        }
        return canOpenNewBatch(kind, urgent);
    }

    /**
     * 工单 08：组件排上计划后登记/更新焦点批次归属与规模。
     *
     * - 同一个组件继续排：批次规模并入（增量）；
     * - 别的组件（放行后或紧急）排：焦点转移，批次规模 = **本轮新排的数量**
     *   （不是队列总数——把别人的旧计划算进自己的批次会让 remaining 虚高，
     *   永远到不了放行阈值，护栏反而更严）；
     * - 没有归属的组件（{@code kind == null}，如旧阶段适配器）：清空焦点，
     *   让 {@link #mayQueue} 按"有在途计划但无焦点"处理。
     */
    public void noteQueued(ComponentPriority.Kind kind, int beforePlans, int afterPlans) {
        if (kind == null) {
            reset();
            return;
        }
        int delta = Math.max(0, afterPlans - beforePlans);
        if (delta <= 0) {
            return;
        }
        // 同一组件继续排 → 并入增量（onBatchQueued 内部按 owner 判断）；
        // 别的组件排 → 焦点转移，规模同样是本轮新排的数量。
        onBatchQueued(kind, delta);
    }

    /**
     * 每轮采样：同步焦点批次的剩余量。
     *
     * @param ownerPending 焦点组件**自己**还没建完的计划数（不是整个队列长度——
     *        别人的计划算进来会让 remaining 虚高，永远到不了放行阈值）。
     *        没有焦点批次时为空操作。
     */
    public void syncPending(int ownerPending) {
        if (active()) {
            onProgress(owner, ownerPending);
        }
    }

    /**
     * 工单 08：登记本批次排出的计划坐标（打包成 long）。
     *
     * 焦点批次要知道自己还有多少计划没建完。`BlockPlan` 没有归属字段，
     * 所以由排计划的组件把坐标报上来；每轮数"队列里还在的坐标"当剩余量
     * （别的组件排的计划不算进来——否则 remaining 虚高，永远到不了放行阈值）。
     */
    public void notePlan(long packed) {
        if (!active()) {
            return;
        }
        planKeys.add(packed);
    }

    /** 本批次登记过的计划里，还有多少在队列中（= 焦点组件自己的剩余量）。 */
    public int countPending(java.util.function.LongPredicate stillQueued) {
        if (!active()) {
            return 0;
        }
        int pending = 0;
        for (long key : planKeys) {
            if (stillQueued.test(key)) {
                pending++;
            }
        }
        return pending;
    }

    /**
     * 工单 08：单批规模上限（spec:106「新批次提交前限制单批规模」）。
     *
     * 单位是**建筑数**（钻机/压机/发电机等，不含传送带）：一条 40 格矿线 =
     * 1 台钻机 + 40 个传送带计划，按计划数算会把整条线截断（矿线断一半 = 钻机变孤岛）。
     * 焦点组件自己的批次可以继续追加（补齐断点），但**新开**批次时建筑数不得超过本上限；
     * 紧急组件不受限（抢修优先）。
     *
     * 注意本上限约束的是"一次开几个建筑"，不是"一条带子多长"——带长由
     * affordableLine（整条线一次买得起）与回本判断约束。
     *
     * @param kind       申请组件
     * @param batchBuilds 本次要排的建筑数
     * @param urgent     是否紧急组件
     * @return true = 规模允许；false = 超过上限（调用方应整批回滚）
     */
    public boolean batchSizeAllowed(ComponentPriority.Kind kind, int batchBuilds, boolean urgent) {
        if (urgent) {
            return true;
        }
        if (ownerMayContinue(kind)) {
            // 焦点组件继续补齐自己批次内的断点：不受单批上限限制。
            return true;
        }
        return batchBuilds <= FOCUS_MAX_BATCH_PLANS;
    }
}
