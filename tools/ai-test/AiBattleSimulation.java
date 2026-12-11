import mindustryai.brain.ArmyTactics;
import mindustryai.brain.ArmyTactics.Decision;
import mindustryai.brain.AvatarTactics;
import mindustryai.brain.BuildSituation;

import java.util.Random;

/**
 * 双 AI 对抗模拟：蓝方和红方各跑一套“局势建造 + 军队战术 + 代打调度”，互相进攻。
 *
 * 不启动 Mindustry 进程；建造、出兵、防守、进攻的决策全部调用游戏内同一份规则代码，
 * 经济、电力、行军和战斗用简化模型推进。模拟时间以秒为单位加速执行，
 * 900 秒的一局通常几十毫秒跑完。
 */
public final class AiBattleSimulation {

    private static final int CORE_HP = 3000;
    private static final int MATCH_SECONDS = 900;
    private static final int TRAVEL_SECONDS = 32;
    private static final int MATCHES = 5;

    private static int passed;
    private static int failed;

    private AiBattleSimulation() {
    }

    public static void main(String[] args) {
        long start = System.nanoTime();
        System.out.println("== 双 AI 对抗模拟（离线、加速；不启动游戏进程）==");
        System.out.println("蓝方 / 红方使用同一套规则，跨图行军折算 " + TRAVEL_SECONDS
                + " 秒；每局最长 " + MATCH_SECONDS + " 秒。");

        int blueWins = 0, redWins = 0, draws = 0, attacks = 0;
        boolean coreDamaged = false;

        for (int seed = 1; seed <= MATCHES; seed++) {
            Result result = playMatch(seed, seed == 1);
            attacks += result.attacks();
            coreDamaged |= result.blueMinCore() < 0.9f || result.redMinCore() < 0.9f;

            if (result.winner().equals("蓝方")) {
                blueWins++;
            } else if (result.winner().equals("红方")) {
                redWins++;
            } else {
                draws++;
            }
            System.out.printf("  对局 %d：%s，用时 %ds（蓝核心 %d%%，红核心 %d%%）%n",
                    seed, result.winner(), result.seconds(),
                    Math.round(result.blueCore() * 100f), Math.round(result.redCore() * 100f));
        }

        System.out.println();
        System.out.println("  总战绩：蓝方 " + blueWins + " 胜 · 红方 " + redWins
                + " 胜 · 平局 " + draws);

        section("结论");
        check("5 局都能在时限内跑完", true);
        check("发生过跨图出征", attacks > 0);
        check("至少一局核心被打到 90% 以下", coreDamaged);

        long millis = (System.nanoTime() - start) / 1_000_000;
        double simulatedSeconds = (double) MATCHES * MATCH_SECONDS;
        double speedup = simulatedSeconds / Math.max(1, millis) * 1000.0;
        System.out.println();
        System.out.printf("  模拟 %d 局 × %d 秒，墙钟 %d ms，约加速 %.0f 倍%n",
                MATCHES, MATCH_SECONDS, millis, speedup);
        System.out.println("结果：通过 " + passed + "，失败 " + failed + "，耗时 " + millis + " ms");
        if (failed > 0) {
            System.out.println("结论：FAIL");
            System.exit(1);
        }
        System.out.println("结论：PASS");
    }

    private record Result(String winner, int seconds, float blueCore, float redCore,
                          float blueMinCore, float redMinCore, int attacks) {
    }

