import mindustryai.brain.LayoutPlanner;
import mindustryai.brain.LayoutTactics;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 规则布局 vs 神经网络布局：同一批随机地图、同一套路线规划器，只比较“选哪种摆法”。
 *
 * 场景包含：钻机在左、右侧 1~3 台设备、随机障碍、0~3 条竖线
 * （铜主干是同物品线，允许交叉器直行汇流；石墨线是异类线，只能绕行）。
 * 两种策略都能计算出具体路线；这里统计成功率、服务设备数、布局成本。
 * 成本 = 传送带格数 + 拐弯 x2 + 交叉器 x6 + 分配器 x10 + 未供料设备 x60。
 */
public final class LayoutAiSimulation {

    private static final int WIDTH = 32;
    private static final int HEIGHT = 20;
    private static final int SCENARIOS = 80;
    private static final int FAIL_COST = 250;

    public static void main(String[] args) {
        System.out.println("== Mindustry AI 布局策略对比（不启动游戏进程）==");
        LayoutTactics.trainIfNeeded();
        System.out.printf("布局网络：%d 特征 -> 14 -> 4，留出集准确率 %.0f%%%n",
                LayoutTactics.FEATURES, LayoutTactics.accuracy() * 100f);

        List<Scenario> scenarios = generate(new Random(20261211L), SCENARIOS);

        Result rule = evaluate(scenarios, false);
        Result network = evaluate(scenarios, true);

        System.out.println("\n-- 前 8 个场景的决策 --");
        System.out.printf("%-6s %-24s %-24s%n", "场景", "规则布局", "网络布局");
        for (int i = 0; i < Math.min(8, scenarios.size()); i++) {
            Scenario scenario = scenarios.get(i);
            LayoutTactics.Result r = LayoutTactics.decide(scenario.situation());
            System.out.printf("%-6d %-24s %-24s%n", i + 1,
                    label(scenario, LayoutTactics.rule(scenario.situation())),
                    label(scenario, r.strategy()) + (r.network() ? "" : "(回退)"));
        }

        System.out.println("\n-- 汇总 --");
        System.out.printf("%-10s %-10s %-12s %-12s %-10s%n",
                "策略", "成功率", "总服务设备", "平均成本", "平均耗时格");
        System.out.printf("%-10s %-10s %-12d %-12.1f %-10.1f%n",
                "规则(旧)", rule.success + "/" + SCENARIOS, rule.served,
                rule.totalCost / (float) SCENARIOS, rule.avgLength());
        System.out.printf("%-10s %-10s %-12d %-12.1f %-10.1f%n",
                "神经网络", network.success + "/" + SCENARIOS, network.served,
                network.totalCost / (float) SCENARIOS, network.avgLength());

        System.out.printf("%n与人类规则一致率：网络 %.0f%%，旧规则 %.0f%%%n",
                agreement(scenarios, s -> LayoutTactics.decide(s.situation()).strategy(),
                        s -> LayoutTactics.rule(s.situation())) * 100f,
                agreement(scenarios, s -> LayoutTactics.baselineRule(s.situation()),
                        s -> LayoutTactics.rule(s.situation())) * 100f);
        System.out.printf("网络回退规则 %d 次%n", network.fallbacks);

        System.out.println("\n-- 决策分布 --");
        for (LayoutTactics.Strategy strategy : LayoutTactics.Strategy.values()) {
            System.out.printf("%-8s 规则 %2d 次 / 网络 %2d 次%n", strategy.title,
                    rule.counts[strategy.ordinal()], network.counts[strategy.ordinal()]);
        }

        renderExample(scenarios, args);

        float ruleCost = rule.totalCost / (float) SCENARIOS;
        float networkCost = network.totalCost / (float) SCENARIOS;
        System.out.printf("%n平均成本：规则 %.1f，网络 %.1f%n", ruleCost, networkCost);

        float delta = (ruleCost - networkCost) / Math.max(1f, ruleCost);
        if (Math.abs(delta) < 0.03f) {
            System.out.println("结论：两种布局基本持平。");
        } else if (delta > 0) {
            System.out.printf("结论：神经网络布局平均成本低 %.0f%%，更有优势。%n", delta * 100f);
        } else {
            System.out.printf("结论：规则布局平均成本低 %.0f%%，更有优势。%n", -delta * 100f);
        }
    }

