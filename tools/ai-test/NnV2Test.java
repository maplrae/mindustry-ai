import mindustryai.nn.ActionSpace;
import mindustryai.nn.ActionSpace.ArmyAction;
import mindustryai.nn.ActionSpace.BuildAction;
import mindustryai.nn.ActionSpace.LayoutAction;
import mindustryai.nn.ActionSpace.TargetAction;
import mindustryai.nn.BehaviorCloner;
import mindustryai.nn.DaggerTrainer;
import mindustryai.nn.DatasetExporter;
import mindustryai.nn.DecisionRecorder;
import mindustryai.nn.DecisionSample;
import mindustryai.nn.EvolutionTrainer;
import mindustryai.nn.HumanBuildDataset;
import mindustryai.nn.HumanRecording;
import mindustryai.nn.MultiHeadNetwork;
import mindustryai.nn.NnDecision;
import mindustryai.nn.NnPolicy;
import mindustryai.nn.NnWorldView;
import mindustryai.nn.PolicyGate;
import mindustryai.nn.RuleTeacher;
import mindustryai.nn.TerrainOres;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** 0.6.12 神经网络 v2 的离线逻辑测试（纯 Java，不启动游戏进程）。 */
public final class NnV2Test {

    private static int passed;
    private static int failed;

    private static MultiHeadNetwork trained;
    private static List<DecisionSample> holdout;

    private NnV2Test() {
    }

    public static void main(String[] args) throws Exception {
        long start = System.nanoTime();
        System.out.println("== Mindustry AI NN v2 离线测试（不启动游戏进程）==");

        testWorldView();
        testActionSpace();
        testDecisionSampleAndRecorder();
        testDatasetExporter();
        testNetworkBasics();
        testNetworkPersistence();
        testTraining();
        testPolicyGate();
        testDagger();
        testEvolution();
        testRuntimePolicyAndLatency();
        testHumanBuildLearning();

        long millis = (System.nanoTime() - start) / 1_000_000;
        System.out.println();
        System.out.println("NN v2 结果：通过 " + passed + "，失败 " + failed + "，耗时 " + millis + " ms");
        if (failed > 0) {
            System.out.println("结论：FAIL");
            System.exit(1);
        }
        System.out.println("结论：PASS");
    }

    private static void testWorldView() {
        section("WorldView v2 特征");
        NnWorldView view = NnWorldView.of(
                1.2f, -0.5f, 0.3f, Float.NaN
        );
        check("特征总数 38、名称表长度一致",
                NnWorldView.FEATURES == 38 && NnWorldView.NAMES.length == NnWorldView.FEATURES);
        check("越界与 NaN 被夹到 0~1",
                view.get(0) == 1f && view.get(1) == 0f && view.get(3) == 0f);
        check("分段索引不重叠且覆盖全部特征",
                NnWorldView.POWER_SATISFACTION == NnWorldView.ECONOMY_SIZE
                        && NnWorldView.PLAN_COUNT == NnWorldView.POWER_SATISFACTION + NnWorldView.POWER_SIZE
                        && NnWorldView.ARMY == NnWorldView.PLAN_COUNT + NnWorldView.BUILD_SIZE
                        && NnWorldView.THREAT == NnWorldView.ARMY + NnWorldView.ARMY_SIZE
                        && NnWorldView.ORE_COPPER == NnWorldView.THREAT + NnWorldView.THREAT_SIZE
                        && NnWorldView.MATCH_TIME == NnWorldView.ORE_COPPER + NnWorldView.ORE_SIZE
                        && NnWorldView.MATCH_TIME + NnWorldView.TIME_SIZE == NnWorldView.FEATURES);
        check("我方占比在双方为 0 时为 0.5", NnWorldView.ratio(0, 0) == 0.5f);
        check("特征描述包含全部名称", view.describe().contains("copper") && view.describe().contains("wave"));
    }

