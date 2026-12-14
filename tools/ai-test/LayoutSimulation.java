import mindustryai.brain.LayoutPlanner;

import java.util.ArrayList;
import java.util.List;

/**
 * 产线布局离线模拟：不启动游戏，只验证布局规则。
 *
 * 覆盖：
 * 1. 两种物品进入同一建筑，线路各自独立、不混线；
 * 2. 不同物品的线相交时不共用格子，也不允许用交叉器把两种物品混在一起；
 * 3. 传送带不会贴着别的建筑的产出面走，会主动绕开；
 * 4. 一台路由器服务多台设备，只拉一条料线；
 * 5. 同物品主干可以用交叉器直行汇流（允许时成功、禁止时绕不过去）；
 * 6. 其它有价值的矿算作额外通行代价，能绕就绕，绕不开时仍能铺过去；
 * 7. 规划结果能渲染成 ASCII，方便人工检查。
 */
public final class LayoutSimulation {

    private static int passed;
    private static int failed;
    private static final List<LayoutImage.Panel> panels = new ArrayList<>();

    public static void main(String[] args) {
        System.out.println("== Mindustry AI 产线布局模拟（不启动游戏进程）==");

        scenarioTwoInputs();
        scenarioCrossing();
        scenarioSameItemMerge();
        scenarioHazardDetour();
        scenarioHub();
        scenarioOreDetour();

        System.out.printf("%n结果：通过 %d 项，失败 %d 项%n", passed, failed);
        if (args.length > 0) {
            try {
                LayoutImage.write(args[0], panels, 2);
                System.out.println("布局图：" + args[0]);
            } catch (Exception error) {
                failed++;
                System.out.println("布局图输出失败：" + error.getMessage());
            }
        }
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** 沙、煤两路进入同一座硅熔炉：两条线各自单物品，末格都接在熔炉上。 */
    private static void scenarioTwoInputs() {
        System.out.println("\n-- 场景 1：沙 + 煤 -> 硅熔炉（两路独立输入）--");

        LayoutPlanner.Board board = new LayoutPlanner.Board(0, 0, 24, 14);
        // 目标：2x2 熔炉
        block(board, 17, 6, 2);
        LayoutPlanner.Lane sand = new LayoutPlanner.Lane("sand", 1, 2, 1, 2, 17, 6, 18, 7);
        LayoutPlanner.Lane coal = new LayoutPlanner.Lane("coal", 1, 10, 1, 10, 17, 6, 18, 7);

        LayoutPlanner.Result sandResult = LayoutPlanner.route(board, sand, 160);
        LayoutPlanner.apply(board, sand, sandResult);
        LayoutPlanner.Result coalResult = LayoutPlanner.route(board, coal, 160);
        LayoutPlanner.apply(board, coal, coalResult);

        check("沙线规划成功", sandResult.ok);
        check("煤线规划成功", coalResult.ok);
        check("沙线只含沙", lineOnly(board, sandResult, "sand"));
        check("煤线只含煤", lineOnly(board, coalResult, "coal"));
        check("两条线不共用传送带", !shareCell(sandResult, coalResult));

        panels.add(new LayoutImage.Panel("场景 1：沙 + 煤 → 硅熔炉",
                "两条单物品线，各走各的", board));
        render(board);
    }

    /** 铜线横穿石墨线：允许直行穿过（改成交叉器），但交叉格不能拐弯、两条线各走各的。 */
    private static void scenarioCrossing() {
        System.out.println("\n-- 场景 2：铜线横穿石墨线（直行穿过，交叉器不混流）--");

        LayoutPlanner.Board board = new LayoutPlanner.Board(0, 0, 24, 14);
        LayoutPlanner.Lane copper = new LayoutPlanner.Lane("copper", 1, 2, 1, 2, 22, 2, 22, 2);
        LayoutPlanner.Lane graphite = new LayoutPlanner.Lane("graphite", 11, 0, 11, 0, 11, 13, 11, 13);

        LayoutPlanner.Result copperResult = LayoutPlanner.route(board, copper, 160);
        LayoutPlanner.apply(board, copper, copperResult);
        LayoutPlanner.Result graphiteResult = LayoutPlanner.route(board, graphite, 160);
        LayoutPlanner.apply(board, graphite, graphiteResult);

        check("铜线规划成功", copperResult.ok);
        check("石墨线直接穿过去", graphiteResult.ok);
        check("交叉器只有一个且在交叉点", junctionCount(graphiteResult) == 1
                && junctionAt(graphiteResult, 11, 2));
        check("石墨线在交叉格两侧都直行", straightThrough(graphiteResult, 11, 2));
        check("除了交叉格，两条线不共用传送带",
                shareExcept(copperResult, graphiteResult, junctionCells(graphiteResult)) == 0);

        // 关掉交叉器时必须绕行：从左侧绕过整条铜线，不产生交叉格。
        LayoutPlanner.Result detour = LayoutPlanner.route(board, graphite, 160, false);
        check("禁止交叉器时改为绕行", detour.ok && junctionCount(detour) == 0);
        check("绕行时不占用铜线格子", detour.ok && disjoint(copperResult, detour));

        panels.add(new LayoutImage.Panel("场景 2：铜线横穿石墨线",
                "交叉器直行，两条线各走各的", board));
        render(board);
    }

    /** 结果里所有交叉格的坐标集合。 */
    private static java.util.Set<String> junctionCells(LayoutPlanner.Result result) {
        java.util.Set<String> cells = new java.util.HashSet<>();
        for (LayoutPlanner.Step step : result.steps) {
            if (step.junction) {
                cells.add(step.x + "," + step.y);
            }
        }
        return cells;
    }

    /** 两条线除了给定的交叉格之外，是否还有共用的格子；返回共用数量。 */
    private static int shareExcept(LayoutPlanner.Result a, LayoutPlanner.Result b,
                                   java.util.Set<String> exempt) {
        java.util.Set<String> cells = new java.util.HashSet<>();
        for (LayoutPlanner.Step step : a.steps) {
            if (!exempt.contains(step.x + "," + step.y)) {
                cells.add(step.x + "," + step.y);
            }
        }
        int shared = 0;
        for (LayoutPlanner.Step step : b.steps) {
            String key = step.x + "," + step.y;
            if (exempt.contains(key)) {
                continue;
            }
            if (!cells.add(key)) {
                shared++;
            }
        }
        return shared;
    }

    /** 交叉格前后两格的方向必须一致，否则物品会被交叉器送到错误方向。 */
    private static boolean straightThrough(LayoutPlanner.Result result, int x, int y) {
        for (int i = 1; i < result.steps.size() - 1; i++) {
            LayoutPlanner.Step step = result.steps.get(i);
            if (step.junction && step.x == x && step.y == y) {
                return result.steps.get(i - 1).rotation == result.steps.get(i + 1).rotation;
            }
        }
        return false;
    }

    /** 同物品主干：允许交叉器时直行汇流，不允许时整列是墙，绕不过去。 */
    private static void scenarioSameItemMerge() {
        System.out.println("\n-- 场景 3：铜线汇入同物品主干（交叉器直行汇流）--");

        LayoutPlanner.Board board = new LayoutPlanner.Board(0, 0, 24, 14);
        // 一条贯通上下的铜主干，把地图切成左右两半。
        for (int y = 0; y < 14; y++) {
            board.belt(11, y, "copper", 1);
        }
        LayoutPlanner.Lane copper = new LayoutPlanner.Lane("copper", 1, 2, 1, 2, 22, 2, 22, 2);

        LayoutPlanner.Result merge = LayoutPlanner.route(board, copper, 160, true);
        LayoutPlanner.apply(board, copper, merge);
        check("允许交叉器时规划成功", merge.ok);
        check("交叉格只有一个且在主干上", junctionCount(merge) == 1 && junctionAt(merge, 11, 2));
        check("只有同物品线被改成交叉器", lineOnly(board, merge, "copper"));

        LayoutPlanner.Result detour = LayoutPlanner.route(board, copper, 160, false);
        check("禁止交叉器时绕不过整列主干", !detour.ok);
        check("禁止交叉器时没有交叉格", junctionCount(detour) == 0);

        panels.add(new LayoutImage.Panel("场景 3：同物品汇流",
                "铜线在主干上放交叉器直行通过", board));
        render(board);
    }

    private static int junctionCount(LayoutPlanner.Result result) {
        int count = 0;
        for (LayoutPlanner.Step step : result.steps) {
            if (step.junction) {
                count++;
            }
        }
        return count;
    }

    private static boolean junctionAt(LayoutPlanner.Result result, int x, int y) {
        for (LayoutPlanner.Step step : result.steps) {
            if (step.junction && step.x == x && step.y == y) {
                return true;
            }
        }
        return false;
    }

    /** 铜线经过石墨压机的产出面：应绕开危险格。 */
    private static void scenarioHazardDetour() {
        System.out.println("\n-- 场景 4：绕过石墨压机的产出面 --");

        LayoutPlanner.Board board = new LayoutPlanner.Board(0, 0, 24, 14);
        // 石墨压机 2x2；它会把石墨吐到四周，铜线不能贴着走。
        block(board, 12, 6, 2);
        block(board, 11, 6, 1);
        block(board, 14, 6, 1);
        block(board, 11, 7, 1);
        block(board, 14, 7, 1);
        block(board, 12, 5, 1);
        block(board, 13, 5, 1);
        block(board, 12, 8, 1);
        block(board, 13, 8, 1);

        LayoutPlanner.Lane copper = new LayoutPlanner.Lane("copper", 1, 8, 1, 8, 22, 8, 22, 8);
        LayoutPlanner.Result result = LayoutPlanner.route(board, copper, 160);
        LayoutPlanner.apply(board, copper, result);

        check("铜线规划成功", result.ok);
        check("没有占用压机产出面", avoids(board, result, new int[][]{
                {12, 8}, {13, 8}, {12, 5}, {13, 5}, {11, 6}, {11, 7}, {14, 6}, {14, 7}}));

        panels.add(new LayoutImage.Panel("场景 4：绕开石墨压机产出面",
                "铜线从下方绕行，避免混入石墨", board));
        render(board);
    }

    /** 铜线穿过有价值的其它矿：能绕就绕（不压矿），整列矿时仍然铺得过去。 */
    private static void scenarioOreDetour() {
        System.out.println("\n-- 场景 6：绕开其它有价值的矿 --");

        LayoutPlanner.Board board = new LayoutPlanner.Board(0, 0, 24, 14);
        // 中间四格是钛/铜之类的其它矿，线路应该从旁边绕过去。
        for (int x = 11; x <= 14; x++) {
            board.penalty(x, 7, 4);
        }
        LayoutPlanner.Lane copper = new LayoutPlanner.Lane("copper", 1, 7, 1, 7, 22, 7, 22, 7);
        LayoutPlanner.Result result = LayoutPlanner.route(board, copper, 160);
        LayoutPlanner.apply(board, copper, result);

        check("矿脉旁边可以绕过去", result.ok);
        check("绕行时避开有价矿", avoids(board, result, new int[][]{
                {11, 7}, {12, 7}, {13, 7}, {14, 7}}));

        // 整列都是矿：绕不开时允许压矿通过，不能因为代价高就判失败。
        LayoutPlanner.Board full = new LayoutPlanner.Board(0, 0, 24, 14);
        for (int x = 11; x <= 14; x++) {
            for (int y = 0; y < 14; y++) {
                full.penalty(x, y, 4);
            }
        }
        LayoutPlanner.Result forced = LayoutPlanner.route(full, copper, 160);
        check("整片矿脉时仍然铺得过去", forced.ok);
        check("绕不开时接受压矿", forced.ok && crossesColumn(forced, 11));

        panels.add(new LayoutImage.Panel("场景 6：绕开其它有价值的矿",
                "蓝色圆点是其它矿，铜线从旁边绕行", board));
        render(board);
    }

    /** 线路是否经过某一列。 */
    private static boolean crossesColumn(LayoutPlanner.Result result, int column) {
        for (LayoutPlanner.Step step : result.steps) {
            if (step.x == column) {
                return true;
            }
        }
        return false;
    }

    /** 一台 1x1 路由器服务多台消费者：只拉一条料线，其余几面直接贴着设备。 */
    private static void scenarioHub() {
        System.out.println("\n-- 场景 5：路由器一对多（一条料线喂 3 台设备）--");

        LayoutPlanner.Board board = new LayoutPlanner.Board(0, 0, 24, 14);
        // 路由器 1x1
        block(board, 12, 6, 1);
        // 三台消费者：上、左、右各一台，下方留出入口接料线。
        block(board, 11, 4, 2);
        block(board, 10, 6, 2);
        block(board, 13, 6, 2);

        LayoutPlanner.Lane copper = new LayoutPlanner.Lane("copper", 1, 10, 1, 10, 12, 6, 12, 6);
        LayoutPlanner.Result result = LayoutPlanner.route(board, copper, 160);
        LayoutPlanner.apply(board, copper, result);

        int served = 0;
        int[][] consumers = {{11, 4}, {10, 6}, {13, 6}};
        for (int[] consumer : consumers) {
            if (touches(12, 6, 1, consumer[0], consumer[1], 2)) {
                served++;
            }
        }

        check("路由器料线规划成功", result.ok);
        check("料线只含铜", lineOnly(board, result, "copper"));
        check("路由器服务 3 台消费者", served == 3);
        check("料线从留出的下方入口接入", endsAdjacentTo(result, 12, 6, 12, 6));

        panels.add(new LayoutImage.Panel("场景 5：路由器一对多",
                "一条铜线喂 3 台设备", board));
        render(board);
    }

    private static boolean touches(int ax, int ay, int asize, int bx, int by, int bsize) {
        int ax0 = ax, ay0 = ay, ax1 = ax + asize - 1, ay1 = ay + asize - 1;
        int bx0 = bx, by0 = by, bx1 = bx + bsize - 1, by1 = by + bsize - 1;
        boolean overlapX = ax0 <= bx1 && ax1 >= bx0;
        boolean overlapY = ay0 <= by1 && ay1 >= by0;
        return (overlapX && (ay1 + 1 == by0 || by1 + 1 == ay0))
                || (overlapY && (ax1 + 1 == bx0 || bx1 + 1 == ax0));
    }

    private static boolean endsAdjacentTo(LayoutPlanner.Result result, int x0, int y0, int x1, int y1) {
        if (!result.ok || result.steps.isEmpty()) {
            return false;
        }
        LayoutPlanner.Step last = result.steps.get(result.steps.size() - 1);
        return last.x >= x0 - 1 && last.x <= x1 + 1 && last.y >= y0 - 1 && last.y <= y1 + 1
                && !(last.x >= x0 && last.x <= x1 && last.y >= y0 && last.y <= y1);
    }

    private static void block(LayoutPlanner.Board board, int x, int y, int size) {
        for (int tx = x; tx < x + size; tx++) {
            for (int ty = y; ty < y + size; ty++) {
                board.block(tx, ty);
            }
        }
    }

    private static boolean lineOnly(LayoutPlanner.Board board, LayoutPlanner.Result result, String item) {
        if (!result.ok) {
            return false;
        }
        for (LayoutPlanner.Step step : result.steps) {
            if (step.junction) {
                continue;
            }
            LayoutPlanner.Cell cell = board.at(step.x, step.y);
            if (cell == null || cell.kind != LayoutPlanner.BELT || !item.equals(cell.item)) {
                return false;
            }
        }
        return true;
    }

    private static boolean shareCell(LayoutPlanner.Result a, LayoutPlanner.Result b) {
        for (LayoutPlanner.Step step : a.steps) {
            for (LayoutPlanner.Step other : b.steps) {
                if (step.x == other.x && step.y == other.y) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean crossesJunction(LayoutPlanner.Board board, LayoutPlanner.Result result) {
        if (!result.ok) {
            return false;
        }
        for (LayoutPlanner.Step step : result.steps) {
            if (step.junction) {
                return true;
            }
        }
        return false;
    }

    /** 两条线路是否完全不相交。 */
    private static boolean disjoint(LayoutPlanner.Result a, LayoutPlanner.Result b) {
        java.util.Set<String> cells = new java.util.HashSet<>();
        for (LayoutPlanner.Step step : a.steps) {
            cells.add(step.x + "," + step.y);
        }
        for (LayoutPlanner.Step step : b.steps) {
            if (!cells.add(step.x + "," + step.y)) {
                return false;
            }
        }
        return true;
    }

    private static boolean avoids(LayoutPlanner.Board board, LayoutPlanner.Result result, int[][] cells) {
        if (!result.ok) {
            return false;
        }
        for (int[] cell : cells) {
            for (LayoutPlanner.Step step : result.steps) {
                if (step.x == cell[0] && step.y == cell[1]) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void render(LayoutPlanner.Board board) {
        StringBuilder legend = new StringBuilder("图例：>v<^ 传送带（朝向），X 交叉器，# 建筑，. 空地");
        System.out.println("  " + legend);

        for (int y = 0; y < board.height; y++) {
            StringBuilder line = new StringBuilder();
            line.append(String.format("%2d ", y));
            for (int x = 0; x < board.width; x++) {
                line.append(LayoutPlanner.glyph(board.at(x, y)));
            }
            System.out.println(line);
        }
    }

    private static void check(String name, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("  [通过] " + name);
        } else {
            failed++;
            System.out.println("  [失败] " + name);
        }
    }
}

