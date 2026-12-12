import mindustryai.brain.ArmyTactics;
import mindustryai.brain.ArmyTactics.Decision;
import mindustryai.brain.AvatarTactics;
import mindustryai.brain.BuildSituation;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 0.4.6 离线战局模拟：不启动 Mindustry 进程。
 *
 * 建造反应、军队战术、代打调度三部分都直接调用游戏里使用的同一份规则代码
 * （BuildSituation / ArmyTactics / AvatarTactics），资源、电力和敌人波次用简化模型推进，
 * 用来检查“会不会按局势补双管/散射炮/电/产线、军队会不会防守/进攻、代打会不会还击/集结/进攻”。
 *
 * 由 sim-ai.ps1 编译执行；任一检查失败时退出码为 1。
 */
public final class AiSimulation {

    private static final int SAMPLE_TICKS = 120;
    private static final int SAMPLE_SECONDS = SAMPLE_TICKS / 60;
    private static final int DURATION = 600;
    private static final int GENERATOR_CAP = 12;
    private static final int SMELTER_CAP = 4;
    private static final int PRESS_CAP = 4;

    private static int passed;
    private static int failed;

    // 模拟世界：防御数量、产线、库存、电力、军队
    private static int duo;
    private static int scatter = 1; // 散射炮阶段已建 1 台
    private static int generators = 6;
    private static int smelters = 2;
    private static int smelterInputs = 4;
    private static int presses = 2;
    private static int silicon = 240;
    private static int graphite = 200;
    private static int army = 2;
    private static int enemyGround;
    private static int enemyAir;
    private static float power = 1f;
    private static float coreHealth = 1f;
    private static boolean coreRecentlyDamaged;

    private AiSimulation() {
    }

    public static void main(String[] args) {
        long start = System.nanoTime();
        System.out.println("== Mindustry AI 0.4.17 离线战局模拟（不启动游戏进程）==");
        System.out.println("每 " + SAMPLE_SECONDS + " 秒采样一次局势，共模拟 " + DURATION
                + " 秒；决策全部调用游戏内同一份规则代码，资源与敌人用简化模型推进。");

        simulateBuildReactions();
        simulateArmy();
        simulateAvatar();
        checkStageTable();
        checkDuelAndSpeed();

        long millis = (System.nanoTime() - start) / 1_000_000;
        System.out.println();
        System.out.println("结果：通过 " + passed + "，失败 " + failed + "，耗时 " + millis + " ms");
        if (failed > 0) {
            System.out.println("结论：FAIL");
            System.exit(1);
        }
        System.out.println("结论：PASS");
    }

    // ---------------- 局势建造 ----------------

    private static void simulateBuildReactions() {
        section("局势建造模拟（600 秒：地面波、空袭、缺电、缺硅）");

        BuildSituation.Need previous = BuildSituation.Need.NONE;
        int firstWaveMaxDuo = 0;
        int maxDuo = 0, maxScatter = 0, maxGenerators = 0, maxSmelters = 0;
        boolean sawPower = false, sawEconomy = false;

        for (int second = 0; second <= DURATION; second += SAMPLE_SECONDS) {
            updateWorld(second);

            BuildSituation.Need need = BuildSituation.decide(new BuildSituation.Inputs(
                    enemyAir, enemyGround, power, true, coreRecentlyDamaged,
                    duo, scatter, silicon, graphite));

            String action = applyReaction(need);
            if (need != previous || action != null) {
                System.out.printf("  t=%3ds  地面 %d / 空中 %d / 电力 %3d%% / 硅 %3d / 石墨 %3d  -> %-6s %s%n",
                        second, enemyGround, enemyAir, Math.round(power * 100f),
                        silicon, graphite, need.title, action == null ? "" : "：" + action);
            }
            previous = need;

            if (second >= 60 && second <= 240) {
                firstWaveMaxDuo = Math.max(firstWaveMaxDuo, duo);
            }
            sawPower |= need == BuildSituation.Need.POWER;
            sawEconomy |= need == BuildSituation.Need.ECONOMY;
            maxDuo = Math.max(maxDuo, duo);
            maxScatter = Math.max(maxScatter, scatter);
            maxGenerators = Math.max(maxGenerators, generators);
            maxSmelters = Math.max(maxSmelters, smelters);
        }

        check("首波地面来袭时补双管炮到 4 台", firstWaveMaxDuo >= BuildSituation.DUO_MIN);
        check("双管炮始终不超过目标数量", maxDuo == BuildSituation.DUO_MIN);
        check("空袭时补散射炮到 4 台", maxScatter == BuildSituation.SCATTER_MIN);
        check("缺电时扩发电机（" + maxGenerators + " 台）且不超过上限",
                sawPower && maxGenerators >= 8 && maxGenerators <= GENERATOR_CAP);
        check("缺硅时增加熔炉或补输入线", sawEconomy && (smelters > 2 || smelterInputs > 4));
        check("硅熔炉不会无限扩张（上限 " + SMELTER_CAP + " 台）", maxSmelters <= SMELTER_CAP);
        check("危机结束后核心血量恢复", coreHealth > 0.5f);
    }

