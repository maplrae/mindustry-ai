package mindustryai.server;

import arc.Core;
import arc.Events;
import arc.math.Mathf;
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
import mindustry.type.Item;
import mindustry.world.Tile;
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
 * - 每 `mindustryai.test.sampleTicks`（默认 1800 = 30 游戏秒）打印核心资源、钻机数量和建造队列；
 * - 到达 `mindustryai.test.ticks`（没有时用 `mindustryai.test.seconds × 60`，默认 180s = 10,800 tick；
 *   30 游戏分钟 = 108,000 tick）后打印总结并退出服务器。
 *
 * 用法见 `server-test.ps1` 与 `harness-econ.ps1`（工单 03 底座）。这不是正式玩法的一部分，默认完全不生效。
 */
public final class ServerMiningTest {

    private static final boolean ENABLED = Boolean.getBoolean("mindustryai.serverTest");

    private static Team team;
    private static boolean started;
    private static boolean startFailed;
    /** 工单 03：计时与采样按 Vars.state.tick（游戏 tick），不再看墙钟秒。 */
    private static long startedAt;
    private static double startTick;
    private static double nextSampleTick;
    private static double lastSampleTick;
    private static double durationTicks;
    private static double sampleIntervalTicks;
    private static float speedFactor = 1f;
    /** 开局首帧之后重置起始 tick，避免把地图加载那一帧的超大 delta 计入计时。 */
    private static boolean firstFrameAfterStart;
    private static int lastCopper;
    private static int lastLead;
    private static int lastCoal;
    private static int lastSand;
    /** 公平性自检：开局时场上 Poly 数量；正式路径之后不应出现新的 Poly（只能来自核心单位/工厂）。 */
    private static int initialPoly;
    private static int peakPoly;
    /** 接管不变量自检：三项原版 AI 规则在整局采样中必须始终为 false。 */
    private static int vanillaRuleViolations;
    private static boolean roleDisabled;
    /** -RoleDisableAt 断言用：角色开启前记录的两队规则（快照恢复的期望值）。 */
    private static boolean preRolePlayerRts, preRolePlayerBuild, preRolePlayerSpawn;
    private static boolean preRoleEnemyRts, preRoleEnemyBuild, preRoleEnemySpawn;

    private ServerMiningTest() {
    }

