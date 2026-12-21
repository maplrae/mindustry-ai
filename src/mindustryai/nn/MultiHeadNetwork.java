package mindustryai.nn;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;

/**
 * 多头神经网络 v2（0.6.12）：共享主干（输入 → tanh → tanh）+ 建造/军队/目标/布局四个头。
 *
 * - 纯 Java，可离线训练与测试，也用于运行时只推理；
 * - 每个头输出 softmax 概率，训练用逐样本交叉熵 SGD，梯度先按更新前的权重复合再统一更新；
 * - 权重支持二进制读写（magic MNW2），模型持久化不依赖第三方库。
 *
 * 网络规模很小（36 → 24 → 16 → 4 个头），单次前向远小于 0.5 ms。
 */
public final class MultiHeadNetwork {

    private static final int MAGIC = 0x4D4E4E32; // "MNN2"
    private static final int FORMAT_VERSION = 2;
    private static final int MAX_DIMENSION = 4096;
    private static final long MAX_PARAMETERS = 10_000_000L;

    private final int inputs;
    private final int hidden1;
    private final int hidden2;
    private final int[] headSizes;
    private final int heads;

    // 共享主干：输入 -> 第一隐层 -> 第二隐层
    private final float[][] w1; // [hidden1][inputs]
    private final float[] b1;   // [hidden1]
    private final float[][] w2; // [hidden2][hidden1]
    private final float[] b2;   // [hidden2]
    // 四个头：第二隐层 -> 各自输出
    private final float[][][] headWeights; // [head][outputs][hidden2]
    private final float[][] headBias;      // [head][outputs]

    public MultiHeadNetwork(int inputs, int hidden1, int hidden2, int[] headSizes, long seed) {
        if (inputs <= 0 || hidden1 <= 0 || hidden2 <= 0) {
            throw new IllegalArgumentException("网络每层大小必须为正数");
        }
        if (headSizes == null || headSizes.length == 0) {
            throw new IllegalArgumentException("至少需要一个输出头");
        }
        int[] sizes = headSizes.clone();
        for (int size : sizes) {
            if (size <= 0) {
                throw new IllegalArgumentException("每个头的输出数必须为正数");
            }
        }

        this.inputs = inputs;
        this.hidden1 = hidden1;
        this.hidden2 = hidden2;
        this.headSizes = sizes;
        this.heads = sizes.length;

        w1 = new float[hidden1][inputs];
        b1 = new float[hidden1];
        w2 = new float[hidden2][hidden1];
        b2 = new float[hidden2];
        headWeights = new float[heads][][];
        headBias = new float[heads][];
        for (int h = 0; h < heads; h++) {
            headWeights[h] = new float[sizes[h]][hidden2];
            headBias[h] = new float[sizes[h]];
        }

        init(seed);
    }

    /** 固定种子初始化（Xavier 缩放），同一 seed 结果完全可复现。 */
    public void init(long seed) {
        Random random = new Random(seed);
        float scale1 = (float) Math.sqrt(1.0 / inputs);
        float scale2 = (float) Math.sqrt(1.0 / hidden1);
        float scaleOut = (float) Math.sqrt(1.0 / hidden2);

        for (int i = 0; i < hidden1; i++) {
            for (int j = 0; j < inputs; j++) {
                w1[i][j] = (random.nextFloat() * 2f - 1f) * scale1;
            }
            b1[i] = 0f;
        }
        for (int i = 0; i < hidden2; i++) {
            for (int j = 0; j < hidden1; j++) {
                w2[i][j] = (random.nextFloat() * 2f - 1f) * scale2;
            }
            b2[i] = 0f;
        }
        for (int h = 0; h < heads; h++) {
            for (int o = 0; o < headSizes[h]; o++) {
                for (int j = 0; j < hidden2; j++) {
                    headWeights[h][o][j] = (random.nextFloat() * 2f - 1f) * scaleOut;
                }
                headBias[h][o] = 0f;
            }
        }
    }

