package mindustryai.nn;

import java.util.ArrayList;
import java.util.List;

/**
 * DAgger 训练模块（0.6.12）：用当前策略跑 rollout，把访问到的状态交给规则教师打标签，
 * 合并进数据集后重训，减少“只学规则常用状态、遇到策略自己跑偏的状态不会处理”的问题。
 *
 * Rollout 通过 {@link Rollout} 接口注入，离线测试用合成状态，以后接真实战局模拟时
 * 只需要实现同一个接口，训练循环本身不改。
 */
public final class DaggerTrainer {

    /** 采样一轮策略访问状态；不依赖游戏类型，方便测试和以后接离线模拟器。 */
    public interface Rollout {
        List<NnWorldView> collect(MultiHeadNetwork policy, long seed);
    }

    public record Config(int rounds, int epochsPerRound, float learningRate,
                         int maxDataset, long seed) {
        public Config {
            rounds = Math.max(1, rounds);
            epochsPerRound = Math.max(1, epochsPerRound);
            learningRate = learningRate <= 0f ? 0.05f : learningRate;
            maxDataset = Math.max(1, maxDataset);
        }

        public static Config defaults() {
            return new Config(3, 40, 0.06f, 2000, 20261220L);
        }
    }

    public record Report(int rounds, int addedSamples, int datasetSize, float[] accuracy) {
    }

    /**
     * 默认合成 rollout：按固定种子生成随机世界，再用当前策略在上一状态上的动作
     * 稍微扰动下一个状态（让访问分布确实受策略影响），足以离线验证 DAgger 闭环。
     */
    public static final class SyntheticRollout implements Rollout {
        private final int statesPerRound;

        public SyntheticRollout(int statesPerRound) {
            this.statesPerRound = Math.max(1, statesPerRound);
        }

        @Override
        public List<NnWorldView> collect(MultiHeadNetwork policy, long seed) {
            java.util.Random random = new java.util.Random(seed);
            List<NnWorldView> states = new ArrayList<>(statesPerRound);
            float[] previous = null;
            for (int i = 0; i < statesPerRound; i++) {
                NnWorldView view = RuleTeacher.randomWorld(random);
                if (previous != null && policy != null) {
                    // 用策略上一帧的动作影响下一帧特征：进攻拉高威胁/兵力，采矿拉低库存。
                    int[] actions = policy.predictActions(previous);
                    float[] values = view.values();
                    if (actions.length > ActionSpace.ARMY
                            && actions[ActionSpace.ARMY] == ActionSpace.ArmyAction.ATTACK.ordinal()) {
                        values[NnWorldView.THREAT] = NnWorldView.clamp01(
                                values[NnWorldView.THREAT] * 0.7f + 0.1f);
                    }
                    if (actions.length > ActionSpace.BUILD
                            && actions[ActionSpace.BUILD] == ActionSpace.BuildAction.MINE_COPPER.ordinal()) {
                        values[NnWorldView.COPPER] = NnWorldView.clamp01(
                                values[NnWorldView.COPPER] * 0.8f);
                    }
                    view = NnWorldView.of(values);
                }
                states.add(view);
                previous = view.values();
            }
            return states;
        }
    }

    private DaggerTrainer() {
    }

    public static Report train(MultiHeadNetwork network, List<DecisionSample> initial,
                               Rollout rollout, Config config) {
        if (network == null || rollout == null) {
            throw new IllegalArgumentException("网络和 rollout 不能为空");
        }
        Config cfg = config == null ? Config.defaults() : config;
        List<DecisionSample> dataset = new ArrayList<>();
        if (initial != null) {
            dataset.addAll(initial);
        }

        int added = 0;
        for (int round = 0; round < cfg.rounds(); round++) {
            long roundSeed = cfg.seed() + round * 0x9E3779B9L;
            List<NnWorldView> states = rollout.collect(network, roundSeed);
            if (states != null) {
                for (NnWorldView state : states) {
                    if (state == null || dataset.size() >= cfg.maxDataset()) {
                        continue;
                    }
                    dataset.add(DecisionSample.of(state, RuleTeacher.ruleActions(state),
                            round + dataset.size() * 0.5f));
                    added++;
                }
            }
            BehaviorCloner.fit(network, dataset, cfg.epochsPerRound(), cfg.learningRate(),
                    cfg.seed() + round * 131L);
        }
        return new Report(cfg.rounds(), added, dataset.size(), network.accuracies(dataset));
    }
}
