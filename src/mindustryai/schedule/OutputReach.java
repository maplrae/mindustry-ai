package mindustryai.schedule;

import java.util.ArrayDeque;
import java.util.HashSet;

/**
 * 工单 09：工厂出料接通判定（纯 Java，无游戏类型依赖，可离线测试）。
 *
 * 从生产建筑（压机/熔炉/窑炉）四边出发，沿运输建筑的实际流向追踪：
 * - 传送带沿自身朝向走；下一格传送带若正对来向（正面拒收）则此路不通；
 * - 路由器四向分流；
 * - 交叉器只能直行穿过（沿进入方向继续，不能拐弯）；
 * - 传送带桥从带链接的一端跳到另一端，再向除来源方向外的三边扩散；
 * - 台账里明确记录为其它物品的带子不参与追踪；
 * - 路径流进目标建筑（核心）的格子或紧贴目标、朝向目标的那一格即视为已接通。
 *
 * 之前的 {@code SimpleBrain.outputReachesBox} 用"格子是否紧贴核心（含斜角）"当判据，
 * 既漏掉桥带（桥后接回核心被误判成没通，反复重铺长带），又会把贴着核心却朝外走的
 * 带子误判成已通（压机满仓送不出）。这里按真实流向严格判定。
 */
public final class OutputReach {

    /** 网格上的运输建筑种类（AI 只铺这几种；其它运输建筑按死路处理）。 */
    public enum Kind { NONE, CONVEYOR, ROUTER, JUNCTION, BRIDGE }

    /** 只读网格视图（世界格坐标）。 */
    public interface Grid {
        Kind kind(int x, int y);

        /** 传送带朝向 0=+x,1=+y,2=-x,3=-y；非传送带返回 -1。 */
        int rotation(int x, int y);

        /** 桥带链接到哪一格（写进 out[0],out[1]）；无链接返回 false。 */
        boolean bridgeLink(int x, int y, int[] out);

        /** 这一格传送带是否可能运目标产物（台账未知按 true）。 */
        boolean carriesProduct(int x, int y);
    }

    /** 矩形范围（含端点）。 */
    public record Rect(int x0, int y0, int x1, int y1) {
        public boolean contains(int x, int y) {
            return x >= x0 && x <= x1 && y >= y0 && y <= y1;
        }
    }

    /** 最多扩展的格数（防止病态地图上的无限搜索）。 */
    public static final int MAX_STEPS = 1200;

    private OutputReach() {
    }

    /** 从 source 四边出发，顺流追踪是否能到达 target。 */
    public static boolean reaches(Grid grid, Rect source, Rect target) {
        // 建筑直接贴着目标（核心）时，产物会直接倒进目标，不需要传送带。
        if (touches(source, target)) {
            return true;
        }
        ArrayDeque<int[]> queue = new ArrayDeque<>();
        HashSet<Long> seen = new HashSet<>();
        int[] link = new int[2];

        // 种子：贴着 source 四边的运输建筑，d 是离开 source 的移动方向。
        for (int y = source.y0(); y <= source.y1(); y++) {
            seed(grid, queue, seen, source.x1() + 1, y, 0);
            seed(grid, queue, seen, source.x0() - 1, y, 2);
        }
        for (int x = source.x0(); x <= source.x1(); x++) {
            seed(grid, queue, seen, x, source.y1() + 1, 1);
            seed(grid, queue, seen, x, source.y0() - 1, 3);
        }

        int steps = 0;
        while (!queue.isEmpty() && steps++ < MAX_STEPS) {
            int[] cur = queue.poll();
            int x = cur[0], y = cur[1], dir = cur[2];
            Kind kind = Kind.values()[cur[3]];
            for (int d = 0; d < 4; d++) {
                if (!exits(kind, dir, d)) {
                    continue;
                }
                int nx = x + dx(d), ny = y + dy(d);
                if (target.contains(nx, ny)) {
                    return true;
                }
                Kind nk = grid.kind(nx, ny);
                if (nk == Kind.CONVEYOR) {
                    int nr = grid.rotation(nx, ny);
                    if (nr < 0 || !grid.carriesProduct(nx, ny)) {
                        continue;
                    }
                    // 正面拒收：传送带朝向与来向相反，说明它是往这边送料的输入带。
                    if (nr == opposite(d)) {
                        continue;
                    }
                    enqueue(queue, seen, nx, ny, nr, Kind.CONVEYOR);
                } else if (nk == Kind.ROUTER) {
                    enqueue(queue, seen, nx, ny, -1, Kind.ROUTER);
                } else if (nk == Kind.JUNCTION) {
                    // 交叉器直行：进入方向 d 就是离开方向。
                    enqueue(queue, seen, nx, ny, d, Kind.JUNCTION);
                } else if (nk == Kind.BRIDGE) {
                    enterBridge(grid, queue, seen, nx, ny, d, link);
                }
            }
        }
        return false;
    }

