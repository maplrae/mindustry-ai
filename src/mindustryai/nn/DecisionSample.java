package mindustryai.nn;

/**
 * 一条训练样本：世界特征 + 四个头的目标动作 + 记录时间（秒）。
 *
 * 构造时复制数组，避免调用方之后改原数组污染数据集；训练循环直接读数组，
 * 请按只读约定使用。
 */
public record DecisionSample(float[] features, int[] labels, float time) {

    public DecisionSample {
        features = features == null ? new float[0] : features.clone();
        labels = labels == null ? new int[0] : labels.clone();
        if (Float.isNaN(time) || Float.isInfinite(time)) {
            time = 0f;
        }
    }

    public static DecisionSample of(NnWorldView view, int[] labels, float time) {
        return new DecisionSample(view == null ? new float[0] : view.values(), labels, time);
    }

    public int featureCount() {
        return features.length;
    }

    public int headCount() {
        return labels.length;
    }
}