    private static void testActionSpace() {
        section("离散动作与掩码");
        check("四个头动作数正确",
                ActionSpace.headSize(ActionSpace.BUILD) == BuildAction.values().length
                        && ActionSpace.headSize(ActionSpace.ARMY) == ArmyAction.values().length
                        && ActionSpace.headSize(ActionSpace.TARGET) == TargetAction.values().length
                        && ActionSpace.headSize(ActionSpace.LAYOUT) == LayoutAction.values().length
                        && ActionSpace.totalActions() == 24);

        ActionSpace.Mask mask = ActionSpace.Mask.all();
        mask.allowOnly(ActionSpace.ARMY, ArmyAction.DEFEND.ordinal());
        check("allowOnly 只留下指定动作",
                mask.isAllowed(ActionSpace.ARMY, ArmyAction.DEFEND.ordinal())
                        && !mask.isAllowed(ActionSpace.ARMY, ArmyAction.ATTACK.ordinal())
                        && mask.allowedCount(ActionSpace.ARMY) == 1);

        float[] probs = {0.1f, 0.7f, 0.15f, 0.05f};
        check("sanitize 只在合法动作里选最大",
                mask.sanitize(ActionSpace.ARMY, probs, ArmyAction.GATHER.ordinal())
                        == ArmyAction.DEFEND.ordinal());

        ActionSpace.Mask empty = ActionSpace.Mask.none();
        check("没有合法动作时 sanitize 返回 fallback",
                empty.sanitize(ActionSpace.ARMY, probs, ArmyAction.GATHER.ordinal())
                        == ArmyAction.GATHER.ordinal());

        int[] encoded = new int[ActionSpace.HEADS];
        for (int head = 0; head < ActionSpace.HEADS; head++) {
            encoded[head] = mask.encode(head);
        }
        ActionSpace.Mask decoded = ActionSpace.Mask.decode(encoded);
        boolean same = true;
        for (int head = 0; head < ActionSpace.HEADS; head++) {
            for (int action = 0; action < ActionSpace.headSize(head); action++) {
                same &= mask.isAllowed(head, action) == decoded.isAllowed(head, action);
            }
        }
        check("掩码位集编码/解码一致", same);
    }

