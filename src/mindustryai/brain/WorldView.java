package mindustryai.brain;

/**
 * 世界状态特征向量（0.6.x WorldView）：把敌我、经济、地图进度压成 16 个 0~1 特征。
 *
 * 纯 Java，可离线测试；游戏侧由 observe 包负责从队伍快照填充。
 */
public final class WorldView {

    public static final int FEATURES = 16;

    public static final String[] NAMES = {
            "army",          // 我方作战单位 / 20
            "enemy",         // 敌方作战单位 / 20
            "ratio",         // 我方占比 army/(army+enemy)
            "threat",        // 威胁 / 20
            "coreHealth",    // 核心血量比例
            "time",          // 局内时间 / 20 分钟
            "copper",        // 铜 / 5000
            "lead",          // 铅 / 3000
            "silicon",       // 硅 / 2000
            "graphite",      // 石墨 / 500
            "drills",        // 钻机 / 20
            "turrets",       // 炮塔 / 10
            "builders",      // 工程单位 / 10
            "logistics",     // 运输建筑 / 40
            "phase",         // 阶段进度 0~1
            "difficulty"     // 难度 0~1
    };

    private final float[] values = new float[FEATURES];

    private WorldView() {
    }

    /** 用原始值构建；不足补 0，超出截断，全部夹到 0~1。 */
    public static WorldView of(float... raw) {
        WorldView view = new WorldView();
        if (raw != null) {
            for (int i = 0; i < Math.min(raw.length, FEATURES); i++) {
                view.values[i] = clamp01(raw[i]);
            }
        }
        return view;
    }

    public float get(int index) {
        return index >= 0 && index < FEATURES ? values[index] : 0f;
    }

    public float[] values() {
        return values.clone();
    }

    /** 返回百分比描述，用于日志。 */
    public String describe() {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < FEATURES; i++) {
            if (i > 0) {
                out.append(' ');
            }
            out.append(NAMES[i]).append('=').append(Math.round(values[i] * 100)).append('%');
        }
        return out.toString();
    }

    public static float clamp01(float value) {
        if (Float.isNaN(value)) {
            return 0f;
        }
        return Math.max(0f, Math.min(1f, value));
    }

    /** 我方占比；双方都为 0 时返回 0.5，避免“没有军队”被误判成劣势。 */
    public static float ratio(float own, float other) {
        float sum = own + other;
        if (sum <= 0f) {
            return 0.5f;
        }
        return clamp01(own / sum);
    }
}
