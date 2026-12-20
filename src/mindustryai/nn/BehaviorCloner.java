package mindustryai.nn;

import java.util.List;

/**
 * 行为克隆训练模块（0.6.12）：用规则教师样本训练多头网络 v2。
 *
 * 只负责“拟合数据集 + 报告各头准确率”，不依赖游戏世界；
 * DAgger / 进化训练都复用它来拟合当前样本集。
 */
public final class BehaviorCloner {

    public record Report(int trainSamples, int holdoutSamples, float[] trainAccuracy,
                         float[] holdoutAccuracy) {
    }

    private BehaviorCloner() {
    }

    public static void fit(MultiHeadNetwork network, List<DecisionSample> samples,
                           int epochs, float learningRate, long shuffleSeed) {
        if (network == null || samples == null || samples.isEmpty()) {
            return;
        }
        network.train(samples, epochs, learningRate, shuffleSeed);
    }

    /** 在训练集和留出集上分别评估每个头的准确率。 */
    public static Report evaluate(MultiHeadNetwork network, List<DecisionSample> train,
                                  List<DecisionSample> holdout) {
        int trainSize = train == null ? 0 : train.size();
        int holdoutSize = holdout == null ? 0 : holdout.size();
        return new Report(trainSize, holdoutSize,
                train == null ? new float[ActionSpace.HEADS] : network.accuracies(train),
                holdout == null ? new float[ActionSpace.HEADS] : network.accuracies(holdout));
    }

    /** 默认规模训练：规则教师生成训练集/留出集，返回训练后的网络和报告。 */
    public static Report pretrain(MultiHeadNetwork network, int trainCount, int holdoutCount,
                                  int epochs, float learningRate, long seed) {
        List<DecisionSample> train = RuleTeacher.dataset(trainCount, seed);
        List<DecisionSample> holdout = RuleTeacher.dataset(holdoutCount, seed ^ 0x9E3779B97F4A7C15L);
        fit(network, train, epochs, learningRate, seed);
        return evaluate(network, train, holdout);
    }
}