    public int inputs() {
        return inputs;
    }

    public int hidden1() {
        return hidden1;
    }

    public int hidden2() {
        return hidden2;
    }

    public int heads() {
        return heads;
    }

    public int headSize(int head) {
        return head >= 0 && head < heads ? headSizes[head] : 0;
    }

    public int[] headSizes() {
        return headSizes.clone();
    }

    /** 所有头的输出概率；输出数组按头分配，长度对应 headSizes。 */
    public float[][] predict(float[] input) {
        float[][] out = new float[heads][];
        for (int h = 0; h < heads; h++) {
            out[h] = new float[headSizes[h]];
        }
        predict(input, out);
        return out;
    }

    /** 复用输出缓冲的前向计算（运行时推理用，避免每帧分配）。 */
    public void predict(float[] input, float[][] out) {
        checkInput(input);
        if (out == null || out.length != heads) {
            throw new IllegalArgumentException("输出头数应为 " + heads);
        }
        for (int h = 0; h < heads; h++) {
            if (out[h] == null || out[h].length != headSizes[h]) {
                throw new IllegalArgumentException("第 " + h + " 个头输出长度应为 " + headSizes[h]);
            }
        }

        float[] h1 = new float[hidden1];
        float[] h2 = new float[hidden2];
        forwardTrunk(input, h1, h2);
        for (int h = 0; h < heads; h++) {
            forwardHead(h, h2, out[h]);
        }
    }

    /** 每个头概率最大的动作下标。 */
    public int[] predictActions(float[] input) {
        float[][] probs = predict(input);
        int[] actions = new int[heads];
        for (int h = 0; h < heads; h++) {
            actions[h] = argmax(probs[h]);
        }
        return actions;
    }

    /** 训练（逐样本 SGD + 交叉熵），每个 epoch 用固定种子打乱顺序。 */
    public void train(List<DecisionSample> samples, int epochs, float learningRate) {
        train(samples, epochs, learningRate, 0x9E3779B97F4A7C15L);
    }

    public void train(List<DecisionSample> samples, int epochs, float learningRate, long shuffleSeed) {
        if (samples == null || samples.isEmpty() || epochs <= 0) {
            return;
        }
        validateSamples(samples);

        int[] order = new int[samples.size()];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        Random random = new Random(shuffleSeed);

        Buffers buffers = new Buffers();
        Optimizer optimizer = new Optimizer(learningRate);
        for (int epoch = 0; epoch < epochs; epoch++) {
            for (int i = order.length - 1; i > 0; i--) {
                int j = random.nextInt(i + 1);
                int tmp = order[i];
                order[i] = order[j];
                order[j] = tmp;
            }
            for (int index : order) {
                DecisionSample sample = samples.get(index);
                trainOne(sample.features(), sample.labels(), learningRate, buffers, optimizer);
            }
        }
    }

    /** 单样本训练（测试/DAgger/进化用）；使用普通 SGD 一步，不维护优化器状态。 */
    public void trainStep(float[] input, int[] labels, float learningRate) {
        checkInput(input);
        checkLabels(labels);
        trainOne(input, labels, learningRate, new Buffers(), null);
    }

