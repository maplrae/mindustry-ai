package mindustryai.brain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 矿田选点（纯 Java，可离线测试）。
 *
 * 借鉴 AutoBuild 的“先规划整片矿田，再逐台接带”思路：
 * 现在会一次性从候选里挑出一组钻机位置，彼此留出至少一格走带间隙，
 * 而不是每台钻机单独贪心——否则前一台钻机很容易把后一台的出带口堵死。
 *
 * 这一步只负责“选位置”，地形/建筑校验和传送带布线仍由游戏侧的
 * SimpleBrain + LayoutPlanner 完成。
 */
public final class MiningField {

    /** 一个候选钻机位置：x/y 是 Build.validPlace 用的左下角坐标，score 越高越优先。 */
    public record Site(int x, int y, int score) {
    }

    /** 默认让两台钻机之间留一格，方便各自接传送带。 */
    public static final int DEFAULT_GAP = 1;

    private MiningField() {
    }

    public static List<Site> select(List<Site> candidates, int count, int drillSize) {
        return select(candidates, count, drillSize, DEFAULT_GAP);
    }

    /**
     * 从候选里挑最多 count 个互不冲突的位置。
     * 冲突判定：两台钻机占地之间至少间隔 gap 格（gap=0 表示可以紧贴）。
     */
    public static List<Site> select(List<Site> candidates, int count, int drillSize, int gap) {
        if (candidates == null || candidates.isEmpty() || count <= 0 || drillSize <= 0) {
            return List.of();
        }

        List<Site> sorted = new ArrayList<>(candidates);
        // 分数相同保留原顺序（调用方按由近到远扫描），排序稳定。
        sorted.sort(Comparator.comparingInt(Site::score).reversed());

        List<Site> out = new ArrayList<>(Math.min(count, sorted.size()));
        for (Site site : sorted) {
            if (out.size() >= count) {
                break;
            }
            boolean conflict = false;
            for (Site chosen : out) {
                if (overlaps(site, chosen, drillSize, gap)) {
                    conflict = true;
                    break;
                }
            }
            if (!conflict) {
                out.add(site);
            }
        }
        return out;
    }

    /** 两个钻机位置在给定间隙内是否冲突。 */
    public static boolean overlaps(Site a, Site b, int drillSize, int gap) {
        int ax0 = a.x() - gap, ax1 = a.x() + drillSize - 1 + gap;
        int ay0 = a.y() - gap, ay1 = a.y() + drillSize - 1 + gap;
        int bx0 = b.x(), bx1 = b.x() + drillSize - 1;
        int by0 = b.y(), by1 = b.y() + drillSize - 1;
        return ax0 <= bx1 && ax1 >= bx0 && ay0 <= by1 && ay1 >= by0;
    }
}