    /** 由 mod 构造时调用；未开启系统属性时什么也不做。 */
    public static void install() {
        if (!ENABLED) {
            return;
        }
        DeadlockDetector.setEnabled(true);
        // 随机图（Fork/Maze/Fortress 的矿脉是加载时随机撒的）默认每局都不一样，
        // 没法判断一次改动是变好还是运气好。指定种子时在启动最早期就固定 Mathf.rand，
        // 地图过滤器的 randomize() 也用它，同一张图就能复现同一份矿脉。
        String seedValue = System.getProperty("mindustryai.test.seed", "");
        if (!seedValue.isBlank()) {
            long seed = Long.parseLong(seedValue.trim());
            Mathf.rand.setSeed(seed);
            Log.info("[aimining] 固定随机种子 @", seed);
        }
        // 工单 03：时长按 state.tick 计。显式 ticks 优先；没有时用 seconds（游戏秒）× 60 换算，
        // 默认 180 秒 = 10,800 tick；30 游戏分钟 = 108,000 tick。
        String ticksValue = System.getProperty("mindustryai.test.ticks", "").trim();
        if (!ticksValue.isBlank()) {
            durationTicks = Double.parseDouble(ticksValue);
        } else {
            durationTicks = Double.parseDouble(System.getProperty("mindustryai.test.seconds", "180")) * 60.0;
        }
        sampleIntervalTicks = Double.parseDouble(System.getProperty("mindustryai.test.sampleTicks", "1800"));
        speedFactor = Math.max(1f, Float.parseFloat(System.getProperty("mindustryai.test.speed", "1")));
        Events.run(Trigger.update, ServerMiningTest::update);
        Log.info("[aimining] 服务器采矿测试已安装 ticks=@ sampleTicks=@ speed=@（-Dmindustryai.serverTest=true）",
                durationTicks, sampleIntervalTicks, speedFactor);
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

        // 工单 06：无头验收可指定建造预设（-Dmindustryai.test.preset=economy-only 等）。
        // 缺省保持 Settings 当前值（默认 full-military 由 ModSettings 兜底）。
        String presetName = System.getProperty("mindustryai.test.preset", "").trim();
        if (!presetName.isEmpty()) {
            var preset = mindustryai.schedule.BuildPreset.parse(presetName);
            if (preset == null) {
                Log.err("[aimining] 未知预设 @（忽略，用当前设置）", presetName);
            } else {
                mindustryai.ModSettings.setBuildPreset(preset);
                Log.info("[aimining] 建造预设 @（@）", preset.id, mindustryai.schedule.BuildPreset.title(preset));
            }
        }

        var rules = team.rules();
        rules.rtsAi = false;
        rules.buildAi = false;
        rules.aiCoreSpawn = false;
        vanillaRuleViolations = 0;
        Vars.state.rules.waves = false;
        // 测试用：加快施工，但仍然真实扣材料、走 TeamData.plans。
        rules.buildSpeedMultiplier = Float.parseFloat(
                System.getProperty("mindustryai.test.buildSpeed", "8"));

        // 测试输入布景：无玩家无头局里原版不会自动生成核心单位（playerSpawn 需要玩家）。
        // 这里按核心自带的原生 unitType 预置一台核心工程单位（Alpha/Beta），
        // 等价于「核心初始单位」，用来验证施工池能接管原生核心单位而不是漏掉。
        // 正式玩法代码绝不这样做；测试专用开关 mindustryai.test.coreUnit 默认为 true。
        if (Boolean.parseBoolean(System.getProperty("mindustryai.test.coreUnit", "true"))) {
            seedCoreBuilder();
        }
        Actuator.adoptBuilders(team);

        // 工单 02 无头验收：mindustryai.test.role=enemy|duel 时走正常 RoleManager 开关，
        // 每帧调用 RoleManager.update()（专用服务器不触发 ClientLoadEvent，所以测试自己驱动），
        // 整局采样断言 rtsAi/buildAi/aiCoreSpawn 始终保持 false。
        String roleMode = System.getProperty("mindustryai.test.role", "").trim().toLowerCase();
        if (isRoleMode()) {
            // 验收布景：先让敌人队伍真的有核心，再记录接管前三项规则供 -RoleDisableAt 断言恢复。
            ensureEnemyCoreForRoleTest(roleMode);
            preRolePlayerRts = team.rules().rtsAi;
            preRolePlayerBuild = team.rules().buildAi;
            preRolePlayerSpawn = team.rules().aiCoreSpawn;
            Team enemyBefore = mindustryai.role.RoleManager.enemyTeam();
            if (enemyBefore != null) {
                preRoleEnemyRts = enemyBefore.rules().rtsAi;
                preRoleEnemyBuild = enemyBefore.rules().buildAi;
                preRoleEnemySpawn = enemyBefore.rules().aiCoreSpawn;
            }
        }
        if ("enemy".equals(roleMode)) {
            mindustryai.role.RoleManager.toggle(mindustryai.role.Role.ENEMY);
            Log.info("[aimining] role mode=enemy");
        } else if ("duel".equals(roleMode)) {
            mindustryai.role.RoleManager.toggle(mindustryai.role.Role.DUEL);
            Log.info("[aimining] role mode=duel");
        }

        // 工单 03：按 state.tick 计时与采样（30 游戏分钟 = 108,000 tick）。
        // 加速时同步把每帧 graphics delta 放大 speed 倍，state.tick 与 Time.delta 一起走，保持同步。
        if (speedFactor > 1f) {
            Vars.maxDeltaServer = Math.max(Vars.maxDeltaServer, speedFactor * 4f);
        }
        resetTickOrigin();
        firstFrameAfterStart = true;
        lastCopper = 0;
        lastLead = 0;
        lastCoal = 0;
        lastSand = 0;

        Log.info("[aimining] start team=@ map=@", team.name, Vars.state.map.plainName());
        DeadlockDetector.resetForNewGame();
        initialPoly = countPoly(team);
        peakPoly = initialPoly;
        logOres();
        sample("start");
    }

