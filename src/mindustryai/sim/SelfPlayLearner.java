package mindustryai.sim;

import mindustryai.nn.ActionSpace;
import mindustryai.nn.BehaviorCloner;
import mindustryai.nn.DecisionSample;
import mindustryai.nn.EvolutionTrainer;
import mindustryai.nn.MultiHeadNetwork;
import mindustryai.nn.NnPolicy;
import mindustryai.nn.NnWorldView;
import mindustryai.nn.PolicyGate;
import mindustryai.nn.RuleTeacher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 神经网络自学习闭环（0.6.12）：
 *
 * 1. 规则教师合成数据做行为克隆（均衡覆盖 9 个建造动作）；
 * 2. 用当前策略在离线对战模拟器上跑 DAgger，把访问状态按规则教师打标签后重训，
 *    纠正合成分布和对局分布的偏差；
 * 3. 小种群进化/自博弈：对手池含旧规则基线和旧网络快照，适应度来自真实对战模拟
 *    的 NnArenaEvaluator；保留精英、交叉、高斯变异；
 * 4. 用同一批评估地图比较进化前后对旧规则基线的胜率，保留更好的一份并写入二进制权重。
 *
 * 全程离线、纯 Java，不依赖游戏主循环；游戏内加载保存的权重后只做推理。
 */
public final class SelfPlayLearner {

    public record Config(int syntheticSamples, int bcEpochs, int daggerRounds, int daggerMaps,
                         int evolutionPopulation, int evolutionGenerations, int mapsPerEval,
                         int evalMatches, long seed) {
        public Config {
            syntheticSamples = Math.max(64, syntheticSamples);
            bcEpochs = Math.max(1, bcEpochs);
            daggerRounds = Math.max(0, daggerRounds);
            daggerMaps = Math.max(1, daggerMaps);
            evolutionPopulation = Math.max(2, evolutionPopulation);
            evolutionGenerations = Math.max(1, evolutionGenerations);
            mapsPerEval = Math.max(1, mapsPerEval);
            evalMatches = Math.max(1, evalMatches);
        }

        public static Config defaults() {
            return new Config(800, 80, 2, 4, 10, 6, 2, 30, NnPolicy.DEFAULT_SEED);
        }

        public static Config fast() {
            return new Config(400, 40, 1, 2, 4, 2, 1, 10, NnPolicy.DEFAULT_SEED);
        }
    }

    public record Report(float beforeWinRate, float afterWinRate, float bestSelfPlayFitness,
                         int datasetSize, int evolutionGenerations, List<EvolutionTrainer.Opponent> pool,
                         Path savedPath, long millis) {
    }

    private SelfPlayLearner() {
    }

    /** 跑完整自学习闭环；{@code savePath} 可为 null（不落盘）。 */
    public static Report learn(Path savePath, Config config) throws IOException {
        Config cfg = config == null ? Config.defaults() : config;
        long startMillis = System.currentTimeMillis();
        PolicyGate.Config gateConfig = new PolicyGate.Config();

        MultiHeadNetwork network = new MultiHeadNetwork(NnWorldView.FEATURES,
                NnPolicy.HIDDEN1, NnPolicy.HIDDEN2, ActionSpace.HEAD_SIZES, cfg.seed());
        List<DecisionSample> dataset = new ArrayList<>(RuleTeacher.dataset(cfg.syntheticSamples(), cfg.seed()));
        BehaviorCloner.fit(network, dataset, cfg.bcEpochs(), 0.008f, cfg.seed());

        for (int round = 0; round < cfg.daggerRounds(); round++) {
            for (int map = 0; map < cfg.daggerMaps(); map++) {
                long trainSeed = 9001L + round * 100L + map * 17L;
                for (NnWorldView view : NnBattleArena.collectStates(trainSeed, network, gateConfig)) {
                    dataset.add(DecisionSample.of(view, RuleTeacher.ruleActions(view),
                            dataset.size() * 0.5f));
                }
            }
            BehaviorCloner.fit(network, dataset, 25, 0.006f, cfg.seed() + round + 1);
        }

        float before = evaluateVsBaseline(network, cfg.evalMatches(), cfg.seed() + 50000L, gateConfig);

        EvolutionTrainer.Config evolution = new EvolutionTrainer.Config();
        evolution.population = cfg.evolutionPopulation();
        evolution.generations = cfg.evolutionGenerations();
        evolution.elites = 2;
        evolution.mutationRate = 0.15f;
        evolution.mutationSigma = 0.05f;
        evolution.crossoverRate = 0.25f;
        evolution.maxPool = 8;
        evolution.seed = cfg.seed();
        NnArenaEvaluator arena = new NnArenaEvaluator(cfg.mapsPerEval(), gateConfig);
        EvolutionTrainer.Result result = EvolutionTrainer.train(network.copy(), arena,
                List.of(EvolutionTrainer.Opponent.rule()), evolution);

        MultiHeadNetwork evolved = result.best();
        float afterEvolved = evaluateVsBaseline(evolved, cfg.evalMatches(), cfg.seed() + 50000L, gateConfig);
        MultiHeadNetwork best = evolved;
        float after = afterEvolved;
        if (before > afterEvolved) {
            best = network;
            after = before;
        }

        if (savePath != null) {
            Path parent = savePath.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            best.save(savePath);
        }
        long millis = System.currentTimeMillis() - startMillis;
        return new Report(before, after, result.bestFitness(), dataset.size(),
                cfg.evolutionGenerations(), result.pool(), savePath, millis);
    }

    /** 对旧规则基线平均得分（胜 1 / 平 0.5 / 负 0）。 */
    public static float evaluateVsBaseline(MultiHeadNetwork network, int matches, long seedBase,
                                           PolicyGate.Config gateConfig) {
        if (network == null || matches <= 0) {
            return 0f;
        }
        PolicyGate.Config config = gateConfig == null ? new PolicyGate.Config() : gateConfig;
        float total = 0f;
        for (int i = 0; i < matches; i++) {
            total += NnBattleArena.playMatch(seedBase + i + 1L, network, null, config).score();
        }
        return total / matches;
    }
}
