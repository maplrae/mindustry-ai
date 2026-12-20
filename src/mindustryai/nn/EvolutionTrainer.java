package mindustryai.nn;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

/**
 * 小种群进化 / 自博弈训练模块（0.6.12）：
 * 对种群做锦标赛式评估（对手池包含规则和旧网络快照），保留精英，
 * 做权重交叉 + 高斯变异生成下一代。
 *
 * Arena 通过接口注入：离线测试可用合成评估；以后接战局模拟时只需实现同一接口。
 */
public final class EvolutionTrainer {

    /** 对手：{@code network == null} 表示内置规则。 */
    public record Opponent(String name, MultiHeadNetwork network) {
        public static Opponent rule() {
            return new Opponent("rule", null);
        }

        public boolean isRule() {
            return network == null;
        }
    }

    /** 评估候选对某个对手的得分，返回 0~1（胜 1、平 0.5、负 0）。 */
    public interface Arena {
        float score(MultiHeadNetwork candidate, Opponent opponent, long seed);
    }

    public static final class Config {
        public int population = 8;
        public int generations = 5;
        public int elites = 2;
        public float mutationRate = 0.15f;
        public float mutationSigma = 0.05f;
        public float crossoverRate = 0.25f;
        public int maxPool = 8;
        /** 规则基线在对手池评分里的权重：自博弈不能只盯着旧快照而忘了规则基线。 */
        public float ruleWeight = 2f;
        public long seed = 20261220L;

        public Config() {
        }
    }

    public record Result(MultiHeadNetwork best, float bestFitness, List<Opponent> pool,
                         int generations) {
    }

    private EvolutionTrainer() {
    }

    public static Result train(MultiHeadNetwork seedNetwork, Arena arena,
                               List<Opponent> initialPool, Config config) {
        if (seedNetwork == null || arena == null) {
            throw new IllegalArgumentException("种子网络和评估器不能为空");
        }
        Config cfg = config == null ? new Config() : config;
        int populationSize = Math.max(2, cfg.population);
        int eliteCount = Math.max(1, Math.min(cfg.elites, populationSize));
        int generations = Math.max(1, cfg.generations);
        int maxPool = Math.max(2, cfg.maxPool);
        Random random = new Random(cfg.seed);

        List<Opponent> pool = new ArrayList<>();
        if (initialPool != null) {
            pool.addAll(initialPool);
        }
        boolean hasRule = false;
        for (Opponent opponent : pool) {
            if (opponent != null && opponent.isRule()) {
                hasRule = true;
                break;
            }
        }
        if (!hasRule) {
            pool.add(0, Opponent.rule());
        }

        List<MultiHeadNetwork> population = new ArrayList<>(populationSize);
        population.add(seedNetwork.copy());
        while (population.size() < populationSize) {
            MultiHeadNetwork child = seedNetwork.copy();
            mutate(child, random, Math.max(0.5f, cfg.mutationRate * 4f), cfg.mutationSigma);
            population.add(child);
        }

        MultiHeadNetwork best = seedNetwork.copy();
        float bestFitness = Float.NEGATIVE_INFINITY;

        for (int generation = 0; generation < generations; generation++) {
            int[] order = new int[population.size()];
            float[] fitness = new float[population.size()];
            Integer[] indices = new Integer[population.size()];
            for (int i = 0; i < population.size(); i++) {
                fitness[i] = evaluate(population.get(i), arena, pool,
                        cfg.seed + generation * 1009L + i * 97L, cfg.ruleWeight);
                indices[i] = i;
            }
            java.util.Arrays.sort(indices, Comparator.comparingDouble((Integer i) -> fitness[i]).reversed());
            int bestIndex = indices[0];
            if (fitness[bestIndex] > bestFitness) {
                bestFitness = fitness[bestIndex];
                best = population.get(bestIndex).copy();
            }
            for (int i = 0; i < order.length; i++) {
                order[i] = indices[i];
            }

            // 旧网络进对手池：后续评估要能打赢之前的最好策略，而不是只过规则。
            pool.add(new Opponent("snapshot-" + generation, best.copy()));
            while (pool.size() > maxPool) {
                // 保留规则（通常在下标 0）和最近的快照，淘汰最老的旧网络。
                int removeAt = -1;
                for (int i = 0; i < pool.size(); i++) {
                    if (!pool.get(i).isRule()) {
                        removeAt = i;
                        break;
                    }
                }
                if (removeAt < 0) {
                    break;
                }
                pool.remove(removeAt);
            }

            List<MultiHeadNetwork> next = new ArrayList<>(populationSize);
            for (int e = 0; e < eliteCount && e < order.length; e++) {
                next.add(population.get(order[e]).copy());
            }
            while (next.size() < populationSize) {
                MultiHeadNetwork first = population.get(order[random.nextInt(Math.min(order.length, eliteCount + 2))]);
                MultiHeadNetwork child;
                if (random.nextFloat() < cfg.crossoverRate && population.size() > 1) {
                    MultiHeadNetwork second = population.get(order[random.nextInt(order.length)]);
                    child = crossover(first, second, random);
                } else {
                    child = first.copy();
                }
                mutate(child, random, cfg.mutationRate, cfg.mutationSigma);
                next.add(child);
            }
            population = next;
        }

        // 用最终对手池重新评估一次最好个体。
        float finalFitness = evaluate(best, arena, pool, cfg.seed + 99991L, cfg.ruleWeight);
        bestFitness = Math.max(bestFitness, finalFitness);
        return new Result(best.copy(), bestFitness, List.copyOf(pool), generations);
    }

    private static float evaluate(MultiHeadNetwork candidate, Arena arena, List<Opponent> pool,
                                  long seed, float ruleWeight) {
        if (pool.isEmpty()) {
            return arena.score(candidate, Opponent.rule(), seed);
        }
        float sum = 0f;
        float weightSum = 0f;
        int index = 0;
        for (Opponent opponent : pool) {
            if (opponent == null) {
                continue;
            }
            float weight = opponent.isRule() ? Math.max(1f, ruleWeight) : 1f;
            sum += weight * arena.score(candidate, opponent, seed + index * 31L);
            weightSum += weight;
            index++;
        }
        return weightSum <= 0f ? 0f : sum / weightSum;
    }

    /** 均匀交叉两个同结构网络的权重。 */
    public static MultiHeadNetwork crossover(MultiHeadNetwork a, MultiHeadNetwork b, Random random) {
        if (a.inputs() != b.inputs() || a.hidden1() != b.hidden1()
                || a.hidden2() != b.hidden2() || a.heads() != b.heads()) {
            throw new IllegalArgumentException("交叉的两个网络结构不一致");
        }
        float[] wa = a.weights();
        float[] wb = b.weights();
        float[] child = new float[wa.length];
        for (int i = 0; i < child.length; i++) {
            child[i] = random.nextBoolean() ? wa[i] : wb[i];
        }
        MultiHeadNetwork out = a.copy();
        out.setWeights(child);
        return out;
    }

    /** 按概率对每个权重加高斯噪声。 */
    public static void mutate(MultiHeadNetwork network, Random random, float rate, float sigma) {
        float[] weights = network.weights();
        float r = Math.max(0f, Math.min(1f, rate));
        float s = Math.max(0f, sigma);
        for (int i = 0; i < weights.length; i++) {
            if (random.nextFloat() < r) {
                weights[i] += (float) random.nextGaussian() * s;
            }
        }
        network.setWeights(weights);
    }
}
