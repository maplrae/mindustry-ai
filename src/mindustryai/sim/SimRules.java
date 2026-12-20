package mindustryai.sim;

import java.util.Random;

/**
 * 离线 NN 对战模拟的真实规则常量（0.6.12/0.6.13）。
 *
 * 成本/配方/速率直接取自 .tools/Mindustry-git 的 Blocks.java：
 * - 机械钻机：12 铜，drillTime 600，2x2 四格 → 0.4 物品/秒；
 * - 石墨压机：75 铜 + 30 铅，90 帧 2 煤 → 1 石墨（0.667 石墨/秒、1.333 煤/秒）；
 * - 硅熔炉：30 铜 + 25 铅，40 帧 1 煤 + 2 沙 → 1 硅（1.5 硅/秒、1.5 煤/秒、3 沙/秒、0.5 电）；
 * - 燃烧发电机：25 铜 + 15 铅，1 电，120 帧 1 煤（0.5 煤/秒）；
 * - 玻璃窑炉：60 铜 + 30 石墨 + 30 铅，30 帧 1 铅 + 1 沙 → 1 玻璃（2 玻璃/秒、0.6 电）；
 * - 地面工厂：50 铜 + 120 铅 + 80 硅，1.2 电，15 秒造 1 台 Dagger（10 硅 + 10 铅）。
 */
public final class SimRules {

    private SimRules() {
    }

    public static final int MATCH_SECONDS = 600;
    public static final float CORE_HP = 3000f;
    public static final int DECISION_INTERVAL = 2;

    // 成本（真实游戏数值）
    public static final float DRILL_COPPER = 12f;
    public static final float PRESS_COPPER = 75f;
    public static final float PRESS_LEAD = 30f;
    public static final float SMELTER_COPPER = 30f;
    public static final float SMELTER_LEAD = 25f;
    public static final float GENERATOR_COPPER = 25f;
    public static final float GENERATOR_LEAD = 15f;
    public static final float KILN_COPPER = 60f;
    public static final float KILN_GRAPHITE = 30f;
    public static final float KILN_LEAD = 30f;
    public static final float FACTORY_COPPER = 50f;
    public static final float FACTORY_LEAD = 120f;
    public static final float FACTORY_SILICON = 80f;
    public static final float DUO_COPPER = 35f;
    public static final float UNIT_SILICON = 10f;
    public static final float UNIT_LEAD = 10f;

    // 速率（与游戏源码一致）
    public static final float DRILL_RATE = 0.4f;
    public static final float PRESS_COAL_PER_SEC = 2f * 60f / 90f;
    public static final float PRESS_GRAPHITE_PER_SEC = 60f / 90f;
    public static final float SMELTER_COAL_PER_SEC = 60f / 40f;
    public static final float SMELTER_SAND_PER_SEC = 2f * 60f / 40f;
    public static final float SMELTER_SILICON_PER_SEC = 60f / 40f;
    public static final float SMELTER_POWER = 0.5f;
    public static final float GENERATOR_POWER = 1f;
    public static final float GENERATOR_COAL_PER_SEC = 60f / 120f;
    public static final float KILN_LEAD_PER_SEC = 60f / 30f;
    public static final float KILN_SAND_PER_SEC = 60f / 30f;
    public static final float KILN_GLASS_PER_SEC = 60f / 30f;
    public static final float KILN_POWER = 0.6f;
    public static final float FACTORY_POWER = 1.2f;
    public static final float FACTORY_SECONDS = 15f;

    /** 每张随机地图的差异：资源丰度、行军距离、钛矿与难度（用于多地图种子评估）。 */
    public record MapSeed(long seed, float copperRich, float leadRich, float coalRich,
                          float sandRich, float titaniumRich, float travelSeconds,
                          float enemyAggression) {
    }

    public static MapSeed mapFor(long seed) {
        Random random = new Random(seed * 0x9E3779B97F4A7C15L + 17L);
        float copperRich = 0.85f + random.nextFloat() * 0.35f;
        float leadRich = 0.80f + random.nextFloat() * 0.45f;
        float coalRich = 0.80f + random.nextFloat() * 0.45f;
        float sandRich = 0.80f + random.nextFloat() * 0.45f;
        float titaniumRich = random.nextFloat();
        float travelSeconds = 24f + random.nextInt(16);
        float aggression = 0.8f + random.nextFloat() * 0.4f;
        return new MapSeed(seed, copperRich, leadRich, coalRich, sandRich,
                titaniumRich, travelSeconds, aggression);
    }
}
