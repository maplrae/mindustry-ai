package mindustryai.debug;

import arc.Core;
import arc.struct.Seq;
import arc.util.Log;
import arc.util.Time;
import mindustry.Vars;
import mindustry.ai.types.BuilderAI;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.content.UnitTypes;
import mindustry.entities.units.BuildPlan;
import mindustry.game.Team;
import mindustry.gen.Unit;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.ConstructBlock;
import mindustry.world.blocks.units.UnitFactory.UnitFactoryBuild;
import mindustryai.ai.CompanionAI;

/**
 * M0 技术验证动作。全部从调试面板触发，不做任何自动开局逻辑。
 */
public final class M0Tests {

    /** 调试时生成的工程单位，建造结束或超时后自动回收。 */
    private static final Seq<TempBuilder> builders = new Seq<>();
    private static final float IDLE_SECONDS = 3f;
    private static final float MAX_LIFE_SECONDS = 180f;

    private static final class TempBuilder {
        final Unit unit;
        float idle, life;

        TempBuilder(Unit unit) {
            this.unit = unit;
        }
    }

    private M0Tests() {
    }

    /** 每帧检查调试工程单位，避免 Poly 建造完成后一直留在场上。 */
    public static void update() {
        for (int i = builders.size - 1; i >= 0; i--) {
            TempBuilder entry = builders.get(i);
            Unit unit = entry.unit;

            if (unit == null || !unit.isValid()) {
                builders.remove(i);
                continue;
            }

            entry.life += Time.delta;
            if (unit.isBuilding()) {
                entry.idle = 0f;
            } else {
                entry.idle += Time.delta;
            }

            if (entry.idle >= IDLE_SECONDS * Time.toSeconds || entry.life >= MAX_LIFE_SECONDS * Time.toSeconds) {
                unit.remove();
                builders.remove(i);
                Log.info("[mindustry-ai] 已回收调试工程单位");
            }
        }
    }

    /** 验证：给玩家队伍生成一个挂自定义 controller 的单位。 */
    public static void spawnAlly() {
        Unit playerUnit = requirePlayer();
        if (playerUnit == null) {
            return;
        }

        Unit ally = UnitTypes.dagger.spawn(Vars.player.team(), playerUnit.x + 40f, playerUnit.y);
        if (ally == null) {
            toast("友军生成失败（可能达到单位上限）");
            return;
        }

        CompanionAI ai = new CompanionAI(playerUnit);
        ai.unit(ally);
        ally.controller(ai);

        toast("已生成友军 Dagger：跟随玩家并自动攻击");
    }

    /** 验证：生成敌对单位，确认阵营、AI 控制器正常。 */
    public static void spawnEnemy() {
        float x = Core.input.mouseWorldX();
        float y = Core.input.mouseWorldY();

        if (Vars.world.tileWorld(x, y) == null) {
            toast("鼠标位置在地图外");
            return;
        }

        Unit enemy = UnitTypes.dagger.spawn(Team.crux, x, y);
        if (enemy == null) {
            toast("敌军生成失败");
            return;
        }

        toast("已在鼠标位置生成 Crux Dagger");
    }

    /**
     * 调试面板：只读查看 Crux 队伍当前的原版 AI 规则。
     *
     * 本 mod 接管的队伍固定 rtsAi/buildAi/aiCoreSpawn=false（工单 02 不变量），
     * 这里不再提供“打开原版 RTS/核心刷兵”的调试开关，避免调试后残留刷兵。
     */
    public static void toggleCruxRts() {
        if (!Vars.state.isGame()) {
            toast("请先进入游戏");
            return;
        }

        var rule = Team.crux.rules();
        toast("Crux 规则（只读）：RTS=" + rule.rtsAi
                + "，Build=" + rule.buildAi + "，核心刷兵=" + rule.aiCoreSpawn);
    }

