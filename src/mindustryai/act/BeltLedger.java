package mindustryai.act;

import arc.util.Nullable;
import mindustry.game.Team;
import mindustry.type.Item;
import mindustryai.brain.GridPathfinder;

import java.util.HashMap;
import java.util.HashSet;

/**
 * 每支队伍的传送带物品台账。
 *
 * 布局规划时，同一条传送带不能出现第二种物品：
 * - 已规划但还没建好的传送带，记录它运送的物品；
 * - 两条不同物品的线相交时，把交叉格改成交叉器（junction），
 *   交叉器让两种物品各自直行通过，不会混合；
 * - 不认识的旧传送带一律当作障碍，宁可绕路也不赌它运的是什么。
 */
public final class BeltLedger {

    private static final HashMap<Team, HashMap<Long, Item>> items = new HashMap<>();
    private static final HashMap<Team, HashSet<Long>> junctions = new HashMap<>();

    private BeltLedger() {
    }

    public static @Nullable Item itemAt(Team team, int x, int y) {
        HashMap<Long, Item> map = items.get(team);
        return map == null ? null : map.get((long)GridPathfinder.pack(x, y));
    }

    public static void setItem(Team team, int x, int y, Item item) {
        items.computeIfAbsent(team, key -> new HashMap<>())
                .put((long)GridPathfinder.pack(x, y), item);
        HashSet<Long> set = junctions.get(team);
        if(set != null){
            set.remove((long)GridPathfinder.pack(x, y));
        }
    }

    public static boolean isJunction(Team team, int x, int y) {
        HashSet<Long> set = junctions.get(team);
        return set != null && set.contains((long)GridPathfinder.pack(x, y));
    }

    public static void setJunction(Team team, int x, int y) {
        junctions.computeIfAbsent(team, key -> new HashSet<>())
                .add((long)GridPathfinder.pack(x, y));
        HashMap<Long, Item> map = items.get(team);
        if(map != null){
            map.remove(GridPathfinder.pack(x, y));
        }
    }

    public static void reset(Team team) {
        items.remove(team);
        junctions.remove(team);
    }

    /** 只清掉一个格子，用于规划回滚。 */
    public static void clearCell(Team team, int x, int y) {
        long key = (long)GridPathfinder.pack(x, y);
        HashMap<Long, Item> map = items.get(team);
        if(map != null){
            map.remove(key);
        }
        HashSet<Long> set = junctions.get(team);
        if(set != null){
            set.remove(key);
        }
    }

    public static void resetAll() {
        items.clear();
        junctions.clear();
    }
}
