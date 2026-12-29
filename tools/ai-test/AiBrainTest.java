import mindustryai.brain.ArmyTactics;
import mindustryai.brain.ArmyTactics.Decision;
import mindustryai.brain.ArmyTactics.Result;
import mindustryai.brain.ArmyTactics.Situation;
import mindustryai.brain.BuildSituation;
import mindustryai.brain.BeltFlow;
import mindustryai.brain.DrillSites;
import mindustryai.brain.GridPathfinder;
import mindustryai.brain.MiningField;
import mindustryai.brain.Reachability;
import mindustryai.brain.TinyNetwork;
import mindustryai.brain.UnitPathfinder;
import mindustryai.act.BuilderPoolRules;
import mindustryai.role.VanillaAiRules;
import mindustryai.server.DeadlockRules;
import mindustryai.schedule.BuildState;
import mindustryai.schedule.BuildPreset;
import mindustryai.schedule.ComponentPriority;
import mindustryai.schedule.CopperBudget;
import mindustryai.schedule.FocusBatch;
import mindustryai.schedule.OutputReach;
import mindustryai.schedule.PowerHysteresis;
import mindustryai.schedule.RetryBackoff;
import mindustryai.schedule.WarnThrottle;
import mindustryai.brain.WorldModel;
import mindustryai.brain.WorldView;

import java.util.List;
import mindustryai.llm.Json;
import mindustryai.llm.LlmHistory;
import mindustryai.llm.LlmIntent;
import mindustryai.llm.LlmPrompts;
import mindustryai.llm.SuggestionLog;
import mindustryai.llm.StrategyFile;
import mindustryai.order.ChatCommand;
import mindustryai.order.Formation;
import mindustryai.order.Order;
import mindustryai.order.OrderBus;
import mindustryai.order.Squad;
import mindustryai.order.SquadManager;

/**
 * 离线 AI 逻辑测试：只跑纯 Java 的 brain 包，不启动 Mindustry 进程。
 * 由项目根目录的 test-ai.ps1 编译并执行，失败时退出码为 1。
 */
public final class AiBrainTest {

    private static int passed;
    private static int failed;

    private AiBrainTest() {
    }

    public static void main(String[] args) throws Exception {
        long start = System.nanoTime();
        System.out.println("== Mindustry AI 离线逻辑测试（不启动游戏进程）==");

        testNetworkBasics();
        testDataset();
        testTraining();
        testDeterminism();
        testTeacherRules();
        testDecisions();
        testBuildSituation();
        testDrillSites();
        testBeltFlow();
        testMiningField();
        testReachability();
        testPathStraight();
        testPathDetour();
        testPathBlocked();
        testPathTouching();
        testPathMaxLength();
        testPack();
        testUnitPathStraight();
        testUnitPathDetour();
        testUnitPathBlocked();
        testUnitPathNoCornerCut();
        testUnitPathNodeLimit();
        testOrderBus();
        testSquads();
        testFormation();
        testChatCommand();
        testChatSetting();
        testJson();
        testLlmIntent();
        testLlmHistory();
        testSuggestionLog();
        testLlmPrompts();
        testStrategyFile();
        testWorldView();
        testWorldModel();
        testBuilderPoolRules();
        testVanillaAiRules();
        testDeadlockRules();
        testSchedulerCore();
        testFocusBatchDispatch();
        testOutputReach();
        testRetryBackoffAndWarnThrottle();
        testProcessingTargets();
        testRuntimeSwitchesPresets();
        testLegacyStagePlan();

        long millis = (System.nanoTime() - start) / 1_000_000;
        endSection();
        System.out.println();
        System.out.println("结果：通过 " + passed + "，失败 " + failed + "，耗时 " + millis + " ms");

        if(failed > 0){
            System.out.println("结论：FAIL");
            System.exit(1);
        }
        System.out.println("结论：PASS");
    }

    private static void testNetworkBasics() {
        section("神经网络基础");
        TinyNetwork net = new TinyNetwork(8, 12, 3, 1L);
        float[] probs = net.predict(new float[8]);

        boolean inRange = probs.length == 3;
        float sum = 0f;
        for(float p : probs){
            sum += p;
            inRange &= p >= 0f && p <= 1f;
        }

        check("输出 3 个概率且都在 [0,1]", inRange);
        check("输出概率和为 1", Math.abs(sum - 1f) < 1e-4f);
        check("输入维度不符会报错", throwsOn(() -> net.predict(new float[7])));
    }

    private static void testDataset() {
        section("合成数据集");
        ArmyTactics.Dataset data = ArmyTactics.dataset(42L, 300);

        boolean shape = data.inputs().length == 300 && data.labels().length == 300;
        boolean featuresInRange = true;
        for(float[] input : data.inputs()){
            if(input.length != ArmyTactics.FEATURES){
                featuresInRange = false;
                continue;
            }
            for(float value : input){
                featuresInRange &= value >= 0f && value <= 1f;
            }
        }

        int[] classCounts = new int[Decision.values().length];
        for(int label : data.labels()){
            if(label >= 0 && label < classCounts.length){
                classCounts[label]++;
            }
        }

        boolean allClasses = true;
        for(int count : classCounts){
            allClasses &= count > 0;
        }

        check("样本数、特征维度正确", shape && featuresInRange);
        check("三种战术都有训练样本（集结 " + classCounts[0] + " / 防守 " + classCounts[1]
                + " / 进攻 " + classCounts[2] + "）", allClasses);
    }

    private static void testTraining() {
        section("神经网络训练");
        long start = System.nanoTime();
        TinyNetwork net = ArmyTactics.train(20261211L);
        long trainMillis = (System.nanoTime() - start) / 1_000_000;

        ArmyTactics.Dataset holdout = ArmyTactics.dataset(777L, 400);
        float accuracy = net.accuracy(holdout.inputs(), holdout.labels());

        System.out.println("  训练耗时 " + trainMillis + " ms，留出集准确率 "
                + Math.round(accuracy * 100f) + "%");
        check("留出集准确率 >= 90%", accuracy >= 0.90f);
        check("惰性网络只训练一次", ArmyTactics.network() == ArmyTactics.network());
    }

    private static void testDeterminism() {
        section("可复现性");
        TinyNetwork a = ArmyTactics.train(9L);
        TinyNetwork b = ArmyTactics.train(9L);
        float[] situation = ArmyTactics.features(new Situation(7, 2, false, true, 0.8f, 0.9f, 600f, 120f));
        float[] pa = a.predict(situation);
        float[] pb = b.predict(situation);

        boolean same = true;
        for(int i = 0; i < pa.length; i++){
            same &= pa[i] == pb[i];
        }
        check("同一随机种子训练结果完全一致", same);
    }

    private static void testTeacherRules() {
        section("规则标签");
        check("6 单位、无威胁、有敌方核心 -> 进攻",
                ArmyTactics.teacher(new Situation(6, 0, false, true, 1f, 1f, 500f, 100f))
                        == Decision.ATTACK);
        check("3 单位、无威胁 -> 集结（兵力不足）",
                ArmyTactics.teacher(new Situation(3, 0, false, true, 1f, 1f, 500f, 100f))
                        == Decision.GATHER);
        check("无敌方核心 -> 集结",
                ArmyTactics.teacher(new Situation(10, 0, false, false, 1f, 1f, 500f, 100f))
                        == Decision.GATHER);
        check("敌人多于我军 -> 防守",
                ArmyTactics.teacher(new Situation(4, 5, false, true, 1f, 1f, 500f, 100f))
                        == Decision.DEFEND);
        check("核心严重受损 -> 防守",
                ArmyTactics.teacher(new Situation(0, 0, true, true, 1f, 0.3f, 500f, 100f))
                        == Decision.DEFEND);
    }

    private static void testDecisions() {
        section("神经网络战术决策");
        Situation clearAttack = new Situation(8, 0, false, true, 0.9f, 0.9f, 800f, 200f);
        Situation overwhelmed = new Situation(4, 6, false, true, 0.8f, 0.9f, 300f, 100f);
        Situation quiet = new Situation(3, 0, false, true, 0.8f, 0.9f, 300f, 100f);
        Situation damaged = new Situation(10, 0, true, true, 0.9f, 0.3f, 500f, 100f);

        check("8 单位无威胁 -> 进攻", ArmyTactics.decide(clearAttack).decision() == Decision.ATTACK);
        check("兵力劣势 -> 防守", ArmyTactics.decide(overwhelmed).decision() == Decision.DEFEND);
        check("兵力不足 -> 集结", ArmyTactics.decide(quiet).decision() == Decision.GATHER);
        check("核心受损 -> 防守", ArmyTactics.decide(damaged).decision() == Decision.DEFEND);

        // 硬性约束：网络再自信也不能违反这些底线。
        check("不会让 2 个单位发起进攻",
                ArmyTactics.decide(new Situation(2, 0, false, true, 1f, 1f, 0f, 0f))
                        .decision() != Decision.ATTACK);
        check("被压制时不会进攻",
                ArmyTactics.decide(new Situation(10, 12, false, true, 1f, 1f, 0f, 0f))
                        .decision() != Decision.ATTACK);
        check("无威胁且核心完好时不会防守",
                ArmyTactics.decide(new Situation(0, 0, false, false, 1f, 1f, 0f, 0f))
                        .decision() != Decision.DEFEND);

        Situation[] cases = {clearAttack, overwhelmed, quiet, damaged};
        int networkUsed = 0;
        for(Situation situation : cases){
            Result result = ArmyTactics.decide(situation);
            if(result.network()){
                networkUsed++;
            }
        }
        check("典型局势中神经网络确实参与决策（" + networkUsed + "/" + cases.length + "）",
                networkUsed > 0);
    }

    private static void testBuildSituation() {
        section("局势建造决策");
        check("敌方空袭、散射炮不足 -> 补对空",
                BuildSituation.decide(new BuildSituation.Inputs(2, 0, 1f, true, false, 4, 1, 500, 200))
                        == BuildSituation.Need.ANTI_AIR);
        check("核心被打、地面来袭、双管不足 -> 补地面防御",
                BuildSituation.decide(new BuildSituation.Inputs(0, 3, 1f, true, true, 1, 6, 500, 200))
                        == BuildSituation.Need.GROUND_DEFENSE);
        check("有吃电建筑但供电不足 -> 补电",
                BuildSituation.decide(new BuildSituation.Inputs(0, 0, 0.4f, true, false, 6, 6, 500, 200))
                        == BuildSituation.Need.POWER);
        check("没有吃电建筑时不急着补电",
                BuildSituation.decide(new BuildSituation.Inputs(0, 0, 0f, false, false, 6, 6, 500, 200))
                        == BuildSituation.Need.NONE);
        check("地面敌人但双管不足 -> 补地面防御",
                BuildSituation.decide(new BuildSituation.Inputs(0, 2, 1f, true, false, 0, 6, 500, 200))
                        == BuildSituation.Need.GROUND_DEFENSE);
        check("硅/石墨短缺 -> 补产线",
                BuildSituation.decide(new BuildSituation.Inputs(0, 0, 1f, true, false, 6, 6, 20, 10))
                        == BuildSituation.Need.ECONOMY);
        check("一切正常 -> 不调整",
                BuildSituation.decide(new BuildSituation.Inputs(0, 0, 1f, true, false, 6, 6, 500, 200))
                        == BuildSituation.Need.NONE);
        check("空袭优先于缺电",
                BuildSituation.decide(new BuildSituation.Inputs(1, 0, 0.2f, true, false, 0, 0, 0, 0))
                        == BuildSituation.Need.ANTI_AIR);
        check("核心被打时防御优先于缺电",
                BuildSituation.decide(new BuildSituation.Inputs(0, 2, 0.2f, true, true, 0, 0, 0, 0))
                        == BuildSituation.Need.GROUND_DEFENSE);
    }

    /** 钻机选点：覆盖矿数、距离、其它矿代价、两种建造目标。 */
    private static void testDrillSites() {
        section("钻机选点");

        DrillSites.Mode output = DrillSites.Mode.OUTPUT;
        DrillSites.Mode efficiency = DrillSites.Mode.EFFICIENCY;

        check("覆盖矿越多分数越高",
                DrillSites.score(output, 4, 0, 10, 4) > DrillSites.score(output, 3, 0, 10, 4));
        check("同样矿数就近优先",
                DrillSites.score(output, 4, 0, 2, 4) > DrillSites.score(output, 4, 0, 20, 4));
        check("压住其它矿要扣分",
                DrillSites.score(output, 4, 2, 2, 4) < DrillSites.score(output, 4, 0, 2, 4));
        check("效率模式更看重距离",
                DrillSites.score(efficiency, 4, 0, 20, 4) < DrillSites.score(output, 4, 0, 20, 4));
        check("效率模式要求至少一半矿",
                DrillSites.score(efficiency, 1, 0, 2, 4) == DrillSites.INVALID
                        && DrillSites.score(efficiency, 2, 0, 2, 4) != DrillSites.INVALID);
        check("产量模式一格矿也可用",
                DrillSites.score(output, 1, 0, 2, 4) != DrillSites.INVALID);
        check("最少矿数", DrillSites.minOre(output, 4) == 1
                && DrillSites.minOre(efficiency, 4) == 2);
        check("设置映射", DrillSites.fromSetting(1) == efficiency
                && DrillSites.fromSetting(0) == output
                && DrillSites.fromSetting(9) == output);
        check("扫描上界随距离下降且不低于实际分数",
                DrillSites.upperBound(output, 4, 2) > DrillSites.upperBound(output, 4, 20)
                        && DrillSites.upperBound(output, 4, 2)
                        >= DrillSites.score(output, 4, 0, 2, 4));
    }

    /** 传送带吞吐与钻机回本：一条主干带几台、多远还算值得铺。 */
    private static void testBeltFlow() {
        section("传送带吞吐");

        check("机械钻一条主干能带 8 台",
                BeltFlow.drillsPerLane(BeltFlow.MECH_RATE) == 8);
        check("气动钻一条主干能带 5 台",
                BeltFlow.drillsPerLane(BeltFlow.PNEUMATIC_RATE) == 5);
        check("激光钻一条主干只能带 1 台",
                BeltFlow.drillsPerLane(BeltFlow.LASER_RATE) == 1);
        check("产出为 0 时至少算 1 台",
                BeltFlow.drillsPerLane(0f) == 1);

        check("机械钻 10 格线约 62.5 秒回本（钻机 12 + 带 10 + 路由器 3）",
                Math.abs(BeltFlow.paybackSeconds(BeltFlow.MECH_RATE, 1, 10) - 62.5f) < 0.01f);
        check("线越长回本越慢",
                BeltFlow.paybackSeconds(BeltFlow.MECH_RATE, 1, 40)
                        > BeltFlow.paybackSeconds(BeltFlow.MECH_RATE, 1, 10));
        check("多台钻机分摊更快回本",
                BeltFlow.paybackSeconds(BeltFlow.MECH_RATE, 4, 40)
                        < BeltFlow.paybackSeconds(BeltFlow.MECH_RATE, 1, 40));
        check("150 秒内回本才值得铺",
                BeltFlow.worthBuilding(BeltFlow.MECH_RATE, 1, 10, 150f)
                        && !BeltFlow.worthBuilding(BeltFlow.MECH_RATE, 1, 90, 150f));
        check("四台钻机共用 40 格主干值得铺",
                BeltFlow.worthBuilding(BeltFlow.MECH_RATE, 4, 40, 150f));
    }

