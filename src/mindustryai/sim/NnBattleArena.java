package mindustryai.sim;

import mindustryai.nn.ActionSpace;
import mindustryai.nn.MultiHeadNetwork;
import mindustryai.nn.NnDecision;
import mindustryai.nn.NnWorldView;
import mindustryai.nn.PolicyGate;
import mindustryai.nn.RuleTeacher;

import java.util.Random;

/**
 * 离线 NN 对战竞技场（0.6.12/0.6.13）：蓝方使用多头网络 v2 + 门控，红方使用旧规则基线。
 *
 * - 经济按真实成本/配方推进（见 {@link SimRules}），双方资源、地图丰度、行军距离完全对称；
 * - 四个头都参与：build 决定造什么，army 决定进攻/防守/撤退，target 给行军/防御小加成，
 *   layout 选择横线/楔形/纵队/龟缩编队；
 * - 多地图种子由 {@link SimRules#mapFor(long)} 生成；
 * - 返回胜率、非法动作、回退原因、单次决策延迟等指标，供 sim-nn.ps1 统计。
 */
public final class NnBattleArena {

    private static final float CLAMP_MAX = 999f;

    public record MatchResult(long seed, boolean nnWin, boolean draw, int seconds,
                              float nnCore, float ruleCore, int decisions, int nnDecisions,
                              int fallbackCount, int illegalCount, int lowConfidenceCount,
                              int suddenChangeCount, double decisionNanos) {
        public float score() {
            if (nnWin) {
                return 1f;
            }
            return draw ? 0.5f : 0f;
        }
    }

    private NnBattleArena() {
    }

    /** 蓝方 NN v2 + 门控 vs 红方旧规则基线。 */
    public static MatchResult playMatch(long seed, MultiHeadNetwork network, PolicyGate.Config gateConfig) {
        return runMatch(seed, network, null, gateConfig, null);
    }

    /**
     * 蓝方/红方各自指定策略：网络为 null 时该方走旧规则基线；
     * 供自博弈/进化/DAgger 对手池使用（双方都可以是网络）。
     */
    public static MatchResult playMatch(long seed, MultiHeadNetwork blueNetwork,
                                        MultiHeadNetwork redNetwork, PolicyGate.Config gateConfig) {
        return runMatch(seed, blueNetwork, redNetwork, gateConfig, null);
    }

    /**
     * 供 DAgger 使用：按当前策略（网络 + 门控）跑一局，收集约 1/4 决策点的世界状态
     * （每 8 秒一条），回来后交给 {@link RuleTeacher} 打标签继续训练。
     */
    public static java.util.List<NnWorldView> collectStates(long seed, MultiHeadNetwork network,
                                                            PolicyGate.Config gateConfig) {
        java.util.List<NnWorldView> states = new java.util.ArrayList<>();
        runMatch(seed, network, null, gateConfig, states);
        return states;
    }

