package mindustryai.brain;

import java.util.Arrays;

/**
 * 纯 Java 网格 A*，给代打单位的移动用。
 *
 * 原来的代打只会朝鼠标直线移动，遇到墙或水面会一直顶着走。这里实现一个
 * 可离线测试的 8 方向 A*：传入起点、终点和“这格能不能走”的判断，返回
 * 从起点到终点的完整格子路径；搜索范围限制在起点/终点外扩 24 格内。
 *
 * 为了不斜穿墙角，斜向移动要求两个正交邻格都可通行。
 */
public final class UnitPathfinder {

    /** 判断某个格子能否通行。 */
    public interface Passable {
        boolean passable(int x, int y);
    }

    private static final int ORTH = 10, DIAG = 14;
    private static final int MARGIN = 24;

    private UnitPathfinder() {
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
     * @return 从起点到终点的格子路径（含起点和终点）；不可达或超出节点上限时返回 null
     */
    public static int[] find(int startX, int startY, int goalX, int goalY,
                             int worldWidth, int worldHeight, int maxNodes,
                             Passable passable) {
        if(worldWidth <= 0 || worldHeight <= 0 || maxNodes <= 0){
            return null;
        }
        if(!inBounds(startX, startY, worldWidth, worldHeight)
                || !inBounds(goalX, goalY, worldWidth, worldHeight)){
            return null;
        }
        if(!passable.passable(goalX, goalY)){
            return null;
        }

        int minX = Math.max(0, Math.min(startX, goalX) - MARGIN);
        int maxX = Math.min(worldWidth - 1, Math.max(startX, goalX) + MARGIN);
        int minY = Math.max(0, Math.min(startY, goalY) - MARGIN);
        int maxY = Math.min(worldHeight - 1, Math.max(startY, goalY) + MARGIN);

        int width = maxX - minX + 1;
        int height = maxY - minY + 1;
        int total = width * height;

        float[] g = new float[total];
        float[] f = new float[total];
        int[] parent = new int[total];
        boolean[] closed = new boolean[total];

        Arrays.fill(g, Float.POSITIVE_INFINITY);
        Arrays.fill(parent, -1);

        int start = (startY - minY) * width + (startX - minX);
        int goal = (goalY - minY) * width + (goalX - minX);

        int[] heap = new int[Math.min(total, maxNodes) + 16];
        int heapSize = 0;

        g[start] = 0f;
        f[start] = heuristic(startX, startY, goalX, goalY);
        heapPush(heap, heapSize, start, f);
        heapSize++;

        int expanded = 0;
        int[] dirX = {1, 1, 0, -1, -1, -1, 0, 1};
        int[] dirY = {0, 1, 1, 1, 0, -1, -1, -1};

        while(heapSize > 0){
            int node = heapPop(heap, heapSize, f);
            heapSize--;

            if(closed[node]){
                continue;
            }
            closed[node] = true;

            if(node == goal){
                return rebuild(parent, node, start, minX, minY, width);
            }
            if(++expanded > maxNodes){
                return null;
            }

            int cx = minX + node % width;
            int cy = minY + node / width;

            for(int i = 0; i < 8; i++){
                int nx = cx + dirX[i], ny = cy + dirY[i];
                if(nx < minX || nx > maxX || ny < minY || ny > maxY){
                    continue;
                }

                boolean diagonal = dirX[i] != 0 && dirY[i] != 0;
                // 斜向不穿墙角：两个正交邻格必须都能走。
                if(diagonal && (!passable.passable(cx + dirX[i], cy)
                        || !passable.passable(cx, cy + dirY[i]))){
                    continue;
                }
                if(!passable.passable(nx, ny)){
                    continue;
                }

                int index = (ny - minY) * width + (nx - minX);
                if(closed[index]){
                    continue;
                }

                float cost = g[node] + (diagonal ? DIAG : ORTH);
                if(cost < g[index]){
                    g[index] = cost;
                    f[index] = cost + heuristic(nx, ny, goalX, goalY);
                    parent[index] = node;

                    if(heapSize >= heap.length){
                        // 堆满通常意味着搜索范围异常，直接放弃让调用方退回直线移动。
                        return null;
                    }
                    heapPush(heap, heapSize, index, f);
                    heapSize++;
                }
            }
        }

        return null;
    }

    private static int[] rebuild(int[] parent, int node, int start, int minX, int minY, int width) {
        int length = 1;
        int cursor = node;
        while(cursor != start){
            cursor = parent[cursor];
            if(cursor < 0){
                return null;
            }
            length++;
        }

        int[] path = new int[length];
        cursor = node;
        for(int i = length - 1; i >= 0; i--){
            int x = minX + cursor % width;
            int y = minY + cursor / width;
            path[i] = pack(x, y);
            cursor = parent[cursor];
        }
        return path;
    }

    private static boolean inBounds(int x, int y, int width, int height) {
        return x >= 0 && y >= 0 && x < width && y < height;
    }

    private static float heuristic(int x, int y, int goalX, int goalY) {
        int dx = Math.abs(x - goalX), dy = Math.abs(y - goalY);
        return ORTH * Math.max(dx, dy) + (DIAG - ORTH) * Math.min(dx, dy);
    }

    private static void heapPush(int[] heap, int size, int value, float[] f) {
        int index = size;
        heap[index] = value;

        while(index > 0){
            int parent = (index - 1) / 2;
            if(f[heap[parent]] <= f[heap[index]]){
                break;
            }
            int temp = heap[parent];
            heap[parent] = heap[index];
            heap[index] = temp;
            index = parent;
        }
    }

    private static int heapPop(int[] heap, int size, float[] f) {
        int result = heap[0];
        heap[0] = heap[size - 1];

        int index = 0;
        while(true){
            int left = index * 2 + 1, right = left + 1, smallest = index;

            // size 是弹出前的元素个数；弹出后有效区间是 0..size-2。
            if(left < size - 1 && f[heap[left]] < f[heap[smallest]]){
                smallest = left;
            }
            if(right < size - 1 && f[heap[right]] < f[heap[smallest]]){
                smallest = right;
            }
            if(smallest == index){
                break;
            }

            int temp = heap[smallest];
            heap[smallest] = heap[index];
            heap[index] = temp;
            index = smallest;
        }
        return result;
    }
}