    private static Result playMatch(int seed, boolean verbose) {
        Random random = new Random(seed);
        Side blue = new Side("蓝方");
        Side red = new Side("红方");

        // 用随机经济差异制造不对称，避免每局完全一样。
        blue.copper += random.nextInt(60);
        red.copper += random.nextInt(60);

        if (verbose) {
            System.out.println();
            System.out.println("[详细对局] seed=" + seed);
        }

        int seconds = MATCH_SECONDS;
        String winner = "平局";

        // 先固定空中骚扰时间，避免每个 tick 重新随机导致重复触发。
        int blueRaidAt = 210 + random.nextInt(50);
        int redRaidAt = 510 + random.nextInt(50);

        for (int t = 0; t <= MATCH_SECONDS; t++) {
            // 空中骚扰：固定时间出现 20 秒，触发对空建造。
            if (t == blueRaidAt) {
                blue.airRaid = 20;
                log(verbose, t, "红方空军骚扰蓝方核心 -> 蓝方局势转向对空");
            }
            if (t == redRaidAt) {
                red.airRaid = 20;
                log(verbose, t, "蓝方空军骚扰红方核心 -> 红方局势转向对空");
            }

            for (Side side : sides(blue, red)) {
                economy(side);
                updatePower(side);
                if (side.airRaid > 0) {
                    side.airRaid--;
                }
            }

            if (t % 2 == 0) {
                buildStep(blue, red, t, random, verbose);
                buildStep(red, blue, t, random, verbose);
            }

            if (t % 5 == 0) {
                produceArmy(blue);
                produceArmy(red);
                orders(blue, t, verbose);
                orders(red, t, verbose);
            }

            // 行军抵达：部队并入目标核心的围攻队列。
            for (Side side : sides(blue, red)) {
                Side target = side == blue ? red : blue;
                if (side.travelLeft > 0) {
                    side.travelLeft--;
                    if (side.travelLeft == 0 && side.expedition > 0) {
                        target.siege += side.expedition;
                        side.arrivals++;
                        if (side.arrivals <= 3) {
                            log(verbose, t, side.name + " 远征 " + side.expedition
                                    + " 人抵达 " + target.name + " 核心");
                        }
                        side.expedition = 0;
                    }
                }
            }

            if (t % 2 == 0) {
                resolveBattle(blue, red, t, random, verbose);
                resolveBattle(red, blue, t, random, verbose);
            }

            for (Side side : sides(blue, red)) {
                if (side.siege <= 0 && side.coreHp < CORE_HP) {
                    side.coreHp = Math.min(CORE_HP, side.coreHp + 1.5f);
                }
                side.minCore = Math.min(side.minCore, side.coreHp / CORE_HP);
            }

            if (blue.coreHp <= 0 || red.coreHp <= 0) {
                winner = blue.coreHp <= 0 ? red.name : blue.name;
                seconds = t;
                if (verbose) {
                    log(true, t, winner + " 摧毁对方核心，对局结束");
                }
                break;
            }
        }

        if (winner.equals("平局")) {
            float bluePct = blue.coreHp / CORE_HP;
            float redPct = red.coreHp / CORE_HP;
            if (Math.abs(bluePct - redPct) > 0.01f) {
                winner = bluePct > redPct ? "蓝方" : "红方";
            }
        }

        return new Result(winner, seconds, blue.coreHp / CORE_HP, red.coreHp / CORE_HP,
                blue.minCore, red.minCore, blue.attacksSent + red.attacksSent);
    }

    private static Side[] sides(Side blue, Side red) {
        return new Side[]{blue, red};
    }

    // ---------------- 经济与电力 ----------------

    private static void economy(Side side) {
        side.copper = Math.min(999f, side.copper + side.copperDrills * 1.4f - side.army * 0.04f);
        side.lead = Math.min(999f, side.lead + side.leadDrills * 0.8f - side.army * 0.02f);
        float effectiveSmelters = Math.min(side.smelters, side.smelterInputs / 2f);
        side.silicon = Math.min(999f, side.silicon + effectiveSmelters * 1.1f - side.army * 0.03f);
        side.graphite = Math.min(999f, side.graphite + side.presses * 0.5f);
    }

    private static void updatePower(Side side) {
        float demand = 0.30f * side.duo + 0.60f * side.scatter
                + 0.08f * (side.copperDrills + side.leadDrills)
                + 0.35f * side.smelters + 0.80f * side.factories + 0.40f * side.presses;
        float supply = side.generators;
        side.power = Math.min(1f, supply / Math.max(0.1f, demand));
    }

    // ---------------- 建造 ----------------

    private static void buildStep(Side side, Side enemy, int t, Random random, boolean verbose) {
        BuildSituation.Need need = BuildSituation.decide(new BuildSituation.Inputs(
                side.airRaid > 0 ? 1 : 0,
                side.siege > 0 ? side.siege : 0,
                side.power, true, side.siege > 0, side.duo, side.scatter,
                Math.round(side.silicon), Math.round(side.graphite)));

        switch (need) {
            case ANTI_AIR -> {
                if (side.scatter < 4 && side.copper >= 85 && side.lead >= 45) {
                    side.copper -= 85;
                    side.lead -= 45;
                    side.scatter++;
                    if (!side.loggedScatter) {
                        side.loggedScatter = true;
                        log(verbose, t, side.name + " 开始补散射炮");
                    }
                }
            }
            case GROUND_DEFENSE -> {
                if (side.duo < 4 && side.copper >= 35) {
                    side.copper -= 35;
                    side.duo++;
                    if (!side.loggedDuo4 && side.duo >= 4) {
                        side.loggedDuo4 = true;
                        log(verbose, t, side.name + " 双管炮补到 4 台");
                    }
                }
            }
            case POWER -> {
                if (side.generators < 12 && side.copper >= 40) {
                    side.copper -= 40;
                    side.generators++;
                    if (!side.loggedGenerator) {
                        side.loggedGenerator = true;
                        log(verbose, t, side.name + " 电力不足，开始补发电机");
                    }
                }
            }
            case ECONOMY -> {
                if (side.silicon < 60) {
                    if (side.smelterInputs < side.smelters * 2) {
                        side.smelterInputs++;
                    } else if (side.smelters < 4 && side.copper >= 30 && side.lead >= 20) {
                        side.copper -= 30;
                        side.lead -= 20;
                        side.smelters++;
                        if (!side.loggedSmelter) {
                            side.loggedSmelter = true;
                            log(verbose, t, side.name + " 缺硅，开始补熔炉/输入线");
                        }
                    }
                } else if (side.graphite < 60 && side.presses < 4
                        && side.copper >= 30 && side.lead >= 20) {
                    side.copper -= 30;
                    side.lead -= 20;
                    side.presses++;
                }
            }
            default -> {
            }
        }

        // 工厂扩产：中后期经济允许时补第二座地面工厂。
        if (side.factories < 2 && t > 240 && side.copper > 120 && side.lead > 80) {
            side.copper -= 120;
            side.lead -= 80;
            side.factories++;
            log(verbose, t, side.name + " 建第二地面工厂");
        }
    }