    private static MatchResult runMatch(long seed, MultiHeadNetwork blueNetwork, MultiHeadNetwork redNetwork,
                                        PolicyGate.Config gateConfig, java.util.List<NnWorldView> collector) {
        SimRules.MapSeed map = SimRules.mapFor(seed);
        ArenaSide nn = new ArenaSide(blueNetwork == null ? "RuleBlue" : "NN", map);
        ArenaSide rule = new ArenaSide(redNetwork == null ? "Rule" : "RedNN", map);
        PolicyGate.State gateState = new PolicyGate.State();
        PolicyGate.State redGateState = new PolicyGate.State();
        PolicyGate.Config config = gateConfig == null ? new PolicyGate.Config() : gateConfig;
        Random random = new Random(seed * 31L + 7L);

        long decisionNanos = 0L;
        int seconds = SimRules.MATCH_SECONDS;
        boolean trace = Boolean.getBoolean("mindustryai.sim.trace");

        for (int t = 1; t <= SimRules.MATCH_SECONDS; t++) {
            tickEconomy(nn);
            tickEconomy(rule);
            if (trace && t % 60 == 0) {
                System.out.printf("  t=%3d NN[cu=%.0f pb=%.0f coal=%.0f sand=%.0f si=%.0f gr=%.0f d=%d/%d/%d/%d p=%d sm=%d g=%d k=%d f=%d duo=%d army=%d exp=%d core=%.0f%%]"
                                + " RULE[cu=%.0f pb=%.0f coal=%.0f sand=%.0f si=%.0f gr=%.0f d=%d/%d/%d/%d p=%d sm=%d g=%d k=%d f=%d duo=%d army=%d exp=%d core=%.0f%%]%n",
                        t, nn.copper, nn.lead, nn.coal, nn.sand, nn.silicon, nn.graphite,
                        nn.copperDrills, nn.leadDrills, nn.coalDrills, nn.sandDrills,
                        nn.presses, nn.smelters, nn.generators, nn.kilns, nn.factories,
                        nn.duo, nn.army, nn.expedition, nn.coreHp / SimRules.CORE_HP * 100f,
                        rule.copper, rule.lead, rule.coal, rule.sand, rule.silicon, rule.graphite,
                        rule.copperDrills, rule.leadDrills, rule.coalDrills, rule.sandDrills,
                        rule.presses, rule.smelters, rule.generators, rule.kilns, rule.factories,
                        rule.duo, rule.army, rule.expedition, rule.coreHp / SimRules.CORE_HP * 100f);
            }

            if (t % SimRules.DECISION_INTERVAL == 0) {
                NnWorldView nnView = viewFor(nn, rule, t);
                if (collector != null && t % 8 == 0) {
                    collector.add(NnWorldView.of(nnView.values()));
                }
                if (blueNetwork == null) {
                    applyActions(nn, rule, baselineActions(nn, rule), t);
                } else {
                    int[] ruleActions = RuleTeacher.ruleActions(nnView);
                    long start = System.nanoTime();
                    NnDecision decision = PolicyGate.decide(blueNetwork, nnView.values(),
                            ActionSpace.Mask.all(), ruleActions, gateState, config);
                    decisionNanos += System.nanoTime() - start;
                    applyActions(nn, rule, decision.actions(), t);
                }

                if (redNetwork == null) {
                    applyActions(rule, nn, baselineActions(rule, nn), t);
                } else {
                    NnWorldView redView = viewFor(rule, nn, t);
                    int[] redRule = RuleTeacher.ruleActions(redView);
                    NnDecision redDecision = PolicyGate.decide(redNetwork, redView.values(),
                            ActionSpace.Mask.all(), redRule, redGateState, config);
                    applyActions(rule, nn, redDecision.actions(), t);
                }
            }

            resolveTravel(nn, rule);
            resolveTravel(rule, nn);
            resolveCombat(nn, rule, random);
            resolveCombat(rule, nn, random);

            if (nn.siege <= 0 && nn.coreHp < SimRules.CORE_HP) {
                nn.coreHp = Math.min(SimRules.CORE_HP, nn.coreHp + 1.2f);
            }
            if (rule.siege <= 0 && rule.coreHp < SimRules.CORE_HP) {
                rule.coreHp = Math.min(SimRules.CORE_HP, rule.coreHp + 1.2f);
            }
            nn.minCore = Math.min(nn.minCore, nn.corePercent());
            rule.minCore = Math.min(rule.minCore, rule.corePercent());

            if (nn.coreHp <= 0f || rule.coreHp <= 0f) {
                seconds = t;
                break;
            }
        }

        boolean nnWin;
        boolean draw = false;
        if (nn.coreHp <= 0f && rule.coreHp <= 0f) {
            draw = true;
            nnWin = false;
        } else if (nn.coreHp <= 0f) {
            nnWin = false;
        } else if (rule.coreHp <= 0f) {
            nnWin = true;
        } else {
            float nnPct = nn.corePercent();
            float rulePct = rule.corePercent();
            if (Math.abs(nnPct - rulePct) <= 0.01f) {
                draw = true;
                nnWin = false;
            } else {
                nnWin = nnPct > rulePct;
            }
        }

        return new MatchResult(seed, nnWin, draw, seconds, nn.corePercent(), rule.corePercent(),
                gateState.totalCount(), gateState.nnCount(), gateState.ruleCount(),
                gateState.illegalCount(), gateState.lowConfidenceCount(),
                gateState.suddenChangeCount(), decisionNanos);
    }

    // ---------------- 经济（真实成本/配方） ----------------

