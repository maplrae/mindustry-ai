package mindustryai.brain;

/**
 * 局势判断：根据受袭方向、电力、库存和已有防御，决定当前最该补什么。
 *
 * 这是纯 Java 的规则层，不依赖游戏对象；SimpleBrain 每 120 tick 采样一次局势，
 * 再按结果插队建造。离线测试可以直接构造输入，不需要启动游戏。
 */
public final class BuildSituation {

    public enum Need {
        NONE("无需调整"),
        POWER("补电"),
        ANTI_AIR("补对空"),
        GROUND_DEFENSE("补地面防御"),
        ECONOMY("补产线");

        public final String title;

        Need(String title) {
            this.title = title;
        }
    }

    /** 对空/地面防御的最低目标数量。 */
    public static final int SCATTER_MIN = 4;
    public static final int DUO_MIN = 4;
    /** 硅/石墨低于这个数量视为缺料。 */
    public static final int ITEM_LOW = 60;
    /** 电力平均满足率低于这个值视为缺电。 */
    public static final float POWER_LOW = 0.6f;

    private BuildSituation() {
    }

    /**
     * 一次局势采样的原始数据。
     *
     * @param enemyAir            核心附近的敌方空中单位
     * @param enemyGround         核心附近的敌方地面单位
     * @param power               有电建筑的平均供电满足率（0..1）
     * @param hasPoweredConsumer  是否已经有吃电的建筑（没有就不该急着补电）
     * @param coreDamaged         核心最近是否被打
     * @param duo                 已有的双管炮数量
     * @param scatter             已有的散射炮数量
     * @param silicon             核心里的硅
     * @param graphite            核心里的石墨
     */
    public record Inputs(int enemyAir, int enemyGround, float power, boolean hasPoweredConsumer,
                         boolean coreDamaged, int duo, int scatter, int silicon, int graphite) {
    }

    /**
     * 优先级：空中威胁 > 核心被打时补地面防御 > 缺电 > 地面威胁 > 缺料。
     * 任何一项都只在数量或比例真的不足时才触发，避免局势采样抖动导致乱建。
     */
    public static Need decide(Inputs in) {
        if (in.enemyAir() > 0 && in.scatter() < SCATTER_MIN) {
            return Need.ANTI_AIR;
        }
        if (in.coreDamaged() && in.enemyGround() > 0 && in.duo() < DUO_MIN) {
            return Need.GROUND_DEFENSE;
        }
        if (in.hasPoweredConsumer() && in.power() < POWER_LOW) {
            return Need.POWER;
        }
        if (in.enemyGround() > 0 && in.duo() < DUO_MIN) {
            return Need.GROUND_DEFENSE;
        }
        if (in.silicon() < ITEM_LOW || in.graphite() < ITEM_LOW) {
            return Need.ECONOMY;
        }
        return Need.NONE;
    }
}