    private static String label(Scenario scenario, LayoutTactics.Strategy strategy) {
        return strategy.title + "（设备 " + scenario.consumers.size() + "）";
    }

    private static Result evaluate(List<Scenario> scenarios, boolean neural) {
        Result result = new Result();
        for (Scenario scenario : scenarios) {
            LayoutTactics.Strategy strategy;
            if (neural) {
                LayoutTactics.Result decision = LayoutTactics.decide(scenario.situation());
                strategy = decision.strategy();
                if (!decision.network()) {
                    result.fallbacks++;
                    result.counts[LayoutTactics.rule(scenario.situation()).ordinal()]++;
                } else {
                    result.counts[strategy.ordinal()]++;
                }
            } else {
                strategy = LayoutTactics.baselineRule(scenario.situation());
                result.counts[strategy.ordinal()]++;
            }

            Outcome outcome = execute(scenario, strategy);
            result.totalCost += outcome.cost;
            result.served += outcome.served;
            result.length += outcome.length;
            if (outcome.success) {
                result.success++;
            }
        }
        return result;
    }

    private static float agreement(List<Scenario> scenarios,
                                   java.util.function.Function<Scenario, LayoutTactics.Strategy> a,
                                   java.util.function.Function<Scenario, LayoutTactics.Strategy> b) {
        int same = 0;
        for (Scenario scenario : scenarios) {
            if (a.apply(scenario) == b.apply(scenario)) {
                same++;
            }
        }
        return same / (float) scenarios.size();
    }

    private static Outcome execute(Scenario scenario, LayoutTactics.Strategy strategy) {
        LayoutPlanner.Board board = scenario.board.copy();
        LayoutPlanner.Box target;
        int served;
        int extraCost;

        if (strategy == LayoutTactics.Strategy.HUB) {
            if (scenario.consumers.size() < 2 || !hubFree(scenario.board, scenario.hub)) {
                return Outcome.fail();
            }
            block(board, scenario.hub);
            target = scenario.hub;
            served = scenario.consumers.size();
            extraCost = 10;
        } else {
            target = scenario.consumers.get(0);
            served = 1;
            extraCost = 0;
        }

        if (strategy == LayoutTactics.Strategy.DIRECT
                && (scenario.foreignLanes > 0 || !scenario.situation.directClear())) {
            return Outcome.fail();
        }

        boolean allowJunction = strategy == LayoutTactics.Strategy.JUNCTION
                || strategy == LayoutTactics.Strategy.HUB;

        LayoutPlanner.Lane lane = new LayoutPlanner.Lane("copper",
                scenario.source.x0, scenario.source.y0, scenario.source.x1, scenario.source.y1,
                target.x0, target.y0, target.x1, target.y1);
        LayoutPlanner.Result route = LayoutPlanner.route(board, lane, 160, allowJunction);
        if (!route.ok) {
            return Outcome.fail();
        }

        int turns = 0;
        int junctions = 0;
        for (int i = 0; i < route.steps.size(); i++) {
            LayoutPlanner.Step step = route.steps.get(i);
            if (step.junction) {
                junctions++;
            }
            if (i > 0 && step.rotation != route.steps.get(i - 1).rotation && !step.junction) {
                turns++;
            }
        }

        int cost = route.steps.size() + turns * 2 + junctions * 6 + extraCost;
        cost += (scenario.consumers.size() - served) * 60;
        LayoutPlanner.apply(board, lane, route);
        return new Outcome(true, served, cost, route.steps.size(), board);
    }

