import mindustryai.nn.ActionSpace;
import mindustryai.nn.HumanBuildDataset;
import mindustryai.nn.NnPolicy;
import mindustryai.nn.NnWorldView;
import mindustryai.sim.HumanBuildLearner;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 0.6.12 人类建造逻辑学习入口：
 * 读取 mindustry-recorder 的 JSONL 录制 + 同局 .msav 地形矿脉，
 * 从现有 NN v2 权重小学习率微调 build 头，报告留一演示准确率与对战回归。
 *
 * 参数：<录制目录> <存档目录|-> <输入权重|-> <输出权重> [epochs lr repeat synthetic holdAnchor dagger evalMatches seed]
 */
public final class NnHumanTrain {

    private NnHumanTrain() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 4) {
            System.out.println("用法：NnHumanTrain <录制目录> <存档目录|-> <输入权重|-> <输出权重> [epochs lr repeat synthetic holdAnchor dagger evalMatches seed]");
            System.exit(2);
        }
        Path recordings = Path.of(args[0]);
        Path saves = args[1].equals("-") ? null : Path.of(args[1]);
        Path input = args[2].equals("-") ? null : Path.of(args[2]);
        Path output = Path.of(args[3]);

        HumanBuildLearner.Config defaults = HumanBuildLearner.Config.defaults();
        int epochs = args.length > 4 ? Integer.parseInt(args[4]) : defaults.epochs();
        float lr = args.length > 5 ? Float.parseFloat(args[5]) : defaults.learningRate();
        int repeat = args.length > 6 ? Integer.parseInt(args[6]) : defaults.humanRepeat();
        int synthetic = args.length > 7 ? Integer.parseInt(args[7]) : defaults.syntheticSamples();
        int holdAnchor = args.length > 8 ? Integer.parseInt(args[8]) : defaults.holdAnchorSamples();
        int dagger = args.length > 9 ? Integer.parseInt(args[9]) : defaults.daggerMaps();
        int evalMatches = args.length > 10 ? Integer.parseInt(args[10]) : defaults.evalMatches();
        long seed = args.length > 11 ? Long.parseLong(args[11]) : defaults.seed();
        HumanBuildLearner.Config config = new HumanBuildLearner.Config(
                epochs, lr, synthetic, holdAnchor, repeat, dagger, evalMatches, seed);

        System.out.println("== NN v2 人类建造逻辑学习（mindustry-recorder 录制 → 行为微调）==");
        System.out.println("录制目录：" + recordings.toAbsolutePath());
        System.out.println("存档地形：" + (saves == null ? "未提供（钻机矿种按库存兜底）" : saves.toAbsolutePath()));
        System.out.println("输入权重：" + (input == null ? "无（从规则教师行为克隆新建）"
                : input.toAbsolutePath() + (Files.isRegularFile(input) ? "" : "（不存在，改为新建）")));
        System.out.printf("配置：%d 轮 × lr %.4f，人类样本重复 ×%d，HOLD 锚点 %d，规则合成 %d，DAgger %d 图，评估 %d 局%n",
                config.epochs(), config.learningRate(), config.humanRepeat(), config.holdAnchorSamples(),
                config.syntheticSamples(), config.daggerMaps(), config.evalMatches());

        HumanBuildLearner.Report report = HumanBuildLearner.run(recordings, saves, input, output, config);
        HumanBuildDataset.Stats stats = report.stats();
        System.out.printf("解析录制 %d 份（快照 %d 条，己方放置 %d 次，坏行 %d）；可用地形 %d 个%n",
                stats.recordings(), stats.snapshots(), stats.ownPlaces(), stats.badLines(), report.terrainCount());
        StringBuilder counts = new StringBuilder();
        ActionSpace.BuildAction[] actions = ActionSpace.BuildAction.values();
        for (int i = 0; i < actions.length; i++) {
            if (counts.length() > 0) {
                counts.append(" / ");
            }
            counts.append(actions[i].name()).append(' ').append(stats.actionCounts()[i]);
        }
        System.out.printf("人类建造样本 %d 条：%s%n", report.humanSamples(), counts);
        System.out.printf("未映射钻机（钛/钍或未知矿）%d 次；跳过物流/电网/防御等放置 %d 次%n",
                stats.unmappedDrill(), stats.skipped());

        System.out.println("按演示（录制文件）留一评估 build 头准确率：");
        for (HumanBuildLearner.DemoResult demo : report.demos()) {
            System.out.printf("  - %-46s %3d 条：基线 %5.1f%% → 留一 %5.1f%%%n",
                    demo.source(), demo.samples(), demo.baseAccuracy() * 100f, demo.lodoAccuracy() * 100f);
        }
        System.out.printf("基线模型人类建造准确率：%.1f%%（留一演示 %.1f%%）%n",
                report.baseHumanAccuracy() * 100f, report.baseLodoAccuracy() * 100f);
        System.out.printf("微调后：训练集 %.1f%%，留一演示 %.1f%%%n",
                report.tunedHumanAccuracy() * 100f, report.tunedLodoAccuracy() * 100f);
        System.out.printf("对战回归（固定 %d 局 vs 旧规则基线）：微调前 %.1f%%（%d 胜 / %d 负 / %d 平）→ 微调后 %.1f%%（%d 胜 / %d 负 / %d 平）%n",
                config.evalMatches(),
                report.baseBattle().score() * 100f, report.baseBattle().wins(),
                report.baseBattle().losses(), report.baseBattle().draws(),
                report.tunedBattle().score() * 100f, report.tunedBattle().wins(),
                report.tunedBattle().losses(), report.tunedBattle().draws());
        System.out.printf("人类样本平均特征值前 5 维：%s%n", topFeatures(report.humanMeanFeatures()));
        boolean pass = report.accepted();
        System.out.println("结论：" + (pass
                ? "PASS（采用人类微调权重，对战不退化且人类动作准确率提升）"
                : "FAIL（微调后对战退化或人类动作准确率没有提升，权重保持基线）"));
        System.out.println("权重：" + output.toAbsolutePath()
                + "（游戏内路径：mindustry-ai/nn-v2-human.bin，优先于 nn-v2.bin 加载，只推理）");

        NnPolicy.reset();
        boolean loaded = NnPolicy.loadShared(output);
        System.out.println("权重回读：" + (loaded && NnPolicy.ready() ? "OK" : "失败"));
        if (!pass || !loaded || !NnPolicy.ready()) {
            System.exit(1);
        }
    }

    private static String topFeatures(float[] mean) {
        if (mean == null || mean.length == 0) {
            return "-";
        }
        Integer[] order = new Integer[mean.length];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        java.util.Arrays.sort(order, (a, b) -> Float.compare(mean[b], mean[a]));
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < Math.min(5, order.length); i++) {
            if (i > 0) {
                out.append(", ");
            }
            out.append(NnWorldView.NAMES[order[i]]).append('=')
                    .append(String.format(java.util.Locale.ROOT, "%.2f", mean[order[i]]));
        }
        return out.toString();
    }
}