    /**
     * 测试布景：按核心自带 unitType 生成一台核心原生工程单位（Alpha/Beta），
     * 仅用于无头验收验证施工池接管核心原生单位；正式玩法路径不调用。
     */
    private static void seedCoreBuilder() {
        var core = team.core();
        if (core == null || !(core.block instanceof mindustry.world.blocks.storage.CoreBlock coreBlock)) {
            return;
        }
        for (Unit unit : team.data().units) {
            if (unit.type == coreBlock.unitType) {
                return;
            }
        }
        mindustry.type.UnitType type = coreBlock.unitType;
        Unit unit = type.create(team);
        unit.set(core);
        // 注意不能设 spawnedByCore(true)：原版 UnitComp.update 会立即 despawn 所有
        // spawnedByCore 且非玩家操控的单位；测试布景需要的是留在场上的核心原生工程单位。
        unit.add();
        Log.info("[aimining] seedCoreBuilder unit=@ controller=@ commandable=@",
                unit.type.name, unit.controller().getClass().getSimpleName(), unit.isCommandable());
    }

    private static void update() {
        if (!started) {
            start();
            return;
        }
        if (team == null || !Vars.state.isGame()) {
            return;
        }

        // 工单 03：请求的加速倍数同步到 graphics delta（Trigger.update 早于 Logic 的 state.tick 累加，
        // 所以本帧 state.tick 与 Time.delta 都按 speed 倍前进，Tick 与逻辑保持同步）。
        applySpeedPatch();

        if (firstFrameAfterStart) {
            // 地图加载那一帧的 delta 往往很大（一次加载几百毫秒），会把 tick 时钟一下推远；
            // 从下一帧开始重新对齐计时基准。
            firstFrameAfterStart = false;
            resetTickOrigin();
        }

        if (isRoleMode()) {
            // 角色模式下由 RoleManager 统一调度（enemy/duel），不重复驱动 SimpleBrain。
            mindustryai.role.RoleManager.update();
        } else {
            SimpleBrain.update(team);
        }
        if (team.core() != null) {
            Actuator.adoptBuilders(team);
            DeadlockDetector.update(team);
        }

        // 工单 03：采样按 state.tick 判定。
        double elapsedTicks = elapsedTicks();
        if (Vars.state.tick >= nextSampleTick) {
            sample("sample");
            nextSampleTick = Vars.state.tick + sampleIntervalTicks;
        }

        // 角色验收：到指定游戏秒数关闭角色，验证 disable 后按快照恢复（-RoleRestore）。
        if (isRoleMode() && !roleDisabled) {
            float disableAt = Float.parseFloat(System.getProperty("mindustryai.test.roleDisableAt", "0"));
            if (disableAt > 0f && elapsedTicks >= disableAt * 60.0) {
                roleDisabled = true;
                Team enemyForLog = mindustryai.role.RoleManager.enemyTeam();
                mindustryai.role.RoleManager.toggle("duel".equals(
                        System.getProperty("mindustryai.test.role", "").trim().toLowerCase())
                        ? mindustryai.role.Role.DUEL : mindustryai.role.Role.ENEMY);
                Team[] after = {team, enemyForLog};
                boolean[] expectedTeam = {true, false};
                boolean restored = true;
                String detail = "";
                for (int i = 0; i < after.length; i++) {
                    Team t = after[i];
                    if (t == null) {
                        continue;
                    }
                    var r = t.rules();
                    boolean match;
                    if (expectedTeam[i]) {
                        match = r.rtsAi == preRolePlayerRts && r.buildAi == preRolePlayerBuild
                                && r.aiCoreSpawn == preRolePlayerSpawn;
                    } else {
                        match = r.rtsAi == preRoleEnemyRts && r.buildAi == preRoleEnemyBuild
                                && r.aiCoreSpawn == preRoleEnemySpawn;
                    }
                    restored &= match;
                    detail += t.name + "(" + r.rtsAi + "," + r.buildAi + "," + r.aiCoreSpawn + ")"
                            + (match ? "=ok " : "=MISMATCH ");
                }
                Log.info("[aimining] role-disabled restored rules: ok=@ @", restored, detail.trim());
                if (!restored) {
                    Log.err("[aimining] VANILLA-AI-RESTORE-VIOLATION 关闭角色后规则未恢复接管前状态：@",
                            detail.trim());
                }
            }
        }

        // 工单 03：到达目标 tick 后采样 final 并退出；done 标记同时给 tick 与墙钟信息。
        if (elapsedTicks >= durationTicks) {
            sample("final");
            double wallSeconds = (System.nanoTime() - startedAt) / 1e9;
            Log.info("[aimining] done ticks=@ gameSeconds=@ wallSeconds=@ speed=@ tps=@",
                    Math.round(elapsedTicks), Math.round(elapsedTicks / 60.0),
                    Math.round(wallSeconds), speedFactor,
                    wallSeconds > 0.01 ? Math.round(elapsedTicks / wallSeconds) : 0);
            System.exit(0);
        }
    }

