package mindustryai.sim;

import mindustryai.nn.ActionSpace;
import mindustryai.nn.BehaviorCloner;
import mindustryai.nn.DecisionSample;
import mindustryai.nn.HumanBuildDataset;
import mindustryai.nn.HumanRecording;
import mindustryai.nn.MultiHeadNetwork;
import mindustryai.nn.NnPolicy;
import mindustryai.nn.NnWorldView;
import mindustryai.nn.PolicyGate;
import mindustryai.nn.RuleTeacher;
import mindustryai.nn.TerrainOres;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 人类建造逻辑学习（0.6.12）：
 *
 * 1. 解析 mindustry-recorder 的 JSONL 录制（按 session_start.team 过滤己方放置），
 * 结合同局 .msav 存档的矿脉表把钻机映射到四个挖矿动作；
 * 2. 用快照 + 已放置建筑重建 38 维特征，得到带人类 build 头标签的样本；
 * 3. 以现有 NN v2 权重为起点，混合“人类样本（重复 ×4）+ 只保留 HOLD 的规则锚点 + 规则教师合成样本”
 * 小学习率微调（默认不混 DAgger：对战状态的低资源规则标签与人类录制冲突，会同时拉低留一和胜率）；
 * 用留一演示（leave-one-demo-out）衡量对人类未见演示的泛化；
 * 4. 在固定评估地图上对比微调前后对旧规则基线的胜率，只有不退化且人类动作准确率提升才采用新权重。
 *
 * 全程离线、纯 Java，不依赖游戏主循环；训练只在离线脚本里发生。
 */
public final class HumanBuildLearner {

    public record Config(int epochs, float learningRate, int syntheticSamples, int holdAnchorSamples,
                         int humanRepeat, int daggerMaps, int evalMatches, long seed) {
        public Config {
            epochs = Math.max(1, epochs);
            learningRate = learningRate <= 0f ? 0.002f : learningRate;
            syntheticSamples = Math.max(0, syntheticSamples);
            holdAnchorSamples = Math.max(0, holdAnchorSamples);
            humanRepeat = Math.max(1, humanRepeat);
            daggerMaps = Math.max(0, daggerMaps);
            evalMatches = Math.max(1, evalMatches);
        }

        public static Config defaults() {
            // 实测这组参数（人类 ×4 + HOLD 锚点 600 + 规则合成 800，不混 DAgger）：
            // 人类 build 头训练集 59.9% → 69.3%、留一演示 31.0% → 38.3%，
            // 30 图验证集门控后 100%（30 胜 / 0 负 / 0 平），固定 100 图对战不退化。
            return new Config(40, 0.002f, 800, 600, 4, 0, 100, NnPolicy.DEFAULT_SEED);
        }

        public static Config fast() {
            return new Config(20, 0.002f, 600, 300, 3, 0, 30, NnPolicy.DEFAULT_SEED);
        }
    }

    public record DemoResult(String source, int samples, float baseAccuracy, float lodoAccuracy) {
    }

    public record BattleResult(float score, int wins, int losses, int draws) {
    }

    public record Report(HumanBuildDataset.Stats stats, int terrainCount, int humanSamples,
                         float[] humanMeanFeatures, List<DemoResult> demos,
                         float baseHumanAccuracy, float tunedHumanAccuracy,
                         float baseLodoAccuracy, float tunedLodoAccuracy,
                         BattleResult baseBattle, BattleResult tunedBattle,
                         boolean accepted, Path inputModel, Path outputModel, long millis) {
    }

    private HumanBuildLearner() {
    }

    /** 只解析录制与地形并提取样本（不训练），供工具脚本统计/调试。 */
    public static HumanBuildDataset.Extraction loadDataset(Path recordingsDir, Path savesDir) throws IOException {
        List<HumanRecording> recordings = new ArrayList<>();
        for (Path file : listFiles(recordingsDir, ".jsonl")) {
            recordings.add(HumanRecording.parse(file));
        }
        List<TerrainOres> terrains = new ArrayList<>();
        if (savesDir != null && Files.isDirectory(savesDir)) {
            for (Path file : listFiles(savesDir, ".msav")) {
                try {
                    terrains.add(TerrainOres.read(file));
                } catch (IOException ignored) {
                    // 旧版/损坏的地图文件跳过，不影响其它地形。
                }
            }
        }
        return HumanBuildDataset.extract(recordings, terrains);
    }