    /**
     * 只微调某一个头（共享主干和其它头保持不动，Adam 逐样本交叉熵）。
     *
     * 人类录制微调 build 头时用：其它头与主干仍保持原有对局策略，
     * 避免少量人类特征样本把整个网络带偏（实测全网络微调会让对战胜率 96.7% → 86.7%）。
     */
    public void trainHead(List<DecisionSample> samples, int head, int epochs,
                          float learningRate, long shuffleSeed) {
        if (head < 0 || head >= heads) {
            throw new IllegalArgumentException("头下标越界：" + head);
        }
        if (samples == null || samples.isEmpty() || epochs <= 0 || learningRate <= 0f) {
            return;
        }
        validateSamples(samples);
        int outSize = headSizes[head];
        int weightCount = outSize * hidden2;
        float[] w = new float[weightCount];
        float[] b = new float[outSize];
        for (int o = 0; o < outSize; o++) {
            System.arraycopy(headWeights[head][o], 0, w, o * hidden2, hidden2);
            b[o] = headBias[head][o];
        }
        float[] mW = new float[weightCount];
        float[] vW = new float[weightCount];
        float[] mB = new float[outSize];
        float[] vB = new float[outSize];
        float beta1 = 0.9f;
        float beta2 = 0.999f;
        float eps = 1e-8f;

        int[] order = new int[samples.size()];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        Random random = new Random(shuffleSeed);
        Buffers buffers = new Buffers();
        float[][] probs = buffers.probs;
        int step = 0;
        for (int epoch = 0; epoch < epochs; epoch++) {
            for (int i = order.length - 1; i > 0; i--) {
                int j = random.nextInt(i + 1);
                int tmp = order[i];
                order[i] = order[j];
                order[j] = tmp;
            }
            for (int index : order) {
                DecisionSample sample = samples.get(index);
                float[] input = sample.features();
                checkInput(input);
                checkLabels(sample.labels());
                forwardTrunk(input, buffers.h1, buffers.h2);
                forwardHead(head, buffers.h2, probs[head]);
                int label = sample.labels()[head];
                float[] delta = probs[head];
                for (int o = 0; o < outSize; o++) {
                    delta[o] -= o == label ? 1f : 0f;
                }

                step++;
                float bias1 = 1f - (float) Math.pow(beta1, step);
                float bias2 = 1f - (float) Math.pow(beta2, step);
                for (int o = 0; o < outSize; o++) {
                    float gBias = delta[o];
                    mB[o] = beta1 * mB[o] + (1f - beta1) * gBias;
                    vB[o] = beta2 * vB[o] + (1f - beta2) * gBias * gBias;
                    b[o] -= learningRate * (mB[o] / bias1) / ((float) Math.sqrt(vB[o] / bias2) + eps);
                    for (int j = 0; j < hidden2; j++) {
                        int pos = o * hidden2 + j;
                        float grad = gBias * buffers.h2[j];
                        mW[pos] = beta1 * mW[pos] + (1f - beta1) * grad;
                        vW[pos] = beta2 * vW[pos] + (1f - beta2) * grad * grad;
                        w[pos] -= learningRate * (mW[pos] / bias1) / ((float) Math.sqrt(vW[pos] / bias2) + eps);
                    }
                }
            }
        }
        for (int o = 0; o < outSize; o++) {
            System.arraycopy(w, o * hidden2, headWeights[head][o], 0, hidden2);
            headBias[head][o] = b[o];
        }
    }

    /** 计算某个头在样本集上的准确率。 */
    public float accuracy(List<DecisionSample> samples, int head) {
        if (samples == null || samples.isEmpty() || head < 0 || head >= heads) {
            return 0f;
        }
        validateSamples(samples);
        int correct = 0;
        for (DecisionSample sample : samples) {
            float[][] probs = predict(sample.features());
            if (argmax(probs[head]) == sample.labels()[head]) {
                correct++;
            }
        }
        return correct / (float) samples.size();
    }

    /** 所有头的准确率。 */
    public float[] accuracies(List<DecisionSample> samples) {
        float[] result = new float[heads];
        for (int h = 0; h < heads; h++) {
            result[h] = accuracy(samples, h);
        }
        return result;
    }