    /** 验证：BuildPlan + 工程单位 + 核心材料扣除的真实建造流程。 */
    public static void testBuild() {
        Unit playerUnit = requirePlayer();
        if (playerUnit == null) {
            return;
        }

        Team team = playerUnit.team();
        Block block = Blocks.copperWall;
        int cx = (int) (playerUnit.x / Vars.tilesize);
        int cy = (int) (playerUnit.y / Vars.tilesize);
        int[] pos = findPlace(block, team, cx, cy);

        if (pos == null) {
            toast("附近找不到合法的建造位置");
            return;
        }

        Unit builder = mindustryai.act.Actuator.spawnDebugBuilder(team,
                playerUnit.x, playerUnit.y + 28f);
        if (builder == null) {
            toast("工程单位生成失败（可能达到单位上限）");
            return;
        }

        BuilderAI ai = new BuilderAI();
        ai.unit(builder);
        builder.controller(ai);
        builder.addBuild(new BuildPlan(pos[0], pos[1], 0, block));
        builders.add(new TempBuilder(builder));

        toast("已下单：Poly 将在 (" + pos[0] + ", " + pos[1] + ") 建造铜墙");
    }

    /**
     * 验证：UnitFactory 生产链路。
     *
     * 调试用途：直接完成建筑、放置供电、填材料，并把进度推到临近完成。
     * 正式经济 AI 会走真实建造、物流和供电，不会用这段代码。
     */
    public static void testFactory() {
        Unit playerUnit = requirePlayer();
        if (playerUnit == null) {
            return;
        }

        Team team = playerUnit.team();
        int cx = (int) (playerUnit.x / Vars.tilesize);
        int cy = (int) (playerUnit.y / Vars.tilesize);

        int[] factoryPos = findPlace(Blocks.groundFactory, team, cx + 3, cy);
        if (factoryPos == null) {
            toast("附近没有 3x3 空地放工厂");
            return;
        }

        Tile factoryTile = Vars.world.tile(factoryPos[0], factoryPos[1]);
        ConstructBlock.constructFinish(factoryTile, Blocks.groundFactory, null, (byte) 0, team, null);

        if (!(factoryTile.build instanceof UnitFactoryBuild factory)) {
            toast("工厂放置失败");
            Log.warn("[mindustry-ai] factory tile build is @", factoryTile.build);
            return;
        }

        // 供电：沙盒电源，调试用。正式版本走电网。
        int[] powerPos = findPlace(Blocks.powerSource, team, factoryPos[0] - 3, factoryPos[1]);
        if (powerPos != null) {
            ConstructBlock.constructFinish(Vars.world.tile(powerPos[0], powerPos[1]),
                    Blocks.powerSource, null, (byte) 0, team, null);
        }

        // 地面工厂第一个计划是 Dagger：10 硅 + 10 铅。
        factory.items.add(Items.silicon, 80);
        factory.items.add(Items.lead, 80);
        factory.currentPlan = 0;
        // 推到还差 30 tick，便于快速观察出兵。
        factory.progress = 60f * 15f - 30f;

        toast("工厂测试：供电+材料已就绪，Dagger 即将产出");
    }

    private static Unit requirePlayer() {
        if (Vars.player == null || Vars.player.dead() || Vars.player.unit() == null) {
            toast("没有可用的玩家单位");
            return null;
        }
        return Vars.player.unit();
    }

    /** 从中心向外找第一个合法放置点。 */
    private static int[] findPlace(Block block, Team team, int cx, int cy) {
        for (int radius = 2; radius <= 14; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dy = -radius; dy <= radius; dy++) {
                    if (Math.max(Math.abs(dx), Math.abs(dy)) != radius) {
                        continue;
                    }
                    int x = cx + dx;
                    int y = cy + dy;
                    if (Vars.world.tile(x, y) == null) {
                        continue;
                    }
                    if (Build.validPlaceIgnoreUnits(block, team, x, y, 0, true, true)) {
                        return new int[]{x, y};
                    }
                }
            }
        }
        return null;
    }

    private static void toast(String text) {
        Log.info("[mindustry-ai] " + text);
        if (!Vars.headless && Vars.ui != null) {
            Vars.ui.showInfoToast(text, 4f);
        }
    }
}