    /** 跑完整的人类建造微调 + 留一演示评估 + 对战回归验证。 */
    public static Report run(Path recordingsDir, Path savesDir, Path inputModel, Path outputModel,
                             Config config) throws IOException {
        Config cfg = config == null ? Config.defaults() : config;
        long startMillis = System.currentTimeMillis();
        PolicyGate.Config gateConfig = new PolicyGate.Config();

        List<HumanRecording> recordings = new ArrayList<>();
        for (Path file : listFiles(recordingsDir, ".jsonl")) {
            recordings.add(HumanRecording.parse(file));
        }
        List<TerrainOres> terrains = new ArrayList<>();
        if (savesDir != null && Files.isDirectory(savesDir)) {
            for (Path file : listFiles(savesDir, ".msav")) {
                try {
                    terrains.add(TerrainOres.read(file));
                } catch (IOException ignored) {
                    // 忽略无法解析的地图/存档。
                }
            }
        }
        HumanBuildDataset.Extraction extraction = HumanBuildDataset.extract(recordings, terrains);
        List<HumanBuildDataset.HumanSample> samples = extraction.samples();
        if (samples.isEmpty()) {
            throw new IllegalStateException("没有可用的人类建造样本：录制目录=" + recordingsDir
                    + "，放置事件=" + extraction.stats().ownPlaces()
                    + "，未映射钻机=" + extraction.stats().unmappedDrill());
        }

        boolean inputExists = inputModel != null && Files.isRegularFile(inputModel);
        MultiHeadNetwork base;
        if (inputExists) {
            base = MultiHeadNetwork.load(inputModel);
        } else {
            base = new MultiHeadNetwork(NnWorldView.FEATURES, NnPolicy.HIDDEN1, NnPolicy.HIDDEN2,
                    ActionSpace.HEAD_SIZES, cfg.seed());
            BehaviorCloner.fit(base, RuleTeacher.dataset(Math.max(400, cfg.syntheticSamples()), cfg.seed()),
                    60, 0.008f, cfg.seed());
        }

        // 对战模拟状态（规则教师标签），防止只学人类录制后把其它头/对局分布忘掉。
        List<DecisionSample> dagger = new ArrayList<>();
        for (int map = 0; map < cfg.daggerMaps(); map++) {
            long seed = 22001L + map * 17L;
            for (NnWorldView view : NnBattleArena.collectStates(seed, base, gateConfig)) {
                dagger.add(DecisionSample.of(view, RuleTeacher.ruleActions(view), dagger.size() * 0.5f));
            }
        }

        // 按录制文件（演示）分组：留一演示衡量泛化。
        Map<String, List<HumanBuildDataset.HumanSample>> demos = new LinkedHashMap<>();
        for (HumanBuildDataset.HumanSample sample : samples) {
            demos.computeIfAbsent(sample.source(), key -> new ArrayList<>()).add(sample);
        }

        float baseHumanAccuracy = buildAccuracy(base, samples);
        List<DemoResult> demoResults = new ArrayList<>();
        float baseLodoSum = 0f;
        float tunedLodoSum = 0f;
        int demoIndex = 0;
        for (Map.Entry<String, List<HumanBuildDataset.HumanSample>> entry : demos.entrySet()) {
            List<HumanBuildDataset.HumanSample> heldout = entry.getValue();
            List<HumanBuildDataset.HumanSample> trainHuman = new ArrayList<>();
            for (Map.Entry<String, List<HumanBuildDataset.HumanSample>> other : demos.entrySet()) {
                if (!other.getKey().equals(entry.getKey())) {
                    trainHuman.addAll(other.getValue());
                }
            }
            float baseAcc = buildAccuracy(base, heldout);
            float lodoAcc = baseAcc;
            if (!trainHuman.isEmpty()) {
                MultiHeadNetwork fold = base.copy();
                List<DecisionSample> mix = mix(trainHuman, cfg, dagger, cfg.seed() + demoIndex);
                BehaviorCloner.fit(fold, mix, cfg.epochs(), cfg.learningRate(), cfg.seed() + demoIndex + 1);
                lodoAcc = buildAccuracy(fold, heldout);
            }
            baseLodoSum += baseAcc * heldout.size();
            tunedLodoSum += lodoAcc * heldout.size();
            demoResults.add(new DemoResult(entry.getKey(), heldout.size(), baseAcc, lodoAcc));
            demoIndex++;
        }
        float baseLodoAccuracy = baseLodoSum / samples.size();
        float tunedLodoAccuracy = tunedLodoSum / samples.size();

        // 用全部演示训练最终候选模型。
        MultiHeadNetwork candidate = base.copy();
        BehaviorCloner.fit(candidate, mix(samples, cfg, dagger, cfg.seed() + 777),
                cfg.epochs(), cfg.learningRate(), cfg.seed() + 778);
        float tunedHumanAccuracy = buildAccuracy(candidate, samples);

        BattleResult baseBattle = evaluateBattle(base, cfg.evalMatches(), gateConfig);
        BattleResult tunedBattle = evaluateBattle(candidate, cfg.evalMatches(), gateConfig);

        boolean battleOk = tunedBattle.score() >= baseBattle.score() - 0.02f;
        boolean humanOk = tunedHumanAccuracy > baseHumanAccuracy + 0.01f
                && tunedLodoAccuracy >= baseLodoAccuracy - 0.02f;
        boolean accepted = battleOk && humanOk;
        MultiHeadNetwork chosen = accepted ? candidate : base;

        if (outputModel != null) {
            Path parent = outputModel.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            chosen.save(outputModel);
        }
        float[] mean = meanFeatures(samples);
        long millis = System.currentTimeMillis() - startMillis;
        return new Report(extraction.stats(), terrains.size(), samples.size(), mean, demoResults,
                baseHumanAccuracy, tunedHumanAccuracy, baseLodoAccuracy, tunedLodoAccuracy,
                baseBattle, tunedBattle, accepted, inputModel, outputModel, millis);
    }

