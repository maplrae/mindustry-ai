package mindustryai.nn;

/**
 * 网络门控（0.6.12）：置信度不足、选中非法动作、局势剧变时回退到规则。
 *
 * 纯 Java，不依赖游戏类型；游戏内运行时只调用 {@link #decide}，
 * 离线测试可以构造任意概率/特征验证所有回退分支和统计计数。
 */
public final class PolicyGate {

    private PolicyGate() {
    }

    /** 门控配置；默认偏保守，宁可回退规则也不要让网络乱选。 */
    public static final class Config {
        /** 所有头里最低的 top 概率低于这个值就回退规则。 */
        public float minConfidence = 0.55f;
        /** 相邻两次决策之间某个特征的最大跳变超过这个值就判定“局势剧变”。 */
        public float maxFeatureJump = 0.45f;
        public boolean detectSuddenChange = true;
    }

    /** 每个决策器/队伍一份的状态与统计。 */
    public static final class State {
        private float[] lastFeatures;
        private boolean hasLast;
        private NnDecision.Reason lastReason = NnDecision.Reason.NO_NETWORK;
        private int nnCount;
        private int ruleCount;
        private int illegalCount;
        private int lowConfidenceCount;
        private int suddenChangeCount;

        public void reset() {
            lastFeatures = null;
            hasLast = false;
            lastReason = NnDecision.Reason.NO_NETWORK;
            nnCount = 0;
            ruleCount = 0;
            illegalCount = 0;
            lowConfidenceCount = 0;
            suddenChangeCount = 0;
        }

        public int nnCount() {
            return nnCount;
        }

        public int ruleCount() {
            return ruleCount;
        }

        public int totalCount() {
            return nnCount + ruleCount;
        }

        public int illegalCount() {
            return illegalCount;
        }

        public int lowConfidenceCount() {
            return lowConfidenceCount;
        }

        public int suddenChangeCount() {
            return suddenChangeCount;
        }

        public NnDecision.Reason lastReason() {
            return lastReason;
        }

        public float[] lastFeatures() {
            return lastFeatures == null ? null : lastFeatures.clone();
        }

        /** 网络占比 0~1；没有决策时返回 0。 */
        public float nnRate() {
            int total = totalCount();
            return total == 0 ? 0f : nnCount / (float) total;
        }

        /** 回退率 0~1；没有决策时返回 1。 */
        public float fallbackRate() {
            int total = totalCount();
            return total == 0 ? 1f : ruleCount / (float) total;
        }

        private void accept(float[] features) {
            lastFeatures = features == null ? null : features.clone();
            hasLast = lastFeatures != null;
        }
    }

    /**
     * 执行门控决策。
     *
     * @param net         共享主干多头网络；为 null 时直接回退规则
     * @param features    当前世界特征（长度应与网络输入一致）
     * @param mask        每个头的合法动作掩码
     * @param ruleActions 规则兜底动作
     * @param state       统计与上一帧特征
     * @param config      门控阈值
     */
    public static NnDecision decide(MultiHeadNetwork net, float[] features, ActionSpace.Mask mask,
                                    int[] ruleActions, State state, Config config) {
        if (state == null) {
            state = new State();
        }
        if (config == null) {
            config = new Config();
        }
        ActionSpace.Mask actionMask = mask == null ? ActionSpace.Mask.all() : mask;
        int[] rule = sanitizeRule(ruleActions, actionMask);

        if (net == null || features == null || features.length != net.inputs()) {
            state.ruleCount++;
            state.lastReason = NnDecision.Reason.NO_NETWORK;
            state.accept(features);
            return new NnDecision(rule, 1f, false, NnDecision.Reason.NO_NETWORK);
        }

        if (config.detectSuddenChange && state.hasLast && state.lastFeatures != null
                && state.lastFeatures.length == features.length) {
            float maxJump = 0f;
            for (int i = 0; i < features.length; i++) {
                maxJump = Math.max(maxJump, Math.abs(features[i] - state.lastFeatures[i]));
            }
            if (maxJump > config.maxFeatureJump) {
                state.ruleCount++;
                state.suddenChangeCount++;
                state.lastReason = NnDecision.Reason.SUDDEN_CHANGE;
                state.accept(features);
                return new NnDecision(rule, 1f - maxJump, false, NnDecision.Reason.SUDDEN_CHANGE);
            }
        }

        float[][] probs = net.predict(features);
        int[] picked = new int[ActionSpace.HEADS];
        float minTop = 1f;
        boolean illegal = false;

        for (int head = 0; head < ActionSpace.HEADS; head++) {
            float[] headProbs = head < probs.length ? probs[head] : new float[0];
            int rawBest = MultiHeadNetwork.argmax(headProbs);
            float top = rawBest >= 0 && rawBest < headProbs.length ? headProbs[rawBest] : 0f;
            minTop = Math.min(minTop, top);

            if (!actionMask.hasAllowed(head) || !actionMask.isAllowed(head, rawBest)) {
                illegal = true;
            }
            // 即使最终回退规则，也把每个头的头部结果记下来便于调试。
            picked[head] = rawBest;
        }

        if (illegal) {
            state.ruleCount++;
            state.illegalCount++;
            state.lastReason = NnDecision.Reason.ILLEGAL_ACTION;
            state.accept(features);
            return new NnDecision(rule, minTop, false, NnDecision.Reason.ILLEGAL_ACTION);
        }
        if (minTop < config.minConfidence) {
            state.ruleCount++;
            state.lowConfidenceCount++;
            state.lastReason = NnDecision.Reason.LOW_CONFIDENCE;
            state.accept(features);
            return new NnDecision(rule, minTop, false, NnDecision.Reason.LOW_CONFIDENCE);
        }

        state.nnCount++;
        state.lastReason = NnDecision.Reason.OK;
        state.accept(features);
        return new NnDecision(picked, minTop, true, NnDecision.Reason.OK);
    }

    public static NnDecision decide(MultiHeadNetwork net, NnWorldView view, ActionSpace.Mask mask,
                                    int[] ruleActions, State state, Config config) {
        return decide(net, view == null ? null : view.values(), mask, ruleActions, state, config);
    }

    /** 把规则动作约束在掩码内：规则动作非法时退到该头第一个合法动作。 */
    public static int[] sanitizeRule(int[] ruleActions, ActionSpace.Mask mask) {
        ActionSpace.Mask actionMask = mask == null ? ActionSpace.Mask.all() : mask;
        int[] out = new int[ActionSpace.HEADS];
        for (int head = 0; head < ActionSpace.HEADS; head++) {
            int candidate = ruleActions != null && head < ruleActions.length ? ruleActions[head] : 0;
            if (actionMask.isAllowed(head, candidate)) {
                out[head] = candidate;
            } else if (actionMask.hasAllowed(head)) {
                out[head] = actionMask.firstAllowed(head);
            } else {
                out[head] = 0;
            }
        }
        return out;
    }

    /** 特征向量的最大单维跳变（用于判断局势剧变）。 */
    public static float maxJump(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length) {
            return 0f;
        }
        float max = 0f;
        for (int i = 0; i < a.length; i++) {
            max = Math.max(max, Math.abs(a[i] - b[i]));
        }
        return max;
    }

    public static float meanAbs(float[] values) {
        if (values == null || values.length == 0) {
            return 0f;
        }
        float sum = 0f;
        for (float value : values) {
            sum += Math.abs(value);
        }
        return sum / values.length;
    }
}