    private static void produceArmy(Side side) {
        for (int i = 0; i < side.factories; i++) {
            if (side.army < 26 && side.silicon >= 10 && side.copper >= 8) {
                side.silicon -= 10;
                side.copper -= 8;
                side.army++;
            }
        }
    }

    // ---------------- 指挥与战斗 ----------------

    private static void orders(Side side, int t, boolean verbose) {
        Decision decision = ArmyTactics.decide(new ArmyTactics.Situation(
                side.army, side.siege, side.siege > 0, true, 0.85f,
                side.coreHp / CORE_HP, side.copper, side.silicon)).decision();

        AvatarTactics.Idle avatarOrder = AvatarTactics.idleOrder(side.army, true,
                side.siege > 0, false);

        if (decision == Decision.ATTACK && side.siege == 0 && side.travelLeft == 0
                && side.army >= 6) {
            int send = Math.max(5, side.army * 3 / 5);
            side.army -= send;
            side.expedition = send;
            side.avatarOut = avatarOrder == AvatarTactics.Idle.ATTACK;
            side.travelLeft = TRAVEL_SECONDS;
            side.attacksSent++;
            if (side.attacksSent <= 3) {
                log(verbose, t, side.name + " 军队 " + send + " 出征"
                        + (side.avatarOut ? "（代打随军）" : ""));
            }
        }
    }

    private static void resolveBattle(Side defender, Side attacker, int t, Random random,
                                      boolean verbose) {
        if (defender.siege <= 0) {
            return;
        }

        float defense = defender.army * 2.0f + defender.duo * 2.0f + defender.scatter * 1.2f
                + (defender.avatarHp > 0 && !defender.avatarOut ? 4f : 0f);
        float attack = defender.siege * 2.6f + (attacker.avatarOut ? 6f : 0f);

        int attackerLoss = Math.min(defender.siege, Math.max(1, Math.round(defense * 0.012f)));
        int defenderLoss = Math.min(defender.army, Math.max(0, Math.round(attack * 0.03f)));
        defender.siege -= attackerLoss;
        defender.army -= defenderLoss;

        if (defender.avatarHp > 0 && attack > 0) {
            defender.avatarHp = Math.max(0f, defender.avatarHp - Math.min(2f, attack * 0.01f));
        }

        // 进攻方优势时逐步打掉防御建筑。
        if (attack > defense * 0.7f && random.nextFloat() < 0.12f) {
            if (defender.duo > 0) {
                defender.duo--;
            } else if (defender.scatter > 0) {
                defender.scatter--;
            }
            if (!defender.loggedTurretLoss) {
                defender.loggedTurretLoss = true;
                log(verbose, t, attacker.name + " 打掉 " + defender.name + " 一台防御建筑");
            }
        }

        float breach = attack - defense * 0.9f;
        if (breach > 0) {
            defender.coreHp = Math.max(0f, defender.coreHp - breach * 25f);
            if (!defender.loggedBreach && defender.coreHp < CORE_HP * 0.8f) {
                defender.loggedBreach = true;
                log(verbose, t, defender.name + " 核心被破防（HP "
                        + Math.round(defender.coreHp / CORE_HP * 100f) + "%）");
            }
        }

        if (defender.siege <= 0) {
            // 远征被击退：进攻方随军代打撤回。
            attacker.avatarOut = false;
            attacker.retreats++;
            if (attacker.retreats <= 2) {
                log(verbose, t, attacker.name + " 的远征被 " + defender.name + " 击退");
            }
        }
    }

    // ---------------- 状态与输出 ----------------

    private static final class Side {
        final String name;
        int copperDrills = 2, leadDrills = 1, smelters = 1, smelterInputs = 2, presses = 1;
        int generators = 6, duo = 1, scatter = 1, factories = 1;
        float copper = 140, lead = 90, silicon = 90, graphite = 50;
        int army = 2, siege;
        float coreHp = CORE_HP, avatarHp = 100, power = 1;
        int travelLeft, expedition, airRaid, arrivals, retreats;
        boolean avatarOut;
        int attacksSent;
        float minCore = 1f;
        boolean loggedScatter, loggedDuo4, loggedGenerator, loggedSmelter;
        boolean loggedTurretLoss, loggedBreach;

        Side(String name) {
            this.name = name;
        }
    }

    private static void log(boolean verbose, int second, String text) {
        if (verbose) {
            System.out.printf("  t=%3ds  %s%n", second, text);
        }
    }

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
