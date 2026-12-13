package mindustryai.brain;

import java.util.Random;

/**
 * 产线布局策略网络：在“直达、交叉器、绕行、路由器枢纽”四种摆法里做选择。
 *
 * 训练标签来自人类摆法的简化规则：
 * - 多台设备能围住一个路由器时，优先一对多（HUB）；
 * - 没有异类线路横穿、且直线真的畅通时，才直接拉直线（DIRECT）；
 * - 障碍不密、过路需求明确时，用交叉器穿过（JUNCTION）；
 * - 障碍密集、直线被挡或交叉代价高时，绕行（DETOUR）。
 *
 * 网络只负责“选策略”，具体路线仍由 LayoutPlanner 计算，因此不会产生混线。
 */
public final class LayoutTactics {

    public enum Strategy {
        DIRECT("直达"),
        JUNCTION("交叉器"),
        DETOUR("绕行"),
        HUB("路由器");

        public final String title;

        Strategy(String title) {
            this.title = title;
        }
    }

    public static final int FEATURES = 6;
    private static final float MIN_CONFIDENCE = 0.55f;

    public record Situation(float distance, int foreignLanes, int consumers,
                            float blockedRatio, boolean hubSpace, boolean directClear) {
    }

    public record Result(Strategy strategy, boolean network, float confidence) {
    }

    private static final int SAMPLES = 640;
    private static final int EPOCHS = 240;
    private static final long SEED = 20261211L;

    private static TinyNetwork network;
    private static float accuracy;

    private LayoutTactics() {
    }

    public static Result decide(Situation situation) {
        // 后台还没训练完时先用规则，避免在主循环里卡一帧。
        if (!ready()) {
            return new Result(rule(situation), false, 0f);
        }

        float[] input = features(situation);
        float[] output = network.predict(input);
        int best = 0;
        for (int i = 1; i < output.length; i++) {
            if (output[i] > output[best]) {
                best = i;
            }
        }

        float confidence = output[best];
        Strategy picked = Strategy.values()[best];

        // 不合法或置信度不足时回退规则，避免网络在边界情况下乱选。
        if (confidence < MIN_CONFIDENCE || !legal(picked, situation)) {
            return new Result(rule(situation), false, confidence);
        }
        return new Result(picked, true, confidence);
    }

    /** 人类摆法的简化规则，同时作为训练标签和对照基线。 */
    public static Strategy rule(Situation situation) {
        if (situation.consumers() >= 2 && situation.hubSpace()) {
            return Strategy.HUB;
        }
        if (situation.foreignLanes() == 0 && situation.directClear()) {
            return Strategy.DIRECT;
        }
        if (situation.blockedRatio() < 0.3f) {
            return Strategy.JUNCTION;
        }
        return Strategy.DETOUR;
    }

    /**
     * 旧规则基线：只看有没有异类线路，不检查直线是否真的畅通。
     * 用来代表“当前实现”，和网络学习到的人类规则做对比。
     */
    public static Strategy baselineRule(Situation situation) {
        if (situation.consumers() >= 2 && situation.hubSpace()) {
            return Strategy.HUB;
        }
        if (situation.foreignLanes() == 0) {
            return Strategy.DIRECT;
        }
        if (situation.blockedRatio() < 0.3f) {
            return Strategy.JUNCTION;
        }
        return Strategy.DETOUR;
    }

    private static boolean legal(Strategy strategy, Situation situation) {
        return switch (strategy) {
            case HUB -> situation.consumers() >= 2 && situation.hubSpace();
            case DIRECT -> situation.foreignLanes() == 0 && situation.directClear();
            default -> true;
        };
    }

    public static float[] features(Situation situation) {
        return new float[]{
                clamp01(situation.distance() / 40f),
                clamp01(situation.foreignLanes() / 3f),
                clamp01(situation.consumers() / 3f),
                clamp01(situation.blockedRatio()),
                situation.hubSpace() ? 1f : 0f,
                situation.directClear() ? 1f : 0f
        };
    }

    /** 合成数据集：特征随机，标签用人类规则生成。 */
    public static Dataset dataset(long seed, int count) {
        Random random = new Random(seed);
        float[][] inputs = new float[count][];
        int[] labels = new int[count];

        for (int i = 0; i < count; i++) {
            Situation situation = new Situation(
                    8f + random.nextInt(33),
                    random.nextInt(4),
                    1 + random.nextInt(3),
                    random.nextFloat(),
                    random.nextFloat() < 0.6f,
                    random.nextFloat() < 0.6f);
            inputs[i] = features(situation);
            labels[i] = rule(situation).ordinal();
        }
        return new Dataset(inputs, labels);
    }

    public record Dataset(float[][] inputs, int[] labels) {
    }

    /** 懒训练：第一次决策时才训练，放在后台线程调用不会卡主循环。 */
    public static synchronized void trainIfNeeded() {
        if (network != null) {
            return;
        }

        Dataset dataset = dataset(SEED, SAMPLES);
        int split = SAMPLES * 4 / 5;

        float[][] trainInputs = new float[split][];
        int[] trainLabels = new int[split];
        System.arraycopy(dataset.inputs(), 0, trainInputs, 0, split);
        System.arraycopy(dataset.labels(), 0, trainLabels, 0, split);

        float[][] holdInputs = new float[SAMPLES - split][];
        int[] holdLabels = new int[SAMPLES - split];
        System.arraycopy(dataset.inputs(), split, holdInputs, 0, SAMPLES - split);
        System.arraycopy(dataset.labels(), split, holdLabels, 0, SAMPLES - split);

        TinyNetwork trained = new TinyNetwork(FEATURES, 14, Strategy.values().length, SEED);
        trained.train(trainInputs, trainLabels, EPOCHS, 0.2f);

        network = trained;
        accuracy = trained.accuracy(holdInputs, holdLabels);
    }

    public static float accuracy() {
        trainIfNeeded();
        return accuracy;
    }

    /** 网络是否已经训练完成；未完成时决策会回退规则。 */
    public static synchronized boolean ready() {
        return network != null;
    }

    private static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }
}