    /**
     * 工单 03：服务端加速补丁。把 MockGraphics 的 deltaTime 按 speed 放大，
     * 让 state.tick（Logic.update 读 graphics.getDeltaTime()*60）与 Time.delta
     * （ServerControl 的 delta provider，也读 graphics.getDeltaTime()）同步放大。
     */
    private static void applySpeedPatch() {
        if (speedFactor <= 1f || Core.graphics == null) {
            return;
        }
        try {
            java.lang.reflect.Field field = null;
            for (Class<?> c = Core.graphics.getClass(); c != null && field == null; c = c.getSuperclass()) {
                try {
                    field = c.getDeclaredField("deltaTime");
                } catch (NoSuchFieldException ignored) {
                    // 继续向上找父类
                }
            }
            if (field == null) {
                return;
            }
            field.setAccessible(true);
            // 上限 50ms：防止 GC/加载/多实例争抢时的超大帧被放大成跳秒。
            float raw = Math.min(field.getFloat(Core.graphics), 0.05f);
            field.setFloat(Core.graphics, raw * speedFactor);
        } catch (Throwable ignored) {
            // 加速补丁只是测试用；失败时仍按 1x 推进（tick 计时不受影响）。
        }
    }

    /** 重置计时基准：startTick 为起点，下一次采样与墙钟起点一起对齐。 */
    private static void resetTickOrigin() {
        startedAt = System.nanoTime();
        startTick = Vars.state.tick;
        lastSampleTick = startTick;
        nextSampleTick = startTick + sampleIntervalTicks;
    }

    /** 相对开局对齐点已推进的游戏 tick 数（state.tick 是 tick 口径）。 */
    private static double elapsedTicks() {
        return Vars.state.tick - startTick;
    }

    /** 打印核心附近与全图的矿格数量，用来核对固定种子是否复现、以及远矿分布。 */
    private static void logOres() {
        if (team == null || team.core() == null) {
            return;
        }
        int cx = team.core().tile.x;
        int cy = team.core().tile.y;
        Item[] ores = {Items.copper, Items.lead, Items.coal, Items.sand};
        int[] near = new int[ores.length];
        int[] total = new int[ores.length];
        for (int x = 0; x < Vars.world.width(); x++) {
            for (int y = 0; y < Vars.world.height(); y++) {
                Tile tile = Vars.world.tile(x, y);
                if (tile == null) {
                    continue;
                }
                Item drop = tile.drop();
                if (drop == null) {
                    continue;
                }
                for (int i = 0; i < ores.length; i++) {
                    if (ores[i] != drop) {
                        continue;
                    }
                    total[i]++;
                    if (Math.max(Math.abs(x - cx), Math.abs(y - cy)) <= 130) {
                        near[i]++;
                    }
                    break;
                }
            }
        }
        Log.info("[aimining] ores near130 cu=@ pb=@ coal=@ sand=@ | total cu=@ pb=@ coal=@ sand=@",
                near[0], near[1], near[2], near[3], total[0], total[1], total[2], total[3]);
    }

