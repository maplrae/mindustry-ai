import mindustryai.nn.EvolutionTrainer;
import mindustryai.nn.NnPolicy;
import mindustryai.sim.SelfPlayLearner;

import java.nio.file.Path;

/** 0.6.12 神经网络自学习入口：BC → DAgger → 小种群自博弈 → 保存权重。 */
public final class NnSelfPlay {

    private NnSelfPlay() {
    }

    public static void main(String[] args) throws Exception {
        String outArg = args.length > 0 ? args[0] : "reports/nn-v2.bin";
        String mode = args.length > 1 ? args[1] : "train";
        SelfPlayLearner.Config config = mode.equalsIgnoreCase("fast")
                ? SelfPlayLearner.Config.fast() : SelfPlayLearner.Config.defaults();
        Path out = Path.of(outArg);
        boolean resume = mode.equalsIgnoreCase("resume");
        Path input = resume && args.length > 2 ? Path.of(args[2]) : out;

        System.out.println(resume
                ? "== NN v2 继续训练：加载已有权重 → 新地图 DAgger → 小种群自博弈 =="
                : "== NN v2 自学习：行为克隆 → DAgger → 小种群自博弈 ==");
        if (resume) {
            System.out.println("加载权重：" + input.toAbsolutePath());
        }
        System.out.printf("配置：合成 %d 样本 × %d 轮，DAgger %d 轮 × %d 图，进化种群 %d × %d 代（每次 %d 图），评估 %d 局%n",
                config.syntheticSamples(), config.bcEpochs(), config.daggerRounds(),
                config.daggerMaps(), config.evolutionPopulation(), config.evolutionGenerations(),
                config.mapsPerEval(), config.evalMatches());

        SelfPlayLearner.Report report = resume
                ? SelfPlayLearner.continueFrom(input, out, config)
                : SelfPlayLearner.learn(out, config);
        System.out.printf("数据集 %d 条；进化 %d 代，自博弈适应度 %.1f%%%n",
                report.datasetSize(), report.evolutionGenerations(),
                report.bestSelfPlayFitness() * 100f);
        if (resume) {
            System.out.printf("对旧规则基线胜率：继续训练前 %.1f%% -> DAgger 后 %.1f%% -> 自博弈后 %.1f%%（耗时 %d ms）%n",
                    report.beforeDaggerWinRate() * 100f, report.beforeWinRate() * 100f,
                    report.afterWinRate() * 100f, report.millis());
        } else {
            System.out.printf("对旧规则基线胜率：仅行为克隆 %.1f%% -> DAgger 后 %.1f%% -> 自博弈后 %.1f%%（耗时 %d ms）%n",
                    report.beforeDaggerWinRate() * 100f, report.beforeWinRate() * 100f,
                    report.afterWinRate() * 100f, report.millis());
        }
        StringBuilder pool = new StringBuilder();
        for (EvolutionTrainer.Opponent opponent : report.pool()) {
            if (pool.length() > 0) {
                pool.append(", ");
            }
            pool.append(opponent.name());
        }
        System.out.println("对手池：" + pool);
        System.out.println("权重：" + report.savedPath().toAbsolutePath()
                + "（游戏内路径：mindustry-ai/nn-v2.bin，加载后只推理）");

        // 继续训练/自学习至少不能比训练前更差；提升幅度取决于种群规模与代数。
        boolean pass = report.afterWinRate() >= report.beforeWinRate() - 1e-4f
                && report.savedPath() != null && java.nio.file.Files.isRegularFile(report.savedPath());
        if (!pass) {
            System.out.println("结论：FAIL（自学习未保留更优权重或权重未落盘）");
            System.exit(1);
        }
        // 顺带验证保存的权重能在运行时策略里读回。
        NnPolicy.reset();
        boolean loaded = NnPolicy.loadShared(report.savedPath());
        System.out.println("权重回读：" + (loaded && NnPolicy.ready() ? "OK" : "失败"));
        System.out.println("结论：" + (loaded && NnPolicy.ready() ? "PASS" : "FAIL"));
        if (!loaded || !NnPolicy.ready()) {
            System.exit(1);
        }
    }
}
