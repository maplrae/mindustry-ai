package mindustryai.brain;

/**
 * 钻机选点评分（纯 Java，可离线测试）。
 *
 * 借鉴 AutoBuild 的“钻机价值 − 连接成本”思路，但只保留适合当前阶段建造规则的部分：
 * - 覆盖的目标矿越多越优先；
 * - 压住其它有价值的矿（钛、铜等）要扣分，留给以后开采；
 * - 离目标建筑越远扣分越多（传送带更长、更容易被打断）；
 * - 材料效率模式下不允许“只蹭到一格矿”的钻机，至少要盖住一半。
 *
 * 砂矿是低优先级资源，不计入“其它矿”，否则沙线几乎无处可铺。
 */
public final class DrillSites {

    /** 每种建造目标：产量优先（尽量多挖）或材料效率（少铺带、少占矿）。 */
    public enum Mode {
        OUTPUT("产量优先"),
        EFFICIENCY("材料效率");

        public final String title;

        Mode(String title) {
            this.title = title;
        }

        public static Mode of(int index) {
            return index == 1 ? EFFICIENCY : OUTPUT;
        }
    }

    /** 分数下限，表示这个位置不可用。 */
    public static final int INVALID = Integer.MIN_VALUE;

    /** 一格目标矿的价值。 */
    private static final int ORE_VALUE = 100;
    /** 压住一格其它矿的代价（约等于 0.8 格目标矿）。 */
    private static final int OTHER_ORE_COST = 80;
    /** 产量优先：一格矿约等于 16 格传送带，距离只做轻微区分。 */
    private static final int OUTPUT_DISTANCE_COST = 6;
    /** 材料效率：一格矿约等于 8 格传送带，更偏向就近铺。 */
    private static final int EFFICIENCY_DISTANCE_COST = 12;

    private DrillSites() {
    }

    /**
     * 计算一个钻机位置的分数，越高越好；不可用返回 {@link #INVALID}。
     *
     * @param ore       钻机覆盖的目标矿格数
     * @param otherOre  钻机覆盖的其它有价值矿格数
     * @param distance  到目标建筑的曼哈顿距离（格）
     * @param footprint 钻机占地格数（2x2 = 4）
     */
    public static int score(Mode mode, int ore, int otherOre, int distance, int footprint) {
        if (mode == null || ore <= 0 || footprint <= 0 || ore < minOre(mode, footprint)) {
            return INVALID;
        }
        int distanceCost = mode == Mode.EFFICIENCY ? EFFICIENCY_DISTANCE_COST : OUTPUT_DISTANCE_COST;
        return ore * ORE_VALUE - Math.max(0, otherOre) * OTHER_ORE_COST
                - Math.max(0, distance) * distanceCost;
    }

    /** 该模式下钻机至少需要覆盖多少格目标矿。 */
    public static int minOre(Mode mode, int footprint) {
        if (mode == Mode.EFFICIENCY && footprint > 1) {
            return Math.max(1, (footprint + 1) / 2);
        }
        return 1;
    }

    /**
     * 给定距离下可能达到的最高分（压住其它矿只会更低），用于提前结束候选扫描。
     * 扫描是按圈向外走的：某圈的上界都不如已找到的最好位置时，更远的圈只会更差。
     */
    public static int upperBound(Mode mode, int footprint, int distance) {
        int distanceCost = mode == Mode.EFFICIENCY ? EFFICIENCY_DISTANCE_COST : OUTPUT_DISTANCE_COST;
        return Math.max(0, footprint) * ORE_VALUE - Math.max(0, distance) * distanceCost;
    }

    /** 从配置里的整数取模式；未知值按产量优先处理。 */
    public static Mode fromSetting(int value) {
        return value == 1 ? Mode.EFFICIENCY : Mode.OUTPUT;
    }
}
