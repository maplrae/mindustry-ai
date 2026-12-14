package mindustryai.brain;

import java.util.function.IntPredicate;

/**
 * 地面可达性（纯 Java，可离线测试）。
 *
 * 用 BFS 从起点出发，只走“可站立”的格子，得到一张可达区域图。
 * 建造 AI 用它排除隔着深水/悬崖的矿点：传送带能画过去，不代表工程单位能走过去施工。
 */
public final class Reachability {

    private Reachability() {
    }

    /**
     * @param width    地图宽（格）
     * @param height   地图高（格）
     * @param starts   起点下标（y * width + x）
     * @param passable 该格是否可以站立/通行
     * @return 每个格子是否可达，长度 width * height
     */
    public static boolean[] compute(int width, int height, int[] starts,
                                    IntPredicate passable) {
        boolean[] seen = new boolean[width * height];
        if (width <= 0 || height <= 0 || starts == null || starts.length == 0) {
            return seen;
        }

        int[] queue = new int[width * height];
        int head = 0;
        int tail = 0;

        for (int start : starts) {
            if (start >= 0 && start < seen.length && !seen[start] && passable.test(start)) {
                seen[start] = true;
                queue[tail++] = start;
            }
        }

        int[] dx = {1, -1, 0, 0};
        int[] dy = {0, 0, 1, -1};

        while (head < tail) {
            int index = queue[head++];
            int x = index % width;
            int y = index / width;

            for (int d = 0; d < 4; d++) {
                int nx = x + dx[d];
                int ny = y + dy[d];
                if (nx < 0 || ny < 0 || nx >= width || ny >= height) {
                    continue;
                }
                int next = ny * width + nx;
                if (seen[next] || !passable.test(next)) {
                    continue;
                }
                seen[next] = true;
                queue[tail++] = next;
            }
        }

        return seen;
    }
}