    /** 找一局“旧规则走不通、网络能走通”的地图，把两边的布线并排画出来。 */
    private static void renderExample(List<Scenario> scenarios, String[] args) {
        for (Scenario scenario : scenarios) {
            LayoutTactics.Strategy oldStrategy = LayoutTactics.baselineRule(scenario.situation());
            LayoutTactics.Strategy newStrategy = LayoutTactics.decide(scenario.situation()).strategy();
            if (oldStrategy == newStrategy) {
                continue;
            }

            Outcome oldOutcome = execute(scenario, oldStrategy);
            Outcome newOutcome = execute(scenario, newStrategy);
            if (oldOutcome.success || !newOutcome.success) {
                continue;
            }

            System.out.println("\n-- 示例布线：旧规则走不通，网络走通 --");
            System.out.printf("旧规则选择 %s（失败），网络选择 %s（成功）%n",
                    oldStrategy.title, newStrategy.title);
            System.out.println("左：旧规则（失败，没有布线）    右：网络布局");
            System.out.println("图例：>v<^ 传送带，X 交叉器，# 建筑，. 空地");

            for (int y = 0; y < HEIGHT; y++) {
                StringBuilder line = new StringBuilder();
                line.append(String.format("%2d ", y));
                for (int x = 0; x < WIDTH; x++) {
                    line.append(glyph(oldOutcome.board, x, y));
                }
                line.append("   ");
                for (int x = 0; x < WIDTH; x++) {
                    line.append(glyph(newOutcome.board, x, y));
                }
                System.out.println(line);
            }

            if (args.length > 0) {
                try {
                    LayoutImage.write(args[0], List.of(
                            new LayoutImage.Panel("旧规则：直达（失败）",
                                    "直线被障碍挡住，没有布线", scenario.board.copy()),
                            new LayoutImage.Panel("网络：交叉器（成功）",
                                    "先绕开障碍，再接入设备", newOutcome.board)), 2);
                    System.out.println("布局图：" + args[0]);
                } catch (Exception error) {
                    System.out.println("布局图输出失败：" + error.getMessage());
                }
            }
            return;
        }
        System.out.println("\n（没有找到旧规则失败、网络成功的对照场景）");
    }

    private static char glyph(LayoutPlanner.Board board, int x, int y) {
        return board == null ? '.' : LayoutPlanner.glyph(board.at(x, y));
    }

    private static List<Scenario> generate(Random random, int count) {
        List<Scenario> scenarios = new ArrayList<>();

        for (int i = 0; i < count; i++) {
            LayoutPlanner.Board board = new LayoutPlanner.Board(0, 0, WIDTH, HEIGHT);

            int sy = 2 + random.nextInt(15);
            LayoutPlanner.Box source = new LayoutPlanner.Box(1, sy, 1, sy);
            block(board, source);

            LayoutPlanner.Box hub = new LayoutPlanner.Box(20, 9, 21, 10);
            LayoutPlanner.Box[] cluster = {
                    new LayoutPlanner.Box(20, 6, 21, 7),
                    new LayoutPlanner.Box(18, 9, 19, 10),
                    new LayoutPlanner.Box(22, 9, 23, 10)
            };

            int consumerCount = 1 + random.nextInt(3);
            List<LayoutPlanner.Box> consumers = new ArrayList<>();
            for (int c = 0; c < consumerCount; c++) {
                consumers.add(cluster[c]);
                block(board, cluster[c]);
            }

            // 两成场景把分配器位置堵掉，逼规则和网络都改选别的摆法。
            boolean hubSpace = random.nextFloat() > 0.2f;
            if (!hubSpace) {
                board.block(20, 9);
            }

            int lanes = random.nextInt(4);
            int foreignLanes = 0;
            for (int lane = 0; lane < lanes; lane++) {
                int x = 5 + random.nextInt(11);
                int y0 = 1 + random.nextInt(4);
                int y1 = 14 + random.nextInt(5);
                // 四成是铜主干：同物品线，允许用交叉器直行汇流；其余是石墨异类线，只能绕行。
                boolean sameItem = random.nextFloat() < 0.4f;
                if (!sameItem) {
                    foreignLanes++;
                }
                for (int y = y0; y <= y1; y++) {
                    if (board.at(x, y) != null && board.at(x, y).kind == LayoutPlanner.EMPTY) {
                        board.belt(x, y, sameItem ? "copper" : "graphite", 1);
                    }
                }
            }

            int obstacleTarget = 6 + random.nextInt(18);
            int placed = 0;
            int attempts = 0;
            while (placed < obstacleTarget && attempts++ < 200) {
                int x = 3 + random.nextInt(27);
                int y = 1 + random.nextInt(18);
                int size = random.nextBoolean() ? 1 : 2;
                if (x + size >= WIDTH || y + size >= HEIGHT) {
                    continue;
                }

                LayoutPlanner.Box area = new LayoutPlanner.Box(x, y, x + size - 1, y + size - 1);
                if (overlaps(area, source) || overlaps(area, hub) || anyOverlap(area, consumers)) {
                    continue;
                }

                boolean free = true;
                for (int tx = x; tx <= x + size - 1 && free; tx++) {
                    for (int ty = y; ty <= y + size - 1 && free; ty++) {
                        LayoutPlanner.Cell cell = board.at(tx, ty);
                        free = cell != null && cell.kind == LayoutPlanner.EMPTY;
                    }
                }
                if (!free) {
                    continue;
                }

                block(board, area);
                placed++;
            }

            int blockedCells = placed;
            float blockedRatio = blockedCells / (float) (WIDTH * HEIGHT);
            float distance = Math.abs(source.x0 - hub.x0) + Math.abs(source.y0 - hub.y0);
            boolean directClear = directPathClear(board, source, consumers.get(0));

            LayoutTactics.Situation situation = new LayoutTactics.Situation(
                    distance, foreignLanes, consumerCount, blockedRatio, hubSpace, directClear);
            scenarios.add(new Scenario(board, source, consumers, hub, lanes, situation));
        }

        return scenarios;
    }