    private static void tickEconomy(ArenaSide side) {
        SimRules.MapSeed map = side.map;
        float oreBonus = side.targetAction == ActionSpace.TargetAction.ORE_FIELD.ordinal()
                ? 1.05f : 1f;
        side.copper = Math.min(CLAMP_MAX, side.copper
                + side.copperDrills * SimRules.DRILL_RATE * map.copperRich() * oreBonus);
        side.lead = Math.min(CLAMP_MAX, side.lead
                + side.leadDrills * SimRules.DRILL_RATE * map.leadRich() * oreBonus);
        side.coal = Math.min(CLAMP_MAX, side.coal
                + side.coalDrills * SimRules.DRILL_RATE * map.coalRich() * oreBonus);
        side.sand = Math.min(CLAMP_MAX, side.sand
                + side.sandDrills * SimRules.DRILL_RATE * map.sandRich() * oreBonus);

        // 第二座地面工厂：双方同一条件，真实成本 50 铜 + 120 铅 + 80 硅。
        if (side.factories < 2
                && side.copper >= SimRules.FACTORY_COPPER
                && side.lead >= SimRules.FACTORY_LEAD
                && side.silicon >= SimRules.FACTORY_SILICON) {
            side.copper -= SimRules.FACTORY_COPPER;
            side.lead -= SimRules.FACTORY_LEAD;
            side.silicon -= SimRules.FACTORY_SILICON;
            side.factories++;
        }

        // 发电机只按当前用电需求烧煤（游戏里发电机按需出力，不会把煤白烧光）。
        float demand = side.smelters * SimRules.SMELTER_POWER
                + side.kilns * SimRules.KILN_POWER
                + side.factories * SimRules.FACTORY_POWER;
        side.powerDemand = demand;
        float wantedSupply = Math.min(demand, side.generators * SimRules.GENERATOR_POWER);
        float wantedFuel = SimRules.GENERATOR_POWER <= 0f ? 0f
                : wantedSupply / SimRules.GENERATOR_POWER * SimRules.GENERATOR_COAL_PER_SEC;
        float fuel = Math.min(side.coal, wantedFuel);
        side.coal -= fuel;
        float supply = SimRules.GENERATOR_COAL_PER_SEC <= 0f ? 0f
                : fuel / SimRules.GENERATOR_COAL_PER_SEC * SimRules.GENERATOR_POWER;
        side.powerSat = demand <= 0.0001f ? 1f : clamp01(supply / demand);

        // 石墨压机：2 煤 → 1 石墨 / 90 帧；产物到 200 就停，避免无意义烧煤。
        float pressCapacity = Math.max(0f, 200f - side.graphite) / SimRules.PRESS_GRAPHITE_PER_SEC;
        float pressRuns = Math.min(side.presses, Math.min(pressCapacity,
                side.coal / SimRules.PRESS_COAL_PER_SEC));
        if (pressRuns > 0f) {
            side.coal -= pressRuns * SimRules.PRESS_COAL_PER_SEC;
            side.graphite = Math.min(CLAMP_MAX, side.graphite
                    + pressRuns * SimRules.PRESS_GRAPHITE_PER_SEC);
        }

        // 硅熔炉：1 煤 + 2 沙 → 1 硅 / 40 帧，需要 0.5 电；硅到 300 就停。
        float smeltCapacity = Math.max(0f, 300f - side.silicon) / SimRules.SMELTER_SILICON_PER_SEC;
        float smeltRuns = Math.min(Math.min(side.smelters * side.powerSat, smeltCapacity),
                Math.min(side.coal / SimRules.SMELTER_COAL_PER_SEC,
                        side.sand / SimRules.SMELTER_SAND_PER_SEC));
        if (smeltRuns > 0f) {
            side.coal -= smeltRuns * SimRules.SMELTER_COAL_PER_SEC;
            side.sand -= smeltRuns * SimRules.SMELTER_SAND_PER_SEC;
            side.silicon = Math.min(CLAMP_MAX, side.silicon
                    + smeltRuns * SimRules.SMELTER_SILICON_PER_SEC);
        }

        // 玻璃窑炉：1 铅 + 1 沙 → 1 玻璃 / 30 帧，需要 0.6 电；玻璃到 100 就停。
        float kilnCapacity = Math.max(0f, 100f - side.metaglass) / SimRules.KILN_GLASS_PER_SEC;
        float kilnRuns = Math.min(Math.min(side.kilns * side.powerSat, kilnCapacity),
                Math.min(side.sand / SimRules.KILN_SAND_PER_SEC,
                        side.lead / SimRules.KILN_LEAD_PER_SEC));
        if (kilnRuns > 0f) {
            side.sand -= kilnRuns * SimRules.KILN_SAND_PER_SEC;
            side.lead -= kilnRuns * SimRules.KILN_LEAD_PER_SEC;
            side.metaglass = Math.min(CLAMP_MAX, side.metaglass
                    + kilnRuns * SimRules.KILN_GLASS_PER_SEC);
        }

        // 地面工厂：每台每 15 秒产 1 台 Dagger（10 硅 + 10 铅），吃 1.2 电。
        side.unitProgress += side.factories * side.powerSat / SimRules.FACTORY_SECONDS;
        int guard = 0;
        while (side.unitProgress >= 1f && guard++ < 8) {
            if (side.silicon >= SimRules.UNIT_SILICON && side.lead >= SimRules.UNIT_LEAD
                    && side.army < 40) {
                side.silicon -= SimRules.UNIT_SILICON;
                side.lead -= SimRules.UNIT_LEAD;
                side.army++;
                side.unitProgress -= 1f;
            } else {
                side.unitProgress = Math.min(side.unitProgress, 1f);
                break;
            }
        }
        if (side.siege <= 0) {
            side.recentlyDamaged = false;
        }
    }

