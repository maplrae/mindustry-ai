package mindustryai.order;

import java.util.HashMap;
import java.util.Map;

/**
 * 指令总线：按“队伍 + 编队”保存当前有效指令。
 *
 * - 人类（PLAYER）指令优先级最高，AI 指令不能覆盖它；
 * - AI / LLM 指令带 TTL，过期后自动清除；
 * - 编队指令优先于全队指令；取消某个编队不影响其它编队。
 *
 * 纯 Java 实现，不依赖游戏类型，离线测试可以直接调用。
 */
public final class OrderBus {

    public static final int TEAMS = 256;
    public static final int SLOTS = 5;
    /** 默认 AI 指令存活时间（秒）。 */
    public static final float AI_TTL = 8f;
    public static final float LLM_TTL = 20f;

    /** [teamId][squad]；squad 0 表示全队。 */
    private static final Order[][] orders = new Order[TEAMS][SLOTS];
    private static final Order.Stance[] stances = new Order.Stance[TEAMS];
    private static final Map<Integer, Float> lastChanged = new HashMap<>();

    private static int accepted;
    private static int rejected;

    private OrderBus() {
    }

    /**
     * 提交一条指令。
     *
     * @return 是否被接受；被更高优先级的未过期指令挡下时返回 false
     */
    public static boolean submit(int teamId, Order order) {
        if (order == null || teamId < 0 || teamId >= TEAMS) {
            rejected++;
            return false;
        }

        int slot = slotOf(order.squad);
        Order current = orders[teamId][slot];
        if (current != null && !current.expired(order.createdAt)
                && current.priority() > order.priority()) {
            // 人类指令优先：AI / LLM 不能覆盖。
            rejected++;
            return false;
        }

        orders[teamId][slot] = order;
        if (order.type == Order.Type.STANCE) {
            stances[teamId] = order.stance;
        }
        if (order.type == Order.Type.CANCEL) {
            // 取消只清自己的槽位；全队取消时连编队一起清。
            orders[teamId][slot] = null;
            if (slot == Order.ALL_SQUADS) {
                for (int i = 1; i < SLOTS; i++) {
                    orders[teamId][i] = null;
                }
            }
        }

        lastChanged.put(teamId, order.createdAt);
        accepted++;
        return true;
    }

    /** 取某编队当前有效的指令；没有编队指令时回落到全队指令。 */
    public static Order current(int teamId, int squad, float now) {
        if (teamId < 0 || teamId >= TEAMS) {
            return null;
        }
        expire(teamId, now);

        Order own = orders[teamId][slotOf(squad)];
        if (own != null) {
            return own;
        }
        return orders[teamId][Order.ALL_SQUADS];
    }

    /** 只取精确槽位，不回落；测试和“取消某编队”用。 */
    public static Order exact(int teamId, int squad, float now) {
        if (teamId < 0 || teamId >= TEAMS) {
            return null;
        }
        expire(teamId, now);
        return orders[teamId][slotOf(squad)];
    }

    public static Order.Stance stance(int teamId) {
        if (teamId < 0 || teamId >= TEAMS || stances[teamId] == null) {
            return Order.Stance.BALANCED;
        }
        return stances[teamId];
    }

    public static float lastChanged(int teamId) {
        Float value = lastChanged.get(teamId);
        return value == null ? 0f : value;
    }

    public static void tick(float now) {
        for (int team = 0; team < TEAMS; team++) {
            expire(team, now);
        }
    }

    public static void clear(int teamId) {
        if (teamId < 0 || teamId >= TEAMS) {
            return;
        }
        for (int i = 0; i < SLOTS; i++) {
            orders[teamId][i] = null;
        }
        stances[teamId] = null;
        lastChanged.remove(teamId);
    }

    public static void resetAll() {
        for (int team = 0; team < TEAMS; team++) {
            clear(team);
        }
        accepted = 0;
        rejected = 0;
    }

    public static int acceptedCount() {
        return accepted;
    }

    public static int rejectedCount() {
        return rejected;
    }

    private static void expire(int teamId, float now) {
        for (int i = 0; i < SLOTS; i++) {
            Order order = orders[teamId][i];
            if (order != null && order.expired(now)) {
                orders[teamId][i] = null;
            }
        }
    }

    private static int slotOf(int squad) {
        return Math.max(Order.ALL_SQUADS, Math.min(4, squad));
    }
}