    /**
     * 工单 08：焦点批次状态摘要（无头采样行用）。
     * 形如 {@code mining:2/4} = 归属 mining、剩余 2、批次规模 4（remaining ≤ submittedTotal）；
     * 无焦点时是 "-"。
     */
    private static String focusSummary(mindustry.game.Team target) {
        var focus = SimpleBrain.focusSummary(target);
        if (focus == null) {
            return "-";
        }
        return focus;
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
            if (Actuator.isPoolBuilder(unit)) {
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

        StringBuilder stuck = new StringBuilder();
        int belts = 0;
        int heldCopper = 0;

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
            if (building.block.group == mindustry.world.meta.BlockGroup.transportation) {
                belts++;
            }
            // 核心以外的建筑里积压的铜：积在钻机/带子上说明料线断了，运不到核心。
            if (building.items != null
                    && !(building instanceof mindustry.world.blocks.storage.CoreBlock.CoreBuild)) {
                heldCopper += building.items.get(Items.copper);
            }
            if (building instanceof DrillBuild drill && drill.items.total() > 0) {
                // 钻机里积压的物品说明它的出料口没接上，运不到核心。
                stuck.append(drill.block.name).append("@")
                        .append(drill.tile.x).append(",").append(drill.tile.y)
                        .append(":").append(drill.dominantItem == null ? "-" : drill.dominantItem.name)
                        .append("=").append(drill.items.total())
                        .append("/").append(drill.block.itemCapacity).append(" ");
            }
        }

        int copper = snapshot.item(Items.copper);
        int lead = snapshot.item(Items.lead);
        int coal = snapshot.item(Items.coal);
        int sand = snapshot.item(Items.sand);
        // 工单 03：时间、速率都用 state.tick 换算成游戏秒（不再用墙钟秒）。
        double elapsedTicks = elapsedTicks();
        float seconds = (float) ((Vars.state.tick - lastSampleTick) / 60.0);
        boolean hasRate = !"start".equals(tag) && seconds >= 1f;

        Log.info("[aimining] @ t=@s tick=@ core cu=@ pb=@ coal=@ sand=@ silicon=@ graphite=@"
                        + " rate cu=@/s pb=@/s coal=@/s sand=@/s"
                        + " drills mech=@ pneumatic=@ laser=@"
                        + " (cu=@ pb=@ coal=@ sand=@)"
                        + " plans=@ (belt=@ drill=@ other=@ first=@)"
                        + " belts=@ heldCu=@"
                        + " focus=@"
                        + " builders=@ [@] stage=@",
                tag, Math.round(elapsedTicks / 60.0), Math.round(elapsedTicks),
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
                belts, heldCopper,
                focusSummary(team),
                Actuator.countBuilders(team), builders.toString().trim(),
                SimpleBrain.stageName(team));

        if (stuck.length() > 0) {
            Log.info("[aimining]   drill-backlog @", stuck.toString().trim());
        }
        int poly = countPoly(team);
        peakPoly = Math.max(peakPoly, poly);
        boolean fair = peakPoly <= initialPoly;
        Log.info("[aimining]   fair-builders initialPoly=@ poly=@ peakPoly=@ ok=@ pool=@ units=@",
                initialPoly, poly, peakPoly, fair, Actuator.countBuilders(team), describeUnits());
        if (!fair && "final".equals(tag)) {
            Log.err("[aimining] FAIR-BUILDER-VIOLATION 正式路径出现了新 Poly：initial=@ peak=@",
                    initialPoly, peakPoly);
        }
        // 工单 02：接管队伍的原版 AI / 核心刷兵三项在整局期间必须始终为 false。
        // 角色模式下检查 RoleManager 接管的全部队伍（team + enemyTeam，去重）。
        checkVanillaAiOff("final".equals(tag));
        // 工单 04：5 条死锁/假死判定的采样摘要（命中即一票否决）。
        Log.info("[aimining]   deadlock @", DeadlockDetector.summary("final".equals(tag)));
        StringBuilder structs = new StringBuilder();
        for (Building building : team.data().buildings) {
            if (isKeyStructure(building)) {
                structs.append(describeBuilding(building)).append(" ");
            }
        }
        Log.info("[aimining]   structs @", structs.length() == 0 ? "-" : structs.toString().trim());
        if ("final".equals(tag) && Boolean.getBoolean("mindustryai.test.dump")) {
            dumpTransport();
        }

        lastCopper = copper;
        lastLead = lead;
        lastCoal = coal;
        lastSand = sand;
        lastSampleTick = Vars.state.tick;
    }

