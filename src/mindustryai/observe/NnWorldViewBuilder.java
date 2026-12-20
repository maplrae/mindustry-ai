package mindustryai.observe;

import mindustry.Vars;
import mindustry.ai.types.BuilderAI;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.game.Teams.BlockPlan;
import mindustry.gen.Building;
import mindustry.gen.Unit;
import mindustry.type.Item;
import mindustry.world.Block;
import mindustry.world.Tile;
import mindustry.world.blocks.power.PowerGraph;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustry.world.meta.BlockGroup;
import mindustryai.Difficulty;
import mindustryai.nn.NnWorldView;

/**
 * 游戏侧把队伍状态和世界信息填进 {@link NnWorldView}（38 维，只读观察，不修改世界）。
 *
 * 与 0.6.0 的 {@link WorldViewBuilder}（16 维军队姿态网络）并存：
 * v2 多了电力、建造队列、军队构成、地图矿点等信息，供多头网络 v2 使用。
 */
public final class NnWorldViewBuilder {

    private static final int TEAMS = 256;
    private static final int CACHE_RADIUS = 90;

    private static final int[] oreCoreX = new int[TEAMS];
    private static final int[] oreCoreY = new int[TEAMS];
    private static final float[][] oreCache = new float[TEAMS][5];
    private static final boolean[] oreCached = new boolean[TEAMS];

    private NnWorldViewBuilder() {
    }

    /**
     * 构建当前队伍的特征向量。
     *
     * @param team              观察队伍
     * @param snapshot          同一时刻的队伍快照（经济/威胁等）
     * @param enemyUnits        核心威胁半径内的敌方单位数
     * @param enemyCorePresent  地图上是否还有敌方核心
     */
    public static NnWorldView build(Team team, TeamSnapshot snapshot,
                                    int enemyUnits, boolean enemyCorePresent) {
        if (team == null || snapshot == null || snapshot.core == null) {
            return NnWorldView.of();
        }
        CoreBuild core = snapshot.core;
        float[] values = new float[NnWorldView.FEATURES];

        // 经济
        values[NnWorldView.COPPER] = NnWorldView.clamp01(snapshot.item(Items.copper) / 5000f);
        values[NnWorldView.LEAD] = NnWorldView.clamp01(snapshot.item(Items.lead) / 3000f);
        values[NnWorldView.COAL] = NnWorldView.clamp01(snapshot.item(Items.coal) / 2000f);
        values[NnWorldView.SAND] = NnWorldView.clamp01(snapshot.item(Items.sand) / 2000f);
        values[NnWorldView.SILICON] = NnWorldView.clamp01(snapshot.item(Items.silicon) / 2000f);
        values[NnWorldView.GRAPHITE] = NnWorldView.clamp01(snapshot.item(Items.graphite) / 500f);
        values[NnWorldView.METAGLASS] = NnWorldView.clamp01(snapshot.item(Items.metaglass) / 1000f);
        int capacity = Math.max(1, snapshot.itemCapacity());
        values[NnWorldView.ITEM_FILL] = NnWorldView.clamp01(snapshot.totalItems() / (float) capacity);
        values[NnWorldView.COPPER_TREND] = 0.5f;
        values[NnWorldView.ECON_PHASE] = NnWorldView.clamp01((float)(Vars.state.tick / 60.0 / 600.0));

        // 电力、建造队列、军队构成（一次遍历建筑和单位）
        PowerGraph graph = null;
        int plans = 0;
        int beltPlans = 0;
        int drillPlans = 0;
        int factoryPlans = 0;
        for (Building building : team.data().buildings) {
            if (graph == null && building.power != null && building.power.graph != null) {
                graph = building.power.graph;
            }
        }
        for (BlockPlan plan : team.data().plans) {
            if (plan.block == null) {
                continue;
            }
            plans++;
            if (plan.block.group == BlockGroup.transportation) {
                beltPlans++;
            } else if (plan.block.group == BlockGroup.drills) {
                drillPlans++;
            } else {
                factoryPlans++;
            }
        }
        int builders = 0;
        int busyBuilders = 0;
        int ground = 0;
        int air = 0;
        float healthSum = 0f;
        int combatUnits = 0;
        for (Unit unit : team.data().units) {
            if (!unit.isValid()) {
                continue;
            }
            boolean builder = unit.controller() instanceof BuilderAI || unit.type.buildSpeed > 0f;
            if (builder) {
                builders++;
                if (unit.buildPlan() != null) {
                    busyBuilders++;
                }
                continue;
            }
            combatUnits++;
            healthSum += unit.maxHealth > 0f ? unit.health / unit.maxHealth : 0f;
            if (unit.type.flying) {
                air++;
            } else {
                ground++;
            }
        }

        if (graph != null) {
            float produced = Math.max(0f, graph.getPowerProduced());
            float needed = Math.max(0f, graph.getPowerNeeded());
            values[NnWorldView.POWER_SATISFACTION] = needed <= 0.001f
                    ? 1f : NnWorldView.clamp01(produced / needed);
            values[NnWorldView.POWER_PRODUCED] = NnWorldView.clamp01(produced / 10f);
            values[NnWorldView.POWER_NEEDED] = NnWorldView.clamp01(needed / 10f);
            float batteryCapacity = graph.getBatteryCapacity();
            values[NnWorldView.BATTERY] = batteryCapacity <= 0f
                    ? 0f : NnWorldView.clamp01(graph.getBatteryStored() / batteryCapacity);
        }
        values[NnWorldView.PLAN_COUNT] = NnWorldView.clamp01(plans / 64f);
        values[NnWorldView.PLAN_BELTS] = NnWorldView.clamp01(beltPlans / 64f);
        values[NnWorldView.PLAN_DRILLS] = NnWorldView.clamp01(drillPlans / 16f);
        values[NnWorldView.PLAN_FACTORIES] = NnWorldView.clamp01(factoryPlans / 8f);
        values[NnWorldView.BUILDER_BUSY] = builders <= 0
                ? 0f : NnWorldView.clamp01(busyBuilders / (float) builders);

        values[NnWorldView.ARMY] = NnWorldView.clamp01(combatUnits / 20f);
        values[NnWorldView.ENEMY] = NnWorldView.clamp01(enemyUnits / 20f);
        values[NnWorldView.ARMY_RATIO] = NnWorldView.ratio(combatUnits, enemyUnits);
        values[NnWorldView.GROUND] = NnWorldView.clamp01(ground / 20f);
        values[NnWorldView.AIR] = NnWorldView.clamp01(air / 10f);
        values[NnWorldView.ARMY_HEALTH] = combatUnits <= 0 ? 0f
                : NnWorldView.clamp01(healthSum / combatUnits);
        values[NnWorldView.ENEMY_CORE] = enemyCorePresent ? 1f : 0f;

        // 威胁
        values[NnWorldView.THREAT] = NnWorldView.clamp01(snapshot.threat / 20f);
        values[NnWorldView.CORE_HEALTH] = core.maxHealth <= 0f ? 0f
                : NnWorldView.clamp01(core.health / core.maxHealth);
        values[NnWorldView.CORE_DAMAGED] = core.wasRecentlyDamaged() ? 1f : 0f;
        values[NnWorldView.THREAT_PRESSURE] = NnWorldView.clamp01(
                snapshot.threat / Math.max(1f, combatUnits + 1f));

        // 地图矿点（按核心位置缓存）
        float[] ores = oreCache(team, core);
        if (ores != null) {
            System.arraycopy(ores, 0, values, NnWorldView.ORE_COPPER, ores.length);
        }

        // 时间
        values[NnWorldView.MATCH_TIME] = NnWorldView.clamp01((float)(Vars.state.tick / 60.0 / 1200.0));
        values[NnWorldView.DIFFICULTY] = NnWorldView.clamp01(Difficulty.current().ordinal() / 3f);
        values[NnWorldView.WAVE] = NnWorldView.clamp01(Vars.state.wave / 50f);
        return NnWorldView.of(values);
    }

