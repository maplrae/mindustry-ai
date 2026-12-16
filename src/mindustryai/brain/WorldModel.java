package mindustryai.brain;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 世界状态评估网络（0.6.x）：16 特征 → 20 tanh → 3 姿态（防守/均衡/进攻）。
 *
 * 纯 Java，可离线训练与测试。训练数据由内置规则 {@link #teacher(WorldView)} 生成，
 * 相当于把启发式规则蒸馏成网络；游戏内用后台线程预训练，决策只做前向。
 */
public final class WorldModel {

    public enum Stance {
        DEFEND("防守"),
        BALANCED("均衡"),
        ATTACK("进攻");

        public final String title;

        Stance(String title) {
            this.title = title;
        }
    }

    public record Result(Stance stance, float confidence, float[] probs) {
    }

    public record Sample(WorldView view, Stance label) {
    }

    private static final int IN = WorldView.FEATURES;
    private static final int HIDDEN = 20;
    private static final int OUT = 3;
    private static final long DEFAULT_SEED = 20261214L;

    private static final WorldModel shared = new WorldModel();
    private static volatile boolean ready;

    private final float[][] w1 = new float[HIDDEN][IN];
    private final float[] b1 = new float[HIDDEN];
    private final float[][] w2 = new float[OUT][HIDDEN];
    private final float[] b2 = new float[OUT];

    public WorldModel() {
        reset(DEFAULT_SEED);
    }

    public static WorldModel shared() {
        return shared;
    }

    /** 预训练是否完成；没完成前不要用网络干预决策。 */
    public static boolean ready() {
        return ready;
    }

    /** 后台预训练共享模型；完成后置 ready。 */
    public static void pretrainShared(int count, int epochs) {
        pretrain(shared, count, epochs, DEFAULT_SEED);
        ready = true;
    }

    /** 固定种子初始化，保证离线与游戏内结果一致。 */
    public void reset(long seed) {
        Random random = new Random(seed);
        for (int h = 0; h < HIDDEN; h++) {
            for (int i = 0; i < IN; i++) {
                w1[h][i] = (random.nextFloat() - 0.5f) * 0.8f;
            }
            b1[h] = 0f;
        }
        for (int o = 0; o < OUT; o++) {
            for (int h = 0; h < HIDDEN; h++) {
                w2[o][h] = (random.nextFloat() - 0.5f) * 0.8f;
            }
            b2[o] = 0f;
        }
    }

    public Result predict(WorldView view) {
        float[] probs = forward(view.values());
        int best = 0;
        for (int i = 1; i < OUT; i++) {
            if (probs[i] > probs[best]) {
                best = i;
            }
        }
        return new Result(Stance.values()[best], probs[best], probs);
    }

    /** 交叉熵 + SGD；tanh 隐层，softmax 输出。 */
    public void train(List<Sample> samples, int epochs, float learningRate) {
        if (samples == null || samples.isEmpty()) {
            return;
        }

        for (int epoch = 0; epoch < epochs; epoch++) {
            for (Sample sample : samples) {
                float[] input = sample.view().values();
                float[] hidden = new float[HIDDEN];
                for (int h = 0; h < HIDDEN; h++) {
                    float sum = b1[h];
                    for (int i = 0; i < IN; i++) {
                        sum += w1[h][i] * input[i];
                    }
                    hidden[h] = (float) Math.tanh(sum);
                }

                float[] probs = forward(input);
                int label = sample.label().ordinal();

                float[] outGrad = new float[OUT];
                for (int o = 0; o < OUT; o++) {
                    outGrad[o] = probs[o] - (o == label ? 1f : 0f);
                }

                // 先按更新前的 w2 算隐层梯度，再更新 w2；反过来会把新权重混进本步梯度。
                float[] hiddenGrad = new float[HIDDEN];
                for (int h = 0; h < HIDDEN; h++) {
                    float sum = 0f;
                    for (int o = 0; o < OUT; o++) {
                        sum += outGrad[o] * w2[o][h];
                    }
                    hiddenGrad[h] = sum * (1f - hidden[h] * hidden[h]);
                }

                for (int o = 0; o < OUT; o++) {
                    b2[o] -= learningRate * outGrad[o];
                    for (int h = 0; h < HIDDEN; h++) {
                        w2[o][h] -= learningRate * outGrad[o] * hidden[h];
                    }
                }

                for (int h = 0; h < HIDDEN; h++) {
                    b1[h] -= learningRate * hiddenGrad[h];
                    for (int i = 0; i < IN; i++) {
                        w1[h][i] -= learningRate * hiddenGrad[h] * input[i];
                    }
                }
            }
        }
    }

    public static float accuracy(WorldModel model, List<Sample> samples) {
        if (samples == null || samples.isEmpty()) {
            return 0f;
        }
        int correct = 0;
        for (Sample sample : samples) {
            if (model.predict(sample.view()).stance() == sample.label()) {
                correct++;
            }
        }
        return correct / (float) samples.size();
    }

    /** 用规则标签生成数据并训练；返回训练用样本。 */
    public static List<Sample> pretrain(WorldModel model, int count, int epochs, long seed) {
        List<Sample> samples = generate(count, seed);
        model.train(samples, epochs, 0.08f);
        return samples;
    }

    /** 生成带规则标签的随机局势。 */
    public static List<Sample> generate(int count, long seed) {
        Random random = new Random(seed);
        List<Sample> samples = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            float army = random.nextFloat() * 20f;
            float enemy = random.nextFloat() * 20f;
            float threat = random.nextFloat() * 10f;
            float coreHealth = 0.1f + random.nextFloat() * 0.9f;

            WorldView view = WorldView.of(
                    army / 20f,
                    enemy / 20f,
                    WorldView.ratio(army, enemy),
                    threat / 20f,
                    coreHealth,
                    random.nextFloat(),
                    random.nextFloat(),
                    random.nextFloat(),
                    random.nextFloat(),
                    random.nextFloat(),
                    random.nextFloat(),
                    random.nextFloat(),
                    random.nextFloat(),
                    random.nextFloat(),
                    random.nextFloat(),
                    random.nextFloat()
            );
            samples.add(new Sample(view, teacher(view)));
        }
        return samples;
    }

    /**
     * 规则教师：核心危险或明显劣势就防守；兵力占优且威胁低就进攻；其余均衡。
     * 这就是 0.4.x 以来军队决策的核心经验，现在蒸馏进网络。
     */
    public static Stance teacher(WorldView view) {
        float army = view.get(0);
        float ratio = view.get(2);
        float threat = view.get(3);
        float core = view.get(4);

        if (core < 0.35f || (ratio < 0.45f && threat > 0.3f)) {
            return Stance.DEFEND;
        }
        if (ratio > 0.62f && threat < 0.45f && army > 0.25f) {
            return Stance.ATTACK;
        }
        return Stance.BALANCED;
    }

    private float[] forward(float[] input) {
        float[] hidden = new float[HIDDEN];
        for (int h = 0; h < HIDDEN; h++) {
            float sum = b1[h];
            for (int i = 0; i < IN; i++) {
                sum += w1[h][i] * input[i];
            }
            hidden[h] = (float) Math.tanh(sum);
        }

        float[] logits = new float[OUT];
        float max = Float.NEGATIVE_INFINITY;
        for (int o = 0; o < OUT; o++) {
            float sum = b2[o];
            for (int h = 0; h < HIDDEN; h++) {
                sum += w2[o][h] * hidden[h];
            }
            logits[o] = sum;
            max = Math.max(max, sum);
        }

        float total = 0f;
        for (int o = 0; o < OUT; o++) {
            logits[o] = (float) Math.exp(logits[o] - max);
            total += logits[o];
        }
        for (int o = 0; o < OUT; o++) {
            logits[o] /= total;
        }
        return logits;
    }
}
