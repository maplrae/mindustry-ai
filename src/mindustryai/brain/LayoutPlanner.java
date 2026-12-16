package mindustryai.brain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 产线布局规划器（纯 Java，可离线测试）。
 *
 * 目标是把“人类的摆法”变成可执行规则：
 * - 一条传送带只负责一种物品，路线按物品登记，避免混线；
 * - 已有传送带允许“直行交叉”：交叉器按来源方向的对面送出物品，
 *   两条线都直行时同物品是汇流、异物品是各走各的，都不会混流；
 *   交叉格不允许拐弯，已有交叉器不碰（只处理计划中的传送带）；
 * - 线路终点必须是紧贴目标建筑的空地，接不上就判失败，不留断头带；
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
    /**
     * 穿过同物品传送带并把那一格改成交叉器的代价。
     *
     * 只对同一物品放行：两种物品在交叉器里直行通过不会混流，同物品汇流更没问题；
     * 不同物品的线仍然一律当墙。
     */
    private static final int CROSS_COST = 6;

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
        /** 额外通行代价：走过有价值的其它矿时加价，让线路尽量绕开。 */
        public int penalty;
        /**
         * 这一格的传送带能不能在交点换成交叉器。
         *
         * 只有“直行”的传送带可以：交叉器把物品从来源方向的对面送出，
         * 拐弯或侧面进料的传送带换成交叉器会把原有物流送错方向、整条线堵死。
         */
        public boolean crossable = true;

        Cell copy() {
            Cell cell = new Cell();
            cell.kind = kind;
            cell.item = item;
            cell.rotation = rotation;
            cell.penalty = penalty;
            cell.crossable = crossable;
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

        /** 标记这一格传送带能不能在交点换成交叉器（见 {@link Cell#crossable}）。 */
        public void crossable(int x, int y, boolean value) {
            Cell cell = at(x, y);
            if (cell != null) {
                cell.crossable = value;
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

        /**
         * 给一格增加通行代价（不阻挡）。用于“别把线铺在有价值的其它矿上”，
         * 绕行代价更低时规划器会主动避开。
         */
        public void penalty(int x, int y, int amount) {
            Cell cell = at(x, y);
            if (cell != null && amount > 0) {
                cell.penalty = Math.max(cell.penalty, amount);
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
     * @param allowJunction true 时允许直行穿过已有传送带，并把那一格改成交叉器：
     *                      同物品是汇流，异物品是各走各的（交叉器按来源方向的对面送出，
     *                      两边都直行就不会混流）。false 时任何已有传送带都当墙，只能绕行。
     *                      交叉格不允许拐弯，这一点两种模式都一样。
     */
    public static Result route(Board board, Lane lane, int maxPath, boolean allowJunction) {
        int w = board.width, h = board.height;
        int cellCount = w * h;
        int stateCount = cellCount * 5;

        // 复用临时数组与堆，避免每次布线都分配几百 KB（远距离矿线尤其明显）。
        int[] dist = scratchDist(stateCount);
        int[] prev = scratchPrev(stateCount);
        Arrays.fill(dist, 0, stateCount, INF);
        Arrays.fill(prev, 0, stateCount, -1);

        IntHeap queue = heap;
        queue.clear();

        // 从目标建筑四周开始，路径最终从这些格子流入目标。
        for (int x = lane.dstX0; x <= lane.dstX1; x++) {
            seed(board, lane, x, lane.dstY0 - 1, allowJunction, dist, queue);
            seed(board, lane, x, lane.dstY1 + 1, allowJunction, dist, queue);
        }
        for (int y = lane.dstY0; y <= lane.dstY1; y++) {
            seed(board, lane, lane.dstX0 - 1, y, allowJunction, dist, queue);
            seed(board, lane, lane.dstX1 + 1, y, allowJunction, dist, queue);
        }

        int goalState = -1;
        while (!queue.isEmpty()) {
            int cost = queue.peekCost();
            int state = queue.popState();
            if (cost > dist[state]) {
                continue;
            }

            int cell = state / 5;
            int cameDir = state % 5;
            int cx = board.minX + cell % w;
            int cy = board.minY + cell / w;

            if (adjacentToSource(lane, cx, cy)) {
                Cell cellData = board.at(cx, cy);
                if (cellData != null && cellData.kind == EMPTY) {
                    goalState = state;
                    break;
                }
            }

            Cell cellData = board.at(cx, cy);
            if (cellData == null) {
                continue;
            }

            // 交叉格只能直行通过：交叉器会把物品按“来源方向的对面”送出，
            // 想在这里拐弯就会把物品送到错误方向，所以只允许直行穿越。
            boolean crossing = allowJunction && cellData.kind == BELT;
            boolean straightOnly = cellData.kind == JUNCTION || crossing;

            // 目标侧的种子格如果本身是“要改成交叉器的传送带”，新线必须从交叉器正对面
            // 进来、再直行进入目标；否则交叉器会把物品直行送过头（实测沙线最后一格
            // 正好落在交叉器上，沙被送向侧面，核心沙一直是 0）。
            int crossingSeedDir = -1;
            if (crossing && cameDir == 4) {
                int exit = directionToLane(lane, cx, cy);
                if (exit < 0) {
                    continue;
                }
                // 回溯一步的方向 = 进入交叉器方向的对面，这样直行出口才指向目标。
                crossingSeedDir = (exit + 2) % 4;
            }

            for (int dir = 0; dir < 4; dir++) {
                if (crossingSeedDir >= 0 && dir != crossingSeedDir) {
                    continue;
                }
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
                // 已有交叉器一律不碰；普通传送带允许直行穿过（改成交叉器），
                // 同物品是汇流，异物品是各走各的——交叉器两边都直行就不会混。
                if (next.kind == JUNCTION) {
                    continue;
                }
                boolean nextCrossing = false;
                int crossCost = 0;
                if (next.kind == BELT) {
                    if (!allowJunction) {
                        continue;
                    }
                    // 只有直行的传送带才能在交点换成交叉器：拐弯或侧面进料的带子换成交叉器
                    // 会把原有物流送错方向、整条线堵死（实测堵到核心 0 铜）。
                    if (!next.crossable) {
                        continue;
                    }
                    // 不要贴着已有交叉器再交叉：一连串交叉器会把一条主干切碎，
                    // 支线再也找不到“干净的传送带格”来分线（实测煤线被切成一串交叉器）。
                    if (nearJunction(board, nx, ny)) {
                        continue;
                    }
                    nextCrossing = true;
                    // 异类线穿越要多花一点：能绕开时优先绕开，减少对既有产线的切割。
                    crossCost = lane.item.equals(next.item) ? CROSS_COST : CROSS_COST + 2;
                }

                int nextCell = (ny - board.minY) * w + (nx - board.minX);
                int nextState = nextCell * 5 + dir;
                int nextCost = cost + costStep + crossCost + Math.max(0, next.penalty);
                if (nextCost < dist[nextState]) {
                    dist[nextState] = nextCost;
                    prev[nextState] = state;
                    queue.push(nextCost, nextState);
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

            // 带物品的格子会被改成交叉器：同物品是汇流，异物品是直行穿过。
            boolean junction = cellData.kind == BELT;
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

    /** 这一格的四邻有没有已有交叉器；贴着交叉器再交叉会把主干切碎。 */
    private static boolean nearJunction(Board board, int x, int y) {
        for (int dir = 0; dir < 4; dir++) {
            Cell neighbor = board.at(x + dx(dir), y + dy(dir));
            if (neighbor != null && neighbor.kind == JUNCTION) {
                return true;
            }
        }
        return false;
    }

    private static void seed(Board board, Lane lane, int x, int y, boolean allowJunction,
                             int[] dist, IntHeap queue) {
        Cell cell = board.at(x, y);
        if (cell == null || cell.kind == BLOCKED) {
            return;
        }
        if (inside(lane, x, y)) {
            return;
        }
        // 不允许交叉时，任何传送带都不能作为起点；交叉器则永远不碰。
        if (cell.kind == BELT && (!allowJunction || !cell.crossable)) {
            return;
        }
        if (cell.kind == JUNCTION) {
            return;
        }

        int state = ((y - board.minY) * board.width + (x - board.minX)) * 5 + 4;
        if (dist[state] > 0) {
            dist[state] = 0;
            queue.push(0, state);
        }
    }

    // ---------------- 复用缓冲，减少 GC 压力 ----------------

    private static int[] distBuf = new int[0];
    private static int[] prevBuf = new int[0];
    private static final IntHeap heap = new IntHeap();

    private static int[] scratchDist(int size) {
        if (distBuf.length < size) {
            distBuf = new int[Math.max(size, distBuf.length * 2)];
        }
        return distBuf;
    }

    private static int[] scratchPrev(int size) {
        if (prevBuf.length < size) {
            prevBuf = new int[Math.max(size, prevBuf.length * 2)];
        }
        return prevBuf;
    }

    /** 最小堆，直接存 (cost, state)，避免每次布线 new 一堆 long[]。 */
    private static final class IntHeap {
        private int[] cost = new int[256];
        private int[] state = new int[256];
        private int size;

        void clear() {
            size = 0;
        }

        boolean isEmpty() {
            return size == 0;
        }

        int peekCost() {
            return cost[0];
        }

        int popState() {
            int out = state[0];
            size--;
            if (size > 0) {
                cost[0] = cost[size];
                state[0] = state[size];
                down(0);
            }
            return out;
        }

        void push(int c, int s) {
            if (size == cost.length) {
                int[] nc = new int[size * 2];
                int[] ns = new int[size * 2];
                System.arraycopy(cost, 0, nc, 0, size);
                System.arraycopy(state, 0, ns, 0, size);
                cost = nc;
                state = ns;
            }
            cost[size] = c;
            state[size] = s;
            up(size);
            size++;
        }

        private void up(int index) {
            while (index > 0) {
                int parent = (index - 1) / 2;
                if (cost[parent] <= cost[index]) {
                    break;
                }
                swap(parent, index);
                index = parent;
            }
        }

        private void down(int index) {
            while (true) {
                int left = index * 2 + 1;
                if (left >= size) {
                    return;
                }
                int right = left + 1;
                int best = right < size && cost[right] < cost[left] ? right : left;
                if (cost[index] <= cost[best]) {
                    return;
                }
                swap(index, best);
                index = best;
            }
        }

        private void swap(int a, int b) {
            int c = cost[a];
            cost[a] = cost[b];
            cost[b] = c;
            int s = state[a];
            state[a] = state[b];
            state[b] = s;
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
        if (y - 1 >= lane.dstY0 && y - 1 <= lane.dstY1 && x >= lane.dstX0 && x <= lane.dstX1) {
            return 3;
        }
        // 最后一格其实没贴着目标：宁可判失败，也不要朝错误方向铺一条断头带。
        return -1;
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