    /** 直线是否真的畅通：只看建筑/障碍，异类线由 foreignLanes 单独描述。 */
    private static boolean directPathClear(LayoutPlanner.Board board, LayoutPlanner.Box source,
                                           LayoutPlanner.Box target) {
        int x0 = (source.x0 + source.x1) / 2, y0 = (source.y0 + source.y1) / 2;
        int x1 = (target.x0 + target.x1) / 2, y1 = (target.y0 + target.y1) / 2;
        int steps = Math.max(Math.abs(x1 - x0), Math.abs(y1 - y0));
        if (steps == 0) {
            return true;
        }

        for (int i = 0; i <= steps; i++) {
            int x = Math.round(x0 + (x1 - x0) * i / (float) steps);
            int y = Math.round(y0 + (y1 - y0) * i / (float) steps);
            if (inside(source, x, y) || inside(target, x, y)) {
                continue;
            }
            LayoutPlanner.Cell cell = board.at(x, y);
            if (cell == null || cell.kind == LayoutPlanner.BLOCKED) {
                return false;
            }
        }
        return true;
    }

    private static boolean inside(LayoutPlanner.Box box, int x, int y) {
        return x >= box.x0 && x <= box.x1 && y >= box.y0 && y <= box.y1;
    }

    private static boolean hubFree(LayoutPlanner.Board board, LayoutPlanner.Box hub) {
        for (int x = hub.x0; x <= hub.x1; x++) {
            for (int y = hub.y0; y <= hub.y1; y++) {
                LayoutPlanner.Cell cell = board.at(x, y);
                if (cell == null || cell.kind != LayoutPlanner.EMPTY) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void block(LayoutPlanner.Board board, LayoutPlanner.Box box) {
        for (int x = box.x0; x <= box.x1; x++) {
            for (int y = box.y0; y <= box.y1; y++) {
                board.block(x, y);
            }
        }
    }

    private static boolean overlaps(LayoutPlanner.Box a, LayoutPlanner.Box b) {
        return a.x0 <= b.x1 && a.x1 >= b.x0 && a.y0 <= b.y1 && a.y1 >= b.y0;
    }

    private static boolean anyOverlap(LayoutPlanner.Box area, List<LayoutPlanner.Box> boxes) {
        for (LayoutPlanner.Box box : boxes) {
            if (overlaps(area, box)) {
                return true;
            }
        }
        return false;
    }

    private record Scenario(LayoutPlanner.Board board, LayoutPlanner.Box source,
                            List<LayoutPlanner.Box> consumers, LayoutPlanner.Box hub,
                            int foreignLanes, LayoutTactics.Situation situation) {
    }

    private static final class Outcome {
        final boolean success;
        final int served;
        final int cost;
        final int length;
        final LayoutPlanner.Board board;

        Outcome(boolean success, int served, int cost, int length, LayoutPlanner.Board board) {
            this.success = success;
            this.served = served;
            this.cost = cost;
            this.length = length;
            this.board = board;
        }

        static Outcome fail() {
            return new Outcome(false, 0, FAIL_COST, 0, null);
        }
    }

    private static final class Result {
        int success;
        int served;
        int totalCost;
        int length;
        int fallbacks;
        final int[] counts = new int[LayoutTactics.Strategy.values().length];

        float avgLength() {
            return success == 0 ? 0f : length / (float) success;
        }
    }
}
