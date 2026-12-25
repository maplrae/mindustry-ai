package mindustryai.act;

import mindustryai.order.Order;

/**
 * 正式模式工程单位池的判定规则（纯 Java，可离线测试）。
 *
 * 只接管场上已存在的可施工单位：核心原生 Alpha/Beta/Gamma、工厂真实生产的工程单位等。
 * 正式路径绝不凭空 spawn 工程单位。
 */
public final class BuilderPoolRules {

    private BuilderPoolRules() {
    }

    /**
     * 判断一个单位是否可被施工池接管。
     *
     * @param buildSpeed     单位施工速度（&lt;=0 表示不能建造）
     * @param commandable    是否处于可指挥状态（isCommandable）
     * @param player         是否正被玩家操控（isPlayer）
     * @param squadIndex     该单位所属编队（0 表示未编入小队，仅响应全队指令）
     * @param effectiveOrder 该单位当前生效的指令（可为 null）
     */
    public static boolean canTake(float buildSpeed, boolean commandable, boolean player,
                                  int squadIndex, Order effectiveOrder) {
        if (buildSpeed <= 0f || !commandable || player) {
            return false;
        }
        if (effectiveOrder == null || effectiveOrder.source != Order.Source.PLAYER) {
            return true;
        }
        if (effectiveOrder.type == Order.Type.STANCE) {
            return true;
        }
        // 小队指令只挡本小队成员；全队指令（或查询时拿到了全队回退指令）挡所有工程单位。
        return effectiveOrder.squad != Order.ALL_SQUADS && effectiveOrder.squad != squadIndex;
    }
}
