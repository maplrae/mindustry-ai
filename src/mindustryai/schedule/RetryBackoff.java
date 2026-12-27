package mindustryai.schedule;

import java.util.HashMap;
import java.util.Map;

/**
 * 工单 09：连接失败后的指数退避（纯 Java，可离线测试）。
 *
 * 同一对源/目标连接失败后依次冷却 30s → 60s → 120s（上限 120s），
 * 冷却期间调用方直接跳过，不再每轮重试；成功后清零，下一次失败重新从 30s 起算。
 * 时间口径为游戏 tick（60 tick = 1 游戏秒，与 DeadlockRules / PowerHysteresis 一致）。
 */
public final class RetryBackoff {

    /** 第一次失败后的冷却：30 游戏秒。 */
    public static final long BASE_TICKS = 30L * 60L;
    /** 指数退避上限：120 游戏秒。 */
    public static final long MAX_TICKS = 120L * 60L;

    private static final class Entry {
        int failures;
        long nextAllowedTick;
    }

    private final Map<Long, Entry> entries = new HashMap<>();

    public RetryBackoff() {
    }

    /** 源/目标左上角坐标打包成退避键（世界格坐标各占 16 位）。 */
    public static long pairKey(int sx, int sy, int tx, int ty) {
        return ((long) (sx & 0xFFFF) << 48) | ((long) (sy & 0xFFFF) << 32)
                | ((long) (tx & 0xFFFF) << 16) | (ty & 0xFFFF);
    }

    /** 这个键当前是否允许重试（未失败过或冷却时间已到）。 */
    public boolean allowed(long key, long nowTick) {
        Entry e = entries.get(key);
        return e == null || nowTick >= e.nextAllowedTick;
    }

    /** 记一次失败并安排下一次允许重试的 tick（30s → 60s → 120s，封顶 120s）。 */
    public void recordFailure(long key, long nowTick) {
        Entry e = entries.computeIfAbsent(key, k -> new Entry());
        e.failures++;
        long delay = BASE_TICKS;
        for (int i = 1; i < e.failures && delay < MAX_TICKS; i++) {
            delay <<= 1;
        }
        delay = Math.min(delay, MAX_TICKS);
        e.nextAllowedTick = nowTick + delay;
    }

    /** 连接成功：清掉该键的失败记录，下次失败重新从 30s 起算。 */
    public void recordSuccess(long key) {
        entries.remove(key);
    }

}