    private static float[] oreCache(Team team, CoreBuild core) {
        if (team.id < 0 || team.id >= TEAMS) {
            return null;
        }
        int cx = core.tile.x;
        int cy = core.tile.y;
        if (oreCached[team.id] && oreCoreX[team.id] == cx && oreCoreY[team.id] == cy) {
            return oreCache[team.id];
        }
        Item[] items = {Items.copper, Items.lead, Items.coal, Items.sand, Items.titanium};
        int[] counts = new int[items.length];
        int width = Vars.world.width();
        int height = Vars.world.height();
        for (int y = Math.max(0, cy - CACHE_RADIUS); y <= Math.min(height - 1, cy + CACHE_RADIUS); y++) {
            for (int x = Math.max(0, cx - CACHE_RADIUS); x <= Math.min(width - 1, cx + CACHE_RADIUS); x++) {
                Tile tile = Vars.world.tile(x, y);
                if (tile == null || tile.solid()) {
                    continue;
                }
                Item drop = tile.drop();
                if (drop == null) {
                    continue;
                }
                for (int i = 0; i < items.length; i++) {
                    if (items[i] == drop) {
                        counts[i]++;
                        break;
                    }
                }
            }
        }
        for (int i = 0; i < items.length; i++) {
            oreCache[team.id][i] = NnWorldView.clamp01(counts[i] / 200f);
        }
        oreCoreX[team.id] = cx;
        oreCoreY[team.id] = cy;
        oreCached[team.id] = true;
        return oreCache[team.id];
    }
}
