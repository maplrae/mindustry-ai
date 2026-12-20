package mindustryai.nn;

/**
 * 世界状态特征向量 v2（0.6.12）：把经济、电力、建造队列、军队构成、威胁、地图矿点、时间
 * 压成 38 个 0~1 特征，供多头网络 v2 使用。
 *
 * 纯 Java，可离线测试；游戏侧由 observe 包负责从队伍快照和世界状态填充。
 */
public final class NnWorldView {

    // 经济（10）
    public static final int COPPER = 0;
    public static final int LEAD = 1;
    public static final int COAL = 2;
    public static final int SAND = 3;
    public static final int SILICON = 4;
    public static final int GRAPHITE = 5;
    public static final int METAGLASS = 6;
    public static final int ITEM_FILL = 7;
    public static final int COPPER_TREND = 8;
    public static final int ECON_PHASE = 9;
    // 电力（4）
    public static final int POWER_SATISFACTION = 10;
    public static final int POWER_PRODUCED = 11;
    public static final int POWER_NEEDED = 12;
    public static final int BATTERY = 13;
    // 建造队列（5）
    public static final int PLAN_COUNT = 14;
    public static final int PLAN_BELTS = 15;
    public static final int PLAN_DRILLS = 16;
    public static final int PLAN_FACTORIES = 17;
    public static final int BUILDER_BUSY = 18;
    // 军队构成（7）
    public static final int ARMY = 19;
    public static final int ENEMY = 20;
    public static final int ARMY_RATIO = 21;
    public static final int GROUND = 22;
    public static final int AIR = 23;
    public static final int ARMY_HEALTH = 24;
    public static final int ENEMY_CORE = 25;
    // 威胁（4）
    public static final int THREAT = 26;
    public static final int CORE_HEALTH = 27;
    public static final int CORE_DAMAGED = 28;
    public static final int THREAT_PRESSURE = 29;
    // 地图矿点（5）
    public static final int ORE_COPPER = 30;
    public static final int ORE_LEAD = 31;
    public static final int ORE_COAL = 32;
    public static final int ORE_SAND = 33;
    public static final int ORE_TITANIUM = 34;
    // 时间（3）
    public static final int MATCH_TIME = 35;
    public static final int DIFFICULTY = 36;
    public static final int WAVE = 37;

    public static final int ECONOMY_SIZE = 10;
    public static final int POWER_SIZE = 4;
    public static final int BUILD_SIZE = 5;
    public static final int ARMY_SIZE = 7;
    public static final int THREAT_SIZE = 4;
    public static final int ORE_SIZE = 5;
    public static final int TIME_SIZE = 3;
    public static final int FEATURES = ECONOMY_SIZE + POWER_SIZE + BUILD_SIZE
            + ARMY_SIZE + THREAT_SIZE + ORE_SIZE + TIME_SIZE;

    public static final String[] NAMES = {
            "copper", "lead", "coal", "sand", "silicon", "graphite", "metaglass", "itemFill",
            "copperTrend", "econPhase",
            "powerSatisfaction", "powerProduced", "powerNeeded", "battery",
            "planCount", "planBelts", "planDrills", "planFactories", "builderBusy",
            "army", "enemy", "armyRatio", "ground", "air", "armyHealth", "enemyCore",
            "threat", "coreHealth", "coreDamaged", "threatPressure",
            "oreCopper", "oreLead", "oreCoal", "oreSand", "oreTitanium",
            "matchTime", "difficulty", "wave"
    };

    private final float[] values = new float[FEATURES];

    private NnWorldView() {
    }

    /** 用原始值构建；不足补 0，超出截断，全部夹到 0~1。 */
    public static NnWorldView of(float... raw) {
        NnWorldView view = new NnWorldView();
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

    /** 返回百分比描述，用于日志和调试。 */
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
