package mindustryai.nn;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 决策采集器（0.6.12）：按 1~2 Hz 压缩记录决策点，并限制单局样本数。
 *
 * - 两次记录间隔小于 {@code minIntervalSeconds} 的决策直接跳过；
 * - 达到 {@code maxSamples} 后不再追加，避免一局长局把日志/内存撑爆；
 * - 只保存特征、标签和时间，不保存任何游戏对象引用，便于离线导出或直接训练。
 */
public final class DecisionRecorder {

    /** 1~2 Hz：默认每 0.5 秒最多记一条。 */
    public static final float DEFAULT_INTERVAL = 0.5f;
    /** 默认单局最多 300 条，足够覆盖 150 秒的经济/军队决策而且不占内存。 */
    public static final int DEFAULT_MAX_SAMPLES = 300;

    private final int maxSamples;
    private final float minIntervalSeconds;
    private final List<DecisionSample> samples = new ArrayList<>();

    private int featureCount = -1;
    private int headCount = -1;
    private float lastTime = Float.NEGATIVE_INFINITY;
    private int skippedInterval;
    private int droppedCap;

    public DecisionRecorder() {
        this(DEFAULT_MAX_SAMPLES, DEFAULT_INTERVAL);
    }

    public DecisionRecorder(int maxSamples, float minIntervalSeconds) {
        this.maxSamples = Math.max(0, maxSamples);
        this.minIntervalSeconds = Math.max(0f, minIntervalSeconds);
    }

    /**
     * 尝试记录一条决策。
     *
     * @return 真正写入返回 true；被频率压缩或达到上限返回 false
     */
    public boolean offer(float nowSeconds, float[] features, int[] labels) {
        if (features == null || labels == null || features.length == 0 || labels.length == 0) {
            throw new IllegalArgumentException("特征和标签不能为空");
        }
        if (featureCount < 0) {
            featureCount = features.length;
            headCount = labels.length;
        } else if (features.length != featureCount || labels.length != headCount) {
            throw new IllegalArgumentException("样本维度不一致：期望 " + featureCount + "/" + headCount
                    + "，实际 " + features.length + "/" + labels.length);
        }

        // 第一条（或时间倒退，比如换局）不受间隔限制。
        if (nowSeconds >= lastTime && nowSeconds - lastTime < minIntervalSeconds) {
            skippedInterval++;
            return false;
        }
        if (samples.size() >= maxSamples) {
            droppedCap++;
            return false;
        }

        samples.add(new DecisionSample(features, labels, nowSeconds));
        lastTime = nowSeconds;
        return true;
    }

    public boolean offer(float nowSeconds, NnWorldView view, int[] labels) {
        return offer(nowSeconds, view == null ? null : view.values(), labels);
    }

    public int size() {
        return samples.size();
    }

    public boolean isFull() {
        return samples.size() >= maxSamples;
    }

    public int maxSamples() {
        return maxSamples;
    }

    public float minIntervalSeconds() {
        return minIntervalSeconds;
    }

    public int featureCount() {
        return featureCount;
    }

    public int headCount() {
        return headCount;
    }

    public int skippedInterval() {
        return skippedInterval;
    }

    public int droppedCap() {
        return droppedCap;
    }

    public float lastTime() {
        return lastTime;
    }

    public List<DecisionSample> samples() {
        return Collections.unmodifiableList(new ArrayList<>(samples));
    }

    public void reset() {
        samples.clear();
        featureCount = -1;
        headCount = -1;
        lastTime = Float.NEGATIVE_INFINITY;
        skippedInterval = 0;
        droppedCap = 0;
    }
}
