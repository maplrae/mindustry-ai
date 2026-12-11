package mindustryai.brain;

import java.util.Random;

/**
 * 纯 Java 小型多层感知机（MLP）：输入 -> tanh 隐藏层 -> softmax 输出。
 *
 * 刻意不依赖任何 Mindustry / Arc 类型，也不依赖第三方库，
 * 这样可以在不启动游戏进程的情况下用 javac + java 直接训练和验证。
 * 网络规模很小（ArmyTactics 用 7 -> 16 -> 3），单次训练只需几百毫秒，游戏内缓存一个实例即可。
 */
public final class TinyNetwork {

    public final int inputs;
    public final int hidden;
    public final int outputs;

    private final float[][] inputWeights;
    private final float[] hiddenBias;
    private final float[][] outputWeights;
    private final float[] outputBias;

    public TinyNetwork(int inputs, int hidden, int outputs, long seed) {
        if(inputs <= 0 || hidden <= 0 || outputs <= 0){
            throw new IllegalArgumentException("网络每层大小必须为正数");
        }

        this.inputs = inputs;
        this.hidden = hidden;
        this.outputs = outputs;

        Random random = new Random(seed);
        inputWeights = new float[hidden][inputs];
        hiddenBias = new float[hidden];
        outputWeights = new float[outputs][hidden];
        outputBias = new float[outputs];

        // 简单的 Xavier 缩放，避免 tanh 一上来就饱和。
        float inputScale = (float)Math.sqrt(1.0 / inputs);
        float outputScale = (float)Math.sqrt(1.0 / hidden);

        for(int i = 0; i < hidden; i++){
            for(int j = 0; j < inputs; j++){
                inputWeights[i][j] = (random.nextFloat() * 2f - 1f) * inputScale;
            }
            hiddenBias[i] = (random.nextFloat() * 2f - 1f) * 0.1f;
        }

        for(int k = 0; k < outputs; k++){
            for(int i = 0; i < hidden; i++){
                outputWeights[k][i] = (random.nextFloat() * 2f - 1f) * outputScale;
            }
            outputBias[k] = (random.nextFloat() * 2f - 1f) * 0.1f;
        }
    }

    /** 前向计算，返回新的概率数组；长度与输出层一致，元素和为 1。 */
    public float[] predict(float[] input) {
        float[] output = new float[outputs];
        predict(input, output);
        return output;
    }

    /** 复用调用方传入的输出缓冲，便于在主循环里避免频繁分配。 */
    public void predict(float[] input, float[] output) {
        if(input.length != inputs){
            throw new IllegalArgumentException("输入维度应为 " + inputs + "，实际 " + input.length);
        }
        if(output.length != outputs){
            throw new IllegalArgumentException("输出维度应为 " + outputs + "，实际 " + output.length);
        }

        float[] hiddenValues = forwardHidden(input);
        float max = Float.NEGATIVE_INFINITY;

        for(int k = 0; k < outputs; k++){
            float sum = outputBias[k];
            for(int i = 0; i < hidden; i++){
                sum += outputWeights[k][i] * hiddenValues[i];
            }
            output[k] = sum;
            max = Math.max(max, sum);
        }

        float total = 0f;
        for(int k = 0; k < outputs; k++){
            output[k] = (float)Math.exp(output[k] - max);
            total += output[k];
        }
        for(int k = 0; k < outputs; k++){
            output[k] /= total;
        }
    }

    /**
     * 单样本随机梯度下降 + softmax 交叉熵。
     * 数据量很小，这里不做小批量，直接逐样本更新，代码更短也足够收敛。
     */
    public void train(float[][] samples, int[] labels, int epochs, float learningRate) {
        if(samples.length != labels.length){
            throw new IllegalArgumentException("样本数与标签数不一致");
        }
        if(samples.length == 0){
            return;
        }
        for(float[] sample : samples){
            if(sample.length != inputs){
                throw new IllegalArgumentException("样本维度应为 " + inputs);
            }
        }

        Random random = new Random(20261211L);
        int[] order = new int[samples.length];
        for(int i = 0; i < order.length; i++){
            order[i] = i;
        }

        float[] probs = new float[outputs];
        float[] hiddenValues = new float[hidden];
        float[] outputDelta = new float[outputs];
        float[] hiddenDelta = new float[hidden];

        for(int epoch = 0; epoch < epochs; epoch++){
            // 每个 epoch 打乱一次，固定种子保证可复现。
            for(int i = order.length - 1; i > 0; i--){
                int j = random.nextInt(i + 1);
                int tmp = order[i];
                order[i] = order[j];
                order[j] = tmp;
            }

            for(int index : order){
                int label = labels[index];
                if(label < 0 || label >= outputs){
                    throw new IllegalArgumentException("标签越界：" + label);
                }

                float[] input = samples[index];
                forwardHidden(input, hiddenValues);
                forwardOutput(hiddenValues, probs);

                for(int k = 0; k < outputs; k++){
                    outputDelta[k] = probs[k] - (k == label ? 1f : 0f);
                }

                // 隐藏层误差要用更新前的输出层权重，先算完再改。
                for(int i = 0; i < hidden; i++){
                    float sum = 0f;
                    for(int k = 0; k < outputs; k++){
                        sum += outputDelta[k] * outputWeights[k][i];
                    }
                    hiddenDelta[i] = sum * (1f - hiddenValues[i] * hiddenValues[i]);
                }

                for(int k = 0; k < outputs; k++){
                    float delta = learningRate * outputDelta[k];
                    for(int i = 0; i < hidden; i++){
                        outputWeights[k][i] -= delta * hiddenValues[i];
                    }
                    outputBias[k] -= delta;
                }

                for(int i = 0; i < hidden; i++){
                    float delta = learningRate * hiddenDelta[i];
                    for(int j = 0; j < inputs; j++){
                        inputWeights[i][j] -= delta * input[j];
                    }
                    hiddenBias[i] -= delta;
                }
            }
        }
    }

    /** 方便测试：给一组样本算准确率。 */
    public float accuracy(float[][] samples, int[] labels) {
        if(samples.length == 0){
            return 0f;
        }

        int correct = 0;
        for(int i = 0; i < samples.length; i++){
            float[] probs = predict(samples[i]);
            int best = 0;
            for(int k = 1; k < probs.length; k++){
                if(probs[k] > probs[best]){
                    best = k;
                }
            }
            if(best == labels[i]){
                correct++;
            }
        }
        return correct / (float)samples.length;
    }

    private float[] forwardHidden(float[] input) {
        float[] out = new float[hidden];
        forwardHidden(input, out);
        return out;
    }

    private void forwardHidden(float[] input, float[] out) {
        for(int i = 0; i < hidden; i++){
            float sum = hiddenBias[i];
            for(int j = 0; j < inputs; j++){
                sum += inputWeights[i][j] * input[j];
            }
            out[i] = (float)Math.tanh(sum);
        }
    }

    private void forwardOutput(float[] hiddenValues, float[] out) {
        float max = Float.NEGATIVE_INFINITY;
        for(int k = 0; k < outputs; k++){
            float sum = outputBias[k];
            for(int i = 0; i < hidden; i++){
                sum += outputWeights[k][i] * hiddenValues[i];
            }
            out[k] = sum;
            max = Math.max(max, sum);
        }

        float total = 0f;
        for(int k = 0; k < outputs; k++){
            out[k] = (float)Math.exp(out[k] - max);
            total += out[k];
        }
        for(int k = 0; k < outputs; k++){
            out[k] /= total;
        }
    }
}
