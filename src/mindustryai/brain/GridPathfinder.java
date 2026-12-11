package mindustryai.brain;

/**
 * 纯 Java 网格 BFS 寻路，用来规划传送带路线。
 *
 * 原实现直接写在 SimpleBrain 里，绑定了 Tile / Build 等游戏类型，没法离线测试。
 * 这里把算法抽出来：建筑矩形、边界、可放置判断全部由调用方传入，
 * 游戏内传 Build.validPlace，测试里传一个布尔网格即可。
 *
 * 返回的路径从“源建筑一侧”排到“目标建筑一侧”，每个元素是 pack(x, y)。
 */
public final class GridPathfinder {

    /** 判断某个格子能否铺传送带。 */
    public interface CellTest {
        boolean test(int x, int y);
    }

    private static final int UNVISITED = -2;
    private static final int ROOT = -1;

    private GridPathfinder() {
    }

    public static int pack(int x, int y) {
        return (y << 16) | (x & 0xFFFF);
    }

    public static int x(int packed) {
        return (short)(packed & 0xFFFF);
    }

    public static int y(int packed) {
        return (short)(packed >>> 16);
    }

    /**
     * 从目标建筑外侧 BFS 到源建筑外侧。
     *
     * @param maxPath 路径最大长度，超过视为失败，避免绕出超长传送带
     * @return 源侧到目标侧的路径；找不到返回 null
     */
    public static int[] find(int minX, int minY, int maxX, int maxY,
                             int goalX0, int goalY0, int goalX1, int goalY1,
                             int sourceX0, int sourceY0, int sourceX1, int sourceY1,
                             CellTest placeable, int maxPath) {
        if(maxX < minX || maxY < minY){
            return null;
        }

        return new Search(minX, minY, maxX, maxY,
                goalX0, goalY0, goalX1, goalY1,
                sourceX0, sourceY0, sourceX1, sourceY1,
                placeable, maxPath).run();
    }

    private static final class Search {
        private final int minX, minY, maxX, maxY;
        private final int gw;
        private final int goalX0, goalY0, goalX1, goalY1;
        private final int sourceX0, sourceY0, sourceX1, sourceY1;
        private final CellTest placeable;
        private final int maxPath;

        private final int[] parent;
        private final int[] queue;
        private int head, tail;

        Search(int minX, int minY, int maxX, int maxY,
               int goalX0, int goalY0, int goalX1, int goalY1,
               int sourceX0, int sourceY0, int sourceX1, int sourceY1,
               CellTest placeable, int maxPath) {
            this.minX = minX;
            this.minY = minY;
            this.maxX = maxX;
            this.maxY = maxY;
            this.gw = maxX - minX + 1;
            this.goalX0 = goalX0;
            this.goalY0 = goalY0;
            this.goalX1 = goalX1;
            this.goalY1 = goalY1;
            this.sourceX0 = sourceX0;
            this.sourceY0 = sourceY0;
            this.sourceX1 = sourceX1;
            this.sourceY1 = sourceY1;
            this.placeable = placeable;
            this.maxPath = maxPath;

            int total = gw * (maxY - minY + 1);
            parent = new int[total];
            queue = new int[total];
            java.util.Arrays.fill(parent, UNVISITED);
        }

        int[] run() {
            // 从目标建筑四周开始，路径最后会从这些格子流入目标。
            for(int x = goalX0; x <= goalX1; x++){
                seed(x, goalY0 - 1);
                seed(x, goalY1 + 1);
            }
            for(int y = goalY0; y <= goalY1; y++){
                seed(goalX0 - 1, y);
                seed(goalX1 + 1, y);
            }

            int end = -1;
            while(head < tail){
                int node = queue[head++];
                int cx = minX + node % gw;
                int cy = minY + node / gw;

                if(adjacentToSource(cx, cy)){
                    end = node;
                    break;
                }

                // 与原实现一致的扩展顺序：+x、+y、-x、-y。
                expand(node, cx + 1, cy);
                expand(node, cx, cy + 1);
                expand(node, cx - 1, cy);
                expand(node, cx, cy - 1);
            }

            return end == -1 ? null : rebuild(end);
        }

        private void seed(int x, int y) {
            if(x < minX || x > maxX || y < minY || y > maxY){
                return;
            }
            if(inGoal(x, y) || inSource(x, y) || !placeable.test(x, y)){
                return;
            }

            int index = (y - minY) * gw + (x - minX);
            if(parent[index] != UNVISITED){
                return;
            }
            parent[index] = ROOT;
            queue[tail++] = index;
        }

        private void expand(int from, int x, int y) {
            if(x < minX || x > maxX || y < minY || y > maxY){
                return;
            }
            if(inGoal(x, y) || inSource(x, y) || !placeable.test(x, y)){
                return;
            }

            int index = (y - minY) * gw + (x - minX);
            if(parent[index] != UNVISITED){
                return;
            }
            parent[index] = from;
            queue[tail++] = index;
        }

        private int[] rebuild(int end) {
            int length = 0;
            int node = end;
            while(node != ROOT){
                // maxPath 是路径的最大格数：第 maxPath+1 格开始就判失败。
                if(length >= maxPath){
                    return null;
                }
                length++;
                node = parent[node];
            }

            int[] path = new int[length];
            node = end;
            for(int i = 0; i < length; i++){
                int x = minX + node % gw;
                int y = minY + node / gw;
                path[i] = pack(x, y);
                node = parent[node];
            }
            return path;
        }

        private boolean adjacentToSource(int x, int y) {
            return inSource(x + 1, y) || inSource(x, y + 1)
                    || inSource(x - 1, y) || inSource(x, y - 1);
        }

        private boolean inGoal(int x, int y) {
            return x >= goalX0 && x <= goalX1 && y >= goalY0 && y <= goalY1;
        }

        private boolean inSource(int x, int y) {
            return x >= sourceX0 && x <= sourceX1 && y >= sourceY0 && y <= sourceY1;
        }
    }
}