    // ---------------- 决策 ----------------

    private static void applyActions(ArenaSide self, ArenaSide enemy, int[] actions, int second) {
        if (actions == null || actions.length < ActionSpace.HEADS) {
            return;
        }
        self.decisions++;
        self.targetAction = actions[ActionSpace.TARGET];
        applyBuild(self, actions[ActionSpace.BUILD]);
        applyArmy(self, enemy, actions[ActionSpace.ARMY], second);
        applyLayout(self, actions[ActionSpace.LAYOUT]);
    }

    private static void applyBuild(ArenaSide side, int action) {
        if (action == ActionSpace.BuildAction.MINE_COPPER.ordinal()) {
            if (side.copper >= SimRules.DRILL_COPPER && side.copperDrills < 8) {
                side.copper -= SimRules.DRILL_COPPER;
                side.copperDrills++;
            }
        } else if (action == ActionSpace.BuildAction.MINE_LEAD.ordinal()) {
            if (side.copper >= SimRules.DRILL_COPPER && side.leadDrills < 8) {
                side.copper -= SimRules.DRILL_COPPER;
                side.leadDrills++;
            }
        } else if (action == ActionSpace.BuildAction.MINE_COAL.ordinal()) {
            if (side.copper >= SimRules.DRILL_COPPER && side.coalDrills < 12) {
                side.copper -= SimRules.DRILL_COPPER;
                side.coalDrills++;
            }
        } else if (action == ActionSpace.BuildAction.MINE_SAND.ordinal()) {
            if (side.copper >= SimRules.DRILL_COPPER && side.sandDrills < 8) {
                side.copper -= SimRules.DRILL_COPPER;
                side.sandDrills++;
            }
        } else if (action == ActionSpace.BuildAction.PROCESS_GRAPHITE.ordinal()) {
            if (side.copper >= SimRules.PRESS_COPPER && side.lead >= SimRules.PRESS_LEAD
                    && side.presses < 2) {
                side.copper -= SimRules.PRESS_COPPER;
                side.lead -= SimRules.PRESS_LEAD;
                side.presses++;
            }
        } else if (action == ActionSpace.BuildAction.PROCESS_SILICON.ordinal()) {
            if (side.copper >= SimRules.SMELTER_COPPER && side.lead >= SimRules.SMELTER_LEAD
                    && side.smelters < 2) {
                side.copper -= SimRules.SMELTER_COPPER;
                side.lead -= SimRules.SMELTER_LEAD;
                side.smelters++;
            }
        } else if (action == ActionSpace.BuildAction.POWER_COAL.ordinal()) {
            if (side.copper >= SimRules.GENERATOR_COPPER && side.lead >= SimRules.GENERATOR_LEAD
                    && side.generators < 4) {
                side.copper -= SimRules.GENERATOR_COPPER;
                side.lead -= SimRules.GENERATOR_LEAD;
                side.generators++;
            }
        } else if (action == ActionSpace.BuildAction.KILN_GLASS.ordinal()) {
            if (side.copper >= SimRules.KILN_COPPER && side.graphite >= SimRules.KILN_GRAPHITE
                    && side.lead >= SimRules.KILN_LEAD && side.kilns < 1) {
                side.copper -= SimRules.KILN_COPPER;
                side.graphite -= SimRules.KILN_GRAPHITE;
                side.lead -= SimRules.KILN_LEAD;
                side.kilns++;
            }
        }
    }