    private static void seed(Grid grid, ArrayDeque<int[]> queue, HashSet<Long> seen,
                             int x, int y, int travelDir) {
        Kind k = grid.kind(x, y);
        if (k == Kind.CONVEYOR) {
            int rot = grid.rotation(x, y);
            if (rot < 0 || !grid.carriesProduct(x, y)) {
                return;
            }
            // 正对 source 的输入带（煤线等）不是出料。
            if (rot == opposite(travelDir)) {
                return;
            }
            enqueue(queue, seen, x, y, rot, Kind.CONVEYOR);
        } else if (k == Kind.ROUTER) {
            enqueue(queue, seen, x, y, -1, Kind.ROUTER);
        } else if (k == Kind.JUNCTION) {
            enqueue(queue, seen, x, y, travelDir, Kind.JUNCTION);
        } else if (k == Kind.BRIDGE) {
            // 传送带桥只从"带链接的一端"收货，且不能从链接所在那一侧收货；
            // 无链接的是接收端，只收链接桥送来的物品（不从相邻传送带收货）。
            enterBridge(grid, queue, seen, x, y, travelDir, new int[2]);
        }
    }

    /**
     * 物品进入一格桥带：带链接的一端跳到链接端，再向除来源方向外的三边扩散；
     * 接收端（无链接）直接向除来源方向外的三边扩散。
     */
    private static void enterBridge(Grid grid, ArrayDeque<int[]> queue, HashSet<Long> seen,
                                    int x, int y, int travelDir, int[] link) {
        if (grid.bridgeLink(x, y, link)) {
            // 物品从相邻格（非桥）进入：链接那一侧会被 checkAccept 拒收。
            int entrySide = opposite(travelDir);
            if (dirBetween(x, y, link[0], link[1]) == entrySide) {
                return;
            }
            int lx = link[0], ly = link[1];
            int excluded = dirBetween(lx, ly, x, y);
            enqueue(queue, seen, lx, ly, excluded, Kind.BRIDGE);
        } else {
            // 没有有效链接的桥端是接收端，只收链接桥送来的物品，不从相邻传送带收货。
            return;
        }
    }

    /** 两个矩形是否边相邻（只碰角不算）。 */
    private static boolean touches(Rect a, Rect b) {
        boolean overlapX = a.x0() <= b.x1() && a.x1() >= b.x0();
        boolean overlapY = a.y0() <= b.y1() && a.y1() >= b.y0();
        return (overlapX && (a.y1() + 1 == b.y0() || b.y1() + 1 == a.y0()))
                || (overlapY && (a.x1() + 1 == b.x0() || b.x1() + 1 == a.x0()));
    }

    /** 这一格的运输建筑能否朝 d 方向送出物品。 */
    private static boolean exits(Kind kind, int dir, int d) {
        return switch (kind) {
            case CONVEYOR, JUNCTION -> d == dir;
            // 路由器四向分流；桥带接收端向除"来源方向"外的三边倒料（checkDump 挡回链接桥）。
            case ROUTER -> true;
            case BRIDGE -> d != dir;
            default -> false;
        };
    }

    private static void enqueue(ArrayDeque<int[]> queue, HashSet<Long> seen,
                                int x, int y, int dir, Kind kind) {
        long key = ((long) (x & 0xFFFF) << 32) | ((long) (y & 0xFFFF) << 16)
                | ((long) (kind.ordinal() & 0xF) << 4) | ((dir + 1) & 0xF);
        if (seen.add(key)) {
            queue.add(new int[]{x, y, dir, kind.ordinal()});
        }
    }

    /** 从 (ax,ay) 指向 (bx,by) 的方向；不在同一直线上返回 -1。 */
    private static int dirBetween(int ax, int ay, int bx, int by) {
        if (bx > ax) return 0;
        if (bx < ax) return 2;
        if (by > ay) return 1;
        if (by < ay) return 3;
        return -1;
    }

    private static int opposite(int dir) {
        return (dir + 2) % 4;
    }

    private static int dx(int dir) {
        return switch (dir) {
            case 0 -> 1;
            case 2 -> -1;
            default -> 0;
        };
    }

    private static int dy(int dir) {
        return switch (dir) {
            case 1 -> 1;
            case 3 -> -1;
            default -> 0;
        };
    }
}
