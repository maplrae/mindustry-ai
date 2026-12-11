package mindustryai.brain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;

/**
 * 产线布局规划器（纯 Java，可离线测试）。
 *
 * 目标是把“人类的摆法”变成可执行规则：
 * - 一条传送带只负责一种物品，路线按物品登记，避免混线；
 * - 两条不同物品的线相交时，在交叉点放交叉器（junction），物品直行通过、不混合；
 * - 传送带不要贴着别的建筑的产出面走，否则会吃到别的物品（由调用方把这类格子标成危险/阻挡）；
 * - 路径尽量直，减少拐弯，拐弯有额外代价。
 *
 * 方向约定：0=+x，1=+y，2=-x，3=-y。
 */
public final class LayoutPlanner {

    public static final int EMPTY = 0;
    public static final int BLOCKED = 1;
    public static final int BELT = 2;
    public static final int JUNCTION = 3;

    private static final int INF = Integer.MAX_VALUE / 4;
    /** 拐弯代价：同样长度下优先走直线。 */
    private static final int TURN_COST = 2;
    /** 穿过别的物品线并改成交叉器的代价。 */
    private static final int JUNCTION_COST = 8;

    private LayoutPlanner() {
    }

    /** 建筑占用的矩形范围（世界坐标，含端点）。 */
    public static final class Box {
        public final int x0, y0, x1, y1;

        public Box(int x0, int y0, int x1, int y1) {
            this.x0 = x0;
            this.y0 = y0;
            this.x1 = x1;
            this.y1 = y1;
        }
    }

    /** 一个格子的占用情况。 */
    public static final class Cell {
        public int kind = EMPTY;
        /** 传送带上运送的物品名；交叉器为 null。 */
        public String item;
        public int rotation;

        Cell copy() {
            Cell cell = new Cell();
            cell.kind = kind;
            cell.item = item;
            cell.rotation = rotation;
            return cell;
        }
    }

    /** 规划用的棋盘；坐标使用世界坐标，边界根据搜索范围创建。 */
    public static final class Board {
        public final int minX, minY, width, height;
        private final Cell[] cells;

        public Board(int minX, int minY, int width, int height) {
            this.minX = minX;
            this.minY = minY;
            this.width = width;
            this.height = height;
            this.cells = new Cell[width * height];
            for (int i = 0; i < cells.length; i++) {
                cells[i] = new Cell();
            }
        }

        public boolean inside(int x, int y) {
            return x >= minX && x < minX + width && y >= minY && y < minY + height;
        }

        public Cell at(int x, int y) {
            if (!inside(x, y)) {
                return null;
            }
            return cells[(y - minY) * width + (x - minX)];
        }

        public void block(int x, int y) {
            Cell cell = at(x, y);
            if (cell != null) {
                cell.kind = BLOCKED;
                cell.item = null;
            }
        }

        public void belt(int x, int y, String item, int rotation) {
            Cell cell = at(x, y);
            if (cell != null) {
                cell.kind = BELT;
                cell.item = item;
                cell.rotation = rotation;
            }
        }

        public void junction(int x, int y) {
            Cell cell = at(x, y);
            if (cell != null) {
                cell.kind = JUNCTION;
                cell.item = null;
                cell.rotation = -1;
            }
        }

        /** 深拷贝，便于对比不同布局策略在同一张地图上的结果。 */
        public Board copy() {
            Board board = new Board(minX, minY, width, height);
            for (int i = 0; i < cells.length; i++) {
                board.cells[i] = cells[i].copy();
            }
            return board;
        }
    }

    /** 一条待规划的线路：从 source 建筑四周出发，流向 target 建筑。 */
    public static final class Lane {
        public final String item;
        public final int srcX0, srcY0, srcX1, srcY1;
        public final int dstX0, dstY0, dstX1, dstY1;

        public Lane(String item, int srcX0, int srcY0, int srcX1, int srcY1,
                    int dstX0, int dstY0, int dstX1, int dstY1) {
            this.item = item;
            this.srcX0 = srcX0;
            this.srcY0 = srcY0;
            this.srcX1 = srcX1;
            this.srcY1 = srcY1;
            this.dstX0 = dstX0;
            this.dstY0 = dstY0;
            this.dstX1 = dstX1;
            this.dstY1 = dstY1;
        }
    }

    /** 路径上的一格：普通传送带，或把已有异类传送带改成交叉器。 */
    public static final class Step {
        public final int x, y;
        public final int rotation;
        /** true 表示这一格已有别的物品的传送带，需要改成交叉器。 */
        public final boolean junction;

        Step(int x, int y, int rotation, boolean junction) {
            this.x = x;
            this.y = y;
            this.rotation = rotation;
            this.junction = junction;
        }
    }