    private static void applyArmy(ArenaSide side, ArenaSide enemy, int action, int second) {
        if (action == ActionSpace.ArmyAction.ATTACK.ordinal()) {
            if (side.expedition == 0 && side.travelLeft == 0 && side.army >= 6) {
                int send = Math.max(4, Math.min(side.army - 2, Math.round(side.army * 0.65f)));
                if (send >= 4) {
                    side.army -= send;
                    side.expedition = send;
                    side.travelLeft = Math.max(4,
                            Math.round(side.map.travelSeconds() / side.formation.travel));
                    side.attacksSent++;
                }
            }
        } else if (action == ActionSpace.ArmyAction.DEFEND.ordinal()) {
            if ((side.siege > 0 || enemy.expedition > 0)
                    && side.duo < 8 && side.copper >= SimRules.DUO_COPPER) {
                side.copper -= SimRules.DUO_COPPER;
                side.duo++;
            }
        } else if (action == ActionSpace.ArmyAction.RETREAT.ordinal()) {
            if (side.expedition > 0 || side.travelLeft > 0) {
                side.army += side.expedition;
                side.expedition = 0;
                side.travelLeft = 0;
                side.retreats++;
            }
        }
    }

    private static void applyLayout(ArenaSide side, int action) {
        if (action == ActionSpace.LayoutAction.CROSS_JUNCTION.ordinal()) {
            side.formation = ArenaSide.Formation.WEDGE;
        } else if (action == ActionSpace.LayoutAction.DETOUR.ordinal()) {
            side.formation = ArenaSide.Formation.COLUMN;
        } else if (action == ActionSpace.LayoutAction.BRIDGE.ordinal()) {
            side.formation = ArenaSide.Formation.TURTLE;
        } else {
            side.formation = ArenaSide.Formation.LINE;
        }
    }

    /** 旧规则基线：固定阈值 + 直接进攻 + 固定横线编队，不使用多头网络。 */
    private static int[] baselineActions(ArenaSide side, ArenaSide enemy) {
        ActionSpace.BuildAction build;
        if (side.powerSat < 0.8f && side.generators < 4) {
            build = ActionSpace.BuildAction.POWER_COAL;
        } else if (side.copper < 90f && side.copperDrills < 8) {
            build = ActionSpace.BuildAction.MINE_COPPER;
        } else if (side.lead < 80f && side.leadDrills < 8) {
            build = ActionSpace.BuildAction.MINE_LEAD;
        } else if (side.coal < 90f && side.coalDrills < 12) {
            build = ActionSpace.BuildAction.MINE_COAL;
        } else if (side.sand < 80f && side.sandDrills < 8) {
            build = ActionSpace.BuildAction.MINE_SAND;
        } else if (side.graphite < 50f && side.presses < 2) {
            build = ActionSpace.BuildAction.PROCESS_GRAPHITE;
        } else if (side.silicon < 50f && side.smelters < 2) {
            build = ActionSpace.BuildAction.PROCESS_SILICON;
        } else {
            build = ActionSpace.BuildAction.HOLD;
        }

        ActionSpace.ArmyAction army;
        if (side.siege > 0 || enemy.expedition > 0) {
            army = ActionSpace.ArmyAction.DEFEND;
        } else if (side.army >= 8 && side.expedition == 0 && side.travelLeft == 0) {
            army = ActionSpace.ArmyAction.ATTACK;
        } else {
            army = ActionSpace.ArmyAction.GATHER;
        }

        return new int[]{
                build.ordinal(),
                army.ordinal(),
                ActionSpace.TargetAction.NONE.ordinal(),
                ActionSpace.LayoutAction.DIRECT.ordinal()
        };
    }

    // ---------------- 行军与战斗（编队加成） ----------------

    private static void resolveTravel(ArenaSide side, ArenaSide enemy) {
        if (side.travelLeft > 0) {
            side.travelLeft--;
            if (side.travelLeft == 0 && side.expedition > 0) {
                enemy.siege += side.expedition;
                side.expedition = 0;
            }
        }
    }

    private static void resolveCombat(ArenaSide defender, ArenaSide attacker, Random random) {
        if (defender.siege <= 0) {
            return;
        }
        float defense = defender.army * 1.05f + defender.duo * 1.6f
                + Math.min(4f, defender.metaglass * 0.04f);
        defense *= defender.formation.defense;
        if (defender.targetAction == ActionSpace.TargetAction.NEAREST_THREAT.ordinal()
                || defender.targetAction == ActionSpace.TargetAction.OWN_CORE.ordinal()) {
            defense *= 1.05f;
        }

        float attack = defender.siege * 2.6f * attacker.formation.attack;
        if (attacker.targetAction == ActionSpace.TargetAction.ENEMY_CORE.ordinal()) {
            attack *= 1.05f;
        }

        int attackerLoss = Math.min(defender.siege, Math.max(1, Math.round(defense * 0.04f)));
        int defenderLoss = Math.min(defender.army, Math.max(0, Math.round(attack * 0.04f)));
        defender.siege -= attackerLoss;
        defender.army -= defenderLoss;

        if (attack > defense * 0.7f && random.nextFloat() < 0.10f) {
            if (defender.duo > 0) {
                defender.duo--;
            } else if (defender.generators > 1) {
                defender.generators--;
            }
        }

        float breach = attack - defense * 0.85f;
        if (breach > 0f) {
            defender.coreHp = Math.max(0f, defender.coreHp - breach * 28f);
            defender.recentlyDamaged = true;
        }
    }

