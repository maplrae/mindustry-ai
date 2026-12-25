package mindustryai.server;

import arc.util.Log;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.world.blocks.production.Drill.DrillBuild;

import java.util.ArrayList;
import java.util.List;

/**
 * 工单 04：无头经济跑局的 5 条死锁/假死一票否决判定（测试专用，正式玩法零开销）。
 *
 * 只在 `-Dmindustryai.serverTest=true` 时由 {@link ServerMiningTest} 启用（enabled 才记账）；
 * `SimpleBrain` 通过 {@link #noteRouteFail} / {@link #noteNoReachableOre} 喂事件，
 * 未启用时这些调用是空操作，不影响正式玩法行为。
 *
 * 本类只负责从游戏世界采集输入（库存、钻机数、plans 签名、压机状态、建筑快照），
 * 全部窗口/阈值判定在纯 Java 的 {@link DeadlockRules}（可离线测试）。
 * 判定节拍：{@link #update} 每帧被调，内部每 60 tick 跑一轮全量判定。
 */
public final class DeadlockDetector {

    private static volatile boolean enabled;
    private static final DeadlockRules rules = new DeadlockRules();

    private DeadlockDetector() {
    }

    /** 由 ServerMiningTest.install() 在属性开启时调用；其余情况保持空操作。 */
    public static void setEnabled(boolean value) {
        enabled = value;
        if (value) {
            rules.reset();
        }
    }

    public static boolean isEnabled() {
        return enabled;
    }

    /** SimpleBrain 布线/分线失败事件（未启用时空操作）。 */
    public static void noteRouteFail(Team team, String label, int x, int y, String reason) {
        if (!enabled || team == null) {
            return;
        }
        DeadlockRules.Violation v = rules.noteRouteFail((long) Vars.state.tick, x, y, label, reason);
        if (v != null) {
            raise(v.rule, team, v.detail);
        }
    }

    /** SimpleBrain 无可达矿告警（Canyon 降级检查用，报告层读日志亦可）。 */
    public static void noteNoReachableOre(Team team, String item) {
        if (!enabled) {
            return;
        }
        Log.info("[aimining]   deadlock no-reachable-ore item=@（Canyon 降级预期信号）", item);
    }

    /** 每帧由 ServerMiningTest.update() 调用（enabled 时才做实际工作）；实际判定每 60 tick 一次。 */
    public static void update(Team team) {
        if (!enabled || team == null || team.core() == null) {
            return;
        }
        double tick = Vars.state.tick;
        if (tick - lastCheckTick < DeadlockRules.TICKS_PER_SECOND) {
            return;
        }
        lastCheckTick = tick;
        collectAndFeed(team, tick);
    }

    private static double lastCheckTick = -1;

    /** 从游戏世界采集输入并喂给纯状态机；所有判定在 DeadlockRules 里。 */
    private static void collectAndFeed(Team team, double tick) {
        var core = team.core();
        int[] stocks = {core.items.get(Items.copper), core.items.get(Items.lead),
                core.items.get(Items.coal), core.items.get(Items.sand)};
        int[] drills = new int[DeadlockRules.ORE_COUNT];
        List<long[]> presses = new ArrayList<>();
        List<double[]> buildings = new ArrayList<>();
        List<String> planEntries = new ArrayList<>();
        int planCount = 0;
        String planFirst = "-";

        for (Building building : team.data().buildings) {
            if (building instanceof DrillBuild drill && drill.dominantItem != null) {
                int idx = dominantIndex(drill.dominantItem.id);
                if (idx >= 0) {
                    drills[idx]++;
                }
            }
            if (building.block == Blocks.graphitePress && building.items != null) {
                presses.add(new long[]{posKey(building.tile.x, building.tile.y),
                        building.items.get(Items.graphite)});
            }
            int rot = building.block == Blocks.conveyor ? building.rotation : -1;
            buildings.add(new double[]{posKey(building.tile.x, building.tile.y),
                    building.block.id, rot});
        }

        for (var plan : team.data().plans) {
            planCount++;
            if (plan.block != null) {
                planEntries.add(plan.x + "," + plan.y + ":" + plan.block.id);
                if ("-".equals(planFirst)) {
                    planFirst = plan.block.name + "@" + plan.x + "," + plan.y;
                }
            }
        }

        String signature = DeadlockRules.planSignature(planEntries);
        List<DeadlockRules.Violation> raised = rules.feed(tick, stocks, drills, signature,
                planCount, planFirst, presses, core.items.get(Items.graphite),
                buildings, Blocks.conveyor.id);
        for (DeadlockRules.Violation v : raised) {
            raise(v.rule, team, v.detail);
        }
    }

    private static long posKey(int x, int y) {
        return ((long) x << 32) ^ (y & 0xffffffffL);
    }

    private static void raise(String rule, Team team, String detail) {
        String line = rule + " team=" + team.name + " tick=" + (long) Vars.state.tick + " " + detail;
        Log.err("[aimining] DEADLOCK-VIOLATION @", line);
    }

    /** 采样行摘要；isFinal 且有违规时打汇总标记。 */
    public static String summary(boolean isFinal) {
        if (!enabled) {
            return "off";
        }
        List<DeadlockRules.Violation> all = rules.violations();
        StringBuilder out = new StringBuilder("ok=").append(all.isEmpty()).append(" rules=");
        if (all.isEmpty()) {
            out.append('-');
        } else {
            List<String> lines = new ArrayList<>();
            for (DeadlockRules.Violation v : all) {
                lines.add(v.rule + " " + v.detail);
            }
            out.append(String.join(" | ", lines));
            if (isFinal) {
                Log.err("[aimining] DEADLOCK-VIOLATION-SUMMARY @", String.join(" || ", lines));
            }
        }
        return out.toString();
    }

    /** 报告层用：当前全部违规行。 */
    public static List<String> violationLines() {
        List<String> lines = new ArrayList<>();
        for (DeadlockRules.Violation v : rules.violations()) {
            lines.add(v.rule + " " + v.detail);
        }
        return lines;
    }

    public static void resetForNewGame() {
        if (!enabled) {
            return;
        }
        lastCheckTick = -1;
        rules.reset();
    }

    private static int dominantIndex(int itemId) {
        if (itemId == Items.copper.id) return 0;
        if (itemId == Items.lead.id) return 1;
        if (itemId == Items.coal.id) return 2;
        if (itemId == Items.sand.id) return 3;
        return -1;
    }
}