    private static boolean isRoleMode() {
        String mode = System.getProperty("mindustryai.test.role", "").trim().toLowerCase();
        return "enemy".equals(mode) || "duel".equals(mode);
    }

    /** 角色验收布景：给敌人队伍铺一小块可建核心的地面并放一个核心，使它进入真实接管流程。 */
    private static void ensureEnemyCoreForRoleTest(String roleMode) {
        Team enemy = mindustryai.role.RoleManager.enemyTeam();
        if (enemy == null || enemy == team || enemy.core() != null) {
            return;
        }
        var enemyRules = enemy.rules();
        boolean beforeRts = enemyRules.rtsAi, beforeBuild = enemyRules.buildAi,
                beforeSpawn = enemyRules.aiCoreSpawn;
        // 测试布景：在核心 12 格外的空地上铺核心区放 coreShard（测试专用，不用于正式玩法）。
        boolean placed = false;
        int bx = -1, by = -1;
        outer:
        for (int r = 8; r < 40 && !placed; r++) {
            for (int dx = -r; dx <= r && !placed; dx++) {
                for (int dy = -r; dy <= r && !placed; dy++) {
                    if (Math.abs(dx) != r && Math.abs(dy) != r) {
                        continue;
                    }
                    Tile t0 = Vars.world.tile(team.core().tile.x + dx, team.core().tile.y + dy);
                    if (t0 == null || t0.block() != Blocks.air || t0.solid()) {
                        continue;
                    }
                    boolean ok = true;
                    for (int x = 0; x < 3 && ok; x++) {
                        for (int y = 0; y < 3 && ok; y++) {
                            Tile n = Vars.world.tile(t0.x + x, t0.y + y);
                            ok = n != null && n.block() == Blocks.air && !n.solid()
                                    && n.floor().allowCorePlacement;
                        }
                    }
                    if (ok) {
                        bx = t0.x + 1;
                        by = t0.y + 1;
                        placed = true;
                    }
                }
            }
        }
        if (!placed) {
            Log.warn("[aimining] role: 找不到可以放敌人核心的空地，敌人队伍将不会被接管");
            return;
        }
        for (int x = -2; x <= 2; x++) {
            for (int y = -2; y <= 2; y++) {
                Tile n = Vars.world.tile(bx + x, by + y);
                if (n != null) {
                    n.setFloor(Blocks.coreZone.asFloor());
                }
            }
        }
        Tile center = Vars.world.tile(bx, by);
        center.setBlock(Blocks.coreShard, enemy);
        // 还原布景前的三项规则，让 RoleManager 接管时读取真实接管前状态（用于验证 disable 恢复）。
        enemyRules.rtsAi = beforeRts;
        enemyRules.buildAi = beforeBuild;
        enemyRules.aiCoreSpawn = beforeSpawn;
        Log.info("[aimining] role: 测试布景已为 @ 放置核心 (coreShard @,@), 接管前规则 rtsAi=@ buildAi=@ aiCoreSpawn=@",
                enemy.name, bx, by, beforeRts, beforeBuild, beforeSpawn);
    }

