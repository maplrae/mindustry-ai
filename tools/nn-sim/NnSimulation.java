import mindustryai.nn.ActionSpace;
import mindustryai.nn.BehaviorCloner;
import mindustryai.nn.MultiHeadNetwork;
import mindustryai.nn.NnPolicy;
import mindustryai.nn.NnWorldView;
import mindustryai.nn.PolicyGate;
import mindustryai.sim.NnBattleArena;

/**
 * 0.6.13 评估：NN v2 vs 旧规则基线，100 局多地图种子离线对战（不启动游戏进程）。
 *
 * 统计胜率、非法动作、单次决策延迟、内存占用与门控回退率；
 * 训练只在开局前做一次，对局中只推理。
 */
public final class NnSimulation {

    private static final int MATCHES = Integer.getInteger("mindustryai.sim.matches", 100);
    private static final long SEED = 20261220L;

    private NnSimulation() {
    }

    public static void main(String[] args) {
        long startNanos = System.nanoTime();
        System.out.println("== NN v2 vs 规则基线：离线对战评估（100 局，多地图种子，不启动游戏）==");

        PolicyGate.Config config = new PolicyGate.Config();
        MultiHeadNetwork network = new MultiHeadNetwork(NnWorldView.FEATURES,
                NnPolicy.HIDDEN1, NnPolicy.HIDDEN2, ActionSpace.HEAD_SIZES, SEED);
        long trainStart = System.nanoTime();
        java.util.List<mindustryai.nn.DecisionSample> dataset = new java.util.ArrayList<>(
                mindustryai.nn.RuleTeacher.dataset(800, SEED));
        BehaviorCloner.fit(network, dataset, 80, 0.008f, SEED);

        // DAgger：用当前策略在训练地图（与评估的 1..100 不同）上跑 rollout，
        // 把访问到的状态交给规则教师打标签后重训，纠正规则合成分布与对局分布的偏差。
        for (int round = 0; round < 2; round++) {
            for (int map = 0; map < 4; map++) {
                long trainSeed = 9001L + round * 100L + map * 17L;
                for (NnWorldView view : NnBattleArena.collectStates(trainSeed, network, config)) {
                    dataset.add(mindustryai.nn.DecisionSample.of(view,
                            mindustryai.nn.RuleTeacher.ruleActions(view),
                            dataset.size() * 0.5f));
                }
            }
            BehaviorCloner.fit(network, dataset, 25, 0.006f, SEED + round + 1);
        }
        long trainMs = (System.nanoTime() - trainStart) / 1_000_000;

        // 用训练地图上的对局状态再算一次四头一致率，确认网络真的学到了对局分布。
        float[] agreement = new float[ActionSpace.HEADS];
        int checked = 0;
        for (int map = 0; map < 4; map++) {
            for (NnWorldView view : NnBattleArena.collectStates(9501L + map * 13L, network, config)) {
                int[] predicted = network.predictActions(view.values());
                int[] target = mindustryai.nn.RuleTeacher.ruleActions(view);
                for (int h = 0; h < ActionSpace.HEADS; h++) {
                    if (predicted[h] == target[h]) {
                        agreement[h] += 1f;
                    }
                }
                checked++;
            }
        }
        System.out.printf("训练：合成 800 样本 × 80 轮 + DAgger 2 轮（%d 条），%d ms；对局分布一致率 ",
                dataset.size(), trainMs);
        for (int head = 0; head < ActionSpace.HEADS; head++) {
            if (head > 0) {
                System.out.print(" / ");
            }
            float rate = checked == 0 ? 0f : agreement[head] / checked;
            System.out.printf("%s=%d%%", ActionSpace.HEAD_NAMES[head], Math.round(rate * 100f));
        }
        System.out.println();

        long usedBefore = usedMemory();
        int wins = 0, losses = 0, draws = 0;
        int decisions = 0, nnDecisions = 0, fallbacks = 0, illegal = 0;
        int lowConfidence = 0, suddenChange = 0;
        long decisionNanos = 0L;
        int crashes = 0;

        for (int i = 0; i < MATCHES; i++) {
            long seed = i + 1L;
            try {
                NnBattleArena.MatchResult result = NnBattleArena.playMatch(seed, network, config);
                if (i < 3) {
                    System.out.printf("  示例对局 seed=%d：%s，%ds，核心 NN %.0f%% / Rule %.0f%%%n",
                            seed, result.nnWin() ? "NN 胜" : result.draw() ? "平" : "Rule 胜",
                            result.seconds(), result.nnCore() * 100f, result.ruleCore() * 100f);
                }
                if (result.nnWin()) {
                    wins++;
                } else if (result.draw()) {
                    draws++;
                } else {
                    losses++;
                }
                decisions += result.decisions();
                nnDecisions += result.nnDecisions();
                fallbacks += result.fallbackCount();
                illegal += result.illegalCount();
                lowConfidence += result.lowConfidenceCount();
                suddenChange += result.suddenChangeCount();
                decisionNanos += result.decisionNanos();
            } catch (Throwable error) {
                crashes++;
                System.out.println("  对局 " + seed + " 异常：" + error.getMessage());
            }
        }
        long usedAfter = usedMemory();
        long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
        float winRate = (wins + draws * 0.5f) / MATCHES;
        float strictWinRate = wins + losses == 0 ? 0f : wins / (float) (wins + losses);
        double avgMs = decisions == 0 ? 0d : decisionNanos / 1_000_000.0 / decisions;
        float fallbackRate = decisions == 0 ? 1f : fallbacks / (float) decisions;
        float nnRate = decisions == 0 ? 0f : nnDecisions / (float) decisions;

        System.out.println();
        System.out.printf("对局：%d 局，NN 胜 %d / 负 %d / 平 %d%n", MATCHES, wins, losses, draws);
        System.out.printf("胜率：%.1f%%（按胜 1 平 0.5 计；非平局胜率 %.1f%%）%n",
                winRate * 100f, strictWinRate * 100f);
        System.out.printf("决策：共 %d 次，网络通过 %d（%.1f%%），门控回退 %d（%.1f%%：低置信 %d / 非法 %d / 突变 %d）%n",
                decisions, nnDecisions, nnRate * 100f, fallbacks, fallbackRate * 100f,
                lowConfidence, illegal, suddenChange);
        System.out.printf("非法动作：%d（目标 0）%n", illegal);
        System.out.printf("延迟：单次决策平均 %.4f ms（目标 < 0.5 ms）%n", avgMs);
        System.out.printf("内存：对局前 %.1f MB，对局后 %.1f MB（变化 %+.1f MB）%n",
                usedBefore / 1048576.0, usedAfter / 1048576.0,
                (usedAfter - usedBefore) / 1048576.0);
        System.out.printf("崩溃：%d，总耗时 %d ms%n", crashes, totalMs);

        boolean pass = crashes == 0 && illegal == 0 && avgMs < 0.5d
                && winRate >= 0.55f && decisions > 0 && nnDecisions > 0;
        System.out.println("结论：" + (pass ? "PASS" : "FAIL"));
        if (!pass) {
            System.exit(1);
        }
    }

    private static long usedMemory() {
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }
}