    // ---------------- 特征向量 ----------------

    static NnWorldView viewFor(ArenaSide self, ArenaSide enemy, int second) {
        float[] v = new float[NnWorldView.FEATURES];
        v[NnWorldView.COPPER] = clamp01(self.copper / 600f);
        v[NnWorldView.LEAD] = clamp01(self.lead / 300f);
        v[NnWorldView.COAL] = clamp01(self.coal / 300f);
        v[NnWorldView.SAND] = clamp01(self.sand / 200f);
        v[NnWorldView.SILICON] = clamp01(self.silicon / 200f);
        v[NnWorldView.GRAPHITE] = clamp01(self.graphite / 150f);
        v[NnWorldView.METAGLASS] = clamp01(self.metaglass / 100f);
        v[NnWorldView.ITEM_FILL] = clamp01((self.copper + self.lead + self.coal
                + self.sand + self.silicon + self.graphite) / 2000f);
        v[NnWorldView.COPPER_TREND] = 0.5f;
        v[NnWorldView.ECON_PHASE] = clamp01(second / (float) SimRules.MATCH_SECONDS);

        v[NnWorldView.POWER_SATISFACTION] = self.powerSat;
        v[NnWorldView.POWER_PRODUCED] = clamp01(self.generators * SimRules.GENERATOR_POWER / 6f);
        v[NnWorldView.POWER_NEEDED] = clamp01(self.powerDemand / 4f);
        v[NnWorldView.BATTERY] = 0f;
        v[NnWorldView.PLAN_COUNT] = 0f;
        v[NnWorldView.BUILDER_BUSY] = 0f;

        float ownArmy = self.army + self.expedition;
        float enemyArmy = enemy.army + enemy.expedition + enemy.siege;
        v[NnWorldView.ARMY] = clamp01(ownArmy / 20f);
        v[NnWorldView.ENEMY] = clamp01(enemyArmy / 20f);
        v[NnWorldView.ARMY_RATIO] = NnWorldView.ratio(ownArmy, enemyArmy);
        v[NnWorldView.GROUND] = clamp01(ownArmy / 20f);
        v[NnWorldView.AIR] = 0f;
        v[NnWorldView.ARMY_HEALTH] = self.coreHp > SimRules.CORE_HP * 0.5f ? 0.9f : 0.6f;
        v[NnWorldView.ENEMY_CORE] = 1f;

        v[NnWorldView.THREAT] = clamp01((self.siege + enemy.expedition * 0.5f) / 10f);
        v[NnWorldView.CORE_HEALTH] = self.corePercent();
        v[NnWorldView.CORE_DAMAGED] = self.recentlyDamaged ? 1f : 0f;
        v[NnWorldView.THREAT_PRESSURE] = clamp01(self.siege
                / Math.max(1f, self.army + self.duo * 1.5f));

        SimRules.MapSeed map = self.map;
        v[NnWorldView.ORE_COPPER] = clamp01(map.copperRich() / 1.2f);
        v[NnWorldView.ORE_LEAD] = clamp01(map.leadRich() / 1.25f);
        v[NnWorldView.ORE_COAL] = clamp01(map.coalRich() / 1.25f);
        v[NnWorldView.ORE_SAND] = clamp01(map.sandRich() / 1.25f);
        v[NnWorldView.ORE_TITANIUM] = clamp01(map.titaniumRich());

        v[NnWorldView.MATCH_TIME] = clamp01(second / 1200f);
        v[NnWorldView.DIFFICULTY] = 0.33f;
        v[NnWorldView.WAVE] = clamp01(self.attacksSent / 10f);
        return NnWorldView.of(v);
    }

    private static float clamp01(float value) {
        if (Float.isNaN(value)) {
            return 0f;
        }
        return Math.max(0f, Math.min(1f, value));
    }
}
