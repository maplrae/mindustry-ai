package mindustryai.server;

import arc.Core;
import arc.Events;
import arc.util.Log;
import arc.util.Time;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.EventType.Trigger;
import mindustry.game.Team;
import mindustry.game.Teams.BlockPlan;
import mindustry.gen.Building;
import mindustry.gen.Unit;
import mindustry.world.blocks.production.Drill.DrillBuild;
import mindustryai.act.Actuator;
import mindustryai.ai.SimpleBrain;
import mindustryai.observe.Observer;
import mindustryai.observe.TeamSnapshot;

/**
 * 专用服务器上的离线采矿测试（不启动客户端）。
 *
 * 只在 JVM 参数 `-Dmindustryai.serverTest=true` 时启用：
 * - 地图加载后接管指定队伍（默认 sharded），关闭原版 AI 和波次；
 * - 每帧调用 {@link SimpleBrain#update(Team)}，让 AI 用真实材料建造；
 * - 每 30 游戏秒打印核心资源、钻机数量和建造队列；
 * - 到达 `mindustryai.test.seconds` 后打印总结并退出服务器。
 *
 * 用法见 `server-test.ps1`。这不是正式玩法的一部分，默认完全不生效。
 */
public final class ServerMiningTest {

    private static final boolean ENABLED = Boolean.getBoolean("mindustryai.serverTest");

    private static Team team;
    private static boolean started;
    private static boolean startFailed;
    private static long startedAt;
    private static long nextSampleAt;
    private static long lastSampleAt;
    private static int lastCopper;
    private static int lastLead;
    private static int lastCoal;
    private static int lastSand;

    private ServerMiningTest() {
    }

    /** 由 mod 构造时调用；未开启系统属性时什么也不做。 */
    public static void install() {
        if (!ENABLED) {
            return;
        }
        Events.run(Trigger.update, ServerMiningTest::update);
        Log.info("[aimining] 服务器采矿测试已安装（-Dmindustryai.serverTest=true）");
    }

    private static void start() {
        if (!Vars.headless || !Vars.state.isGame() || Vars.state.map == null) {
            return;
        }

        String name = System.getProperty("mindustryai.test.team", "sharded");
        for (Team candidate : Team.all) {
            if (candidate != null && candidate.name.equalsIgnoreCase(name)) {
                team = candidate;
                break;
            }
        }

        if (team == null || team.core() == null) {
            if (!startFailed) {
                startFailed = true;
                Log.err("[aimining] 队伍 @ 还没有核心，稍后重试", name);
            }
            return;
        }
        started = true;

        var rules = team.rules();
        rules.rtsAi = false;
        rules.buildAi = false;
        rules.aiCoreSpawn = false;
        Vars.state.rules.waves = false;
        // 测试用：加快施工，但仍然真实扣材料、走 TeamData.plans。
        rules.buildSpeedMultiplier = Float.parseFloat(
                System.getProperty("mindustryai.test.buildSpeed", "8"));

        Actuator.ensureBuilders(team, team.core(), 3);

        // 注意：headless 下 Time.time 推进的是逻辑帧，不是真实秒；
        // 测试时长和采样必须用墙钟，否则 2 秒真实时间就会跑完 120 “游戏秒”。
        startedAt = System.nanoTime();
        lastSampleAt = startedAt;
        nextSampleAt = startedAt + 30_000_000_000L;
        lastCopper = 0;
        lastLead = 0;
        lastCoal = 0;
        lastSand = 0;

        Log.info("[aimining] start team=@ map=@", team.name, Vars.state.map.plainName());
        sample("start");
    }

    private static void update() {
        if (!started) {
            start();
            return;
        }
        if (team == null || !Vars.state.isGame()) {
            return;
        }

        SimpleBrain.update(team);
        if (team.core() != null) {
            Actuator.ensureBuilders(team, team.core(), 3);
        }

        long now = System.nanoTime();
        if (now >= nextSampleAt) {
            sample("sample");
            nextSampleAt = now + 30_000_000_000L;
        }

        float duration = Float.parseFloat(System.getProperty("mindustryai.test.seconds", "180"));
        if (now - startedAt >= duration * 1_000_000_000L) {
            sample("final");
            Log.info("[aimining] done realSeconds=@", Math.round((now - startedAt) / 1e9));
            System.exit(0);
        }
    }