    /** 把所有权重展平复制（进化/交叉用）。顺序固定：w1、b1、w2、b2、各头权重、各头偏置。 */
    public float[] weights() {
        float[] out = new float[parameterCount()];
        int at = 0;
        for (float[] row : w1) {
            for (float value : row) {
                out[at++] = value;
            }
        }
        for (float value : b1) {
            out[at++] = value;
        }
        for (float[] row : w2) {
            for (float value : row) {
                out[at++] = value;
            }
        }
        for (float value : b2) {
            out[at++] = value;
        }
        for (int h = 0; h < heads; h++) {
            for (float[] row : headWeights[h]) {
                for (float value : row) {
                    out[at++] = value;
                }
            }
        }
        for (int h = 0; h < heads; h++) {
            for (float value : headBias[h]) {
                out[at++] = value;
            }
        }
        return out;
    }

    public void setWeights(float[] flat) {
        if (flat == null || flat.length != parameterCount()) {
            throw new IllegalArgumentException("权重数量应为 " + parameterCount());
        }
        int at = 0;
        for (float[] row : w1) {
            for (int j = 0; j < row.length; j++) {
                row[j] = flat[at++];
            }
        }
        for (int i = 0; i < b1.length; i++) {
            b1[i] = flat[at++];
        }
        for (float[] row : w2) {
            for (int j = 0; j < row.length; j++) {
                row[j] = flat[at++];
            }
        }
        for (int i = 0; i < b2.length; i++) {
            b2[i] = flat[at++];
        }
        for (int h = 0; h < heads; h++) {
            for (float[] row : headWeights[h]) {
                for (int j = 0; j < row.length; j++) {
                    row[j] = flat[at++];
                }
            }
        }
        for (int h = 0; h < heads; h++) {
            for (int i = 0; i < headBias[h].length; i++) {
                headBias[h][i] = flat[at++];
            }
        }
    }

    public int parameterCount() {
        int count = hidden1 * inputs + hidden1 + hidden2 * hidden1 + hidden2;
        for (int h = 0; h < heads; h++) {
            count += headSizes[h] * hidden2 + headSizes[h];
        }
        return count;
    }

    public MultiHeadNetwork copy() {
        MultiHeadNetwork copy = new MultiHeadNetwork(inputs, hidden1, hidden2, headSizes, 0L);
        copy.setWeights(weights());
        return copy;
    }

    public void save(Path path) throws IOException {
        try (OutputStream out = Files.newOutputStream(path)) {
            save(out);
        }
    }

    public void save(OutputStream out) throws IOException {
        DataOutputStream data = new DataOutputStream(out);
        data.writeInt(MAGIC);
        data.writeInt(FORMAT_VERSION);
        data.writeInt(inputs);
        data.writeInt(hidden1);
        data.writeInt(hidden2);
        data.writeInt(heads);
        for (int size : headSizes) {
            data.writeInt(size);
        }
        for (float value : weights()) {
            data.writeFloat(value);
        }
        data.flush();
    }

    public static MultiHeadNetwork load(Path path) throws IOException {
        try (InputStream in = Files.newInputStream(path)) {
            return load(in);
        }
    }

    public static MultiHeadNetwork load(InputStream in) throws IOException {
        DataInputStream data = new DataInputStream(in);
        int magic = data.readInt();
        if (magic != MAGIC) {
            throw new IOException("不是 MNW2 权重文件");
        }
        int version = data.readInt();
        if (version != FORMAT_VERSION) {
            throw new IOException("不支持的权重版本：" + version);
        }
        int inputs = data.readInt();
        int hidden1 = data.readInt();
        int hidden2 = data.readInt();
        int heads = data.readInt();
        if (inputs <= 0 || inputs > MAX_DIMENSION
                || hidden1 <= 0 || hidden1 > MAX_DIMENSION
                || hidden2 <= 0 || hidden2 > MAX_DIMENSION
                || heads <= 0 || heads > 16) {
            throw new IOException("权重文件维度非法");
        }
        int[] sizes = new int[heads];
        for (int h = 0; h < heads; h++) {
            sizes[h] = data.readInt();
            if (sizes[h] <= 0 || sizes[h] > MAX_DIMENSION) {
                throw new IOException("权重文件头大小非法");
            }
        }
        MultiHeadNetwork network = new MultiHeadNetwork(inputs, hidden1, hidden2, sizes, 0L);
        if (network.parameterCount() > MAX_PARAMETERS) {
            throw new IOException("权重数量超出上限");
        }
        float[] flat = new float[network.parameterCount()];
        for (int i = 0; i < flat.length; i++) {
            flat[i] = data.readFloat();
        }
        network.setWeights(flat);
        return network;
    }