    /** 矿田选点：高分优先、互不重叠、留出走带间隙、数量上限。 */
    private static void testMiningField() {
        section("矿田选点");

        MiningField.Site first = new MiningField.Site(0, 0, 100);
        MiningField.Site overlapping = new MiningField.Site(2, 0, 90);
        MiningField.Site far = new MiningField.Site(5, 0, 80);
        MiningField.Site farther = new MiningField.Site(9, 0, 70);

        java.util.List<MiningField.Site> picked =
                MiningField.select(java.util.List.of(first, overlapping, far, farther), 3, 2);
        check("高分优先", !picked.isEmpty() && picked.get(0) == first);
        check("重叠位置被跳过", !picked.contains(overlapping));
        check("留出走带间隙", picked.size() == 3 && noOverlap(picked, 2, 1));
        check("数量上限", MiningField.select(java.util.List.of(first, far, farther), 2, 2).size() == 2);

        java.util.List<MiningField.Site> tight = MiningField.select(
                java.util.List.of(new MiningField.Site(0, 0, 10), new MiningField.Site(2, 0, 9)),
                2, 2, 0);
        check("gap=0 时允许紧贴", tight.size() == 2);

        check("空输入", MiningField.select(java.util.List.of(), 2, 2).isEmpty()
                && MiningField.select(null, 2, 2).isEmpty());
        check("数量为 0", MiningField.select(java.util.List.of(first), 0, 2).isEmpty());

        java.util.Random random = new java.util.Random(20261214L);
        java.util.List<MiningField.Site> candidates = new java.util.ArrayList<>();
        for (int i = 0; i < 40; i++) {
            candidates.add(new MiningField.Site(random.nextInt(60), random.nextInt(60),
                    random.nextInt(1000)));
        }
        java.util.List<MiningField.Site> field = MiningField.select(candidates, 8, 2);
        check("随机矿田：最多 8 台且互不冲突",
                field.size() <= 8 && noOverlap(field, 2, MiningField.DEFAULT_GAP));
    }