    private static void checkVanillaAiOff(boolean isFinal) {
        Team[] teams = mindustryai.role.RoleManager.checkedTeamsForVanillaRules(team);
        StringBuilder detail = new StringBuilder();
        boolean allOff = true;
        for (Team t : teams) {
            var r = t.rules();
            boolean off = mindustryai.role.VanillaAiRules.isDisabled(r.rtsAi, r.buildAi, r.aiCoreSpawn);
            allOff &= off;
            detail.append(t.name).append("(").append(r.rtsAi).append(",")
                    .append(r.buildAi).append(",").append(r.aiCoreSpawn).append(") ");
        }
        if (!allOff) {
            vanillaRuleViolations++;
        }
        Log.info("[aimining]   vanilla-ai-off ok=@ violations=@ teams=@",
                allOff, vanillaRuleViolations, detail.toString().trim());
        if (!allOff) {
            // 工单 02 要求「整局期间始终保持 false」：任一次采样发现被打开就立即记录违规，
            // 下一次采样前被改回也不掩盖（server-test.ps1 检测到该标记即以退出码 1 失败）。
            Log.err("[aimining] VANILLA-AI-VIOLATION 接管队伍的原版 AI/核心刷兵被打开：@",
                    detail.toString().trim());
        }
    }

    private static String describeUnits() {
        StringBuilder out = new StringBuilder();
        out.append(team.data().units.size).append(":");
        for (Unit u : team.data().units) {
            out.append(u.type.name).append(" valid=").append(u.isValid())
                    .append(" ctrl=").append(u.controller() == null ? "null" : u.controller().getClass().getSimpleName())
                    .append(" cmd=").append(u.isCommandable())
                    .append(" pool=").append(Actuator.isPoolBuilder(u)).append(" ");
        }
        return out.toString().trim();
    }

    private static int countPoly(Team team) {
        int count = 0;
        for (Unit unit : team.data().units) {
            if (unit.isValid() && unit.type == mindustry.content.UnitTypes.poly) {
                count++;
            }
        }
        return count;
    }

    private static boolean isKeyStructure(Building building) {
        return building.block == Blocks.graphitePress
                || building.block == Blocks.siliconSmelter
                || building.block == Blocks.siliconCrucible
                || building.block == Blocks.combustionGenerator
                || building.block == Blocks.thermalGenerator
                || building.block == Blocks.kiln
                || building.block == Blocks.powerNode
                || building.block == Blocks.battery
                || building.block == Blocks.batteryLarge;
    }

    private static String describeBuilding(Building building) {
        StringBuilder out = new StringBuilder();
        out.append(building.block.name).append("@")
                .append(building.tile.x).append(",").append(building.tile.y)
                .append("r").append(building.rotation);
        if (building.items != null && building.items.total() > 0) {
            out.append("[");
            int[] first = {1};
            building.items.each((item, amount) -> {
                if (amount > 0) {
                    if (first[0] == 0) {
                        out.append(",");
                    }
                    out.append(item.name).append("=").append(amount);
                    first[0] = 0;
                }
            });
            out.append("]");
        } else {
            out.append("[]");
        }
        out.append(" en=").append(building.enabled ? 1 : 0);
        if (building.power != null) {
            out.append(" pw=").append(fmt(building.power.status));
            if (building.power.graph != null) {
                out.append(" gen=").append(fmt(building.power.graph.getPowerProduced()));
                out.append(" need=").append(fmt(building.power.graph.getPowerNeeded()));
                out.append(" grp=").append(Integer.toHexString(System.identityHashCode(building.power.graph)));
            }
        }
        if (building instanceof mindustry.world.blocks.power.PowerGenerator.GeneratorBuild gen) {
            out.append(" prod=").append(fmt(gen.productionEfficiency));
            out.append(" make=").append(fmt(gen.getPowerProduction()));
        }
        out.append(" ef=").append(fmt(building.efficiency));
        return out.toString();
    }

    private static String fmt(float value) {
        return String.format(java.util.Locale.ROOT, "%.2f", value);
    }

    /** 结束前把所有建筑的坐标、朝向、库存和电力状态打出来，便于离线核对线路有没有接错。 */
    private static void dumpTransport() {
        StringBuilder out = new StringBuilder();
        int count = 0;
        for (Building building : team.data().buildings) {
            if (count++ >= 600) {
                out.append("...");
                break;
            }
            out.append(describeBuilding(building)).append(" ");
        }
        Log.info("[aimining] dump @", out.toString().trim());
    }
}
