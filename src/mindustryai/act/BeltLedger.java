package mindustryai.act;

import arc.struct.IntMap;
import arc.struct.IntSet;
import arc.util.Nullable;
import mindustry.Vars;
import mindustry.game.Team;
import mindustry.type.Item;
import mindustry.world.meta.BlockGroup;
import mindustryai.brain.GridPathfinder;

import java.util.HashMap;

/**
 * 每支队伍的传送带物品台账。
 *
 * 布局规划时，同一条传送带不能出现第二种物品：
 * - 已规划但还没建好的传送带，记录它运送的物品；
 * - 两条不同物品的线相交只能绕行（0.4.23 起不再放交叉器混流）；
 * - 不认识的旧传送带一律当作障碍，宁可绕路也不赌它运的是什么。
 *
 * 0.4.24 起用 arc 的 IntMap / IntSet 存包好的格子坐标：
 * 每个格子不再 new 一个 Long，长期经营的大基地能省下可观的内存。
 */
public final class BeltLedger {

    private static final HashMap<Team, IntMap<Item>> items = new HashMap<>();
    private static final HashMap<Team, IntSet> junctions = new HashMap<>();

    private BeltLedger() {
    }

    public static @Nullable Item itemAt(Team team, int x, int y) {
        IntMap<Item> map = items.get(team);
        return map == null ? null : map.get(GridPathfinder.pack(x, y));
    }

    public static void setItem(Team team, int x, int y, Item item) {
        int key = GridPathfinder.pack(x, y);
        items.computeIfAbsent(team, k -> new IntMap<>()).put(key, item);
        IntSet set = junctions.get(team);
        if (set != null) {
            set.remove(key);
        }
    }

    public static boolean isJunction(Team team, int x, int y) {
        IntSet set = junctions.get(team);
        return set != null && set.contains(GridPathfinder.pack(x, y));
    }

    public static void setJunction(Team team, int x, int y) {
        int key = GridPathfinder.pack(x, y);
        junctions.computeIfAbsent(team, k -> new IntSet()).add(key);
        IntMap<Item> map = items.get(team);
        if (map != null) {
            map.remove(key);
        }
    }

    public static void reset(Team team) {
        items.remove(team);
        junctions.remove(team);
    }

    /** 只清掉一个格子，用于规划回滚。 */
    public static void clearCell(Team team, int x, int y) {
        int key = GridPathfinder.pack(x, y);
        IntMap<Item> map = items.get(team);
        if (map != null) {
            map.remove(key);
        }
        IntSet set = junctions.get(team);
        if (set != null) {
            set.remove(key);
        }
    }

    public static void resetAll() {
        items.clear();
        junctions.clear();
    }

    /**
     * 清掉已经不存在对应传送带/计划的台账项。
     *
     * 长时间游戏里传送带会被拆掉重建，台账只增不减会一直占内存；
     * 定期按“这一格还有没有本队传送带或传送带计划”清理一次即可。
     */
    public static void prune(Team team) {
        IntSet planned = new IntSet();
        for (mindustry.game.Teams.BlockPlan plan : team.data().plans) {
            planned.add(GridPathfinder.pack(plan.x, plan.y));
        }

        IntMap<Item> map = items.get(team);
        if (map != null) {
            IntMap.Keys keys = map.keys();
            while (keys.hasNext) {
                int key = keys.next();
                if (!alive(team, key, planned)) {
                    keys.remove();
                }
            }
        }

        IntSet set = junctions.get(team);
        if (set != null) {
            IntSet.IntSetIterator it = set.iterator();
            while (it.hasNext) {
                int key = it.next();
                if (!alive(team, key, planned)) {
                    it.remove();
                }
            }
        }
    }

    private static boolean alive(Team team, int key, IntSet planned) {
        int x = GridPathfinder.x(key), y = GridPathfinder.y(key);

        var building = Vars.world.build(x, y);
        if (building != null && building.team == team
                && building.block.group == BlockGroup.transportation) {
            return true;
        }
        return planned.contains(key);
    }
}