    public static final class Result {
        public final boolean ok;
        public final String note;
        public final List<Step> steps;
        public final int length;

        Result(boolean ok, String note, List<Step> steps) {
            this.ok = ok;
            this.note = note;
            this.steps = steps;
            this.length = steps.size();
        }
    }

    /**
     * 规划一条线路。
     *
     * @param maxPath 传送带格数上限；超过视为失败
     */
    public static Result route(Board board, Lane lane, int maxPath) {
        return route(board, lane, maxPath, true);
    }

    /**
     * 规划一条线路。
     *
     * @param allowJunction true 时允许把异类传送带交叉点改成交叉器；
     *                      false 时把异类线当墙，只能绕行
     */
    public static Result route(Board board, Lane lane, int maxPath, boolean allowJunction) {
        int w = board.width, h = board.height;
        int cellCount = w * h;
        int stateCount = cellCount * 5;

        int[] dist = new int[stateCount];
        int[] prev = new int[stateCount];
        Arrays.fill(dist, INF);
        Arrays.fill(prev, -1);

        PriorityQueue<long[]> queue = new PriorityQueue<>((a, b) -> Long.compare(a[0], b[0]));

        // 从目标建筑四周开始，路径最终从这些格子流入目标。
        for (int x = lane.dstX0; x <= lane.dstX1; x++) {
            seed(board, lane, x, lane.dstY0 - 1, dist, queue);
            seed(board, lane, x, lane.dstY1 + 1, dist, queue);
        }
        for (int y = lane.dstY0; y <= lane.dstY1; y++) {
            seed(board, lane, lane.dstX0 - 1, y, dist, queue);
            seed(board, lane, lane.dstX1 + 1, y, dist, queue);
        }

        int goalState = -1;
        while (!queue.isEmpty()) {
            long[] head = queue.poll();
            int cost = (int) head[0];
            int state = (int) head[1];
            if (cost > dist[state]) {
                continue;
            }

            int cell = state / 5;
            int cameDir = state % 5;
            int cx = board.minX + cell % w;
            int cy = board.minY + cell / w;

            if (adjacentToSource(lane, cx, cy)) {
                Cell cellData = board.at(cx, cy);
                if (cellData != null && (cellData.kind == EMPTY
                        || (cellData.kind == BELT && lane.item.equals(cellData.item)))) {
                    goalState = state;
                    break;
                }
            }

            Cell cellData = board.at(cx, cy);
            if (cellData == null) {
                continue;
            }

            // 异类传送带和交叉器只能直行通过。
            boolean straightOnly = cellData.kind == JUNCTION
                    || (cellData.kind == BELT && !lane.item.equals(cellData.item));

            for (int dir = 0; dir < 4; dir++) {
                if (straightOnly && cameDir != 4 && dir != cameDir) {
                    continue;
                }

                int costStep = 1;
                if (cameDir != 4 && dir != cameDir) {
                    costStep += TURN_COST;
                }

                int nx = cx + dx(dir), ny = cy + dy(dir);
                Cell next = board.at(nx, ny);
                if (next == null || next.kind == BLOCKED) {
                    continue;
                }
                if (inside(lane, nx, ny)) {
                    // 不能把传送带铺进建筑内部。
                    continue;
                }
                if (next.kind == JUNCTION) {
                    if (!allowJunction) {
                        continue;
                    }
                    costStep += 1;
                } else if (next.kind == BELT && !lane.item.equals(next.item)) {
                    if (!allowJunction) {
                        continue;
                    }
                    costStep += JUNCTION_COST;
                }

                int nextCell = (ny - board.minY) * w + (nx - board.minX);
                int nextState = nextCell * 5 + dir;
                int nextCost = cost + costStep;
                if (nextCost < dist[nextState]) {
                    dist[nextState] = nextCost;
                    prev[nextState] = state;
                    queue.add(new long[]{nextCost, nextState});
                }
            }
        }

        if (goalState == -1) {
            return new Result(false, "没有可行路线", List.of());
        }

        // prev 链是“目标侧种子 -> ... -> 源侧终点”，反转后得到源→目标。
        List<Integer> states = new ArrayList<>();
        int cursor = goalState;
        while (cursor != -1) {
            states.add(cursor);
            cursor = prev[cursor];
        }

        List<Step> steps = new ArrayList<>();
        for (int i = 0; i < states.size(); i++) {
            int state = states.get(i);
            int cell = state / 5;
            int x = board.minX + cell % w;
            int y = board.minY + cell / w;
            Cell cellData = board.at(x, y);

            if (cellData == null) {
                return new Result(false, "路径越界", List.of());
            }

            boolean junction = cellData.kind == BELT && !lane.item.equals(cellData.item);
            int rotation;

            if (junction || cellData.kind == JUNCTION) {
                rotation = 0;
            } else if (i + 1 < states.size()) {
                int nextState = states.get(i + 1);
                int nextCell = nextState / 5;
                rotation = direction(board.minX + nextCell % w - x, board.minY + nextCell / w - y);
            } else {
                rotation = directionToLane(lane, x, y);
                if (rotation < 0) {
                    return new Result(false, "最后一格接不上目标", List.of());
                }
            }

            steps.add(new Step(x, y, rotation, junction));
        }

        if (steps.size() > maxPath) {
            return new Result(false, "路径过长 " + steps.size(), List.of());
        }

        return new Result(true, "ok", steps);
    }