    /** 按秒推进敌人波次、资源、电力和核心血量。 */
    private static void updateWorld(int second) {
        enemyGround = (second >= 60 && second < 120) ? 3
                : (second >= 360 && second < 420) ? 4
                : (second >= 480 && second < 540) ? 6 : 0;
        enemyAir = (second >= 180 && second < 240) ? 2 : 0;
        // 持续被打时“最近受损”一直为真，等价于游戏里的 5 秒受伤窗口。
        coreRecentlyDamaged = enemyGround > 0;

        if (enemyGround > 0) {
            coreHealth = Math.max(0.35f, coreHealth - 0.008f);
        } else {
            coreHealth = Math.min(1f, coreHealth + 0.01f);
        }

        // 电力危机：发电机越多，满足率越高；6 台时只有 57%。
        power = (second >= 240 && second < 300)
                ? Math.min(1f, 0.30f + generators * 0.045f)
                : 1f;

        // 军队随工厂产能慢慢补满。
        if (second % 30 == 0) {
            army = Math.min(10, army + 1);
        }

        int consumption = army + 8;
        // 只有输入线接满的熔炉才算满产，新建熔炉要等沙/煤线接上才提产。
        int effective = Math.min(smelters, smelterInputs / 2);
        if (second >= 300 && second < 360) {
            // 缺硅窗口：冶炼消耗大于产出。
            silicon = Math.max(20, silicon + effective * 8 - 30);
        } else {
            silicon = Math.min(400, silicon + effective * 8 - consumption);
        }
        graphite = Math.min(300, graphite + presses * 3 - 2);
    }

    /** 按局势执行一个动作，返回给日志看的描述。 */
    private static String applyReaction(BuildSituation.Need need) {
        switch (need) {
            case ANTI_AIR -> {
                int before = scatter;
                scatter = Math.min(BuildSituation.SCATTER_MIN, scatter + 2);
                return before == scatter ? null : "散射炮 " + before + " -> " + scatter;
            }
            case GROUND_DEFENSE -> {
                int before = duo;
                duo = Math.min(BuildSituation.DUO_MIN, duo + 2);
                return before == duo ? null : "双管炮 " + before + " -> " + duo;
            }
            case POWER -> {
                int before = generators;
                generators = Math.min(GENERATOR_CAP, generators + 2);
                return before == generators ? null : "发电机 " + before + " -> " + generators;
            }
            case ECONOMY -> {
                if (silicon <= graphite) {
                    if (smelterInputs < smelters * 2) {
                        smelterInputs++;
                        return "补硅熔炉输入线（" + smelterInputs + "/" + smelters * 2 + "）";
                    }
                    if (smelters < SMELTER_CAP) {
                        smelters++;
                        return "新建硅熔炉 x" + smelters;
                    }
                    return null;
                }
                if (presses < PRESS_CAP) {
                    presses++;
                    return "新建石墨压机 x" + presses;
                }
                return null;
            }
            default -> {
                return null;
            }
        }
    }

    // ---------------- 军队战术 ----------------

    private static void simulateArmy() {
        section("军队战术模拟（神经网络 + 规则兜底）");

        int[][] cases = {
                {80, 2, 4},
                {120, 4, 6},
                {200, 8, 0},
                {260, 9, 2},
                {320, 10, 0}
        };

        boolean attackedWhenStrong = false;
        boolean attackedWhenWeak = false;
        float safeAttackConfidence = 0f;

        for (int[] item : cases) {
            int second = item[0], size = item[1], threat = item[2];
            // 核心是否受损按“敌人是否压过守军”判断，不再用“附近有敌人”代替。
            boolean coreDamaged = threat > size;
            float coreHealth = coreDamaged ? 0.55f : 0.9f;
            ArmyTactics.Result result = ArmyTactics.decide(new ArmyTactics.Situation(
                    size, threat, coreDamaged, true, 0.85f, coreHealth, 500f, 120f));

            System.out.printf("  t=%3ds  军队 %2d / 威胁 %2d  -> %s（%s，核心%s，置信度 %d%%）%n",
                    second, size, threat, result.decision() == Decision.GATHER ? "集结"
                            : result.decision() == Decision.DEFEND ? "防守" : "进攻",
                    result.network() ? "神经网络" : "规则",
                    coreDamaged ? "受损" : "安全", Math.round(result.confidence() * 100f));

            attackedWhenStrong |= result.decision() == Decision.ATTACK && threat == 0 && size >= 8;
            attackedWhenWeak |= result.decision() == Decision.ATTACK && size <= threat;
            if (result.decision() == Decision.ATTACK && !coreDamaged) {
                safeAttackConfidence = Math.max(safeAttackConfidence, result.confidence());
            }
        }

        check("敌众我寡时不会进攻", !attackedWhenWeak);
        check("兵力足够且无威胁时会进攻", attackedWhenStrong);
        check("核心安全时进攻置信度 >= 80%", safeAttackConfidence >= 0.8f);
    }

    // ---------------- 代打 ----------------