    private static boolean noOverlap(java.util.List<MiningField.Site> sites, int size, int gap) {
        for (int i = 0; i < sites.size(); i++) {
            for (int j = i + 1; j < sites.size(); j++) {
                if (MiningField.overlaps(sites.get(i), sites.get(j), size, gap)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void testReachability() {
        section("地面可达性");

        // 5x5，中间一列（x=2）是墙，左半边可达，右半边不可达。
        boolean[] seen = Reachability.compute(5, 5, new int[]{0}, index -> index % 5 != 2);
        check("起点可达", seen[0]);
        check("墙左侧连通", seen[1] && seen[5] && seen[6]);
        check("墙右侧不可达", !seen[2] && !seen[3] && !seen[4] && !seen[7]);
        check("空起点返回全 false", !Reachability.compute(5, 5, new int[0], i -> true)[0]);
    }

    private static void testPathStraight() {
        section("寻路：直线");
        int[] path = GridPathfinder.find(0, 0, 63, 63,
                30, 18, 30, 20,
                8, 18, 8, 20,
                (x, y) -> true, 96);

        check("直线路径存在", path != null);
        checkPath("直线路径连续且贴合两端", path, 30, 18, 30, 20, 8, 18, 8, 20);
        check("直线路径是最短路线（21 格）", path != null && path.length == 21);
    }

    private static void testPathDetour() {
        section("寻路：绕障");
        int[] path = GridPathfinder.find(0, 0, 63, 39,
                50, 15, 52, 17,
                6, 15, 8, 17,
                (x, y) -> !(x == 30 && y <= 30), 96);

        check("障碍物上方有缺口时能找到绕行路线", path != null);
        checkPath("绕行路径连续且避开障碍", path, 50, 15, 52, 17, 6, 15, 8, 17);
        check("绕行路径比直线更长", path != null && path.length > 42);
    }

    private static void testPathBlocked() {
        section("寻路：完全阻断");
        int[] path = GridPathfinder.find(0, 0, 63, 63,
                50, 25, 52, 27,
                6, 25, 8, 27,
                (x, y) -> x != 30, 96);

        check("整面墙阻断时返回 null", path == null);
    }

    private static void testPathTouching() {
        section("寻路：紧邻目标");
        int[] path = GridPathfinder.find(0, 0, 63, 63,
                10, 10, 12, 12,
                8, 10, 8, 12,
                (x, y) -> true, 96);

        check("目标与钻机只隔一格时路径长度 1", path != null && path.length == 1);
        checkPath("紧邻路径贴合两端", path, 10, 10, 12, 12, 8, 10, 8, 12);
    }

    private static void testPathMaxLength() {
        section("寻路：路径上限");
        int[] path = GridPathfinder.find(0, 0, 63, 63,
                30, 18, 30, 20,
                8, 18, 8, 20,
                (x, y) -> true, 5);

        check("超过路径上限时返回 null", path == null);
    }

    private static void testPack() {
        section("坐标打包");
        check("pack/x/y 可往返", GridPathfinder.x(GridPathfinder.pack(95, 120)) == 95
                && GridPathfinder.y(GridPathfinder.pack(95, 120)) == 120);
    }

    private static void testUnitPathStraight() {
        section("单位寻路：直线");
        boolean[][] blocked = new boolean[32][32];
        int[] path = UnitPathfinder.find(5, 5, 15, 5, 32, 32, 600,
                (x, y) -> !blocked[x][y]);

        check("直线路径存在", path != null);
        check("直线路径含起点和终点", path != null && path.length == 11
                && UnitPathfinder.x(path[0]) == 5 && UnitPathfinder.y(path[0]) == 5
                && UnitPathfinder.x(path[path.length - 1]) == 15
                && UnitPathfinder.y(path[path.length - 1]) == 5);
        checkUnitPath("直线路径连续且不穿障碍", path, blocked);
    }

    private static void testUnitPathDetour() {
        section("单位寻路：绕墙");
        boolean[][] blocked = new boolean[32][32];
        for(int y = 0; y <= 20; y++){
            blocked[10][y] = true;
        }

        int[] path = UnitPathfinder.find(5, 10, 15, 10, 32, 32, 1200,
                (x, y) -> !blocked[x][y]);

        check("墙上方有缺口时能绕过去", path != null);
        check("绕行路径比直线更长", path != null && path.length > 11);
        checkUnitPath("绕行路径连续且不穿墙", path, blocked);
    }

    private static void testUnitPathBlocked() {
        section("单位寻路：完全阻断");
        boolean[][] blocked = new boolean[32][32];
        for(int y = 0; y < 32; y++){
            blocked[10][y] = true;
        }

        int[] path = UnitPathfinder.find(5, 10, 15, 10, 32, 32, 1200,
                (x, y) -> !blocked[x][y]);
        check("整面墙阻断时返回 null", path == null);
    }

    private static void testUnitPathNoCornerCut() {
        section("单位寻路：不穿墙角");
        boolean[][] blocked = new boolean[16][16];
        blocked[6][5] = true;
        blocked[5][6] = true;

        int[] path = UnitPathfinder.find(5, 5, 6, 6, 16, 16, 600,
                (x, y) -> !blocked[x][y]);
        check("可以绕过被堵住的斜角", path != null);
        checkUnitPath("路径不会从一个角斜穿过去", path, blocked);
    }

    private static void testUnitPathNodeLimit() {
        section("单位寻路：节点上限");
        boolean[][] blocked = new boolean[32][32];
        int[] path = UnitPathfinder.find(2, 2, 28, 28, 32, 32, 1,
                (x, y) -> !blocked[x][y]);
        check("展开节点超限时返回 null", path == null);
    }

    /** 校验单位路径：8 方向连续、避开障碍、不斜穿墙角。 */
    private static void checkUnitPath(String name, int[] path, boolean[][] blocked) {
        if(path == null || path.length == 0){
            check(name, false);
            return;
        }

        boolean valid = true;
        for(int i = 0; i < path.length; i++){
            int x = UnitPathfinder.x(path[i]), y = UnitPathfinder.y(path[i]);
            if(x < 0 || y < 0 || x >= blocked.length || y >= blocked[0].length || blocked[x][y]){
                valid = false;
            }

            if(i + 1 < path.length){
                int nx = UnitPathfinder.x(path[i + 1]), ny = UnitPathfinder.y(path[i + 1]);
                int dx = nx - x, dy = ny - y;
                if(Math.abs(dx) > 1 || Math.abs(dy) > 1 || (dx == 0 && dy == 0)){
                    valid = false;
                }
                if(dx != 0 && dy != 0){
                    // 斜向移动时两个正交邻格必须可通行。
                    int ax = x + dx, ay = y + dy;
                    if(ax < 0 || ay < 0 || ax >= blocked.length || ay >= blocked[0].length
                            || blocked[x + dx][y] || blocked[x][y + dy]){
                        valid = false;
                    }
                }
            }
        }
        check(name, valid);
    }

    private static void checkPath(String name, int[] path,
                                  int goalX0, int goalY0, int goalX1, int goalY1,
                                  int sourceX0, int sourceY0, int sourceX1, int sourceY1) {
        if(path == null || path.length == 0){
            check(name, false);
            return;
        }

        boolean adjacentToSource = false;
        int firstX = GridPathfinder.x(path[0]), firstY = GridPathfinder.y(path[0]);
        for(int[] delta : new int[][]{{1, 0}, {0, 1}, {-1, 0}, {0, -1}}){
            if(inBox(firstX + delta[0], firstY + delta[1], sourceX0, sourceY0, sourceX1, sourceY1)){
                adjacentToSource = true;
            }
        }

        int lastX = GridPathfinder.x(path[path.length - 1]);
        int lastY = GridPathfinder.y(path[path.length - 1]);
        boolean adjacentToGoal = false;
        for(int[] delta : new int[][]{{1, 0}, {0, 1}, {-1, 0}, {0, -1}}){
            if(inBox(lastX + delta[0], lastY + delta[1], goalX0, goalY0, goalX1, goalY1)){
                adjacentToGoal = true;
            }
        }

        boolean continuous = true;
        boolean outside = true;
        for(int i = 0; i < path.length; i++){
            int x = GridPathfinder.x(path[i]), y = GridPathfinder.y(path[i]);
            outside &= !inBox(x, y, goalX0, goalY0, goalX1, goalY1)
                    && !inBox(x, y, sourceX0, sourceY0, sourceX1, sourceY1);

            if(i + 1 < path.length){
                int nx = GridPathfinder.x(path[i + 1]), ny = GridPathfinder.y(path[i + 1]);
                continuous &= Math.abs(nx - x) + Math.abs(ny - y) == 1;
            }
        }

        check(name, adjacentToSource && adjacentToGoal && continuous && outside);
    }

    private static boolean inBox(int x, int y, int x0, int y0, int x1, int y1) {
        return x >= x0 && x <= x1 && y >= y0 && y <= y1;
    }

    private static boolean throwsOn(Runnable action) {
        try{
            action.run();
            return false;
        }catch(RuntimeException error){
            return true;
        }
    }

    /** 指令优先级、TTL、编队/全队回落、取消与非法参数。 */
    private static void testOrderBus() {
        section("指令总线");
        OrderBus.resetAll();
        int team = 200;
        int other = 201;

        Order ai = Order.ai(Order.Type.ATTACK_MOVE, 1, 100f, 100f, 5f, 0f);
        check("AI 指令可以提交", OrderBus.submit(team, ai));
        check("AI 指令能被取到", OrderBus.current(team, 1, 0f) == ai);

        Order player = Order.player(Order.Type.HOLD, 1, 10f, 10f, 1f);
        check("玩家指令覆盖 AI", OrderBus.submit(team, player)
                && OrderBus.current(team, 1, 1f) == player);

        Order ai2 = Order.ai(Order.Type.MOVE, 1, 5f, 5f, 5f, 2f);
        check("AI 不能覆盖玩家指令", !OrderBus.submit(team, ai2)
                && OrderBus.current(team, 1, 2f) == player);

        Order ai3 = Order.ai(Order.Type.MOVE, 2, 0f, 0f, 5f, 0f);
        OrderBus.submit(team, ai3);
        check("AI 指令未到 TTL 仍有效", OrderBus.current(team, 2, 4.9f) == ai3);
        check("AI 指令超过 TTL 自动失效", OrderBus.current(team, 2, 5.1f) == null);
        check("玩家指令永不过期", OrderBus.current(team, 1, 999f) == player);

        Order all = Order.player(Order.Type.RALLY, Order.ALL_SQUADS, 50f, 50f, 10f);
        OrderBus.submit(team, all);
        check("没编队指令时回落到全队指令", OrderBus.current(team, 3, 10f) == all);

        Order squad3 = Order.player(Order.Type.HOLD, 3, 1f, 2f, 10f);
        OrderBus.submit(team, squad3);
        check("编队指令优先于全队指令", OrderBus.current(team, 3, 10f) == squad3);
        check("exact 不回落到全队", OrderBus.exact(team, 4, 10f) == null);

        Order cancel = Order.player(Order.Type.CANCEL, 3, Order.NO_POSITION,
                Order.NO_POSITION, 10f);
        OrderBus.submit(team, cancel);
        check("取消只清指定编队", OrderBus.exact(team, 3, 10f) == null
                && OrderBus.current(team, 3, 10f) == all);

        Order stance = Order.playerStance(Order.Stance.DEFENSIVE, 10f);
        OrderBus.submit(team, stance);
        check("姿态被记录", OrderBus.stance(team) == Order.Stance.DEFENSIVE);
        check("姿态指令不占编队槽位", OrderBus.exact(team, 1, 10f) == player);
        check("姿态不覆盖全队指令", OrderBus.current(team, 3, 10f) == all);
        Order llmStance = new Order(Order.Type.STANCE, Order.ALL_SQUADS,
                Order.NO_POSITION, Order.NO_POSITION, Order.NO_UNIT,
                Order.Stance.AGGRESSIVE, Order.Source.LLM, 5f, 20f);
        check("AI/LLM 姿态不能覆盖玩家姿态",
                !OrderBus.submit(team, llmStance)
                        && OrderBus.stance(team, 21f) == Order.Stance.DEFENSIVE);
        int timed = 202;
        Order timedStance = new Order(Order.Type.STANCE, Order.ALL_SQUADS,
                Order.NO_POSITION, Order.NO_POSITION, Order.NO_UNIT,
                Order.Stance.AGGRESSIVE, Order.Source.LLM, 5f, 20f);
        OrderBus.submit(timed, timedStance);
        check("LLM 姿态有效期内生效", OrderBus.stance(timed, 24.9f) == Order.Stance.AGGRESSIVE);
        check("LLM 姿态过期回到均衡", OrderBus.stance(timed, 25.1f) == Order.Stance.BALANCED);

        check("teamId 越界被拒", !OrderBus.submit(-1, ai));
        check("squad 越界会被夹到 1~4",
                new Order(Order.Type.MOVE, 9, 0f, 0f, -1, null, null, 0f, 0f).squad == 4);
        check("指令按队伍隔离", OrderBus.current(other, 1, 10f) == null);
        Order teamA = Order.player(Order.Type.ATTACK_MOVE, 1, 1f, 1f, 10f);
        Order teamB = Order.player(Order.Type.RETREAT, 1, 2f, 2f, 10f);
        OrderBus.submit(100, teamA);
        OrderBus.submit(101, teamB);
        check("双方托管时同编队号互不串",
                OrderBus.current(100, 1, 10f) == teamA
                        && OrderBus.current(101, 1, 10f) == teamB);
        check("接受/拒绝都有计数",
                OrderBus.acceptedCount() > 0 && OrderBus.rejectedCount() > 0);

        OrderBus.resetAll();
    }

    /** 编队归属、换队、阵亡清理与队长。 */
    private static void testSquads() {
        section("编队管理");
        SquadManager.resetAll();
        int team = 210;

        Squad s1 = SquadManager.assign(team, 1, 101);
        Squad s2 = SquadManager.assign(team, 2, 102);
        check("编队 1/2 各有 1 个单位", s1.size() == 1 && s2.size() == 1);
        check("队长是第一个单位", s1.leaderId() == 101);

        SquadManager.assign(team, 2, 101);
        check("换队会从原编队移除", s1.isEmpty() && SquadManager.squadIndex(101) == 2);

        SquadManager.release(102);
        check("移除单位后编队变小", s2.size() == 1 && SquadManager.squadIndex(102) == 0);

        SquadManager.assign(team, 3, 103);
        SquadManager.assign(team, 4, 104);
        check("活跃编队数量", SquadManager.activeSquads(team) == 3);
        check("总人数", SquadManager.total(team) == 3);

        s2.leader(999);
        check("队长只能是自己编队成员", s2.leaderId() == 101);

        SquadManager.clearTeam(team);
        check("清空队伍后人数为 0", SquadManager.total(team) == 0);
        SquadManager.resetAll();
    }

    /** 队形偏移：横线对称、纵队前后、楔形左右交替。 */
    private static void testFormation() {
        section("编队队形");

        float[] none = Formation.offset(Formation.NONE, 3, 5, 1f, 0f, 24f);
        check("无队形不偏移", none[0] == 0f && none[1] == 0f);

        float[] lineLeft = Formation.offset(Formation.LINE, 0, 3, 1f, 0f, 24f);
        float[] lineRight = Formation.offset(Formation.LINE, 2, 3, 1f, 0f, 24f);
        check("横线左右对称", Math.abs(lineLeft[1] + 24f) < 1e-3f
                && Math.abs(lineRight[1] - 24f) < 1e-3f
                && Math.abs(lineLeft[0]) < 1e-3f);

        float[] column = Formation.offset(Formation.COLUMN, 2, 3, 1f, 0f, 24f);
        check("纵队沿前进方向后撤", Math.abs(column[0] + 48f) < 1e-3f
                && Math.abs(column[1]) < 1e-3f);

        float[] wedgeLeft = Formation.offset(Formation.WEDGE, 1, 3, 1f, 0f, 24f);
        float[] wedgeRight = Formation.offset(Formation.WEDGE, 2, 3, 1f, 0f, 24f);
        check("楔形左右交替", wedgeLeft[1] > 0f && wedgeRight[1] < 0f
                && Math.abs(wedgeLeft[0] - wedgeRight[0]) < 1e-3f);

        float[] zeroDir = Formation.offset(Formation.COLUMN, 1, 3, 0f, 0f, 24f);
        check("零方向也有稳定偏移", Math.abs(zeroDir[0] + 24f) < 1e-3f);
    }

    /** 聊天指令：英文、中文别名、姿态/队形参数、非法输入。 */
    private static void testChatCommand() {
        section("聊天指令");

        check("/ai attack", ChatCommand.parse("/ai attack").action() == ChatCommand.Action.ATTACK);
        check("/ai 防守", ChatCommand.parse("/ai 防守").action() == ChatCommand.Action.DEFEND);
        check("/ai follow", ChatCommand.parse("/ai follow").action() == ChatCommand.Action.FOLLOW);
        check("/ai 采矿", ChatCommand.parse("/ai 采矿").action() == ChatCommand.Action.MINE);
        check("/ai status", ChatCommand.parse("/ai status").action() == ChatCommand.Action.STATUS);

        ChatCommand.Result stance = ChatCommand.parse("/ai stance 保守");
        check("/ai stance 保守", stance.handled()
                && stance.action() == ChatCommand.Action.STANCE
                && stance.stance() == Order.Stance.DEFENSIVE);

        ChatCommand.Result formation = ChatCommand.parse("/ai formation 楔形");
        check("/ai formation 楔形", formation.handled()
                && formation.action() == ChatCommand.Action.FORMATION
                && formation.formation() == Formation.WEDGE);

        check("普通聊天不处理", !ChatCommand.parse("hello").handled());
        check("未知子命令不处理", !ChatCommand.parse("/ai unknown").handled());
        check("姿态参数错误不处理", !ChatCommand.parse("/ai stance 乱写").handled());
        check("动作多余参数不触发", !ChatCommand.parse("/ai attack 5").handled()
                && !ChatCommand.parse("/ai stance 保守 多余").handled());
        check("指令前缀必须独立", !ChatCommand.parse("/aifoo").handled()
                && ChatCommand.parseSetting("/aibuild off") == null);
        check("空消息不处理", !ChatCommand.parse(null).handled());
    }

    /** 配置类指令：/ai miners 4、/ai build off、中文键；动作指令不会被当成配置。 */
    private static void testChatSetting() {
        section("聊天设置");

        ChatCommand.Setting miners = ChatCommand.parseSetting("/ai miners 4");
        check("/ai miners 4", miners != null && miners.key().equals("miners")
                && miners.value().equals("4"));

        ChatCommand.Setting build = ChatCommand.parseSetting("/ai build off");
        check("/ai build off", build != null && build.key().equals("build")
                && build.value().equals("off"));

        ChatCommand.Setting chinese = ChatCommand.parseSetting("/ai 军队 8");
        check("中文键与中文开关", chinese != null && chinese.key().equals("army")
                && chinese.value().equals("8")
                && ChatCommand.parseSetting("/ai 扩张 关") != null);

        ChatCommand.Setting mode = ChatCommand.parseSetting("/ai mode efficiency");
        check("建造模式", mode != null && mode.key().equals("mode")
                && mode.value().equals("efficiency")
                && ChatCommand.parseSetting("/ai 模式 产量") != null);

        check("动作指令不算配置", ChatCommand.parseSetting("/ai attack") == null
                && ChatCommand.parseSetting("/ai stance 保守") == null);
        check("非法取值被拒", ChatCommand.parseSetting("/ai build 也许") == null
                && ChatCommand.parseSetting("/ai miners 很多") == null
                && ChatCommand.parseSetting("/ai miners 100") == null
                && ChatCommand.parseSetting("/ai mode 随便") == null);
        check("普通聊天不算配置", ChatCommand.parseSetting("hello") == null
                && ChatCommand.parseSetting(null) == null);

        // 工单 06：预设与组件开关命令
        ChatCommand.Setting preset = ChatCommand.parseSetting("/ai preset economy-only");
        check("/ai preset economy-only", preset != null && preset.key().equals("preset")
                && preset.value().equals("economy-only"));
        check("/ai 预设 全军工", ChatCommand.parseSetting("/ai 预设 全军工") != null
                && ChatCommand.parseSetting("/ai preset full-military") != null);
        check("未知预设被拒", ChatCommand.parseSetting("/ai preset nope") == null);
        ChatCommand.Setting comp = ChatCommand.parseSetting("/ai component power off");
        check("/ai component power off", comp != null
                && comp.key().equals("component:power") && comp.value().equals("off"));
        check("/ai 组件 电力 关", ChatCommand.parseSetting("/ai 组件 电力 关") != null
                && ChatCommand.parseSetting("/ai component mining on") != null);
        check("未知组件/非法开关被拒", ChatCommand.parseSetting("/ai component nope on") == null
                && ChatCommand.parseSetting("/ai component power maybe") == null
                && ChatCommand.parseSetting("/ai component power") == null);
    }

    /** 极简 JSON：对象、数组、转义、代码块围栏、非法输入。 */
    private static void testJson() {
        section("LLM JSON 解析");

        java.util.Map<String, Object> obj = Json.object(
                Json.parse("{\"a\":1,\"b\":\"x\\n\",\"c\":true,\"d\":[1,2]}"));
        check("对象/数字/字符串", Json.number(obj, "a", 0) == 1
                && Json.string(obj, "b", "").equals("x\n"));
        check("布尔/数组", Json.bool(obj, "c", false)
                && obj.get("d") instanceof java.util.List<?>);

        check("代码块围栏", "attack".equals(Json.object(
                Json.parseLenient("```json\n{\"action\":\"attack\"}\n```")).get("action")));
        check("前后说明文字", Json.parseLenient("好的：{\"a\":1} 完成") instanceof java.util.Map);
        check("非法 JSON 抛错", throwsOn(() -> Json.parse("{")));
    }

    /** LLM 意图：动作别名、默认值、非法输出与坐标限制。 */
    private static void testLlmIntent() {
        section("LLM 意图");

        LlmIntent.Result attack = LlmIntent.parse(
                "{\"action\":\"attack\",\"squad\":2,\"x\":100,\"y\":200,\"reason\":\"推进\"}");
        check("解析进攻意图", attack.ok()
                && attack.action() == LlmIntent.Action.ATTACK_MOVE
                && attack.squad() == 2 && attack.hasPosition());

        LlmIntent.Result hold = LlmIntent.parse("```json\n{\"action\":\"defend\"}\n```");
        check("防守别名且可无坐标", hold.ok()
                && hold.action() == LlmIntent.Action.HOLD && !hold.hasPosition());

        LlmIntent.Result stance = LlmIntent.parse("{\"action\":\"stance\",\"stance\":\"defensive\"}");
        check("姿态参数", stance.ok() && stance.stance() == Order.Stance.DEFENSIVE);

        check("未知动作被拒", !LlmIntent.parse("{\"action\":\"build_wall\"}").ok());

        LlmIntent.Result clamped = LlmIntent.parse(
                "{\"action\":\"attack\",\"squad\":9,\"x\":1e9,\"y\":0}");
        check("squad 夹取与坐标限制", clamped.ok()
                && clamped.squad() == 4 && clamped.x() <= 100000f);

        check("空回复被拒", !LlmIntent.parse("").ok());
    }

    /** 多轮上下文：成对裁剪、清空、上限 0。 */
    private static void testLlmHistory() {
        section("LLM 上下文");

        LlmHistory history = new LlmHistory(4);
        history.add("a", "b");
        history.add("c", "d");
        check("保留两轮", history.size() == 4);

        history.add("e", "f");
        check("超出上限成对裁剪", history.size() == 4
                && history.messages().get(0).content().equals("c")
                && history.messages().get(3).content().equals("f"));

        history.clear();
        check("清空上下文", history.size() == 0);

        LlmHistory none = new LlmHistory(0);
        none.add("x", "y");
        check("上限 0 不保存", none.size() == 0);
    }

    /** 建议历史：待处理、采纳/拒绝计数、上限裁剪、清空。 */
    private static void testSuggestionLog() {
        section("LLM 建议历史");

        SuggestionLog log = new SuggestionLog(3);
        LlmIntent.Result hold = LlmIntent.parse("{\"action\":\"hold\",\"reason\":\"守住\"}");

        SuggestionLog.Entry first = log.add(hold, 1f);
        check("待处理建议", log.lastPending() == first);

        check("采纳计数", log.markApplied(first.id())
                && log.appliedCount() == 1 && log.total() == 1);

        SuggestionLog.Entry second = log.add(hold, 2f);
        check("拒绝计数", log.markRejected(second.id())
                && log.rejectedCount() == 1);
        check("重复标记无效", !log.markApplied(first.id()));

        log.add(hold, 3f);
        log.add(hold, 4f);
        log.add(hold, 5f);
        check("历史上限裁剪", log.recent(10).size() == 3);

        log.clear();
        check("清空建议", log.total() == 0 && log.recent(3).isEmpty());
    }

    /** prompt 模板：中英文都包含动作列表与格式约束。 */
    private static void testLlmPrompts() {
        section("LLM prompt");

        check("中文模板", LlmPrompts.system("zh").contains("attack")
                && LlmPrompts.system("zh").contains("JSON"));
        check("英文模板", LlmPrompts.system("en").contains("JSON object")
                && LlmPrompts.isEnglish("en"));
        check("用户消息模板", LlmPrompts.user("zh", "局势A", "守住").contains("局势A")
                && LlmPrompts.user("en", "Situation A", "hold").contains("Situation A"));
        check("建议模板", LlmPrompts.suggestionUser("zh", "X").contains("最关键")
                && LlmPrompts.suggestionSuffix("en").contains("automatic"));
        check("策略后缀", LlmPrompts.strategySuffix("zh", "先补电").contains("先补电")
                && LlmPrompts.strategySuffix("en", " ").isEmpty());
    }

    /** 策略文件：读取、去空白、超长截断、空文件与不存在都返回空串。 */
    private static void testStrategyFile() throws Exception {
        section("策略文件");

        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("mindustry-ai-test");
        java.nio.file.Path file = dir.resolve("strategy.md");

        check("文件不存在返回空", StrategyFile.load(file).isEmpty());

        java.nio.file.Files.writeString(file, "  先补电，再进攻  ");
        check("读取并去空白", StrategyFile.load(file).equals("先补电，再进攻"));

        java.nio.file.Files.writeString(file, "0123456789");
        check("超长截断", StrategyFile.load(file, 4).equals("0123…"));

        java.nio.file.Files.writeString(file, "   ");
        check("空文件返回空", StrategyFile.load(file).isEmpty());

        java.nio.file.Files.deleteIfExists(file);
        java.nio.file.Files.deleteIfExists(dir);
    }

    /** WorldView：16 维、夹取、缺失补 0、占比。 */
    private static void testWorldView() {
        section("世界特征");

        WorldView view = WorldView.of(2f, -1f, 0.5f);
        check("长度与夹取", view.get(0) == 1f && view.get(1) == 0f && view.get(2) == 0.5f);
        check("缺失维度补 0", view.get(15) == 0f);
        check("占比", WorldView.ratio(2, 6) == 0.25f && WorldView.ratio(0, 0) == 0.5f);
        check("描述包含特征名", view.describe().contains("army="));
    }

    /** WorldModel：规则蒸馏后的训练/留出准确率与确定性。 */
    private static void testWorldModel() {
        section("世界评估网络");

        WorldModel model = new WorldModel();
        List<WorldModel.Sample> train = WorldModel.generate(900, 7L);
        List<WorldModel.Sample> test = WorldModel.generate(300, 99L);
        model.train(train, 200, 0.08f);

        float trainAcc = WorldModel.accuracy(model, train);
        float testAcc = WorldModel.accuracy(model, test);
        check("训练集准确率 > 90%", trainAcc > 0.9f);
        check("留出集准确率 > 85%", testAcc > 0.85f);

        WorldModel a = new WorldModel();
        WorldModel b = new WorldModel();
        a.train(WorldModel.generate(50, 3L), 20, 0.08f);
        b.train(WorldModel.generate(50, 3L), 20, 0.08f);
        check("同种子训练确定性",
                a.predict(WorldView.of(0.8f, 0.2f)).stance()
                        == b.predict(WorldView.of(0.8f, 0.2f)).stance());
    }

    /** 公平工程单位池：只接管现有可施工单位，排除玩家操控与玩家/LLM 指令占用。 */
    private static void testBuilderPoolRules() {
        section("公平工程单位池规则");
        OrderBus.resetAll();
        SquadManager.resetAll();

        check("核心原生 Alpha（buildSpeed=0.5、可指挥、非玩家）可入池",
                BuilderPoolRules.canTake(0.5f, true, false, 1, null));
        check("原生可施工 Gamma 可入池",
                BuilderPoolRules.canTake(0.7f, true, false, 0, null));
        check("战斗单位 buildSpeed=-1 不可入池",
                !BuilderPoolRules.canTake(-1f, true, false, 1, null));
        check("零施工速度单位不可入池",
                !BuilderPoolRules.canTake(0f, true, false, 1, null));
        check("不可指挥单位（如纯 FlyingAI 不可命令状态）不入池",
                !BuilderPoolRules.canTake(0.5f, false, false, 1, null));
        check("玩家正在操控的单位不入池",
                !BuilderPoolRules.canTake(0.5f, true, true, 1, null));

        Order playerMove = Order.player(Order.Type.MOVE, 1, 100f, 100f, 10f);
        check("编队 1 有玩家 MOVE 指令时，编队 1 工程单位不被接管",
                !BuilderPoolRules.canTake(0.5f, true, false, 1, playerMove));
        OrderBus.submit(2, Order.player(Order.Type.MOVE, 2, 100f, 100f, 10f));
        check("编队 2 有玩家 MOVE 指令时，编队 2 工程单位不被接管",
                !BuilderPoolRules.canTake(0.5f, true, false, 2,
                        OrderBus.current(2, 2, 10f)));
        check("编队 2 的玩家指令不影响编队 1（编队 1 无指令回落到空）",
                BuilderPoolRules.canTake(0.5f, true, false, 1,
                        OrderBus.current(2, 1, 10f)));

        OrderBus.submit(50, Order.player(Order.Type.HOLD, Order.ALL_SQUADS, 0f, 0f, 10f));
        check("全队玩家 HOLD 指令占用所有未单独指定的工程单位",
                !BuilderPoolRules.canTake(0.5f, true, false,
                        SquadManager.squadIndex(90001),
                        OrderBus.current(50, 0, 10f)));

        Order aiOrder = Order.ai(Order.Type.MOVE, 1, 50f, 50f, 8f, 10f);
        check("AI 自己的编队指令不阻止工程单位入池",
                BuilderPoolRules.canTake(0.5f, true, false, 1, aiOrder));
        Order stance = Order.playerStance(Order.Stance.BALANCED, 10f);
        check("姿态指令不占用工程单位",
                BuilderPoolRules.canTake(0.5f, true, false, 1, stance));
        Order timedPlayer = new Order(Order.Type.MOVE, 1, 100f, 100f, Order.NO_UNIT,
                Order.Stance.BALANCED, Order.Source.PLAYER, 5f, 10f);
        check("限时玩家指令过期后（由 OrderBus 过期清除为 null）不占用工程单位",
                timedPlayer.expired(20f)
                        && BuilderPoolRules.canTake(0.5f, true, false, 1, null));
        check("永久玩家指令不会自行过期",
                !playerMove.expired(99999f));

        OrderBus.resetAll();
        SquadManager.resetAll();
    }

    /** 接管队伍的原版 AI 规则不变量：rtsAi / buildAi / aiCoreSpawn 三项全关，恢复按快照。 */
    private static void testVanillaAiRules() {
        section("接管队伍的原版 AI 规则");
        check("三项全 false 才满足不变量",
                VanillaAiRules.isDisabled(false, false, false));
        check("rtsAi=true 不满足", !VanillaAiRules.isDisabled(true, false, false));
        check("buildAi=true 不满足", !VanillaAiRules.isDisabled(false, true, false));
        check("aiCoreSpawn=true 不满足", !VanillaAiRules.isDisabled(false, false, true));
        VanillaAiRules.Book book = new VanillaAiRules.Book();
        book.save(1, true, false, true);
        book.save(1, false, false, false);
        VanillaAiRules.Snapshot first = book.take(1);
        check("同一队伍只保存首次快照（不覆盖接管前状态）",
                book.size() == 0 && first != null && first.rtsAi && !first.buildAi && first.aiCoreSpawn);
        check("取出快照后 book 不再保留该队", !book.has(1) && book.take(1) == null);
        book.save(1, true, false, true);
        book.save(2, false, true, false);
        boolean bothSaved = book.has(1) && book.has(2) && book.size() == 2;
        VanillaAiRules.Snapshot second = book.take(2);
        check("多支队伍快照互不串（敌人 / 双方托管两队）",
                bothSaved
                        && second != null && second.buildAi && !second.rtsAi && !second.aiCoreSpawn
                        && book.peek(1) != null && book.peek(1).aiCoreSpawn);
        book.clear();
        check("清空快照", book.size() == 0);

        VanillaAiRules.Snapshot saved = new VanillaAiRules.Snapshot(true, false, true);
        check("有快照时按原值恢复",
                VanillaAiRules.restoreRtsAi(saved)
                        && !VanillaAiRules.restoreBuildAi(saved)
                        && VanillaAiRules.restoreAiCoreSpawn(saved));
        check("没有快照时保持关闭，不残留刷兵",
                !VanillaAiRules.restoreRtsAi(null)
                        && !VanillaAiRules.restoreBuildAi(null)
                        && !VanillaAiRules.restoreAiCoreSpawn(null));
        VanillaAiRules.Snapshot off = new VanillaAiRules.Snapshot(false, false, false);
        check("快照本就是关闭时恢复后仍关闭",
                VanillaAiRules.isDisabled(VanillaAiRules.restoreRtsAi(off),
                        VanillaAiRules.restoreBuildAi(off),
                        VanillaAiRules.restoreAiCoreSpawn(off)));
    }

    /** 工单 04：死锁判定纯状态机——窗口语义、空签名守卫、拆了再建记账、入流节拍。 */
    private static void testDeadlockRules() {
        section("死锁判定状态机（工单 04）");

        // —— ORE_STARVED：窗口不再被每帧清零（评审 H1），豁免窗口与触发 ——
        DeadlockRules rules = new DeadlockRules();
        List<DeadlockRules.Violation> none = rules.feed(
                DeadlockRules.ORE_STARVE_AFTER - 60, // 10 分钟前 1 秒：豁免窗口内
                new int[]{0, 0, 0, 0}, new int[]{4, 2, 4, 2}, "", 0, "-",
                new java.util.ArrayList<>(), 0, new java.util.ArrayList<>(), 22);
        check("豁免窗口内铜贴 0 不触发", none.isEmpty());

        // 10 分钟后：库存 <5、有钻机、入流 0 —— 持续喂 91 秒应触发 ORE_STARVED
        int[] stocks = {0, 30, 30, 30};
        int[] drills = {4, 2, 4, 2};
        double tick = DeadlockRules.ORE_STARVE_AFTER;
        boolean fired = false;
        for (int i = 0; i < 95; i++) {
            List<DeadlockRules.Violation> r = rules.feed(tick, stocks, drills, "", 0, "-",
                    new java.util.ArrayList<>(), 0, new java.util.ArrayList<>(), 22);
            if (!r.isEmpty()) {
                fired = r.stream().anyMatch(v -> "ORE_STARVED".equals(v.rule));
                break;
            }
            tick += 60; // 每次喂 1 游戏秒
        }
        check("铜枯竭（库存 0 有钻机入流 0）90 秒后触发 ORE_STARVED", fired);

        // 恢复入流（库存回升）后不继续触发
        int[] recovered = {50, 30, 30, 30};
        List<DeadlockRules.Violation> after = rules.feed(tick + 60, recovered, drills, "", 0, "-",
                new java.util.ArrayList<>(), 0, new java.util.ArrayList<>(), 22);
        check("库存恢复后不再触发 ORE_STARVED", after.isEmpty());

        // —— PLAN_STALLED：空签名不开窗（评审 H 边界）——
        DeadlockRules rules2 = new DeadlockRules();
        for (double t = 60; t <= DeadlockRules.PLAN_STALL_TICKS + 120; t += 60) {
            rules2.feed(t, new int[]{30, 30, 30, 30}, new int[]{4, 2, 4, 2}, "", 0, "-",
                    new java.util.ArrayList<>(), 0, new java.util.ArrayList<>(), 22);
        }
        check("空签名（无计划）不开 PLAN_STALLED 窗口", rules2.violations().stream()
                .noneMatch(v -> "PLAN_STALLED".equals(v.rule)));

        // 签名不变 181 秒 → 触发；签名一变就重置
        DeadlockRules rules3 = new DeadlockRules();
        String sig = DeadlockRules.planSignature(java.util.Arrays.asList("10,20:5"));
        boolean planFired = false;
        double t3 = 60;
        for (int i = 0; i < 185; i++) {
            List<DeadlockRules.Violation> r = rules3.feed(t3, new int[]{30, 30, 30, 30},
                    new int[]{4, 2, 4, 2}, sig, 1, "conveyor@10,20",
                    new java.util.ArrayList<>(), 0, new java.util.ArrayList<>(), 22);
            if (r.stream().anyMatch(v -> "PLAN_STALLED".equals(v.rule))) {
                planFired = true;
                break;
            }
            t3 += 60;
        }
        check("计划签名不变 180 秒触发 PLAN_STALLED", planFired);
        List<DeadlockRules.Violation> reset = rules3.feed(t3 + 60, new int[]{30, 30, 30, 30},
                new int[]{4, 2, 4, 2},
                DeadlockRules.planSignature(java.util.Arrays.asList("10,20:5", "11,20:5")),
                2, "conveyor@10,20", new java.util.ArrayList<>(), 0,
                new java.util.ArrayList<>(), 22);
        check("签名一变 PLAN_STALLED 计时重置", reset.isEmpty());

        // —— PRESS_FULL：满仓 91 秒触发（含格式参数类型正确性——此前混 arc @ 会抛异常）——
        DeadlockRules rules4 = new DeadlockRules();
        List<long[]> presses = new java.util.ArrayList<>();
        presses.add(new long[]{12345L, 10}); // 石墨满仓 10
        boolean pressFired = false;
        double t4 = 60;
        for (int i = 0; i < 95; i++) {
            List<DeadlockRules.Violation> r = rules4.feed(t4, new int[]{30, 30, 30, 30},
                    new int[]{4, 2, 4, 2}, "", 0, "-", presses, 10,
                    new java.util.ArrayList<>(), 22);
            if (r.stream().anyMatch(v -> "PRESS_FULL".equals(v.rule))) {
                pressFired = true;
                break;
            }
            t4 += 60;
        }
        check("压机满仓且核心石墨<50 持续 90 秒触发 PRESS_FULL", pressFired);

        // —— BUILD_LOOP：拆了再建同类型也记账（评审 H6）——
        DeadlockRules rules5 = new DeadlockRules();
        java.util.List<double[]> withBelt = new java.util.ArrayList<>();
        withBelt.add(new double[]{777L, 22, 2}); // pos=777 传送带 rot=2
        java.util.List<double[]> empty = new java.util.ArrayList<>();
        java.util.List<double[]> withBeltAgain = new java.util.ArrayList<>();
        withBeltAgain.add(new double[]{777L, 22, 2});
        double t5 = 60;
        // 反复：有带 → 拆（消失）→ 再建同类型，共 7 个来回
        for (int i = 0; i < 7; i++) {
            rules5.feed(t5, new int[]{30, 30, 30, 30}, new int[]{4, 2, 4, 2}, "", 0, "-",
                    new java.util.ArrayList<>(), 0, withBelt, 22);
            t5 += 60;
            rules5.feed(t5, new int[]{30, 30, 30, 30}, new int[]{4, 2, 4, 2}, "", 0, "-",
                    new java.util.ArrayList<>(), 0, empty, 22);
            t5 += 60;
            rules5.feed(t5, new int[]{30, 30, 30, 30}, new int[]{4, 2, 4, 2}, "", 0, "-",
                    new java.util.ArrayList<>(), 0, withBeltAgain, 22);
            t5 += 60;
        }
        check("同格拆了再建传送带 6 次触发 BUILD_LOOP（>5 次方向/拆建限制）",
                rules5.violations().stream().anyMatch(v -> "BUILD_LOOP".equals(v.rule)));

        // —— ROUTE_STORM：同坐标同原因 30 秒内 >4 次 ——
        DeadlockRules rules6 = new DeadlockRules();
        DeadlockRules.Violation storm = null;
        for (int i = 0; i < 6; i++) {
            DeadlockRules.Violation v = rules6.noteRouteFail(60 * i + 1, 100, 200, "压机", "没有可行路线");
            if (v != null) {
                storm = v;
            }
        }
        check("同坐标同原因 30 秒内 >4 次布线失败触发 ROUTE_STORM",
                storm != null && "ROUTE_STORM".equals(storm.rule));
        check("不同坐标不汇入同一计数", rules6.noteRouteFail(400, 300, 400, "压机", "没有可行路线") == null);
    }

    /** 工单 05：建造调度内核——三态契约、焦点批次、铜预算、优先级、电力滞回。 */
    private static void testSchedulerCore() {
        section("建造调度内核（工单 05）");

        // —— 三态枚举语义边界 ——
        check("三态枚举三个值齐备",
                BuildState.QUEUED != null && BuildState.BUSY != null && BuildState.IDLE != null);

        // —— 焦点批次：开批 → 未到阈值挡住其他组件 → 紧急组件插队 → 焦点自续 → 放行 ——
        FocusBatch focus = new FocusBatch();
        check("无焦点时任意组件可开批", focus.canOpenNewBatch(ComponentPriority.Kind.MINING, false));
        focus.onBatchQueued(ComponentPriority.Kind.MINING, 30); // 30 格矿线批次
        check("开批后进入焦点状态", focus.active() && focus.owner() == ComponentPriority.Kind.MINING);
        check("焦点未到阈值时其他组件不能开批",
                !focus.canOpenNewBatch(ComponentPriority.Kind.PROCESSING, false));
        check("焦点未到阈值时紧急组件可插队开批",
                focus.canOpenNewBatch(ComponentPriority.Kind.POWER, true));
        check("焦点组件自身可继续喂自己的计划",
                focus.ownerMayContinue(ComponentPriority.Kind.MINING));
        // 紧急插队开批后焦点转移，原焦点计数并入/复位由 onBatchQueued 决定
        focus.onBatchQueued(ComponentPriority.Kind.POWER, 4);
        check("紧急插队开批后焦点转移到紧急组件", focus.owner() == ComponentPriority.Kind.POWER);

        // —— 焦点组件追加自己的批次：规模并入而非覆盖（评审 H1）——
        FocusBatch append = new FocusBatch();
        append.onBatchQueued(ComponentPriority.Kind.MINING, 30);
        append.onProgress(ComponentPriority.Kind.MINING, 25); // 完成 5 个
        append.onBatchQueued(ComponentPriority.Kind.MINING, 5); // 焦点组件追加 5 个
        check("焦点追加后总规模并入（35）", append.submittedTotal() == 35);
        check("焦点追加后剩余并入（30，护栏保持）", append.remaining() == 30);
        check("焦点追加后护栏未静默解除（其他组件仍被挡）",
                !append.canOpenNewBatch(ComponentPriority.Kind.PROCESSING, false));
        append.onProgress(ComponentPriority.Kind.MINING, 30); // 追加时 remaining 已抬到 30：报告 30 非上涨
        check("追加后 onProgress 报告新基准（30）被接受",
                append.remaining() == 30 && append.active());
        append.onProgress(ComponentPriority.Kind.MINING, 99); // 凭空上涨（无追加）
        check("无追加时剩余数凭空上涨被拒（保持 30）", append.remaining() == 30);
        FocusBatch noAppend = new FocusBatch();
        noAppend.onBatchQueued(ComponentPriority.Kind.MINING, 20);
        noAppend.onProgress(ComponentPriority.Kind.MINING, 10);
        noAppend.onProgress(ComponentPriority.Kind.MINING, 18); // 无追加时凭空上涨
        check("无追加时剩余数凭空上涨被拒（保持 10）", noAppend.remaining() == 10);

        focus.onProgress(ComponentPriority.Kind.MINING, 9); // 剩 9/30：完成度 70%
        check("完成度 ≥70% 放行其他组件开批",
                focus.canOpenNewBatch(ComponentPriority.Kind.PROCESSING, false));
        check("放行后非焦点组件开批转移焦点",
                focus.canOpenNewBatch(ComponentPriority.Kind.PROCESSING, false));
        focus.onBatchQueued(ComponentPriority.Kind.PROCESSING, 8);
        check("非焦点组件放行后开批，焦点转移", focus.owner() == ComponentPriority.Kind.PROCESSING);

        FocusBatch focus2 = new FocusBatch();
        focus2.onBatchQueued(ComponentPriority.Kind.MINING, 20);
        focus2.onProgress(ComponentPriority.Kind.MINING, 5); // 剩 5 ≤ 6：零散收尾
        check("剩余 ≤6 放行（零散收尾）", focus2.canOpenNewBatch(ComponentPriority.Kind.DEFENSE, false));
        check("零散收尾时紧急组件可插队", focus2.canOpenNewBatch(ComponentPriority.Kind.POWER, true));
        focus2.onProgress(ComponentPriority.Kind.MINING, 0);
        check("剩余 0 清空焦点", !focus2.active());
        focus2.onBatchQueued(ComponentPriority.Kind.MINING, 12);
        focus2.onCleared();
        check("外部清空计划后焦点复位", !focus2.active());

        // —— 铜预算：30 底线 / heldCu / 3-4 放宽白名单 / 安全垫 ——
        // 基础采矿不受底线约束，只须买得起
        check("基础采矿买得起即放行（底线不约束）",
                CopperBudget.check(CopperBudget.Tier.MINING, 40, 45, 0, false, false) == null);
        check("基础采矿买不起仍拒绝",
                CopperBudget.check(CopperBudget.Tier.MINING, 40, 20, 0, false, false) != null);

        // 基础加工/电力：全额需 90+30 底线；铜在涨放宽到 3/4
        check("基础加工铜在涨时不放宽则拒绝（50 铜 + 底线 30 > 可用 70）",
                CopperBudget.check(CopperBudget.Tier.CORE_CHAIN, 50, 70, 0, false, false) != null);
        check("基础加工铜在涨放宽 3/4 后放行（38 + 30 ≤ 70）",
                CopperBudget.check(CopperBudget.Tier.CORE_CHAIN, 50, 70, 0, true, false) == null);
        check("铜不涨时 3/4 白名单不生效",
                CopperBudget.check(CopperBudget.Tier.CORE_CHAIN, 50, 70, 0, false, false) != null);

        // heldCu 占库存口径
        check("heldCu 扣减可用铜（50+0-20=30 < 50+30）",
                CopperBudget.check(CopperBudget.Tier.CORE_CHAIN, 50, 50, 20, true, false) != null);

        // 单位工厂：核心铜 ≥ 预算 + 30（字面口径，不扣 heldCu）+ 剩余底线（扣 heldCu）
        check("单位工厂安全垫通过（核心 130 ≥ 60+30，剩余 130-60=70 ≥ 30）",
                CopperBudget.check(CopperBudget.Tier.FACTORY, 60, 130, 0, true, false) == null);
        check("单位工厂无安全垫拒绝（核心 80 < 60+30，即使铜在涨也不放宽）",
                CopperBudget.check(CopperBudget.Tier.FACTORY, 60, 80, 0, true, false) != null);
        check("高级加工同样全额+安全垫",
                CopperBudget.check(CopperBudget.Tier.ADVANCED, 60, 80, 0, true, false) != null);
        check("高级挖矿同样全额+安全垫",
                CopperBudget.check(CopperBudget.Tier.ADVANCED_MINING, 60, 80, 0, true, false) != null);
        check("高级挖矿达标放行",
                CopperBudget.check(CopperBudget.Tier.ADVANCED_MINING, 60, 130, 0, true, false) == null);

        // 防御维修：普通全额；紧急时等同 CORE_CHAIN 放宽
        check("防御维修普通不足额拒绝（40+30 > 60）",
                CopperBudget.check(CopperBudget.Tier.DEFENSE, 40, 60, 0, false, false) != null);
        check("防御维修紧急（铜在涨）放宽放行",
                CopperBudget.check(CopperBudget.Tier.DEFENSE, 40, 60, 0, true, true) == null);

        // —— 静态优先级 + 动态提升 ——
        check("静态：采矿先于加工",
                ComponentPriority.compare(ComponentPriority.Kind.MINING,
                        ComponentPriority.Kind.PROCESSING, ComponentPriority.Dynamics.none()) < 0);
        check("静态：加工先于防御",
                ComponentPriority.compare(ComponentPriority.Kind.PROCESSING,
                        ComponentPriority.Kind.DEFENSE, ComponentPriority.Dynamics.none()) < 0);
        check("静态：防御先于单位工厂",
                ComponentPriority.compare(ComponentPriority.Kind.DEFENSE,
                        ComponentPriority.Kind.FACTORY, ComponentPriority.Dynamics.none()) < 0);
        check("静态：单位工厂先于高级加工",
                ComponentPriority.compare(ComponentPriority.Kind.FACTORY,
                        ComponentPriority.Kind.ADVANCED, ComponentPriority.Dynamics.none()) < 0);
        check("静态：高级加工先于高级挖矿",
                ComponentPriority.compare(ComponentPriority.Kind.ADVANCED,
                        ComponentPriority.Kind.ADVANCED_MINING, ComponentPriority.Dynamics.none()) < 0);
        check("静态：电力排在加工之后、防御之前（同级组边界）",
                ComponentPriority.compare(ComponentPriority.Kind.POWER,
                        ComponentPriority.Kind.PROCESSING, ComponentPriority.Dynamics.none()) > 0
                        && ComponentPriority.compare(ComponentPriority.Kind.POWER,
                        ComponentPriority.Kind.DEFENSE, ComponentPriority.Dynamics.none()) < 0);
        check("动态：威胁时防御升全管线最高",
                ComponentPriority.compare(ComponentPriority.Kind.DEFENSE,
                        ComponentPriority.Kind.MINING,
                        new ComponentPriority.Dynamics(true, false, false)) < 0);
        check("动态：保底防线同样提升防御",
                ComponentPriority.compare(ComponentPriority.Kind.DEFENSE,
                        ComponentPriority.Kind.MINING,
                        new ComponentPriority.Dynamics(false, true, false)) < 0);
        check("动态：低电时电力升同级组首位（先于加工、后于采矿）",
                ComponentPriority.compare(ComponentPriority.Kind.POWER,
                        ComponentPriority.Kind.PROCESSING,
                        new ComponentPriority.Dynamics(false, false, true)) < 0
                        && ComponentPriority.compare(ComponentPriority.Kind.MINING,
                        ComponentPriority.Kind.POWER,
                        new ComponentPriority.Dynamics(false, false, true)) < 0);
        check("静态基准序共 7 档",
                ComponentPriority.Kind.values().length == 7);

        // —— 电力滞回：<85% 触发；≥95% 保持 30 游戏秒解除；85-95 间重计 ——
        PowerHysteresis hyst = new PowerHysteresis();
        hyst.feed(0.95, 60);
        check("供电充足不触发低电", !hyst.lowPower());
        hyst.feed(0.80, 60);      // 连续第 1 次 <85%
        hyst.feed(0.80, 60);      // 连续第 2 次 → 触发
        check("连续 <85% 触发低电保护", hyst.lowPower());
        hyst.feed(0.90, 60); // 85~95 之间：保持时长重计
        check("回到 85~95% 不解除", hyst.lowPower());
        hyst.feed(0.99, 60);
        check("回到 ≥95% 开始计保持时长", hyst.lowPower() && hyst.holdTicks() > 0);
        boolean stillLow = true;
        for (int i = 0; i < 28; i++) {
            hyst.feed(0.99, 60); // 每秒喂一次，共 28 秒（累计 29 秒）
        }
        stillLow = hyst.lowPower();
        check("≥95% 保持不足 30 游戏秒不解除", stillLow);
        hyst.feed(0.99, 60); // 第 30 秒
        check("≥95% 保持满 30 游戏秒解除", !hyst.lowPower());
        hyst.feed(0.70, 60);      // 单次 <85%：触发侧需连续 2 次
        check("单次 <85% 不立即触发（连续性去抖）", !hyst.lowPower());
        hyst.feed(0.70, 60);      // 连续第 2 次 → 触发
        check("连续 <85% 触发低电保护", hyst.lowPower());
        hyst.feed(0.99, 1800); // 一次性喂满 30 游戏秒 tick
        check("一次性喂满保持时长也解除", !hyst.lowPower());

        // 三态契约与调度内核联用：焦点批次驱动组件返回 BUSY 的判定输入
        FocusBatch fb = new FocusBatch();
        fb.onBatchQueued(ComponentPriority.Kind.POWER, 10);
        BuildState powerState = fb.ownerMayContinue(ComponentPriority.Kind.POWER)
                ? BuildState.BUSY : BuildState.IDLE;
        check("焦点组件在施工时上报 BUSY", powerState == BuildState.BUSY);
        BuildState otherState = fb.canOpenNewBatch(ComponentPriority.Kind.FACTORY, false)
                ? BuildState.QUEUED : BuildState.IDLE;
        check("未放行时其他组件只能 IDLE 让位", otherState == BuildState.IDLE);
    }

    /**
     * 工单 08：焦点批次派发闸门（废除"plans 非空即整轮 return"的全局硬闸）。
     *
     * spec:106 "焦点批次（Focus Batch）替代全局 plans 硬闸"：
     * 废除"team.data().plans 非空即整轮 return"；焦点批次剩余 ≤6 或完成度 ≥70% 前，
     * 其他组件不另开新批次（焦点组件自身可补齐自己批次内的断点）；队列仅剩零散收尾时，
     * 高优先级紧急组件允许插队。
     */
    private static void testFocusBatchDispatch() {
        section("焦点批次派发闸门（工单 08）");

        // —— 没有在途计划：任何组件都可以开新批次 ——
        FocusBatch fb = new FocusBatch();
        check("没有在途计划时任何组件都可开批（plans 非空不再整轮挡住）",
                fb.mayQueue(ComponentPriority.Kind.MINING, 0, false)
                        && fb.mayQueue(ComponentPriority.Kind.FACTORY, 0, false));

        // —— 登记焦点批次：MINING 排了 10 个计划，其余组件被挡住 ——
        fb.noteQueued(ComponentPriority.Kind.MINING, 0, 10);
        check("登记焦点：归属是 MINING", fb.owner() == ComponentPriority.Kind.MINING);
        checkInt("登记焦点：批次规模 = 10", 10, fb.submittedTotal());
        check("焦点未放行时别的组件不能开批",
                !fb.mayQueue(ComponentPriority.Kind.PROCESSING, 10, false));
        check("焦点组件自己可以继续补齐批次（不受放行阈值限制）",
                fb.ownerMayContinue(ComponentPriority.Kind.MINING)
                        && fb.mayQueue(ComponentPriority.Kind.MINING, 10, false));

        // —— 焦点批次消化到零散收尾（剩余 ≤6）后放行 ——
        fb.syncPending(6);
        checkInt("同步在途计划：剩余 = 6", 6, fb.remaining());
        check("剩余 ≤6（零散收尾）后放行其它组件",
                fb.mayQueue(ComponentPriority.Kind.PROCESSING, 6, false));

        // —— 完成度 ≥70% 也放行（10 批里建好 7 个）——
        FocusBatch fb2 = new FocusBatch();
        fb2.noteQueued(ComponentPriority.Kind.MINING, 0, 10);
        fb2.syncPending(3); // 10 → 3，完成度 70%
        check("完成度 ≥70% 放行其它组件",
                fb2.mayQueue(ComponentPriority.Kind.PROCESSING, 3, false));

        // —— 未放行时紧急组件可以插队 ——
        FocusBatch fb3 = new FocusBatch();
        fb3.noteQueued(ComponentPriority.Kind.MINING, 0, 10);
        check("未放行时紧急组件可插队（抢修电力/核心防御）",
                fb3.mayQueue(ComponentPriority.Kind.POWER, 10, true));
        check("未放行时非紧急组件仍被挡住",
                !fb3.mayQueue(ComponentPriority.Kind.DEFENSE, 10, false));

        // —— 有在途计划但没有登记焦点（外部排的计划）：只按零散阈值放行 ——
        FocusBatch fb4 = new FocusBatch();
        check("无焦点但有 6 个在途计划：放行（零散收尾）",
                fb4.mayQueue(ComponentPriority.Kind.MINING, 6, false));
        check("无焦点但有 10 个在途计划：挡住",
                !fb4.mayQueue(ComponentPriority.Kind.MINING, 10, false));

        // —— noteQueued 的规模口径 ——
        FocusBatch fb5 = new FocusBatch();
        fb5.noteQueued(ComponentPriority.Kind.MINING, 0, 10);
        fb5.noteQueued(ComponentPriority.Kind.MINING, 10, 14); // 同一组件继续排：并入增量
        checkInt("同一组件继续排：规模并入增量（10 + 4）", 14, fb5.submittedTotal());
        checkInt("同一组件继续排：剩余同步抬高", 14, fb5.remaining());
        fb5.noteQueued(ComponentPriority.Kind.POWER, 14, 18); // 别的组件排：焦点转移
        check("别的组件排计划后焦点转移", fb5.owner() == ComponentPriority.Kind.POWER);
        checkInt("焦点转移时规模 = 本轮新排的数量（不把别人的旧计划算进来）", 4, fb5.submittedTotal());
        checkInt("焦点转移后 remaining = 本轮新排数量", 4, fb5.remaining());
        check("转移后 4 个计划属于零散收尾（≤6），其它组件可开批",
                fb5.mayQueue(ComponentPriority.Kind.PROCESSING, 4, false));

        // —— 无归属组件（旧阶段适配器）排计划：清空焦点 ——
        FocusBatch fb6 = new FocusBatch();
        fb6.noteQueued(ComponentPriority.Kind.MINING, 0, 10);
        fb6.noteQueued(null, 10, 12);
        check("无归属组件排计划后焦点清空", !fb6.active());

        // —— 计划全部建成：焦点复位 ——
        FocusBatch fb7 = new FocusBatch();
        fb7.noteQueued(ComponentPriority.Kind.MINING, 0, 10);
        fb7.syncPending(0);
        check("计划建完焦点复位", !fb7.active());
        check("复位后没有在途计划也能开批",
                fb7.mayQueue(ComponentPriority.Kind.PROCESSING, 0, false));

        // —— 单批规模上限（spec:106「新批次提交前限制单批规模」）——
        FocusBatch fb8 = new FocusBatch();
        check("新批次规模 ≤6 允许",
                fb8.batchSizeAllowed(ComponentPriority.Kind.MINING, 6, false));
        check("新批次规模 >6 拒绝（避免一次 30–50 格带子抽干核心铜）",
                !fb8.batchSizeAllowed(ComponentPriority.Kind.MINING, 7, false));
        check("紧急组件不受单批上限限制",
                fb8.batchSizeAllowed(ComponentPriority.Kind.DEFENSE, 12, true));
        fb8.noteQueued(ComponentPriority.Kind.MINING, 0, 6);
        check("焦点组件继续补齐自己的批次不受上限限制",
                fb8.batchSizeAllowed(ComponentPriority.Kind.MINING, 9, false));
        check("别的组件开新批次仍受上限限制",
                !fb8.batchSizeAllowed(ComponentPriority.Kind.POWER, 9, false));

        // —— 剩余量口径：焦点批次只算**自己**还没建完的计划（别的组件的计划不算）——
        FocusBatch fb9 = new FocusBatch();
        fb9.noteQueued(ComponentPriority.Kind.MINING, 0, 3);
        fb9.notePlan(101L);
        fb9.notePlan(102L);
        fb9.notePlan(103L);
        // 队列里还剩 101、103（102 建好了），别的组件另排了 201（不算进本批次）
        java.util.Set<Long> stillQueued = java.util.Set.of(101L, 103L, 201L);
        checkInt("剩余量只数本批次还在队列里的计划", 2, fb9.countPending(stillQueued::contains));
        fb9.syncPending(fb9.countPending(stillQueued::contains));
        checkInt("同步后 remaining = 本批次剩余", 2, fb9.remaining());
        checkInt("同步后提交总量不变", 3, fb9.submittedTotal());
        check("本批次剩 2 个（≤6）→ 放行其它组件",
                fb9.mayQueue(ComponentPriority.Kind.PROCESSING, 3, false));
        // 本批次全建完 → 焦点复位
        fb9.syncPending(0);
        check("本批次全部建完后焦点复位", !fb9.active());

        // —— onProgress 的防御分支（单调下降 + clamp）——
        FocusBatch fb10 = new FocusBatch();
        fb10.onBatchQueued(ComponentPriority.Kind.MINING, 10);
        fb10.onProgress(ComponentPriority.Kind.MINING, 15); // 超过提交总量 → clamp 到 10
        checkInt("onProgress 超总量 clamp 到 submittedTotal", 10, fb10.remaining());
        fb10.onProgress(ComponentPriority.Kind.MINING, 4);
        checkInt("正常下降生效", 4, fb10.remaining());
        fb10.onProgress(ComponentPriority.Kind.MINING, 9); // 凭空上涨 → 拒绝
        checkInt("onProgress 凭空上涨被拒绝（单调下降）", 4, fb10.remaining());
        fb10.onProgress(ComponentPriority.Kind.POWER, 0); // 非归属组件的采样无效
        checkInt("非归属组件的 onProgress 无效", 4, fb10.remaining());

        // —— 生产调用顺序：每轮 syncPending(自己剩余) → 组件排队 → noteQueued(增量) ——
        FocusBatch fb11 = new FocusBatch();
        fb11.noteQueued(ComponentPriority.Kind.MINING, 0, 40); // 一条 40 格矿线
        java.util.Set<Long> lane = java.util.Set.of(1L, 2L, 3L, 4L, 5L);
        for(long p = 1; p <= 5; p++){
            fb11.notePlan(p);
        }
        // 35 个建完，队列里还剩 5 个（≤6 放行阈值）
        fb11.syncPending(fb11.countPending(lane::contains));
        checkInt("矿线剩 5 个计划", 5, fb11.remaining());
        check("剩余 ≤6 放行其它组件（完成度 87.5%）",
                fb11.mayQueue(ComponentPriority.Kind.PROCESSING, 5, false));
        // 放行后 PROCESSING 开新批次：焦点转移，规模 = 本轮新排数量
        fb11.noteQueued(ComponentPriority.Kind.PROCESSING, 5, 7);
        check("放行后焦点转移到 PROCESSING", fb11.owner() == ComponentPriority.Kind.PROCESSING);
        checkInt("转移后规模 = 本轮新排数量", 2, fb11.submittedTotal());
    }

    /** 工单 09：出料接通判定（纯 Java 网格追踪）。 */
    private static void testOutputReach() {
        section("出料接通判定（工单 09）");

        // 最小网格视图：只登记测试需要的格子。
        class Grid implements OutputReach.Grid {
            final java.util.Map<Long, OutputReach.Kind> kinds = new java.util.HashMap<>();
            final java.util.Map<Long, Integer> rots = new java.util.HashMap<>();
            final java.util.Map<Long, int[]> links = new java.util.HashMap<>();
            final java.util.Set<Long> foreign = new java.util.HashSet<>();

            static long k(int x, int y) {
                return ((long) x << 32) ^ (y & 0xffffffffL);
            }

            Grid belt(int x, int y, int rot) {
                kinds.put(k(x, y), OutputReach.Kind.CONVEYOR);
                rots.put(k(x, y), rot);
                return this;
            }

            Grid router(int x, int y) {
                kinds.put(k(x, y), OutputReach.Kind.ROUTER);
                return this;
            }

            Grid junction(int x, int y) {
                kinds.put(k(x, y), OutputReach.Kind.JUNCTION);
                return this;
            }

            Grid bridge(int x, int y, int lx, int ly) {
                kinds.put(k(x, y), OutputReach.Kind.BRIDGE);
                links.put(k(x, y), new int[]{lx, ly});
                return this;
            }

            Grid foreign(int x, int y) {
                foreign.add(k(x, y));
                return this;
            }

            @Override
            public OutputReach.Kind kind(int x, int y) {
                return kinds.getOrDefault(k(x, y), OutputReach.Kind.NONE);
            }

            @Override
            public int rotation(int x, int y) {
                return rots.getOrDefault(k(x, y), -1);
            }

            @Override
            public boolean bridgeLink(int x, int y, int[] out) {
                int[] l = links.get(k(x, y));
                if (l == null) {
                    return false;
                }
                out[0] = l[0];
                out[1] = l[1];
                return true;
            }

            @Override
            public boolean carriesProduct(int x, int y) {
                return !foreign.contains(k(x, y));
            }
        }

        OutputReach.Rect source = new OutputReach.Rect(10, 10, 10, 10);
        OutputReach.Rect target = new OutputReach.Rect(16, 10, 17, 11);

        // 直连：压机 (10,10) 右侧一条朝 +x 的带子直通核心左边缘。
        Grid straight = new Grid();
        for (int x = 11; x <= 15; x++) {
            straight.belt(x, 10, 0);
        }
        check("直连出料线（带子朝核心方向）判定为已接通",
                OutputReach.reaches(straight, source, target));

        // 空白网格：没有任何带子 → 未接通。
        check("没有任何运输建筑判定为未接通",
                !OutputReach.reaches(new Grid(), source, target));

        // 旧判据的假阳性：带子紧贴核心却朝外走（压机满仓送不出的 Maze 现场）。
        Grid away = new Grid();
        for (int x = 11; x <= 14; x++) {
            away.belt(x, 10, 0);
        }
        away.belt(15, 10, 1); // 贴着核心左侧，却朝 +y 走（不进核心）
        check("紧贴核心但朝外走的带子不算接通（旧 touching 判据的假阳性）",
                !OutputReach.reaches(away, source, target));

        // 旧判据的另一个假阳性：对角格（x0-1,y0-1）即使没接通也不算。
        Grid diagonal = new Grid();
        diagonal.belt(10, 9, 0);
        diagonal.belt(11, 9, 0);
        diagonal.belt(12, 9, 0);
        diagonal.belt(13, 9, 0);
        diagonal.belt(14, 9, 0);
        diagonal.belt(15, 9, 1);
        check("斜角带子不算接通（旧包围盒判据的假阳性）",
                !OutputReach.reaches(diagonal, source, target));

        // 输入带（正对压机吹的煤线）不是出料。
        Grid inputOnly = new Grid();
        inputOnly.belt(11, 10, 2); // 指向压机（-x）
        check("正对工厂的输入带不算出料",
                !OutputReach.reaches(inputOnly, source, target));

        // 路由器分流：路由器把物品分给四条边，任一条顺流到核心即接通。
        Grid router = new Grid();
        router.router(11, 10);
        router.belt(11, 11, 1);
        router.belt(11, 12, 1);
        router.belt(11, 13, 1);
        check("经路由器分流后顺流到核心判定为已接通",
                OutputReach.reaches(router, source, new OutputReach.Rect(11, 14, 12, 14)));

        // 路由器成环：终止且判定未接通（不无限循环）。
        Grid loop = new Grid();
        loop.router(11, 10);
        loop.router(12, 10);
        check("路由器互连成环时终止并判定未接通",
                !OutputReach.reaches(loop, source, new OutputReach.Rect(40, 40, 40, 40)));

        // 交叉器只能直行穿过。
        Grid junction = new Grid();
        junction.belt(11, 10, 0);
        junction.junction(12, 10);
        junction.belt(13, 10, 0);
        junction.belt(14, 10, 0);
        junction.belt(15, 10, 0);
        check("经交叉器直行穿过判定为已接通",
                OutputReach.reaches(junction, source, target));

        Grid junctionTurn = new Grid();
        junctionTurn.belt(11, 10, 0);
        junctionTurn.junction(12, 10);
        junctionTurn.belt(12, 11, 1);
        junctionTurn.belt(12, 12, 1);
        check("交叉器不能拐弯（只直行，向上那条不算）",
                !OutputReach.reaches(junctionTurn, source, new OutputReach.Rect(12, 13, 12, 13)));

        // 桥带：从带链接的一端跳到链接端，再向另外三边扩散。
        Grid bridge = new Grid();
        bridge.belt(11, 10, 0);
        bridge.bridge(12, 10, 16, 10);
        bridge.bridge(16, 10, -1, -1);
        bridge.belt(17, 10, 0);
        check("经桥带跳到链接端后接回核心判定为已接通",
                OutputReach.reaches(bridge, source, new OutputReach.Rect(18, 10, 18, 10)));

        Grid bridgeTouch = new Grid();
        bridgeTouch.belt(11, 10, 0);
        bridgeTouch.bridge(12, 10, 16, 10);
        bridgeTouch.bridge(16, 10, -1, -1);
        check("桥带链接端紧贴核心（无后续带子）也算接通",
                OutputReach.reaches(bridgeTouch, source, new OutputReach.Rect(17, 10, 18, 11)));

        // 台账明确记录为其它物品的带子不参与出料追踪。
        Grid foreign = new Grid();
        for (int x = 11; x <= 15; x++) {
            foreign.belt(x, 10, 0);
        }
        foreign.foreign(13, 10);
        check("台账标明运其它物品的带子不能当作产物出料线",
                !OutputReach.reaches(foreign, source, target));

        // 传送带正面拒收：下一格带子正对来向（朝回走）时此路不通。
        Grid headOn = new Grid();
        headOn.belt(11, 10, 0);
        headOn.belt(12, 10, 2);
        headOn.belt(11, 11, 1);
        headOn.belt(11, 12, 1);
        headOn.belt(11, 13, 1);
        headOn.belt(11, 14, 1);
        check("正面相对的传送带拒收（不能穿过反向带子）",
                !OutputReach.reaches(headOn, source, new OutputReach.Rect(11, 15, 11, 15)));

        // 侧向进料（垂直方向）可以接收：带子拐弯后顺流到核心。
        Grid side = new Grid();
        side.belt(11, 10, 0);
        side.belt(12, 10, 1);
        side.belt(12, 11, 1);
        side.belt(12, 12, 1);
        side.belt(12, 13, 1);
        check("传送带侧面进料可接收并顺流到核心",
                OutputReach.reaches(side, source, new OutputReach.Rect(12, 14, 12, 14)));

        // 工厂直接贴着核心（中间没有带子）：产物直接倒进核心，算已接通。
        check("工厂与核心边相邻时直接算接通",
                OutputReach.reaches(new Grid(), source, new OutputReach.Rect(11, 10, 11, 10)));
        check("工厂与核心只碰斜角不算接通（必须边相邻）",
                !OutputReach.reaches(new Grid(), source, new OutputReach.Rect(11, 11, 11, 11)));

        // 搜索步数上限：1200 格路径够用，1201 格判定为不可达（防病态地图无限搜索）。
        Grid maxPath = new Grid();
        for (int x = 11; x <= 1210; x++) {
            maxPath.belt(x, 10, 0);
        }
        check("1200 格出料线可判定为接通（搜索上限内）",
                OutputReach.reaches(maxPath, source, new OutputReach.Rect(1211, 10, 1211, 10)));
        maxPath.belt(1211, 10, 0);
        check("超过搜索步数上限（1201 格）返回未接通",
                !OutputReach.reaches(maxPath, source, new OutputReach.Rect(1212, 10, 1212, 10)));

        // 交叉器直行穿过之后，下游普通带子仍可按自己的朝向转弯。
        Grid junctionExitTurn = new Grid();
        junctionExitTurn.belt(11, 10, 0);
        junctionExitTurn.junction(12, 10);
        junctionExitTurn.belt(13, 10, 1); // 在 junction 后面拐向上
        junctionExitTurn.belt(13, 11, 1);
        check("交叉器直行后可由下游带子再拐弯（可达）",
                OutputReach.reaches(junctionExitTurn, source, new OutputReach.Rect(13, 12, 13, 12)));

        // 桥带接收端不能再被相邻传送带喂料（link=-1 的桥端只收链接桥的货）。
        Grid bridgeReceiverSeed = new Grid();
        bridgeReceiverSeed.bridge(11, 10, -1, -1);
        bridgeReceiverSeed.belt(12, 10, 0);
        check("无链接桥端不能直接从工厂收货",
                !OutputReach.reaches(bridgeReceiverSeed, source, target));

        // 桥带链接端被链接侧来料时应拒收（checkAccept rel == rel2）。
        Grid bridgeWrongSide = new Grid();
        bridgeWrongSide.bridge(11, 10, 9, 10); // 链接到工厂所在侧（x0-1）
        check("桥带链接端不能从链接所在那一侧收货",
                !OutputReach.reaches(bridgeWrongSide, source, target));
    }

    /** 工单 09：失败指数退避与告警限频。 */
    private static void testRetryBackoffAndWarnThrottle() {
        section("失败退避与告警限频（工单 09）");

        // spec:96 "失败执行 30s → 60s → 120s 指数退避冷却"
        RetryBackoff backoff = new RetryBackoff();
        long key = RetryBackoff.pairKey(116, 80, 110, 83);
        check("未失败过的连接立即允许重试", backoff.allowed(key, 0));

        long t0 = 1000;
        backoff.recordFailure(key, t0);
        check("第一次失败后 30 秒内不再重试（1799 tick 仍冷却）",
                !backoff.allowed(key, t0 + 1799));
        check("第一次失败后满 30 秒（1800 tick）恢复重试",
                backoff.allowed(key, t0 + 1800));

        long t1 = t0 + 1800;
        backoff.recordFailure(key, t1);
        check("第二次失败后 60 秒内不再重试（3599 tick 仍冷却）",
                !backoff.allowed(key, t1 + 3599));
        check("第二次失败后满 60 秒（3600 tick）恢复重试",
                backoff.allowed(key, t1 + 3600));

        long t2 = t1 + 3600;
        backoff.recordFailure(key, t2);
        check("第三次失败后 120 秒内不再重试（7199 tick 仍冷却）",
                !backoff.allowed(key, t2 + 7199));
        check("第三次失败后满 120 秒（7200 tick）恢复重试",
                backoff.allowed(key, t2 + 7200));

        long t3 = t2 + 7200;
        backoff.recordFailure(key, t3);
        check("第四次失败仍封顶 120 秒（不无限翻倍）",
                !backoff.allowed(key, t3 + 7199) && backoff.allowed(key, t3 + 7200));

        long other = RetryBackoff.pairKey(1, 2, 3, 4);
        check("不同连接对的退避互不影响", other != key && backoff.allowed(other, 0));
        check("坐标不同退避键不同",
                RetryBackoff.pairKey(116, 80, 110, 83) != RetryBackoff.pairKey(116, 80, 110, 84));

        backoff.recordSuccess(key);
        check("成功后清除退避记录，可立即重试", backoff.allowed(key, t3));
        backoff.recordFailure(key, t3 + 10);
        check("成功后再次失败重新从 30 秒起算（不是接着 120 秒）",
                backoff.allowed(key, t3 + 10 + 1800));

        // spec:96 "确保同坐标同原因告警在任意 30 游戏秒内 ≤4 次"
        WarnThrottle warn = new WarnThrottle();
        int allowed = 0;
        for (int i = 0; i < 6; i++) {
            if (warn.allow(110, 83, "没有可行路线", 1000 + i)) {
                allowed++;
            }
        }
        checkInt("同坐标同原因连续 6 次告警只放行 4 次", 4, allowed);
        check("窗口内第 5 次之后继续拒绝",
                !warn.allow(110, 83, "没有可行路线", 1000 + 1700));
        // 边界与 DeadlockRules 对齐：t < tick - 1800 才滑出，t=2800 时 1000 仍在窗口内。
        check("恰好 30 秒边界仍算在窗口内（t=2800 的 1000 未严格滑出）",
                !warn.allow(110, 83, "没有可行路线", 1000 + 1800));
        check("窗口边界过后恢复放行（t=2801 时 1000 严格滑出）",
                warn.allow(110, 83, "没有可行路线", 1000 + 1801));
        check("不同坐标独立计数",
                warn.allow(111, 83, "没有可行路线", 1000));
        check("同坐标不同原因独立计数",
                warn.allow(110, 83, "计划校验不通过", 1000));
        check("同坐标同原因 30 秒内恰 4 次边界：第 4 次放行、第 5 次拒绝",
                warn.allow(200, 200, "r", 5000)
                        && warn.allow(200, 200, "r", 5001)
                        && warn.allow(200, 200, "r", 5002)
                        && warn.allow(200, 200, "r", 5003)
                        && !warn.allow(200, 200, "r", 5004));
        // DeadlockRules 用 t < tick - 1800 才删除，所以 t=6800 时 5000 仍在窗口内
        check("窗口下边界与 DeadlockRules 对齐：t=6800 仍拒绝（5000 未严格小于 5000）",
                !warn.allow(200, 200, "r", 6800));
        check("t=6801 时 5000 严格滑出，恢复放行",
                warn.allow(200, 200, "r", 6801));
    }

    /** 工单 10：基础加工台数目标与第 2 台门槛（纯 Java 判定，spec:96 原文抄在注释里）。 */
    private static void testProcessingTargets() {
        section("基础加工台数目标（工单 10）");

        // spec:96 "石墨压机（目标 1→2 台，第 2 台门槛沿用：首台就位、熔炉已建、核心石墨 ≥20、
        // 离旧压机 ≥6 格）"
        check("首台未就位（pressCount=0）不建第 2 台压机",
                !mindustryai.schedule.ProcessingTargets.secondPressReady(0, true, 100));
        check("熔炉未建时不建第 2 台压机（spec:96 第二条门槛）",
                !mindustryai.schedule.ProcessingTargets.secondPressReady(1, false, 100));
        check("核心石墨 <20 时不建第 2 台压机（边界：19 拒绝）",
                !mindustryai.schedule.ProcessingTargets.secondPressReady(1, true, 19));
        check("核心石墨 =20 时建第 2 台压机（边界：20 放行）",
                mindustryai.schedule.ProcessingTargets.secondPressReady(1, true, 20));
        check("已有 2 台压机时不再建第 3 台（目标就是 2）",
                !mindustryai.schedule.ProcessingTargets.secondPressReady(2, true, 100));
        check("离旧压机 =6 格刚好达标（边界：6 放行 / 5 拒绝）",
                mindustryai.schedule.ProcessingTargets.farEnoughFromOldPress(6)
                        && !mindustryai.schedule.ProcessingTargets.farEnoughFromOldPress(5));

        // spec:96 "硅熔炉（目标 1→2 台，收编旧阶段 32）"：首台就位即补第 2 台
        check("首台熔炉未建时不建第 2 台熔炉",
                !mindustryai.schedule.ProcessingTargets.secondSmelterReady(0));
        check("首台熔炉已建（smelterCount=1）时补第 2 台",
                mindustryai.schedule.ProcessingTargets.secondSmelterReady(1));
        check("已有 2 台熔炉时不再建第 3 台（目标就是 2）",
                !mindustryai.schedule.ProcessingTargets.secondSmelterReady(2));
        checkInt("目标台数 = 2（spec:96「目标 1→2 台」）",
                2, mindustryai.schedule.ProcessingTargets.TARGET);

        // 第 2 台放不下时不能无限重试、也不能从此再也不试：连续 20 轮失败 → 冷却 20 轮 → 再试。
        check("stall 未到 20 轮时仍在尝试",
                !mindustryai.schedule.ProcessingTargets.coolingDown(0, 20, 20)
                        && !mindustryai.schedule.ProcessingTargets.coolingDown(19, 20, 20));
        check("stall 到 20 轮进入冷却（边界：20 冷却 / 39 仍冷却）",
                mindustryai.schedule.ProcessingTargets.coolingDown(20, 20, 20)
                        && mindustryai.schedule.ProcessingTargets.coolingDown(39, 20, 20));
        check("冷却 20 轮过后恢复尝试（边界：40 不再冷却）",
                !mindustryai.schedule.ProcessingTargets.coolingDown(40, 20, 20));
        int stall = 0;
        stall = mindustryai.schedule.ProcessingTargets.advanceStall(stall, 20, 20);
        check("advanceStall 把 0 推成 1（仍在尝试区间）",
                stall == 1 && !mindustryai.schedule.ProcessingTargets.coolingDown(stall, 20, 20));
        int atCap = 39;
        int wrapped = mindustryai.schedule.ProcessingTargets.advanceStall(atCap, 20, 20);
        checkInt("advanceStall 在 stall+retry 处归零（冷却结束重新开始）", 0, wrapped);
    }

    /** 工单 06：组件级运行时开关与预设档位（纯 Java 内核）。 */
    private static void testRuntimeSwitchesPresets() {
        section("运行时开关与预设（工单 06）");

        // —— 预设集合：spec:127 的四个档位 ——
        var economy = BuildPreset.components(BuildPreset.Preset.ECONOMY_ONLY);
        check("economy-only = 采矿+加工+电力+高级加工",
                economy.size() == 4
                        && economy.contains(BuildPreset.ComponentId.BASIC_MINING)
                        && economy.contains(BuildPreset.ComponentId.BASIC_PROCESSING)
                        && economy.contains(BuildPreset.ComponentId.POWER)
                        && economy.contains(BuildPreset.ComponentId.ADVANCED_PROCESSING));

        var industrial = BuildPreset.components(BuildPreset.Preset.INDUSTRIAL);
        check("industrial = economy + 防御维修",
                industrial.size() == 5
                        && industrial.contains(BuildPreset.ComponentId.DEFENSE)
                        && industrial.containsAll(economy));

        var full = BuildPreset.components(BuildPreset.Preset.FULL_MILITARY);
        check("full-military = industrial + 单位工厂（高级挖矿默认关）",
                full.size() == 6
                        && full.contains(BuildPreset.ComponentId.UNIT_FACTORY)
                        && full.containsAll(industrial)
                        && !full.contains(BuildPreset.ComponentId.ADVANCED_MINING));

        check("默认预设是 full-military", BuildPreset.DEFAULT_PRESET == BuildPreset.Preset.FULL_MILITARY);

        // —— 预设名解析（英文/中文/下划线宽松）——
        check("预设名解析英文", BuildPreset.parse("economy-only") == BuildPreset.Preset.ECONOMY_ONLY
                && BuildPreset.parse("industrial") == BuildPreset.Preset.INDUSTRIAL
                && BuildPreset.parse("full-military") == BuildPreset.Preset.FULL_MILITARY
                && BuildPreset.parse("legacy-0.6") == BuildPreset.Preset.LEGACY_0_6);
        check("预设名解析宽松格式", BuildPreset.parse("ECONOMY_ONLY") == BuildPreset.Preset.ECONOMY_ONLY
                && BuildPreset.parse("  full_military ") == BuildPreset.Preset.FULL_MILITARY);
        check("未知预设名返回 null", BuildPreset.parse("unknown") == null
                && BuildPreset.parse(null) == null);

        // —— 组件 id 解析 ——
        check("组件 id 解析英文与中文",
                BuildPreset.parseComponent("mining") == BuildPreset.ComponentId.BASIC_MINING
                        && BuildPreset.parseComponent("基础采矿") == BuildPreset.ComponentId.BASIC_MINING
                        && BuildPreset.parseComponent("factory") == BuildPreset.ComponentId.UNIT_FACTORY
                        && BuildPreset.parseComponent("防御维修") == BuildPreset.ComponentId.DEFENSE);
        check("未知组件名返回 null", BuildPreset.parseComponent("nope") == null);

        // —— State：预设默认值 ——
        BuildPreset.State state = new BuildPreset.State();
        check("默认预设下采矿/加工/电力/防御/工厂启用",
                state.enabled(BuildPreset.ComponentId.BASIC_MINING)
                        && state.enabled(BuildPreset.ComponentId.UNIT_FACTORY)
                        && state.enabled(BuildPreset.ComponentId.DEFENSE));
        check("默认预设下高级挖矿关闭",
                !state.enabled(BuildPreset.ComponentId.ADVANCED_MINING));
        check("默认预设未自定义", !state.customized());

        // —— 切换预设：全部组件重写为该预设默认 ——
        state.applyPreset(BuildPreset.Preset.ECONOMY_ONLY);
        check("切 economy-only 后工厂/防御关闭",
                !state.enabled(BuildPreset.ComponentId.UNIT_FACTORY)
                        && !state.enabled(BuildPreset.ComponentId.DEFENSE)
                        && state.enabled(BuildPreset.ComponentId.POWER));
        check("切 economy-only 后 militaryEnabled=false", !state.militaryEnabled());
        check("economy-only 不是 legacy 管线", !state.legacyPipeline());

        state.applyPreset(BuildPreset.Preset.INDUSTRIAL);
        check("industrial 有防御无工厂",
                state.enabled(BuildPreset.ComponentId.DEFENSE)
                        && !state.enabled(BuildPreset.ComponentId.UNIT_FACTORY));
        check("industrial militaryEnabled=true（防御启用）", state.militaryEnabled());

        // —— 单组件开关：只改一个，不影响其他 ——
        state.applyPreset(BuildPreset.Preset.FULL_MILITARY);
        state.setEnabled(BuildPreset.ComponentId.ADVANCED_MINING, true);
        check("单组件开启高级挖矿", state.enabled(BuildPreset.ComponentId.ADVANCED_MINING));
        check("单组件覆盖后 customized=true", state.customized());
        state.setEnabled(BuildPreset.ComponentId.POWER, false);
        check("单组件关闭电力不影响采矿",
                !state.enabled(BuildPreset.ComponentId.POWER)
                        && state.enabled(BuildPreset.ComponentId.BASIC_MINING));
        // 切预设清掉所有单组件覆盖
        state.applyPreset(BuildPreset.Preset.ECONOMY_ONLY);
        check("切换预设清空单组件覆盖（电力回默认开、高级挖矿回默认关）",
                state.enabled(BuildPreset.ComponentId.POWER)
                        && !state.enabled(BuildPreset.ComponentId.ADVANCED_MINING));

        // —— legacy-0.6：迁移期对照档 ——
        BuildPreset.State legacy = new BuildPreset.State();
        legacy.applyPreset(BuildPreset.Preset.LEGACY_0_6);
        check("legacy-0.6 走旧管线标记", legacy.legacyPipeline());
        check("legacy-0.6 沿用 0.6.12 经济行为（采矿/加工/电力/高级加工开）",
                legacy.enabled(BuildPreset.ComponentId.BASIC_MINING)
                        && legacy.enabled(BuildPreset.ComponentId.BASIC_PROCESSING)
                        && legacy.enabled(BuildPreset.ComponentId.POWER)
                        && legacy.enabled(BuildPreset.ComponentId.ADVANCED_PROCESSING)
                        && !legacy.enabled(BuildPreset.ComponentId.UNIT_FACTORY));

        // —— 持久化往返：load(export) 保留预设与显式覆盖 ——
        BuildPreset.State saved = new BuildPreset.State();
        saved.applyPreset(BuildPreset.Preset.INDUSTRIAL);
        saved.setEnabled(BuildPreset.ComponentId.ADVANCED_MINING, true);
        BuildPreset.State restored = new BuildPreset.State();
        restored.load(saved.preset(), saved.export());
        check("load/export 保留预设", restored.preset() == BuildPreset.Preset.INDUSTRIAL);
        check("load/export 保留单组件覆盖", restored.enabled(BuildPreset.ComponentId.ADVANCED_MINING));
        check("load/export 保留其他组件默认", restored.enabled(BuildPreset.ComponentId.DEFENSE)
                && !restored.enabled(BuildPreset.ComponentId.UNIT_FACTORY));

        // —— 阶段名表与组件映射同表（StageGates.NAMES 单一事实来源）——
        check("StageGates 阶段数 = 61 且名字表长度一致",
                mindustryai.schedule.StageGates.STAGE_COUNT == 61
                        && mindustryai.schedule.StageGates.NAMES.length == 61);
        int unnamed = 0;
        for (String n : mindustryai.schedule.StageGates.NAMES) {
            if (n == null || n.isBlank()) {
                unnamed++;
            }
        }
        check("阶段名表无空项", unnamed == 0);
        check("越界阶段名回落到「维护」",
                "维护".equals(mindustryai.schedule.StageGates.name(
                        mindustryai.schedule.StageGates.STAGE_COUNT)));

        // —— 旧编译期行为等价性：默认 full-military 比 economy-only 多工厂/防御 ——
        check("full-military 的军事组件多于 economy-only",
                BuildPreset.components(BuildPreset.Preset.FULL_MILITARY).size()
                        > BuildPreset.components(BuildPreset.Preset.ECONOMY_ONLY).size());

        // —— 阶段→组件映射（旧 61 阶段表；关闭组件时跳过对应阶段）——
        check("stage 10/12 归单位工厂，13/14 归防御维修，47/48（双管+弹药）归防御维修",
                mindustryai.schedule.StageGates.componentFor(10) == BuildPreset.ComponentId.UNIT_FACTORY
                        && mindustryai.schedule.StageGates.componentFor(12) == BuildPreset.ComponentId.UNIT_FACTORY
                        && mindustryai.schedule.StageGates.componentFor(13) == BuildPreset.ComponentId.DEFENSE
                        && mindustryai.schedule.StageGates.componentFor(14) == BuildPreset.ComponentId.DEFENSE
                        && mindustryai.schedule.StageGates.componentFor(47) == BuildPreset.ComponentId.DEFENSE
                        && mindustryai.schedule.StageGates.componentFor(48) == BuildPreset.ComponentId.DEFENSE);
        check("stage 46 归高级挖矿，stage 7/9 归电力，stage 35 归高级加工",
                mindustryai.schedule.StageGates.componentFor(46) == BuildPreset.ComponentId.ADVANCED_MINING
                        && mindustryai.schedule.StageGates.componentFor(7) == BuildPreset.ComponentId.POWER
                        && mindustryai.schedule.StageGates.componentFor(9) == BuildPreset.ComponentId.POWER
                        && mindustryai.schedule.StageGates.componentFor(35) == BuildPreset.ComponentId.ADVANCED_PROCESSING);
        int mappedMilitary = 0;
        int unmapped = 0;
        for (int stage = 0; stage < mindustryai.schedule.StageGates.STAGE_COUNT; stage++) {
            var id = mindustryai.schedule.StageGates.componentFor(stage);
            if (id == null) {
                unmapped++;
            } else if (id == BuildPreset.ComponentId.UNIT_FACTORY
                    || id == BuildPreset.ComponentId.DEFENSE) {
                mappedMilitary++;
            }
        }
        check("24 个军事阶段全部映射（旧 24 个军事阶段编号无遗漏）", mappedMilitary == 24);
        check("仅「扩建核心」阶段 19 无组件归属（始终允许）", unmapped == 1
                && mindustryai.schedule.StageGates.componentFor(19) == null);

        // —— allowed()：按组件开关裁剪阶段 ——
        BuildPreset.State industrialState = new BuildPreset.State();
        industrialState.applyPreset(BuildPreset.Preset.INDUSTRIAL);
        check("industrial（防御开、工厂关）允许 13/14/47/48、拒绝 10/12",
                mindustryai.schedule.StageGates.allowed(13, industrialState::enabled)
                        && mindustryai.schedule.StageGates.allowed(47, industrialState::enabled)
                        && mindustryai.schedule.StageGates.allowed(48, industrialState::enabled)
                        && !mindustryai.schedule.StageGates.allowed(10, industrialState::enabled)
                        && !mindustryai.schedule.StageGates.allowed(12, industrialState::enabled));
        BuildPreset.State fullState = new BuildPreset.State();
        fullState.applyPreset(BuildPreset.Preset.FULL_MILITARY);
        check("full-military 默认关闭高级挖矿（stage 46 被跳过）",
                !mindustryai.schedule.StageGates.allowed(46, fullState::enabled));
        check("无归属阶段 19 始终允许", mindustryai.schedule.StageGates.allowed(19, id -> false));
        check("关闭 BASIC_MINING 时,矿业阶段 0/1 被跳过",
                !mindustryai.schedule.StageGates.allowed(0, id -> false)
                        && !mindustryai.schedule.StageGates.allowed(1, id -> false));

        // —— 预设语义：legacy-0.6 组件集 = economy-only 集（但走旧阶段表路径）——
        check("legacy-0.6 与经济预设组件集相同但标记为旧管线",
                BuildPreset.components(BuildPreset.Preset.LEGACY_0_6)
                        .equals(BuildPreset.components(BuildPreset.Preset.ECONOMY_ONLY))
                        && legacy.legacyPipeline()
                        && !new BuildPreset.State().legacyPipeline());
    }

    /** 工单 07：旧阶段适配器的纯 Java 判定（跳过规则、下一阶段、预算、让位）。 */
    private static void testLegacyStagePlan() {
        section("旧阶段适配器（工单 07）");

        // spec:122 "未迁移的非军事旧阶段放进最末位的 LegacyStageAdapter，旧 24 个军事阶段不进适配器"
        // 跳过规则单一来源在 StageGates（规则 9）：18/20/28/29 归 BASIC_MINING 且适配器跳过。
        check("旧分矿阶段 18/20/28/29 归基础采矿且被 StageGates.adapterSkips 跳过",
                mindustryai.schedule.StageGates.isMigratedMiningStage(18)
                        && mindustryai.schedule.StageGates.isMigratedMiningStage(20)
                        && mindustryai.schedule.StageGates.isMigratedMiningStage(28)
                        && mindustryai.schedule.StageGates.isMigratedMiningStage(29)
                        && mindustryai.schedule.StageGates.adapterSkips(18)
                        && mindustryai.schedule.StageGates.adapterSkips(20)
                        && mindustryai.schedule.StageGates.adapterSkips(28)
                        && mindustryai.schedule.StageGates.adapterSkips(29));
        check("非分矿阶段不误判为跳过",
                !mindustryai.schedule.StageGates.adapterSkips(2)
                        && !mindustryai.schedule.StageGates.adapterSkips(19)
                        && !mindustryai.schedule.StageGates.adapterSkips(35));
        // 工单 10：旧加工阶段 30~34（第二压机/压机煤线2/第二硅熔炉/熔炉沙线2/熔炉煤线2）由基础加工组件接管。
        check("旧加工阶段 30~34 归基础加工且被 StageGates.adapterSkips 跳过（spec:96 收编旧阶段 32）",
                mindustryai.schedule.StageGates.isMigratedProcessingStage(30)
                        && mindustryai.schedule.StageGates.isMigratedProcessingStage(32)
                        && mindustryai.schedule.StageGates.isMigratedProcessingStage(34)
                        && mindustryai.schedule.StageGates.adapterSkips(30)
                        && mindustryai.schedule.StageGates.adapterSkips(32)
                        && mindustryai.schedule.StageGates.adapterSkips(34));
        check("29 与 35 不在已迁移加工阶段集合里（边界）",
                !mindustryai.schedule.StageGates.isMigratedProcessingStage(29)
                        && !mindustryai.schedule.StageGates.isMigratedProcessingStage(35));
        check("军事阶段（工厂/防御 24 个）不进适配器",
                !mindustryai.schedule.LegacyStagePlan.isAdapterStage(10)
                        && !mindustryai.schedule.LegacyStagePlan.isAdapterStage(13)
                        && !mindustryai.schedule.LegacyStagePlan.isAdapterStage(60));
        int militarySkipped = 0;
        for (int s = 0; s < mindustryai.schedule.StageGates.STAGE_COUNT; s++) {
            if (mindustryai.schedule.StageGates.isMilitary(s)) {
                militarySkipped++;
            }
        }
        checkInt("军事阶段数（票 07 要求全部不进适配器）", 24, militarySkipped);
        check("高级挖矿阶段 46 非军事，属适配器（由组件开关门控）",
                mindustryai.schedule.LegacyStagePlan.isAdapterStage(46)
                        && !mindustryai.schedule.StageGates.allowed(46, id -> false));
        check("经济阶段进适配器（0/2/7/19/35/39/58）",
                mindustryai.schedule.LegacyStagePlan.isAdapterStage(0)
                        && mindustryai.schedule.LegacyStagePlan.isAdapterStage(2)
                        && mindustryai.schedule.LegacyStagePlan.isAdapterStage(7)
                        && mindustryai.schedule.LegacyStagePlan.isAdapterStage(19)
                        && mindustryai.schedule.LegacyStagePlan.isAdapterStage(35)
                        && mindustryai.schedule.LegacyStagePlan.isAdapterStage(39)
                        && mindustryai.schedule.LegacyStagePlan.isAdapterStage(58));
        int adapterStages = 0;
        for (int s = 0; s < mindustryai.schedule.StageGates.STAGE_COUNT; s++) {
            if (mindustryai.schedule.LegacyStagePlan.isAdapterStage(s)) {
                adapterStages++;
            }
        }
        checkInt("适配器阶段数（61 − 24 军事 − 4 分矿 − 5 加工）", 28, adapterStages);
        check("越界阶段不是适配器阶段",
                !mindustryai.schedule.LegacyStagePlan.isAdapterStage(-1)
                        && !mindustryai.schedule.LegacyStagePlan.isAdapterStage(
                                mindustryai.schedule.StageGates.STAGE_COUNT));

        // —— nextAdapterStage：从当前位置找下一个可跑阶段，跳过军事与分矿 ——
        check("从 0 起下一个可跑阶段是 0",
                mindustryai.schedule.LegacyStagePlan.nextAdapterStage(0) == 0);
        check("从 10 起跳到 15（跳过 10-14 的军事阶段）",
                mindustryai.schedule.LegacyStagePlan.nextAdapterStage(10) == 15);
        check("从 17 起跳到 19（跳过 17 维修器、18 分矿）",
                mindustryai.schedule.LegacyStagePlan.nextAdapterStage(17) == 19);
        check("从 19 起是 19（扩建核心仍由适配器跑）",
                mindustryai.schedule.LegacyStagePlan.nextAdapterStage(19) == 19);
        check("从 29 起跳到 35（跳过 29 第二铅线之外的 30~34 已迁移加工阶段）",
                mindustryai.schedule.LegacyStagePlan.nextAdapterStage(29) == 35);
        check("从 60 起返回 STAGE_COUNT（没有可跑阶段）",
                mindustryai.schedule.LegacyStagePlan.nextAdapterStage(60)
                        == mindustryai.schedule.StageGates.STAGE_COUNT);

        // —— nextRunnableStage：适配器阶段 + 运行时组件开关都放行（关开关 = 跳过，不耗预算）——
        check("所有组件关掉时 nextRunnableStage 落到唯一无归属阶段 19，过了 19 就表尾（不卡禁用阶段等铜）",
                mindustryai.schedule.LegacyStagePlan.nextRunnableStage(0, id -> false) == 19
                        && mindustryai.schedule.LegacyStagePlan.nextRunnableStage(20, id -> false)
                        == mindustryai.schedule.StageGates.STAGE_COUNT);
        check("只关电力时 0 仍可跑，跳过 7-9/15/16/21 等到 19（无归属阶段始终允许）",
                mindustryai.schedule.LegacyStagePlan.nextRunnableStage(0,
                        id -> id != mindustryai.schedule.BuildPreset.ComponentId.POWER) == 0
                        && mindustryai.schedule.LegacyStagePlan.nextRunnableStage(7,
                        id -> id != mindustryai.schedule.BuildPreset.ComponentId.POWER) == 19);
        check("nextRunnableStage 同样跳过 24 个军事阶段（从 10 起、工厂/防御关 → 15）",
                mindustryai.schedule.LegacyStagePlan.nextRunnableStage(10, id ->
                        id != mindustryai.schedule.BuildPreset.ComponentId.UNIT_FACTORY
                                && id != mindustryai.schedule.BuildPreset.ComponentId.DEFENSE) == 15);

        // —— 预算：适配器走严格预算（不享受"铜在涨放宽 3/4"）+ 30 铜底线 ——
        // 价 40 / 核心铜 60：严格 40+30=70>60 拒绝；若误接线到 3/4 放宽则 30+30=60 放行。
        // （这是能区分"放宽"与"严格"的边界数字，替代原先 45/60 的恒真断言。）
        check("预算刚好覆盖成本 + 30 底线放行",
                mindustryai.schedule.LegacyStagePlan.budgetAllows(50, 80, 0));
        check("预算不足（50+30 > 70）拒绝",
                !mindustryai.schedule.LegacyStagePlan.budgetAllows(50, 70, 0));
        check("严格预算不放宽：成本 40、核心铜 60 → 拒绝（3/4 放宽才会放行）",
                !mindustryai.schedule.LegacyStagePlan.budgetAllows(40, 60, 0));
        check("heldCu 计入占用：80 库存、held 20、成本 40 → 可用 60 < 40+30 拒绝",
                !mindustryai.schedule.LegacyStagePlan.budgetAllows(40, 80, 20));
        check("heldCu 不阻止刚好达标的情况：库存 90、held 20、成本 40 → 70 ≥ 70 放行",
                mindustryai.schedule.LegacyStagePlan.budgetAllows(40, 90, 20));

        // —— decide：让位顺序 ——
        check("新管线忙时让位（不抢料）",
                mindustryai.schedule.LegacyStagePlan.decide(true, 0, true)
                        == mindustryai.schedule.LegacyStagePlan.Outcome.YIELD_PIPELINE_BUSY);
        check("新管线空闲但预算不足时让位",
                mindustryai.schedule.LegacyStagePlan.decide(false, 0, false)
                        == mindustryai.schedule.LegacyStagePlan.Outcome.YIELD_BUDGET);
        check("新管线空闲且预算通过时可以推进",
                mindustryai.schedule.LegacyStagePlan.decide(false, 0, true)
                        == mindustryai.schedule.LegacyStagePlan.Outcome.RUN);
        check("没有可跑旧阶段时交给维护期（EXHAUSTED）",
                mindustryai.schedule.LegacyStagePlan.decide(false,
                        mindustryai.schedule.StageGates.STAGE_COUNT - 1, true)
                        == mindustryai.schedule.LegacyStagePlan.Outcome.EXHAUSTED);

        // —— 重阶段节流：仅 46（18/20 已被适配器跳过，永远不跑）——
        check("46 钛矿线是重阶段（适配器要节流）",
                mindustryai.schedule.LegacyStagePlan.isHeavyAdapterStage(46));
        check("已跳过的 18/20 不算适配器重阶段",
                !mindustryai.schedule.LegacyStagePlan.isHeavyAdapterStage(18)
                        && !mindustryai.schedule.LegacyStagePlan.isHeavyAdapterStage(20));
        check("非重阶段（2 压机）不节流",
                !mindustryai.schedule.LegacyStagePlan.isHeavyAdapterStage(2));

        // —— 成本估算表：官方造价下界（评审抓到 19 核心 1000 铜只按 12 算）——
        // 参照 .tools/Mindustry-git/core/src/mindustry/content/Blocks.java 的 requirements。
        checkInt("扩建核心 19 按 core-shard 真实造价 1000 铜估算（不能放行 12 铜就排核心）",
                1000, mindustryai.schedule.LegacyStagePlan.stageCostCopper(19));
        check("19 的预算：核心铜 1030 放行（1000+30）、1029 拒绝",
                mindustryai.schedule.LegacyStagePlan.budgetAllows(
                        mindustryai.schedule.LegacyStagePlan.stageCostCopper(19), 1030, 0)
                        && !mindustryai.schedule.LegacyStagePlan.budgetAllows(
                        mindustryai.schedule.LegacyStagePlan.stageCostCopper(19), 1029, 0));
        check("第二台石墨压机 30 按 2×75 估算", 
                mindustryai.schedule.LegacyStagePlan.stageCostCopper(30) == 150);
        check("第二台硅熔炉 32 按 2×30 估算",
                mindustryai.schedule.LegacyStagePlan.stageCostCopper(32) == 60);
        check("压机 2 = 75 铜、熔炉 4 = 30 铜（官方造价）",
                mindustryai.schedule.LegacyStagePlan.stageCostCopper(2) == 75
                        && mindustryai.schedule.LegacyStagePlan.stageCostCopper(4) == 30);
        check("所有适配器阶段成本都 ≥ 0 且预算必查（null 安全：0 成本只要 ≥30 铜）",
                mindustryai.schedule.LegacyStagePlan.budgetAllows(0, 30, 0)
                        && !mindustryai.schedule.LegacyStagePlan.budgetAllows(0, 29, 0));
        // 复盘 07：成本表原来的 default -> 12 会把没登记的阶段（含 1000 铜的扩建核心）当 12 铜。
        // 现在默认分支抛错——遍历全部适配器阶段必须都能查到成本，新加阶段忘了登记就会红。
        int unregistered = 0;
        try {
            for (int s = 0; s < mindustryai.schedule.StageGates.STAGE_COUNT; s++) {
                if (mindustryai.schedule.LegacyStagePlan.isAdapterStage(s)) {
                    if (mindustryai.schedule.LegacyStagePlan.stageCostCopper(s) < 0) {
                        unregistered++;
                    }
                }
            }
        } catch (IllegalArgumentException e) {
            unregistered++;
        }
        check("28 个适配器阶段的成本全部登记（没有 default 兜底掩盖新阶段）",
                unregistered == 0);
        check("未登记阶段直接抛错而不是静默按默认值放行",
                throwsIllegalArgument(() -> mindustryai.schedule.LegacyStagePlan.stageCostCopper(99)));
    }

    private static boolean throwsIllegalArgument(Runnable body) {
        try {
            body.run();
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    /** 当前分节标题（section 结束时打印该节用例数，票面数字直接可抄——复盘 08）。 */
    private static String currentSection;
    /** 当前分节开始的用例序号。 */
    private static int sectionStartPassed;

    private static void section(String title) {
        endSection();
        currentSection = title;
        sectionStartPassed = passed;
        System.out.println();
        System.out.println("[" + title + "]");
    }

    /** 打印刚结束分节的用例数（格式：`[标题] (N)`，票面写"N 项"时照抄）。 */
    private static void endSection() {
        if(currentSection == null){
            return;
        }
        System.out.println("[" + currentSection + "] (" + (passed - sectionStartPassed) + " 项)");
        currentSection = null;
    }

    private static void check(String name, boolean condition) {
        if(condition){
            passed++;
            System.out.println("  [PASS] " + name);
        }else{
            failed++;
            System.out.println("  [FAIL] " + name);
        }
    }

    /**
     * 数值断言：失败时把实际值与期望值一起打出来（复盘 07——本轮 3 次「断言写错」）
     * 只看到 [FAIL] 时还得回去读实现/手算；带实际值能秒判是写错了期望还是实现错。
     */
    private static void checkInt(String name, int expected, int actual) {
        if(expected == actual){
            passed++;
            System.out.println("  [PASS] " + name);
        }else{
            failed++;
            System.out.println("  [FAIL] " + name + " 期望 " + expected + " 实际 " + actual);
        }
    }
}