    public static int argmax(float[] values) {
        if (values == null || values.length == 0) {
            return 0;
        }
        int best = 0;
        for (int i = 1; i < values.length; i++) {
            if (values[i] > values[best]) {
                best = i;
            }
        }
        return best;
    }

    private void forwardTrunk(float[] input, float[] h1, float[] h2) {
        for (int i = 0; i < hidden1; i++) {
            float sum = b1[i];
            for (int j = 0; j < inputs; j++) {
                sum += w1[i][j] * input[j];
            }
            h1[i] = (float) Math.tanh(sum);
        }
        for (int i = 0; i < hidden2; i++) {
            float sum = b2[i];
            for (int j = 0; j < hidden1; j++) {
                sum += w2[i][j] * h1[j];
            }
            h2[i] = (float) Math.tanh(sum);
        }
    }

    private void forwardHead(int head, float[] h2, float[] out) {
        int size = headSizes[head];
        float max = Float.NEGATIVE_INFINITY;
        for (int o = 0; o < size; o++) {
            float sum = headBias[head][o];
            float[] row = headWeights[head][o];
            for (int j = 0; j < hidden2; j++) {
                sum += row[j] * h2[j];
            }
            out[o] = sum;
            max = Math.max(max, sum);
        }
        float total = 0f;
        for (int o = 0; o < size; o++) {
            out[o] = (float) Math.exp(out[o] - max);
            total += out[o];
        }
        for (int o = 0; o < size; o++) {
            out[o] /= total;
        }
    }

    private void trainOne(float[] input, int[] labels, float learningRate, Buffers buffers,
                          Optimizer optimizer) {
        float[] h1 = buffers.h1;
        float[] h2 = buffers.h2;
        forwardTrunk(input, h1, h2);

        float[][] probs = buffers.probs;
        float[][] outDelta = buffers.outDelta;
        for (int h = 0; h < heads; h++) {
            forwardHead(h, h2, probs[h]);
            int label = labels[h];
            if (label < 0 || label >= headSizes[h]) {
                throw new IllegalArgumentException("第 " + h + " 个头标签越界：" + label);
            }
            for (int o = 0; o < headSizes[h]; o++) {
                outDelta[h][o] = probs[h][o] - (o == label ? 1f : 0f);
            }
        }

        // 先按更新前的全部权重反向传播梯度，再统一更新，避免把新权重混进本步梯度。
        float[] gradH2 = buffers.gradH2;
        for (int j = 0; j < hidden2; j++) {
            float sum = 0f;
            for (int h = 0; h < heads; h++) {
                for (int o = 0; o < headSizes[h]; o++) {
                    sum += outDelta[h][o] * headWeights[h][o][j];
                }
            }
            gradH2[j] = sum * (1f - h2[j] * h2[j]);
        }
        float[] gradH1 = buffers.gradH1;
        for (int i = 0; i < hidden1; i++) {
            float sum = 0f;
            for (int j = 0; j < hidden2; j++) {
                sum += gradH2[j] * w2[j][i];
            }
            gradH1[i] = sum * (1f - h1[i] * h1[i]);
        }

        if (optimizer != null) {
            optimizer.beginStep();
        }
        for (int h = 0; h < heads; h++) {
            for (int o = 0; o < headSizes[h]; o++) {
                float gBias = outDelta[h][o];
                float stepBias = optimizer != null ? optimizer.update(gBias)
                        : learningRate * gBias;
                headBias[h][o] -= stepBias;
                float[] row = headWeights[h][o];
                for (int j = 0; j < hidden2; j++) {
                    float grad = gBias * h2[j];
                    float step = optimizer != null ? optimizer.update(grad)
                            : learningRate * grad;
                    row[j] -= step;
                }
            }
        }
        for (int j = 0; j < hidden2; j++) {
            float gBias = gradH2[j];
            b2[j] -= optimizer != null ? optimizer.update(gBias) : learningRate * gBias;
            for (int i = 0; i < hidden1; i++) {
                float grad = gBias * h1[i];
                w2[j][i] -= optimizer != null ? optimizer.update(grad) : learningRate * grad;
            }
        }
        for (int i = 0; i < hidden1; i++) {
            float gBias = gradH1[i];
            b1[i] -= optimizer != null ? optimizer.update(gBias) : learningRate * gBias;
            for (int j = 0; j < inputs; j++) {
                float grad = gBias * input[j];
                w1[i][j] -= optimizer != null ? optimizer.update(grad) : learningRate * grad;
            }
        }
    }