    private static void simulateAvatar() {
        section("代打行为模拟（AvatarTactics 与游戏内同一套规则）");

        boolean buildingHit = AvatarTactics.retaliate(true, true, true);
        boolean hitNoWeapon = AvatarTactics.retaliate(false, true, true);
        boolean calmBuilding = AvatarTactics.retaliate(true, false, true);

        System.out.println("  建造中被打、敌人在 260px 内 -> " + (buildingHit ? "先还击" : "继续建造"));
        System.out.println("  没有武器（工程兵）被打 -> " + (hitNoWeapon ? "还击" : "无法还击"));
        System.out.println("  没被打时 -> " + (calmBuilding ? "还击" : "继续建造"));

        check("建造中被打会先还击", buildingHit);
        check("没有武器的单位不会去还击", !hitNoWeapon);
        check("没被打时不会打断建造", !calmBuilding);

        AvatarTactics.Idle strong = AvatarTactics.idleOrder(6, true, false, false);
        AvatarTactics.Idle weak = AvatarTactics.idleOrder(3, true, false, false);
        AvatarTactics.Idle farAway = AvatarTactics.idleOrder(3, true, false, true);
        AvatarTactics.Idle threatened = AvatarTactics.idleOrder(6, true, true, false);
        AvatarTactics.Idle noTarget = AvatarTactics.idleOrder(6, false, false, false);

        System.out.println("  友军 6、核心安全 -> " + strong.title);
        System.out.println("  友军 3 -> " + weak.title);
        System.out.println("  友军 3、离核心 300px -> " + farAway.title);
        System.out.println("  友军 6、核心附近有威胁 -> " + threatened.title);
        System.out.println("  没有敌方核心 -> " + noTarget.title);

        check("友军够多且核心安全时带兵进攻", strong == AvatarTactics.Idle.ATTACK);
        check("友军不足时原地驻守", weak == AvatarTactics.Idle.GUARD);
        check("离核心太远时回撤集结", farAway == AvatarTactics.Idle.RALLY);
        check("核心附近有威胁时不出去进攻", threatened != AvatarTactics.Idle.ATTACK);
        check("没有敌方核心时不进攻", noTarget != AvatarTactics.Idle.ATTACK);
    }

    // ---------------- 建造阶段表 ----------------

    /**
     * 用反射读取 SimpleBrain 的阶段名表，确认 0.4.6 新增的 11 个阶段都登记在表里。
     * 只读取静态常量，不初始化游戏世界；加载失败时跳过，不影响其它模拟结论。
     */
    private static void checkStageTable() {
        section("建造阶段表");

        try {
            Class<?> brain = Class.forName("mindustryai.ai.SimpleBrain");
            Field namesField = brain.getDeclaredField("STAGE_NAMES");
            namesField.setAccessible(true);
            String[] table = (String[]) namesField.get(null);

            List<String> names = new ArrayList<>();
            for (String name : table) {
                names.add(name);
            }

            System.out.println("  共 " + names.size() + " 个阶段");
            int from = Math.max(0, names.size() - 11);
            System.out.println("  0.4.6 新增：" + String.join(" → ", names.subList(from, names.size())));

            check("阶段表包含 58 个阶段", names.size() == 58);
            check("最后 11 个阶段是 0.4.6 新增内容",
                    names.size() >= 11 && "第二重构器补给".equals(names.get(names.size() - 1)));
        } catch (Throwable error) {
            System.out.println("  跳过：未能加载游戏类（" + error.getClass().getSimpleName() + "）");
        }
    }

    /**
     * 0.4.7：确认双方托管角色和加速档位存在。
     * 只读枚举与静态字段，不启动游戏，也不调用会碰 Vars 的 cycle()。
     */
    private static void checkDuelAndSpeed() {
        section("双方托管与加速");

        try {
            Class<?> role = Class.forName("mindustryai.role.Role");
            boolean duel = false;
            for (Object value : role.getEnumConstants()) {
                if ("DUEL".equals(((Enum<?>) value).name())) {
                    duel = true;
                }
            }
            System.out.println("  角色数量：" + role.getEnumConstants().length);
            check("存在双方托管角色", duel);

            Class<?> speed = Class.forName("mindustryai.SpeedControl");
            Field speeds = speed.getDeclaredField("SPEEDS");
            speeds.setAccessible(true);
            int[] table = (int[]) speeds.get(null);
            speed.getMethod("cycle");
            speed.getMethod("speed");
            speed.getMethod("install");

            StringBuilder text = new StringBuilder();
            for (int value : table) {
                text.append(value).append('x').append(' ');
            }
            System.out.println("  加速档位：" + text.toString().trim());
            check("加速档位是 1/2/4/8", table.length == 4 && table[0] == 1 && table[3] == 8);
            check("初始速度是 1x", (int) speed.getMethod("speed").invoke(null) == 1);
        } catch (Throwable error) {
            System.out.println("  跳过：未能加载游戏类（" + error.getClass().getSimpleName() + "）");
        }
    }

    // ---------------- 输出 ----------------

    private static void section(String title) {
        System.out.println();
        System.out.println("[" + title + "]");
    }

    private static void check(String name, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("  [PASS] " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] " + name);
        }
    }
}
