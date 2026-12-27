package mindustryai.schedule;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * 工单 09：同坐标同原因告警限频（纯 Java，可离线测试）。
 *
 * 任意 30 游戏秒内，同一 (坐标, 原因) 最多放行 4 次告警；超出的告警直接丢弃，
 * 等窗口滑出后恢复。时间口径为游戏 tick（60 tick = 1 游戏秒）。
 *
 * 之前的 `SimpleBrain` 用 arc 的 `Interval.get(0, 30f)` 当"30 秒"，但 arc 的 Interval
 * 以帧（tick）计时，30f 实际只有 0.5 秒，导致失败告警每秒刷两次。
 *
 * 窗口边界与 `DeadlockRules.noteRouteFail` 对齐：事件在 `tick - 1800` 时仍算在窗口内
 * （DeadlockRules 用 `t < tick - WINDOW` 才删除），所以这里也只删除严格小于窗口起点的
 * 事件，保证我们放行的告警数永远不会超过死锁判定里的阈值。
 */
public final class WarnThrottle {

    /** 滑动窗口：30 游戏秒。 */
    public static final long WINDOW_TICKS = 30L * 60L;
    /** 同一窗口内最多放行的告警次数。 */
    public static final int LIMIT = 4;

    private record Key(int x, int y, String reason) {
    }

    private final Map<Key, Deque<Long>> events = new HashMap<>();

    public WarnThrottle() {
    }

    /**
     * 尝试放行一条告警：放行时记录本次时间并返回 true，超过窗口上限返回 false。
     *
     * @param x       告警坐标 x（与 DeadlockRules.noteRouteFail 的坐标口径一致）
     * @param y       告警坐标 y
     * @param reason  失败原因
     * @param nowTick 当前游戏 tick
     */
    public boolean allow(int x, int y, String reason, long nowTick) {
        Deque<Long> list = events.computeIfAbsent(new Key(x, y, reason), k -> new ArrayDeque<>());
        while (!list.isEmpty() && list.peekFirst() < nowTick - WINDOW_TICKS) {
            list.pollFirst();
        }
        if (list.size() >= LIMIT) {
            return false;
        }
        list.addLast(nowTick);
        return true;
    }

}