    private void checkInput(float[] input) {
        if (input == null) {
            throw new IllegalArgumentException("输入不能为空");
        }
        if (input.length != inputs) {
            throw new IllegalArgumentException("输入维度应为 " + inputs + "，实际 " + input.length);
        }
    }

    private void checkLabels(int[] labels) {
        if (labels == null || labels.length != heads) {
            throw new IllegalArgumentException("标签头数应为 " + heads);
        }
        for (int h = 0; h < heads; h++) {
            if (labels[h] < 0 || labels[h] >= headSizes[h]) {
                throw new IllegalArgumentException("第 " + h + " 个头标签越界：" + labels[h]);
            }
        }
    }

    private void validateSamples(List<DecisionSample> samples) {
        for (DecisionSample sample : samples) {
            if (sample == null) {
                throw new IllegalArgumentException("样本不能为空");
            }
            checkInput(sample.features());
            checkLabels(sample.labels());
        }
    }

    /**
     * Adam 优化器：按固定顺序维护一阶/二阶动量，比纯 SGD 对学习率更稳，
     * 多任务共享主干时不容易被某一个头的大梯度带偏。
     */
    private final class Optimizer {
        private static final float BETA1 = 0.9f;
        private static final float BETA2 = 0.999f;
        private static final float EPS = 1e-8f;

        private final float learningRate;
        private final float[] firstMoment;
        private final float[] secondMoment;
        private int step;
        private int cursor;
        private float bias1;
        private float bias2;

        Optimizer(float learningRate) {
            this.learningRate = learningRate;
            int count = parameterCount();
            this.firstMoment = new float[count];
            this.secondMoment = new float[count];
        }

        void beginStep() {
            step++;
            cursor = 0;
            bias1 = 1f - (float) Math.pow(BETA1, step);
            bias2 = 1f - (float) Math.pow(BETA2, step);
        }

        float update(float gradient) {
            if (cursor >= firstMoment.length) {
                throw new IllegalStateException("优化器参数数量与网络不一致");
            }
            int i = cursor++;
            float m = firstMoment[i] = BETA1 * firstMoment[i] + (1f - BETA1) * gradient;
            float v = secondMoment[i] = BETA2 * secondMoment[i] + (1f - BETA2) * gradient * gradient;
            float mHat = m / bias1;
            float vHat = v / bias2;
            return learningRate * mHat / ((float) Math.sqrt(vHat) + EPS);
        }
    }

    private final class Buffers {
        final float[] h1 = new float[hidden1];
        final float[] h2 = new float[hidden2];
        final float[][] probs = new float[heads][];
        final float[][] outDelta = new float[heads][];
        final float[] gradH2 = new float[hidden2];
        final float[] gradH1 = new float[hidden1];

        Buffers() {
            for (int h = 0; h < heads; h++) {
                probs[h] = new float[headSizes[h]];
                outDelta[h] = new float[headSizes[h]];
            }
        }
    }
}