    private static void sample(String tag) {
        if (team == null || team.core() == null) {
            return;
        }

        TeamSnapshot snapshot = Observer.snapshot(team);
        int mechanical = 0;
        int pneumatic = 0;
        int laser = 0;
        int copperDrills = 0;
        int leadDrills = 0;
        int coalDrills = 0;
        int sandDrills = 0;
        int beltPlans = 0;
        int drillPlans = 0;
        int otherPlans = 0;
        String firstPlan = "-";

        for (BlockPlan plan : team.data().plans) {
            if (plan.block == Blocks.conveyor) {
                beltPlans++;
            } else if (plan.block != null && plan.block.group == mindustry.world.meta.BlockGroup.drills) {
                drillPlans++;
            } else {
                otherPlans++;
            }
            if ("-".equals(firstPlan) && plan.block != null) {
                firstPlan = plan.block.name + "@" + plan.x + "," + plan.y;
            }
        }

        StringBuilder builders = new StringBuilder();
        for (Unit unit : team.data().units) {
            if (unit.controller() instanceof mindustry.ai.types.BuilderAI) {
                builders.append(unit.type.name).append("@")
                        .append(Math.round(unit.x / 8f)).append(",")
                        .append(Math.round(unit.y / 8f))
                        .append(" q=").append(unit.plans.size);
                var next = unit.buildPlan();
                if (next != null) {
                    builders.append(" ->").append(next.x).append(",").append(next.y);
                }
                builders.append(" ");
            }
        }

        for (Building building : team.data().buildings) {
            if (building.block == Blocks.mechanicalDrill) {
                mechanical++;
            } else if (building.block == Blocks.pneumaticDrill) {
                pneumatic++;
            } else if (building.block == Blocks.laserDrill) {
                laser++;
            }
            if (building instanceof DrillBuild drill) {
                if (drill.dominantItem == Items.copper) copperDrills++;
                else if (drill.dominantItem == Items.lead) leadDrills++;
                else if (drill.dominantItem == Items.coal) coalDrills++;
                else if (drill.dominantItem == Items.sand) sandDrills++;
            }
        }

        int copper = snapshot.item(Items.copper);
        int lead = snapshot.item(Items.lead);
        int coal = snapshot.item(Items.coal);
        int sand = snapshot.item(Items.sand);
        // 开头那次采样没有上一个参照点，间隔太短算出来的速率没有意义，直接报 0。
        float seconds = (System.nanoTime() - lastSampleAt) / 1e9f;
        boolean hasRate = !"start".equals(tag) && seconds >= 1f;

        Log.info("[aimining] @ t=@s core cu=@ pb=@ coal=@ sand=@ silicon=@ graphite=@"
                        + " rate cu=@/s pb=@/s coal=@/s sand=@/s"
                        + " drills mech=@ pneumatic=@ laser=@"
                        + " (cu=@ pb=@ coal=@ sand=@)"
                        + " plans=@ (belt=@ drill=@ other=@ first=@)"
                        + " builders=@ [@] stage=@",
                tag, Math.round((System.nanoTime() - startedAt) / 1e9),
                copper, lead, coal, sand, snapshot.item(Items.silicon),
                snapshot.item(Items.graphite),
                hasRate ? Math.round((copper - lastCopper) / seconds) : 0,
                hasRate ? Math.round((lead - lastLead) / seconds) : 0,
                hasRate ? Math.round((coal - lastCoal) / seconds) : 0,
                hasRate ? Math.round((sand - lastSand) / seconds) : 0,
                mechanical, pneumatic, laser,
                copperDrills, leadDrills, coalDrills, sandDrills,
                team.data().plans.size,
                beltPlans, drillPlans, otherPlans, firstPlan,
                Actuator.countBuilders(team), builders.toString().trim(),
                SimpleBrain.stageName(team));

        lastCopper = copper;
        lastLead = lead;
        lastCoal = coal;
        lastSand = sand;
        lastSampleAt = System.nanoTime();
    }
}