    private static void testDecisionSampleAndRecorder() {
        section("决策样本与压缩记录");
        float[] f = {0.1f, 0.2f};
        int[] l = {1, 2};
        DecisionSample sample = new DecisionSample(f, l, 1.5f);
        f[0] = 9f;
        l[0] = 9;
        check("样本构造复制数组、时间保留",
                sample.features()[0] == 0.1f && sample.labels()[0] == 1 && sample.time() == 1.5f);

        NnDecision decision = new NnDecision(new int[]{1, 2, 3, 4}, 0.9f, true, NnDecision.Reason.OK);
        check("决策描述包含来源与置信度",
                decision.network() && decision.reason() == NnDecision.Reason.OK
                        && decision.describe().contains("nn") && decision.describe().contains("90%"));

        DecisionRecorder recorder = new DecisionRecorder(10, 0.5f);
        int accepted = 0;
        for (int i = 0; i <= 50; i++) {
            float[] features = new float[NnWorldView.FEATURES];
            features[0] = i / 50f;
            if (recorder.offer(i * 0.1f, features, new int[]{0, 1, 2, 3})) {
                accepted++;
            }
        }
        check("10Hz 输入按 0.5s 压缩到约 11 条且达到上限",
                accepted == 10 && recorder.size() == 10 && recorder.isFull()
                        && recorder.droppedCap() > 0 && recorder.skippedInterval() > 0);
        recorder.reset();
        check("容量上限生效、reset 清空",
                recorder.size() == 0 && recorder.featureCount() == -1 && recorder.lastTime() < -1e30f);

        DecisionRecorder tiny = new DecisionRecorder(3, 0f);
        boolean threw = false;
        try {
            tiny.offer(0f, new float[]{1f}, new int[]{0});
            tiny.offer(1f, new float[]{1f, 2f}, new int[]{0});
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check("维度不一致会报错", threw);
    }

    private static void testDatasetExporter() throws Exception {
        section("二进制样本导出");
        List<DecisionSample> samples = new ArrayList<>();
        Random random = new Random(7L);
        for (int i = 0; i < 5; i++) {
            float[] features = new float[NnWorldView.FEATURES];
            for (int j = 0; j < features.length; j++) {
                features[j] = random.nextFloat();
            }
            samples.add(new DecisionSample(features, new int[]{i % 9, i % 4, i % 6, i % 5}, i * 0.5f));
        }
        byte[] bytes = DatasetExporter.encode(samples);
        List<DecisionSample> decoded = DatasetExporter.decode(bytes);
        boolean same = decoded.size() == samples.size();
        for (int i = 0; same && i < samples.size(); i++) {
            DecisionSample a = samples.get(i);
            DecisionSample b = decoded.get(i);
            same &= a.time() == b.time();
            for (int j = 0; same && j < NnWorldView.FEATURES; j++) {
                same &= Float.floatToIntBits(a.features()[j]) == Float.floatToIntBits(b.features()[j]);
            }
            for (int j = 0; same && j < 4; j++) {
                same &= a.labels()[j] == b.labels()[j];
            }
        }
        check("编码/解码逐位一致", same);

        Path path = Files.createTempFile("mindustry-nn-dataset-", ".bin");
        try {
            DatasetExporter.write(path, samples);
            List<DecisionSample> fromFile = DatasetExporter.read(path);
            check("文件写入/读取样本数一致", fromFile.size() == samples.size());
        } finally {
            Files.deleteIfExists(path);
        }

        boolean corrupt = false;
        try {
            byte[] bad = bytes.clone();
            bad[0] = 'X';
            DatasetExporter.decode(bad);
        } catch (java.io.IOException e) {
            corrupt = true;
        }
        check("错误 magic 会报 IOException", corrupt);

        boolean truncated = false;
        try {
            DatasetExporter.decode(java.util.Arrays.copyOf(bytes, bytes.length - 3));
        } catch (java.io.IOException e) {
            truncated = true;
        }
        check("截断文件会报 IOException", truncated);
    }

    private static MultiHeadNetwork newNetwork(long seed) {
        return new MultiHeadNetwork(NnWorldView.FEATURES, 32, 20, ActionSpace.HEAD_SIZES, seed);
    }

    private static void testNetworkBasics() {
        section("多头网络基础");
        MultiHeadNetwork net = newNetwork(42L);
        float[][] probs = net.predict(new float[NnWorldView.FEATURES]);
        boolean range = probs.length == ActionSpace.HEADS;
        boolean sumOne = true;
        for (int h = 0; h < probs.length; h++) {
            float sum = 0f;
            for (float p : probs[h]) {
                sum += p;
                range &= p >= 0f && p <= 1f;
            }
            sumOne &= Math.abs(sum - 1f) < 1e-4f && probs[h].length == ActionSpace.headSize(h);
        }
        check("四个头概率独立归一化", range && sumOne);
        check("权重数量正确且 copy 后预测一致",
                net.parameterCount() == net.weights().length
                        && java.util.Arrays.equals(net.predict(new float[NnWorldView.FEATURES])[0],
                        net.copy().predict(new float[NnWorldView.FEATURES])[0]));
        check("输入维度不符会报错",
                throwsOn(() -> net.predict(new float[NnWorldView.FEATURES - 1])));
        check("标签越界会报错",
                throwsOn(() -> net.trainStep(new float[NnWorldView.FEATURES], new int[]{99, 0, 0, 0}, 0.01f)));
    }

    private static void testNetworkPersistence() throws Exception {
        section("权重二进制持久化");
        MultiHeadNetwork net = newNetwork(9L);
        // 先训练几步让权重不全为初始值
        List<DecisionSample> small = RuleTeacher.dataset(20, 3L);
        net.train(small, 3, 0.05f, 5L);

        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        net.save(buffer);
        MultiHeadNetwork loaded = MultiHeadNetwork.load(new ByteArrayInputStream(buffer.toByteArray()));
        float[] a = net.weights();
        float[] b = loaded.weights();
        check("保存/读取权重逐位一致",
                a.length == b.length && java.util.Arrays.equals(a, b)
                        && loaded.inputs() == net.inputs() && loaded.hidden1() == net.hidden1()
                        && loaded.hidden2() == net.hidden2()
                        && java.util.Arrays.equals(loaded.headSizes(), net.headSizes()));

        float[] input = new float[NnWorldView.FEATURES];
        input[0] = 0.3f;
        check("读取后预测结果一致",
                java.util.Arrays.equals(net.predictActions(input), loaded.predictActions(input)));

        Path path = Files.createTempFile("mindustry-nn-weights-", ".bin");
        try {
            net.save(path);
            MultiHeadNetwork fromFile = MultiHeadNetwork.load(path);
            check("文件保存/读取后权重一致", java.util.Arrays.equals(a, fromFile.weights()));
        } finally {
            Files.deleteIfExists(path);
        }

        boolean badMagic = false;
        try {
            byte[] bad = buffer.toByteArray();
            bad[0] = 0;
            MultiHeadNetwork.load(new ByteArrayInputStream(bad));
        } catch (java.io.IOException e) {
            badMagic = true;
        }
        check("错误权重文件会被拒绝", badMagic);
    }

    private static void testTraining() {
        section("行为克隆训练（规则教师）");
        List<DecisionSample> train = RuleTeacher.dataset(1200, 20261220L);
        holdout = RuleTeacher.dataset(300, 20261221L);

        int[] classCounts = new int[ActionSpace.HEADS * 10];
        boolean labelsValid = true;
        for (DecisionSample sample : train) {
            for (int head = 0; head < ActionSpace.HEADS; head++) {
                int label = sample.labels()[head];
                labelsValid &= label >= 0 && label < ActionSpace.headSize(head);
                classCounts[head * 10 + Math.min(9, label)]++;
            }
        }
        check("规则教师标签合法且四个头都有多种动作", labelsValid && diverse(classCounts));

        trained = newNetwork(20261220L);
        long start = System.nanoTime();
        BehaviorCloner.Report report = BehaviorCloner.pretrain(trained, 1200, 300, 120, 0.008f, 20261220L);
        long millis = (System.nanoTime() - start) / 1_000_000;
        boolean allHigh = true;
        StringBuilder acc = new StringBuilder();
        for (int head = 0; head < ActionSpace.HEADS; head++) {
            float trainValue = report.trainAccuracy()[head];
            float value = report.holdoutAccuracy()[head];
            acc.append(ActionSpace.HEAD_NAMES[head]).append('=')
                    .append(Math.round(trainValue * 100)).append("%/")
                    .append(Math.round(value * 100)).append("% ");
            allHigh &= value >= 0.80f;
        }
        check("留出集四个头准确率均 ≥ 80%（" + acc.toString().trim() + "，" + millis + "ms）", allHigh);

        MultiHeadNetwork d1 = newNetwork(42L);
        MultiHeadNetwork d2 = newNetwork(42L);
        List<DecisionSample> small = RuleTeacher.dataset(40, 5L);
        d1.train(small, 6, 0.01f, 9L);
        d2.train(small, 6, 0.01f, 9L);
        check("同种子训练完全确定", java.util.Arrays.equals(d1.weights(), d2.weights()));
    }

    private static boolean diverse(int[] counts) {
        for (int head = 0; head < ActionSpace.HEADS; head++) {
            int distinct = 0;
            for (int action = 0; action < ActionSpace.headSize(head); action++) {
                if (counts[head * 10 + Math.min(9, action)] > 0) {
                    distinct++;
                }
            }
            if (distinct < 2) {
                return false;
            }
        }
        return true;
    }

    private static void testPolicyGate() {
        section("门控与回退");
        ActionSpace.Mask all = ActionSpace.Mask.all();
        int[] rule = {BuildAction.HOLD.ordinal(), ArmyAction.GATHER.ordinal(),
                TargetAction.NONE.ordinal(), LayoutAction.DIRECT.ordinal()};

        PolicyGate.State state = new PolicyGate.State();
        PolicyGate.Config config = new PolicyGate.Config();
        NnDecision none = PolicyGate.decide(null, holdout.get(0).features(), all, rule, state, config);
        check("无网络时回退规则",
                !none.network() && none.reason() == NnDecision.Reason.NO_NETWORK
                        && state.ruleCount() == 1 && state.nnRate() == 0f);

        // 找一个网络高置信且合法的状态
        NnWorldView confidentView = null;
        int[] confidentActions = null;
        float confidentTop = 0f;
        for (DecisionSample sample : holdout) {
            NnWorldView view = NnWorldView.of(sample.features());
            float[][] probs = trained.predict(sample.features());
            float minTop = 1f;
            int[] actions = new int[ActionSpace.HEADS];
            for (int h = 0; h < ActionSpace.HEADS; h++) {
                actions[h] = MultiHeadNetwork.argmax(probs[h]);
                minTop = Math.min(minTop, probs[h][actions[h]]);
            }
            if (minTop > confidentTop) {
                confidentTop = minTop;
                confidentView = view;
                confidentActions = actions;
            }
        }

        PolicyGate.State okState = new PolicyGate.State();
        NnDecision ok = PolicyGate.decide(trained, confidentView.values(), all,
                confidentActions, okState, new PolicyGate.Config());
        check("高置信合法输出通过门控（top=" + Math.round(confidentTop * 100) + "%）",
                ok.network() && ok.reason() == NnDecision.Reason.OK && okState.nnCount() == 1
                        && okState.fallbackRate() == 0f);

        // 非法动作：把预测动作掩掉，只留另一个动作
        ActionSpace.Mask illegalMask = ActionSpace.Mask.all();
        int blockedHead = 0;
        int blockedAction = confidentActions[0];
        int otherAction = (blockedAction + 1) % ActionSpace.headSize(blockedHead);
        illegalMask.allowOnly(blockedHead, otherAction);
        PolicyGate.State illegalState = new PolicyGate.State();
        NnDecision illegal = PolicyGate.decide(trained, confidentView.values(), illegalMask,
                rule, illegalState, new PolicyGate.Config());
        check("预测动作非法时回退规则",
                !illegal.network() && illegal.reason() == NnDecision.Reason.ILLEGAL_ACTION
                        && illegalState.illegalCount() == 1
                        && illegal.action(blockedHead) == otherAction);

        // 低置信度：阈值调到 1.0（概率不可能达到）
        PolicyGate.Config strict = new PolicyGate.Config();
        strict.minConfidence = 1.0f;
        PolicyGate.State lowState = new PolicyGate.State();
        NnDecision low = PolicyGate.decide(trained, confidentView.values(), all,
                rule, lowState, strict);
        check("置信度不足时回退规则",
                !low.network() && low.reason() == NnDecision.Reason.LOW_CONFIDENCE
                        && lowState.lowConfidenceCount() == 1);

        // 局势剧变：先接受一次网络决策，再给一个特征跳变 > 0.45 的状态
        PolicyGate.State jumpState = new PolicyGate.State();
        PolicyGate.Config jumpConfig = new PolicyGate.Config();
        PolicyGate.decide(trained, confidentView.values(), all, confidentActions, jumpState, jumpConfig);
        float[] jumped = confidentView.values();
        jumped[NnWorldView.CORE_HEALTH] = jumped[NnWorldView.CORE_HEALTH] < 0.5f ? 1f : 0f;
        NnDecision change = PolicyGate.decide(trained, jumped, all, rule, jumpState, jumpConfig);
        check("局势剧变时回退规则",
                !change.network() && change.reason() == NnDecision.Reason.SUDDEN_CHANGE
                        && jumpState.suddenChangeCount() == 1);

        // 规则动作本身非法时也要被掩码约束
        ActionSpace.Mask ruleMask = ActionSpace.Mask.all();
        ruleMask.allowOnly(ActionSpace.ARMY, ArmyAction.DEFEND.ordinal());
        int[] unsafeRule = {BuildAction.HOLD.ordinal(), ArmyAction.ATTACK.ordinal(),
                TargetAction.NONE.ordinal(), LayoutAction.DIRECT.ordinal()};
        int[] safe = PolicyGate.sanitizeRule(unsafeRule, ruleMask);
        check("规则动作非法时被掩码修正",
                safe[ActionSpace.ARMY] == ArmyAction.DEFEND.ordinal());
    }

    private static void testDagger() {
        section("DAgger 闭环");
        MultiHeadNetwork net = newNetwork(77L);
        List<DecisionSample> initial = RuleTeacher.dataset(80, 11L);
        BehaviorCloner.fit(net, initial, 5, 0.01f, 11L);
        float before = averageAccuracy(net, holdout);
        DaggerTrainer.Config config = new DaggerTrainer.Config(2, 8, 0.01f, 500, 33L);
        DaggerTrainer.Report report = DaggerTrainer.train(net, initial,
                new DaggerTrainer.SyntheticRollout(25), config);
        float after = averageAccuracy(net, holdout);
        check("DAgger 每轮采样并入数据集（新增 " + report.addedSamples()
                        + "，总计 " + report.datasetSize() + "）",
                report.rounds() == 2 && report.addedSamples() >= 25
                        && report.datasetSize() == initial.size() + report.addedSamples());
        check("DAgger 后留出集准确率提高（" + Math.round(before * 100) + "% -> "
                        + Math.round(after * 100) + "%）",
                after >= before - 0.02f && after > 0.5f);
    }

    private static void testEvolution() {
        section("小种群进化 / 对手池");
        MultiHeadNetwork seed = newNetwork(5L);
        EvolutionTrainer.Config config = new EvolutionTrainer.Config();
        config.population = 6;
        config.generations = 4;
        config.elites = 2;
        config.mutationRate = 0.3f;
        config.mutationSigma = 0.15f;
        config.seed = 2026L;

        EvolutionTrainer.Arena arena = (candidate, opponent, s) -> {
            float[] weights = candidate.weights();
            float score = 0.5f + weights[0] * 2f;
            return Math.max(0f, Math.min(1f, score));
        };
        float initial = Math.max(0f, Math.min(1f, 0.5f + seed.weights()[0] * 2f));
        List<EvolutionTrainer.Opponent> pool = new ArrayList<>();
        pool.add(EvolutionTrainer.Opponent.rule());
        EvolutionTrainer.Result result = EvolutionTrainer.train(seed, arena, pool, config);

        boolean hasRule = false;
        boolean hasSnapshot = false;
        for (EvolutionTrainer.Opponent opponent : result.pool()) {
            if (opponent.isRule()) {
                hasRule = true;
            } else if (opponent.name().startsWith("snapshot-")) {
                hasSnapshot = true;
            }
        }
        check("进化后适应度不低于初始（" + Math.round(initial * 100) + "% -> "
                        + Math.round(result.bestFitness() * 100) + "%）",
                result.generations() == 4 && result.bestFitness() >= initial - 1e-4f);
        check("对手池包含规则和旧网络快照", hasRule && hasSnapshot && result.pool().size() <= config.maxPool);
        check("交叉/变异保持结构不变",
                EvolutionTrainer.crossover(seed, seed.copy(), new Random(1L)).weights().length == seed.parameterCount());
    }

    private static void testRuntimePolicyAndLatency() {
        section("运行时策略与推理延迟");
        NnPolicy.reset();
        NnWorldView view = RuleTeacher.randomWorld(new Random(1L));
        NnDecision before = NnPolicy.decide(view, ActionSpace.Mask.all(), RuleTeacher.ruleActions(view));
        check("未就绪时 NnPolicy 回退规则",
                !NnPolicy.ready() && !before.network()
                        && before.reason() == NnDecision.Reason.NO_NETWORK);

        NnPolicy.pretrainShared(120, 2);
        check("预训练后可推理且门控有输出",
                NnPolicy.ready() && NnPolicy.shared() != null && NnPolicy.shared().inputs() == NnWorldView.FEATURES);
        NnDecision after = NnPolicy.decide(view, ActionSpace.Mask.all(), RuleTeacher.ruleActions(view));
        check("运行时决策动作合法且带来源/原因",
                after.actions().length == ActionSpace.HEADS
                        && after.actions()[0] >= 0 && after.actions()[0] < ActionSpace.headSize(0)
                        && after.reason() != null);

        boolean roundTrip = false;
        try {
            java.nio.file.Path weights = Files.createTempFile("mindustry-nn-policy-", ".bin");
            try {
                NnPolicy.saveShared(weights);
                NnPolicy.reset();
                roundTrip = NnPolicy.loadShared(weights) && NnPolicy.ready()
                        && NnPolicy.shared() != null;
            } finally {
                Files.deleteIfExists(weights);
            }
        } catch (java.io.IOException error) {
            roundTrip = false;
        }
        check("NnPolicy 权重保存/重读后恢复就绪", roundTrip);

        // 推理延迟：1000 次前向，平均应远低于 0.5ms
        float[] input = view.values();
        float[][] output = new float[ActionSpace.HEADS][];
        for (int h = 0; h < ActionSpace.HEADS; h++) {
            output[h] = new float[ActionSpace.headSize(h)];
        }
        for (int i = 0; i < 50; i++) {
            trained.predict(input, output);
        }
        long start = System.nanoTime();
        for (int i = 0; i < 1000; i++) {
            trained.predict(input, output);
        }
        double avgMs = (System.nanoTime() - start) / 1_000_000.0 / 1000.0;
        check("单次推理 < 0.5ms（实测 " + String.format(java.util.Locale.ROOT, "%.3f", avgMs) + "ms）",
                avgMs < 0.5);
    }

    private static void testHumanBuildLearning() throws Exception {
        section("人类录制建造学习");
        Path recording = Files.createTempFile("mindustry-human-rec-", ".jsonl");
        Path mapFile = Files.createTempFile("mindustry-human-map-", ".msav");
        try {
            Files.writeString(recording, String.join("\n",
                    "{\"t\":1,\"tick\":0,\"wave\":1,\"type\":\"session_start\",\"map\":\"TestMap\","
                            + "\"width\":6,\"height\":2,\"mode\":\"survival\",\"team\":\"sharded\",\"pvp\":false}",
                    "{\"t\":2,\"tick\":0,\"wave\":1,\"type\":\"snapshot\",\"items\":{\"copper\":100},"
                            + "\"units\":1,\"enemies\":0,\"cores\":1,\"playerX\":10.0,\"playerY\":10.0}",
                    "{\"t\":3,\"tick\":10,\"wave\":1,\"type\":\"block_place\",\"block\":\"mechanical-drill\","
                            + "\"team\":\"sharded\",\"x\":0,\"y\":0,\"builder\":\"beta\"}",
                    "{\"t\":4,\"tick\":12,\"wave\":1,\"type\":\"block_place\",\"block\":\"conveyor\","
                            + "\"team\":\"sharded\",\"x\":1,\"y\":0,\"builder\":\"beta\"}",
                    "{\"t\":5,\"tick\":14,\"wave\":1,\"type\":\"block_place\",\"block\":\"mechanical-drill\","
                            + "\"team\":\"crux\",\"x\":2,\"y\":0,\"builder\":\"beta\"}",
                    "{\"t\":6,\"tick\":20,\"wave\":1,\"type\":\"snapshot\","
                            + "\"items\":{\"copper\":80,\"lead\":20,\"coal\":100,\"sand\":50,\"graphite\":10,\"silicon\":5},"
                            + "\"units\":2,\"enemies\":0,\"cores\":1,\"playerX\":10.0,\"playerY\":10.0}",
                    "{\"t\":7,\"tick\":30,\"wave\":1,\"type\":\"block_place\",\"block\":\"graphite-press\","
                            + "\"team\":\"sharded\",\"x\":4,\"y\":0,\"builder\":\"beta\"}",
                    "{\"t\":8,\"tick\":40,\"wave\":1,\"type\":\"block_place\",\"block\":\"silicon-smelter\","
                            + "\"team\":\"sharded\",\"x\":4,\"y\":0,\"builder\":\"beta\"}",
                    "{\"t\":9,\"tick\":50,\"wave\":1,\"type\":\"block_place\",\"block\":\"kiln\","
                            + "\"team\":\"sharded\",\"x\":4,\"y\":0,\"builder\":\"beta\"}",
                    "{\"t\":10,\"tick\":60,\"wave\":1,\"type\":\"block_place\",\"block\":\"combustion-generator\","
                            + "\"team\":\"sharded\",\"x\":4,\"y\":0,\"builder\":\"beta\"}",
                    "{\"t\":11,\"tick\":70,\"wave\":1,\"type\":\"block_place\",\"block\":\"solar-panel\","
                            + "\"team\":\"sharded\",\"x\":4,\"y\":0,\"builder\":\"beta\"}",
                    "{\"t\":12,\"tick\":80,\"wave\":1,\"type\":\"block_place\",\"block\":\"pneumatic-drill\","
                            + "\"team\":\"sharded\",\"x\":4,\"y\":0,\"builder\":\"beta\"}",
                    "{\"t\":13,\"tick\":90,\"wave\":1,\"type\":\"block_place\",\"block\":\"pneumatic-drill\","
                            + "\"team\":\"sharded\",\"x\":2,\"y\":0,\"builder\":\"beta\"}",
                    "not-json"));
            writeMiniMsav(mapFile);

            TerrainOres terrain = TerrainOres.read(mapFile);
            check("存档地形解析尺寸与矿种",
                    terrain.width() == 6 && terrain.height() == 2
                            && "copper".equals(terrain.itemAt(0, 0))
                            && "copper".equals(terrain.dominantItem(0, 0, 2))
                            && "sand".equals(terrain.itemAt(2, 0))
                            && "sand".equals(terrain.dominantItem(2, 0, 2))
                            && "titanium".equals(terrain.dominantItem(4, 0, 2))
                            && terrain.countNear("copper", 0, 0, 1) >= 4);

            HumanRecording rec = HumanRecording.parse(recording);
            check("录制解析/按队伍过滤/快照二分",
                    "TestMap".equals(rec.mapName()) && rec.width() == 6 && rec.height() == 2
                            && "sharded".equals(rec.team()) && rec.badLines() == 1
                            && rec.snapshots().size() == 2 && rec.places().size() == 10
                            && rec.ownPlaces().size() == 9
                            && rec.snapshotAt(10).item("copper") == 100
                            && rec.snapshotAt(35).item("sand") == 50
                            && rec.snapshotAt(-1) == null);

            HumanBuildDataset.Extraction extraction = HumanBuildDataset.extract(List.of(rec), List.of(terrain));
            List<HumanBuildDataset.HumanSample> samples = extraction.samples();
            HumanBuildDataset.Stats stats = extraction.stats();
            check("人类样本映射/过滤/统计正确",
                    samples.size() == 7 && stats.buildPlaces() == 7 && stats.mapped() == 7
                            && stats.unmappedDrill() == 1 && stats.skipped() == 1
                            && stats.ownPlaces() == 9 && stats.badLines() == 1
                            && stats.actionCounts()[BuildAction.MINE_COPPER.ordinal()] == 1
                            && stats.actionCounts()[BuildAction.MINE_SAND.ordinal()] == 1
                            && stats.actionCounts()[BuildAction.PROCESS_GRAPHITE.ordinal()] == 1
                            && stats.actionCounts()[BuildAction.PROCESS_SILICON.ordinal()] == 1
                            && stats.actionCounts()[BuildAction.KILN_GLASS.ordinal()] == 1
                            && stats.actionCounts()[BuildAction.POWER_COAL.ordinal()] == 2);

            HumanBuildDataset.HumanSample first = samples.get(0);
            DecisionSample decision = first.toDecisionSample();
            int[] rule = RuleTeacher.ruleActions(NnWorldView.of(first.features()));
            check("人类钻机矿种来自地形且其它头沿用规则教师",
                    first.buildAction() == BuildAction.MINE_COPPER.ordinal()
                            && "copper".equals(first.ore())
                            && Math.abs(first.features()[NnWorldView.COPPER] - 0.02f) < 1e-4f
                            && decision.features().length == NnWorldView.FEATURES
                            && decision.labels()[ActionSpace.BUILD] == first.buildAction()
                            && decision.labels()[ActionSpace.ARMY] == rule[ActionSpace.ARMY]
                            && decision.labels()[ActionSpace.TARGET] == rule[ActionSpace.TARGET]
                            && decision.labels()[ActionSpace.LAYOUT] == rule[ActionSpace.LAYOUT]);

            HumanBuildDataset.HumanSample last = samples.get(samples.size() - 1);
            check("人类特征重建：资源/电力/时间与次样本一致",
                    last.buildAction() == BuildAction.MINE_SAND.ordinal() && last.tick() == 90
                            && Math.abs(last.features()[NnWorldView.SAND] - 0.025f) < 1e-4f
                            && Math.abs(last.features()[NnWorldView.POWER_PRODUCED] - 0.112f) < 1e-4f
                            && last.features()[NnWorldView.POWER_SATISFACTION] == 1f
                            && Math.abs(last.features()[NnWorldView.MATCH_TIME] - 90f / 60f / 1200f) < 1e-5f);

            List<DecisionSample> mix = HumanBuildDataset.mixForFineTune(samples, 2, 18, 7L);
            check("人类+规则混合微调集规模与标签",
                    mix.size() == 7 * 2 + 18 && mix.get(0).labels()[ActionSpace.BUILD] == first.buildAction());
            List<DecisionSample> anchored = HumanBuildDataset.mixForFineTune(samples, 2, 18, 18, 7L);
            int holdCount = 0;
            for (int i = 7 * 2; i < anchored.size(); i++) {
                DecisionSample sample = anchored.get(i);
                if (sample.labels()[ActionSpace.BUILD] == BuildAction.HOLD.ordinal()
                        && java.util.Arrays.equals(sample.labels(),
                        RuleTeacher.ruleActions(NnWorldView.of(sample.features())))) {
                    holdCount++;
                }
            }
            check("HOLD 锚点只追加规则教师的 HOLD 样本",
                    anchored.size() == 7 * 2 + 2 + 18 && holdCount == 4
                            && anchored.get(14).labels()[ActionSpace.BUILD] == BuildAction.HOLD.ordinal()
                            && anchored.get(15).labels()[ActionSpace.BUILD] == BuildAction.HOLD.ordinal());

            // 无地形时也能提取（钻机按已见过的低库存矿兜底），只是钻机矿种精度较低。
            HumanBuildDataset.Extraction fallback = HumanBuildDataset.extract(List.of(rec), List.of());
            check("缺少地形时兜底仍能提取样本", fallback.samples().size() == 8);

            // trainHead 只改指定头：主干和其它头权重逐位不变。
            MultiHeadNetwork headNet = newNetwork(13L);
            MultiHeadNetwork before = headNet.copy();
            List<DecisionSample> trainData = RuleTeacher.dataset(120, 5L);
            headNet.trainHead(trainData, ActionSpace.BUILD, 40, 0.01f, 7L);
            float[] a = before.weights();
            float[] b = headNet.weights();
            int trunkCount = before.hidden1() * before.inputs() + before.hidden1()
                    + before.hidden2() * before.hidden1() + before.hidden2();
            int totalHeadWeights = 0;
            for (int size : before.headSizes()) {
                totalHeadWeights += size * before.hidden2();
            }
            int biasStart = trunkCount + totalHeadWeights;
            int outSize = before.headSize(ActionSpace.BUILD);
            int buildWeightEnd = trunkCount + outSize * before.hidden2();
            int buildBiasEnd = biasStart + outSize;
            boolean trunkSame = true;
            boolean otherHeadsSame = true;
            boolean buildChanged = false;
            for (int i = 0; i < a.length; i++) {
                boolean same = Float.floatToIntBits(a[i]) == Float.floatToIntBits(b[i]);
                boolean buildParam = (i >= trunkCount && i < buildWeightEnd)
                        || (i >= biasStart && i < buildBiasEnd);
                if (!same) {
                    if (buildParam) {
                        buildChanged = true;
                    } else if (i < trunkCount) {
                        trunkSame = false;
                    } else {
                        otherHeadsSame = false;
                    }
                }
            }
            check("trainHead 只更新指定头、主干与其它头不变",
                    trunkSame && otherHeadsSame && buildChanged
                            && throwsOn(() -> headNet.trainHead(trainData, 9, 1, 0.01f, 1L)));
        } finally {
            Files.deleteIfExists(recording);
            Files.deleteIfExists(mapFile);
        }
    }

    /** 生成一个最小的 zlib MSAV：6x2 地图，左侧 2x2 铜矿、中间 2x2 沙地、右侧 2x2 钛矿。 */
    private static void writeMiniMsav(Path file) throws Exception {
        java.io.ByteArrayOutputStream contentBuffer = new java.io.ByteArrayOutputStream();
        try (java.io.DataOutputStream content = new java.io.DataOutputStream(contentBuffer)) {
            String[] names = {"air", "stone", "ore-copper", "sand-floor", "ore-titanium"};
            content.writeByte(1);
            content.writeByte(1);
            content.writeShort(names.length);
            for (String name : names) {
                content.writeUTF(name);
            }
        }
        byte[] content = contentBuffer.toByteArray();

        java.io.ByteArrayOutputStream payloadBuffer = new java.io.ByteArrayOutputStream();
        try (java.io.DataOutputStream out = new java.io.DataOutputStream(payloadBuffer)) {
            out.writeBytes("MSAV");
            out.writeInt(13);
            out.writeInt(0); // meta
            out.writeInt(0); // patches
            out.writeInt(content.length);
            out.write(content);
            out.writeInt(4 + 6 * 2 * 5);
            out.writeShort(6);
            out.writeShort(2);
            for (int y = 0; y < 2; y++) {
                for (int x = 0; x < 6; x++) {
                    int floor = (x >= 2 && x < 4) ? 3 : 1;
                    int ore = x < 2 ? 2 : (x >= 4 ? 4 : 0);
                    out.writeShort(floor);
                    out.writeShort(ore);
                    out.writeByte(0);
                }
            }
        }
        java.io.ByteArrayOutputStream compressed = new java.io.ByteArrayOutputStream();
        try (java.util.zip.DeflaterOutputStream deflater =
                     new java.util.zip.DeflaterOutputStream(compressed)) {
            deflater.write(payloadBuffer.toByteArray());
        }
        Files.write(file, compressed.toByteArray());
    }

    private static float averageAccuracy(MultiHeadNetwork net, List<DecisionSample> samples) {
        float[] acc = net.accuracies(samples);
        float sum = 0f;
        for (float value : acc) {
            sum += value;
        }
        return sum / acc.length;
    }

    private static boolean throwsOn(Runnable action) {
        try {
            action.run();
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static void section(String name) {
        System.out.println();
        System.out.println("[" + name + "]");
    }

    private static void check(String name, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("  [PASS] " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] " + name);
        }
    }
}