    private static void seed(Board board, Lane lane, int x, int y,
                             int[] dist, PriorityQueue<long[]> queue) {
        Cell cell = board.at(x, y);
        if (cell == null || cell.kind == BLOCKED) {
            return;
        }
        if (inside(lane, x, y)) {
            return;
        }
        if (cell.kind == BELT && !lane.item.equals(cell.item)) {
            return;
        }
        if (cell.kind == JUNCTION) {
            return;
        }

        int state = ((y - board.minY) * board.width + (x - board.minX)) * 5 + 4;
        if (dist[state] > 0) {
            dist[state] = 0;
            queue.add(new long[]{0, state});
        }
    }

    private static boolean adjacentToSource(Lane lane, int x, int y) {
        return inSource(lane, x + 1, y) || inSource(lane, x, y + 1)
                || inSource(lane, x - 1, y) || inSource(lane, x, y - 1);
    }

    private static boolean inSource(Lane lane, int x, int y) {
        return x >= lane.srcX0 && x <= lane.srcX1 && y >= lane.srcY0 && y <= lane.srcY1;
    }

    private static boolean inside(Lane lane, int x, int y) {
        return (x >= lane.srcX0 && x <= lane.srcX1 && y >= lane.srcY0 && y <= lane.srcY1)
                || (x >= lane.dstX0 && x <= lane.dstX1 && y >= lane.dstY0 && y <= lane.dstY1);
    }

    private static int directionToLane(Lane lane, int x, int y) {
        if (x + 1 >= lane.dstX0 && x + 1 <= lane.dstX1 && y >= lane.dstY0 && y <= lane.dstY1) {
            return 0;
        }
        if (y + 1 >= lane.dstY0 && y + 1 <= lane.dstY1 && x >= lane.dstX0 && x <= lane.dstX1) {
            return 1;
        }
        if (x - 1 >= lane.dstX0 && x - 1 <= lane.dstX1 && y >= lane.dstY0 && y <= lane.dstY1) {
            return 2;
        }
        return 3;
    }

    private static int dx(int dir) {
        return dir == 0 ? 1 : dir == 2 ? -1 : 0;
    }

    private static int dy(int dir) {
        return dir == 1 ? 1 : dir == 3 ? -1 : 0;
    }

    private static int direction(int dx, int dy) {
        if (dx == 1) {
            return 0;
        }
        if (dy == 1) {
            return 1;
        }
        if (dx == -1) {
            return 2;
        }
        return 3;
    }

    /** 把规划结果写回棋盘，供模拟脚本继续规划下一条线并做 ASCII 渲染。 */
    public static void apply(Board board, Lane lane, Result result) {
        if (!result.ok) {
            return;
        }
        for (Step step : result.steps) {
            Cell cell = board.at(step.x, step.y);
            if (cell == null) {
                continue;
            }
            if (step.junction) {
                board.junction(step.x, step.y);
            } else if (cell.kind == EMPTY) {
                board.belt(step.x, step.y, lane.item, step.rotation);
            }
        }
    }

    /** 统计棋盘上的混合线：同一格出现两种物品是不可能的，这里检查相邻格是否被错误当作同线。 */
    public static int countJunctions(Board board) {
        int count = 0;
        for (int y = 0; y < board.height; y++) {
            for (int x = 0; x < board.width; x++) {
                Cell cell = board.at(board.minX + x, board.minY + y);
                if (cell != null && cell.kind == JUNCTION) {
                    count++;
                }
            }
        }
        return count;
    }

    public static char glyph(Cell cell) {
        if (cell == null || cell.kind == EMPTY) {
            return '.';
        }
        if (cell.kind == BLOCKED) {
            return '#';
        }
        if (cell.kind == JUNCTION) {
            return 'X';
        }
        return switch (cell.rotation) {
            case 0 -> '>';
            case 1 -> 'v';
            case 2 -> '<';
            default -> '^';
        };
    }
}