    private static List<DecisionSample> mix(List<HumanBuildDataset.HumanSample> human, Config cfg,
                                            List<DecisionSample> dagger, long seed) {
        List<DecisionSample> mix = new ArrayList<>(HumanBuildDataset.mixForFineTune(
                human, cfg.humanRepeat(), cfg.syntheticSamples(), cfg.holdAnchorSamples(), seed));
        mix.addAll(dagger);
        return mix;
    }

    /** build 头在人类样本上的 top-1 准确率（只看第 0 个头）。 */
    public static float buildAccuracy(MultiHeadNetwork network, List<HumanBuildDataset.HumanSample> samples) {
        if (network == null || samples == null || samples.isEmpty()) {
            return 0f;
        }
        int correct = 0;
        for (HumanBuildDataset.HumanSample sample : samples) {
            int[] actions = network.predictActions(sample.features());
            if (actions[ActionSpace.BUILD] == sample.buildAction()) {
                correct++;
            }
        }
        return correct / (float) samples.size();
    }

    /** 在固定地图种子（1..matches）上对旧规则基线评估，与 sim-nn 的 100 局口径一致。 */
    public static BattleResult evaluateBattle(MultiHeadNetwork network, int matches,
                                              PolicyGate.Config gateConfig) {
        int wins = 0;
        int losses = 0;
        int draws = 0;
        for (int i = 0; i < matches; i++) {
            NnBattleArena.MatchResult result = NnBattleArena.playMatch(1L + i, network, null, gateConfig);
            if (result.nnWin()) {
                wins++;
            } else if (result.draw()) {
                draws++;
            } else {
                losses++;
            }
        }
        return new BattleResult((wins + 0.5f * draws) / Math.max(1, matches), wins, losses, draws);
    }

    private static float[] meanFeatures(List<HumanBuildDataset.HumanSample> samples) {
        float[] mean = new float[NnWorldView.FEATURES];
        if (samples.isEmpty()) {
            return mean;
        }
        for (HumanBuildDataset.HumanSample sample : samples) {
            for (int i = 0; i < mean.length && i < sample.features().length; i++) {
                mean[i] += sample.features()[i];
            }
        }
        for (int i = 0; i < mean.length; i++) {
            mean[i] /= samples.size();
        }
        return mean;
    }

    private static List<Path> listFiles(Path dir, String suffix) throws IOException {
        List<Path> files = new ArrayList<>();
        if (dir == null || !Files.isDirectory(dir)) {
            return files;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path path : stream) {
                if (Files.isRegularFile(path) && path.getFileName().toString().toLowerCase().endsWith(suffix)) {
                    files.add(path);
                }
            }
        }
        files.sort((a, b) -> a.getFileName().toString().compareToIgnoreCase(b.getFileName().toString()));
        return files;
    }
}
